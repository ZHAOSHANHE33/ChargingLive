package com.fish.charging.service

import android.app.NotificationManager
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.os.BatteryManager
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.fish.charging.core.AppSettings
import com.fish.charging.core.BatterySample
import com.fish.charging.core.ChargeSession
import com.fish.charging.core.PowerBus
import com.fish.charging.core.PowerReader
import com.fish.charging.core.SampleRate
import com.fish.charging.core.SampleStore
import com.fish.charging.core.SessionRepository
import com.fish.charging.watch.WatchMonitor
import com.fish.charging.watch.WatchNotifier

/**
 * 采样前台服务。
 *
 * 这是整个方案的核心：**采样与查看解耦**。
 * 服务在熄屏时也照常采样（充电状态下 Android 不会进入 Doze，所以不需要 wakelock），
 * 用户点亮屏幕时看到的"熄屏峰值"早就已经记录好了 —— 不需要在亮屏期间去测量。
 *
 * 同时负责充电会话的生命周期：插上即开一段，拔掉/换充电器即落盘成一条记录。
 *
 * 前台通知只在**插着电**时存在。未充电时调用 [goBackground] 撤掉通知并降级为普通服务，
 * 因为一个常驻的"0.0 W"通知既没用也碍眼；服务本身留着，这样再次插电可以立刻恢复，
 * 不必依赖系统重新拉起进程。
 */
class PowerSamplerService : Service() {

    companion object {
        private const val TAG = "PowerSampler"

        /** 少于这么多次采样视为误插，不值得记一条会话。 */
        private const val MIN_SAMPLES_FOR_SESSION = 5

        /**
         * 草稿落盘间隔。
         *
         * ColorOS 冻结进程时不给 `onDestroy`，内存里的采样会随进程一起消失。
         * 每 60 秒存一份，最坏情况也只丢最后 1 分钟。
         */
        private const val DRAFT_INTERVAL_MS = 60_000L

        /**
         * 起点最多往回补多久。
         *
         * 拔电后服务并没有停，仍然每 10 秒采一次，所以"最后一次确认没插电"的时刻
         * 离真正的插电时刻通常只差一个采样间隔。但如果进程刚被冻结过，这个时刻
         * 可能是几小时前的，那就不能用了，否则"已充 3 小时"会离谱到可笑。
         */
        private const val MAX_BACKFILL_MS = 10 * 60_000L

        /**
         * 启动采样。
         *
         * 只在插着电时调用 —— 前台服务必须立刻挂一条通知，
         * 未充电时启动会闪一下"0.0 W"，正是要避免的观感。
         */
        fun start(context: Context) {
            val intent = Intent(context, PowerSamplerService::class.java)
            val ok = runCatching { ContextCompat.startForegroundService(context, intent) }.isSuccess
            if (!ok) {
                // 从后台广播里启动可能被 FGS 限制拦下，退一步用普通服务：
                // 广播处理期间应用处于临时白名单，普通服务是允许启动的。
                runCatching { context.startService(intent) }
            }
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, PowerSamplerService::class.java))
        }

        /** 当前是否插着电（读 sticky 广播，不注册常驻接收器）。 */
        fun isPlugged(context: Context): Boolean {
            val intent = context.registerReceiver(
                null,
                IntentFilter(Intent.ACTION_BATTERY_CHANGED),
            ) ?: return false
            return intent.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) != 0
        }
    }

    private lateinit var reader: PowerReader
    private lateinit var settings: AppSettings
    private lateinit var repository: SessionRepository

    private val handler = Handler(Looper.getMainLooper())

    private var running = false
    private var foreground = false
    /** 系统拒绝晋升前台服务时置位，避免每个采样周期都重试一次。 */
    private var fgBlocked = false
    private var screenOn = true
    private var pluggedAt = 0L
    private var lastPlugged = Int.MIN_VALUE
    private var lastNotifyAt = 0L
    private var nextInterval = 1_000L
    /** 上一次写草稿的时刻，节流用。 */
    private var lastDraftAt = 0L
    /**
     * 最后一次确认"没插电"的采样时刻。
     *
     * 用来把充电会话的起点倒推回去 —— 之前直接用"服务第一次看到插电"的时刻，
     * 而服务可能是插上之后一两分钟才被闹钟/JobScheduler 拉起的，
     * 那样"已充多久"从第一秒起就是少的。
     */
    private var lastUnpluggedAt = 0L
    /** 拔电后要补发的那条"本次结果"，在 transition 里产生、在拔电分支里发出去。 */
    private var pendingSummary: ChargeSession? = null

    /**
     * 屏幕状态订阅。
     *
     * 只作为"及时发现"的加速通道 —— 真正判定一律走 [PowerManager.isInteractive]，
     * 因为广播会丢：进程被冻结期间的通知收不到，服务重建时也会错过时机。
     * 之前"熄屏峰值恒为 0"就是栽在只信这个标志上。
     */
    private val screenReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            when (intent?.action) {
                Intent.ACTION_SCREEN_ON -> screenOn = true
                Intent.ACTION_SCREEN_OFF -> screenOn = false
            }
        }
    }

    /**
     * 拔电的即时通知。
     *
     * 靠 10 秒轮询发现拔电太迟钝，而且拔电后第一次采样如果没赶上，
     * 整段会话的收尾就要等到下一次 tick。运行时注册能立刻收到。
     *
     * 注意：进程被冻结时这个广播同样收不到 —— 那种情况交给 [ChargingAlarm] 兜底。
     */
    private val powerReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action != Intent.ACTION_POWER_DISCONNECTED) return
            handler.post {
                runCatching { sampleOnce() }
                    .onFailure { Log.e(TAG, "拔电即时采样失败", it) }
            }
        }
    }

    private val ticker = object : Runnable {
        override fun run() {
            if (!running) return
            try {
                sampleOnce()
            } catch (t: Throwable) {
                // 任何一处异常都不能让采样的自循环断掉：一旦断掉，
                // 通知会永远停在最后一个数字上，看起来就像"通知不刷新"。
                Log.e(TAG, "本轮采样失败，已跳过", t)
            }
            // 手表监控借这趟车，不另开前台服务。
            // 它内部有 30 秒节流，不会跟着 0.5 秒的采样频率把 BLE 跑满。
            runCatching { WatchMonitor.tick(this@PowerSamplerService) }
                .onFailure { Log.e(TAG, "手表 tick 失败", it) }
            // 哪怕上面出错，也要把下一次排上
            handler.postDelayed(this, nextInterval.coerceIn(500L, 60_000L))
        }
    }

    override fun onCreate() {
        super.onCreate()
        reader = PowerReader(this)
        settings = AppSettings.get(this)
        repository = SessionRepository.get(this)
        screenOn = isScreenOn()

        // 手表的两条渠道（充电中 / 低电量）在这里一次建好，
        // 避免第一次触发时渠道还没建完就把通知丢了
        runCatching { WatchNotifier.ensureChannels(this) }

        ContextCompat.registerReceiver(
            this,
            screenReceiver,
            IntentFilter().apply {
                addAction(Intent.ACTION_SCREEN_ON)
                addAction(Intent.ACTION_SCREEN_OFF)
            },
            ContextCompat.RECEIVER_NOT_EXPORTED,
        )

        ContextCompat.registerReceiver(
            this,
            powerReceiver,
            IntentFilter(Intent.ACTION_POWER_DISCONNECTED),
            ContextCompat.RECEIVER_NOT_EXPORTED,
        )
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (!running) {
            running = true
            // 前台服务必须在 5 秒内挂通知，否则系统会判 ANR
            startAsForeground(placeholderSample())

            if (!isPlugged(this)) {
                // 从后台被重新拉起时可能早就拔掉了，别留着一条"等待中"
                goBackground()
                // 上次拔电那一刻进程可能已经被冻结，这条汇报现在补上
                reportPendingIfAny()
            } else {
                // 还在充电 —— 说明上一次只是服务重启，不是真的结束，
                // 把"待汇报"撤掉，免得充到一半冒出"充电结束"
                repository.clearPendingReport()
            }

            PowerBus.running.value = true
            handler.post(ticker)
        }
        return START_STICKY
    }

    override fun onDestroy() {
        running = false
        handler.removeCallbacksAndMessages(null)
        // 服务被杀时如果还在充电，把这一段草稿会话落盘，别让数据白丢
        runCatching { finalizeSession(endSoc = PowerBus.latest.value?.soc, plugged = lastPlugged) }
        runCatching { unregisterReceiver(screenReceiver) }
        runCatching { unregisterReceiver(powerReceiver) }
        cancelNotification()
        PowerBus.running.value = false
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    // ── 前台状态切换 ──────────────────────────────────────────────────────────

    private fun startAsForeground(sample: BatterySample) {
        if (foreground || fgBlocked) return
        val ok = runCatching {
            ServiceCompat.startForeground(
                this,
                LiveUpdateNotifier.NOTIFICATION_ID,
                LiveUpdateNotifier.build(
                    context = this,
                    sample = sample,
                    displayWatts = PowerBus.displayWatts.value,
                    peakWatts = peakWatts(),
                    elapsedMs = elapsedMs(System.currentTimeMillis()),
                    promote = settings.liveUpdateEnabled,
                ),
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE,
            )
        }.isSuccess
        foreground = ok
        // 被 FGS 限制拦下时不重试：继续以普通后台服务采样，数据照收
        if (!ok) {
            fgBlocked = true
            Log.w(TAG, "前台服务晋升被系统拒绝，改为后台采样")
        }
    }

    /** 撤掉常驻通知，服务降级为普通后台服务（还在采，只是不打扰）。 */
    private fun goBackground() {
        if (foreground) {
            runCatching {
                ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
            }
            foreground = false
        }
        fgBlocked = false
        cancelNotification()
    }

    private fun cancelNotification() {
        runCatching {
            getSystemService(NotificationManager::class.java)
                ?.cancel(LiveUpdateNotifier.NOTIFICATION_ID)
        }
    }

    // ── 采样 ──────────────────────────────────────────────────────────────────

    private fun sampleOnce() {
        val now = System.currentTimeMillis()
        // 每轮现取一次屏幕状态：广播可能没到，这个调用不会骗人
        val interactive = isScreenOn()
        screenOn = interactive

        val sample = reader.read(settings.cellMultiplier, interactive, now) ?: return

        handlePlugTransition(sample, now)

        // 未插电：不记采样、不算功率、不留通知。
        // 真实的放电电流乘电压会得到 0.5-1W 的假数字，那正是"没充电却在充电"的来源。
        if (!sample.isPlugged) {
            goBackground()
            PowerBus.latest.value = sample
            PowerBus.displayWatts.value = 0.0
            nextInterval = 10_000L
            // 记下"此刻确定没插电"：下一次插上时，会话起点就从这里算起，
            // 误差被压到"上一次采样间隔"以内，而不是"服务什么时候醒过来"。
            lastUnpluggedAt = now
            ChargingAlarm.cancel(this)
            // 刚拔掉：把这次的结果留在通知栏，比"啪一下全没了"更有交代。
            // 通知不再设超时，会一直留到用户划掉或下次充电覆盖。
            pendingSummary?.let { done ->
                pendingSummary = null
                runCatching { LiveUpdateNotifier.postSummary(this, done) }
                repository.clearPendingReport()
            }
            return
        }

        // 插上了：把通知挂回去（可能刚从后台状态恢复）
        startAsForeground(sample)

        val smoothed = PowerBus.store.add(sample)
        PowerBus.displayWatts.value = smoothed
        PowerBus.latest.value = sample

        // 只提示一次，别反复骚扰
        if (!settings.dualCell && !PowerBus.dualCellSuspect.value &&
            reader.suggestsDualCells(sample.voltageMv, sample.currentUa)
        ) {
            PowerBus.dualCellSuspect.value = true
        }

        val sincePlugged = if (pluggedAt == 0L) Long.MAX_VALUE else now - pluggedAt
        nextInterval = SampleRate.sampleIntervalMs(
            mode = settings.samplingMode,
            soc = sample.soc,
            isCharging = sample.isCharging,
            msSincePlugged = sincePlugged,
        )

        maybeNotify(sample, now)

        // 定期把这一场存成草稿。进程被冻结时 onDestroy 不会执行，内存里的数据
        // 会整个消失；有草稿才能让闹钟醒来后补发一条像样的汇报。
        if (now - lastDraftAt >= DRAFT_INTERVAL_MS) {
            lastDraftAt = now
            persistDraft()
        }
    }

    /**
     * 插拔状态变化 = 充电会话边界。
     *
     * 两种情况都要先收尾上一段：彻底拔掉，以及换了另一种充电方式（有线换无线）。
     * 后者的峰值不能混进前一段，否则"这套充电器能跑多快"就再也说不清了。
     */
    private fun handlePlugTransition(sample: BatterySample, now: Long) {
        val store = PowerBus.store
        val firstRead = lastPlugged == Int.MIN_VALUE
        val changed = !firstRead && lastPlugged != sample.plugged

        if (!changed && !firstRead) return

        if (firstRead) {
            lastPlugged = sample.plugged
            // 服务被系统回收后重建：内存里的会话还在，就接着记，不要重开一段。
            // 之前这里无条件 resetSession，把已经采到的熄屏峰值全抹掉了。
            if (sample.plugged != 0 && store.hasSession && store.sessionPlugged == sample.plugged) {
                pluggedAt = store.sessionStats()?.startMs ?: now
                return
            }
            if (sample.plugged != 0) {
                fgBlocked = false
                store.resetSession()
                val start = sessionStartFor(now)
                store.beginSession(start, sample.soc, sample.plugged)
                pluggedAt = start
                lastDraftAt = now
                // 每 5 分钟自检一次：进程被冻结时只有闹钟能把它叫醒
                ChargingAlarm.schedule(this)
            } else {
                pluggedAt = 0L
            }
            return
        }

        if (lastPlugged != 0) {
            // 收尾这一段；样本太少的会被 finalizeSession 内部丢掉
            pendingSummary = finalizeSession(endSoc = sample.soc, plugged = lastPlugged)
        }

        if (sample.plugged != 0) {
            fgBlocked = false
            store.resetSession()
            val start = sessionStartFor(now)
            store.beginSession(start, sample.soc, sample.plugged)
            pluggedAt = start
            lastDraftAt = now
            ChargingAlarm.schedule(this)
        } else {
            pluggedAt = 0L
            lastUnpluggedAt = now
            // 拔掉后清空实时曲线，避免上一次的峰值挂在界面上误导
            runCatching { store.resetSession() }
        }

        lastPlugged = sample.plugged
    }

    /** 把当前会话落盘。样本太少（误插、试一下）直接丢弃。 */
    private fun finalizeSession(endSoc: Int?, plugged: Int): ChargeSession? {
        if (plugged == 0) return null
        val stats = PowerBus.store.sessionStats() ?: return null
        val bestPeak = maxOf(stats.peakScreenOff, stats.peakScreenOn)

        if (stats.sampleCount < MIN_SAMPLES_FOR_SESSION) {
            PowerBus.store.resetSession()
            repository.clearDraft()
            Log.d(TAG, "会话样本太少（${stats.sampleCount}），丢弃")
            return null
        }

        // 全程读不到功率时不要落盘 —— 一条 0.0W 的记录比没有记录更误导人
        if (bestPeak <= 0.0) {
            PowerBus.store.resetSession()
            repository.clearDraft()
            Log.d(TAG, "全程没有读到功率，丢弃")
            return null
        }

        val provisional = snapshot(stats, endSoc, plugged)
        val saved = provisional.copy(label = repository.rememberedName(provisional.chargerKey))
        repository.add(saved)
        // 标记"还没跟用户汇报"：拔电那一刻进程很可能已经被冻结，真正的通知
        // 要等下一次醒过来（打开 App / 服务重启 / 闹钟）补发
        repository.markPendingReport(saved.id)
        repository.clearDraft()
        Log.d(
            TAG,
            "会话落盘：${saved.sampleCount} 点（熄屏 ${saved.screenOffSamples}）" +
                " 有效 ${saved.coveredMs / 1000}s/${saved.durationMs / 1000}s" +
                " 峰值 ${saved.peakScreenOff}/${saved.peakScreenOn}W",
        )
        PowerBus.store.resetSession()
        return saved
    }

    /**
     * 把当前 store 拍成一条会话。
     *
     * 曲线必须在 `resetSession()` 之前取，所以调用方负责保证顺序。
     */
    private fun snapshot(
        stats: SampleStore.SessionStats,
        endSoc: Int?,
        plugged: Int,
    ): ChargeSession {
        val points = PowerBus.store.curve()
        return ChargeSession(
            id = stats.startMs,
            startMs = stats.startMs,
            endMs = System.currentTimeMillis(),
            startSoc = stats.startSoc,
            endSoc = endSoc ?: stats.startSoc,
            peakScreenOff = stats.peakScreenOff,
            peakScreenOn = stats.peakScreenOn,
            avgWatts = stats.avgWatts,
            sampleCount = stats.sampleCount,
            plugged = plugged,
            label = null,
            curve = points.map { it.watts },
            screenOffSamples = stats.screenOffCount,
            screenOnSamples = stats.screenOnCount,
            curveTs = points.map { ((it.tMs - stats.startMs) / 1000.0).toFloat() },
            // 首末采样点之差 = 真正测了多久；和"插了多久"差得远说明中途被冻结过
            coveredMs = if (points.size >= 2) points.last().tMs - points.first().tMs else 0L,
        )
    }

    /**
     * 把进行中的这一场存成草稿。
     *
     * 目的只有一个：进程被系统直接杀掉（没有 onDestroy）时，闹钟醒来还能
     * 拿到"到刚才为止"的数据，补发一条像样的汇报，而不是一片空白。
     */
    private fun persistDraft() {
        val stats = PowerBus.store.sessionStats() ?: return
        if (stats.sampleCount < MIN_SAMPLES_FOR_SESSION) return
        if (maxOf(stats.peakScreenOff, stats.peakScreenOn) <= 0.0) return
        runCatching { repository.saveDraft(snapshot(stats, endSoc = null, plugged = stats.plugged)) }
    }

    /** 补发上次没来得及发的收尾汇报。 */
    private fun reportPendingIfAny() {
        val pending = repository.pendingReport() ?: return
        runCatching { LiveUpdateNotifier.postSummary(this, pending) }
            .onSuccess {
                repository.clearPendingReport()
                Log.d(TAG, "补发了上次的收尾汇报：${pending.sampleCount} 点")
            }
            .onFailure { Log.e(TAG, "补发收尾汇报失败", it) }
    }

    /**
     * 通知刷新与采样频率分离 —— 系统对同一包的通知派发有节流，
     * 刷太快会被直接丢弃（logcat: Package enqueue rate is X. Shedding）。
     *
     * 注意：这里**不再**受"流体云"开关控制。开关只管要不要以流体云的形式呈现，
     * 通知里的功率该刷新还是得刷新，否则关掉开关后就成了一张静态图。
     */
    private fun maybeNotify(sample: BatterySample, now: Long) {
        val interval = SampleRate.notifyIntervalMs(
            mode = settings.samplingMode,
            soc = sample.soc,
            isCharging = sample.isCharging,
        )
        if (now - lastNotifyAt < interval) return

        lastNotifyAt = now
        val manager = getSystemService(NotificationManager::class.java) ?: return
        val notification = LiveUpdateNotifier.build(
            context = this,
            sample = sample,
            displayWatts = PowerBus.displayWatts.value,
            peakWatts = peakWatts(),
            elapsedMs = elapsedMs(now),
            promote = settings.liveUpdateEnabled,
        )
        val ok = runCatching { manager.notify(LiveUpdateNotifier.NOTIFICATION_ID, notification) }
            .onFailure { Log.e(TAG, "通知刷新失败", it) }
            .isSuccess
        if (ok) {
            PowerBus.notifyCount.value += 1
            PowerBus.lastNotifyAt.value = now
            PowerBus.lastNotifyElapsed.value = SystemClock.elapsedRealtime()
        }
    }

    private fun isScreenOn(): Boolean =
        getSystemService(PowerManager::class.java)?.isInteractive ?: screenOn

    /**
     * 这一场充电的真实起点。
     *
     * 插电那一刻服务未必醒着 —— 可能是闹钟或 JobScheduler 过后才把它拉起来。
     * 但服务在拔电后并没有停，仍然每 10 秒采一次，所以它手里有"最后一次确认没插电"
     * 的时刻；插电必然发生在那之后。用这个时刻当起点，误差从"分钟级"压到"十秒级"。
     */
    private fun sessionStartFor(now: Long): Long {
        val last = lastUnpluggedAt
        if (last <= 0L || last > now) return now
        return if (now - last <= MAX_BACKFILL_MS) last else now
    }

    /** 这一场到目前为止的最高功率（熄屏 / 亮屏取大）。 */
    private fun peakWatts(): Double =
        maxOf(PowerBus.store.peakScreenOff, PowerBus.store.peakScreenOn)

    /**
     * 已充时长。
     *
     * 必须是墙钟差。**绝不能用"采样点数 × 间隔"** —— 服务被冻结期间没有采样，
     * 累加出来的时长会凭空少掉被冻结的那一段，跟当初"48 个点画满 5 分钟"是同一个坑。
     */
    private fun elapsedMs(now: Long): Long {
        val start = pluggedAt
        if (start <= 0L) return 0L
        return (now - start).coerceAtLeast(0L)
    }

    private fun placeholderSample(): BatterySample {
        return BatterySample(
            timestampMs = System.currentTimeMillis(),
            watts = 0.0,
            voltageMv = 0,
            currentUa = 0L,
            soc = 0,
            tempC = 0f,
            status = BatteryManager.BATTERY_STATUS_UNKNOWN,
            plugged = 0,
            screenOn = screenOn,
        )
    }
}
