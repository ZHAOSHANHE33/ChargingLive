package com.fish.charging.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.graphics.drawable.Icon
import android.net.Uri
import android.os.BatteryManager
import android.provider.Settings
import android.text.format.DateFormat
import com.fish.charging.MainActivity
import com.fish.charging.R
import com.fish.charging.core.BatterySample
import com.fish.charging.core.ChargeSession
import java.util.Date
import java.util.Locale

/**
 * 流体云 / Live Update 通知。
 *
 * ColorOS 16 起流体云完整接入原生 Android Live Updates API，所以走标准通知就行，
 * 不需要 OPPO 的泛在服务白名单。ColorOS 17（Android 17）继续沿用。
 *
 * 系统对"晋升"有一套硬性准入条件，缺一条就退化成普通通知：
 *  - 声明 POST_PROMOTED_NOTIFICATIONS（非运行时权限）
 *  - 请求晋升：extras 里带 requestPromotedOngoing
 *  - FLAG_ONGOING_EVENT（setOngoing(true)）
 *  - 必须 setContentTitle
 *  - 样式必须是 Standard / BigText / CallStyle / ProgressStyle / MetricStyle
 *  - 渠道 importance 不能是 MIN
 *  - 不能 setCustomContentView，不能 setColorized(true)，不能是 group summary
 *  - 小图标要单色 VectorDrawable
 */
object LiveUpdateNotifier {

    const val CHANNEL_ID = "charging_live"
    const val NOTIFICATION_ID = 0x10AD

    /** 拔电后那条"本次结果"用独立 ID，不能和前台服务那条抢同一个键。 */
    const val SUMMARY_ID = 0x10AE

    /**
     * 系统对"晋升"有一套硬性准入条件，缺一条就退化成普通通知。
     * 这里用平台 API `setRequestPromotedOngoing(true)`（API 36 起提供），
     * 不再手工往 extras 里塞字符串键 —— 后者在不同版本上键名可能变。
     */
    fun ensureChannel(context: Context) {
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        if (manager.getNotificationChannel(CHANNEL_ID) != null) return

        val channel = NotificationChannel(
            CHANNEL_ID,
            context.getString(R.string.channel_live_name),
            // 不能是 IMPORTANCE_MIN，否则没有晋升资格
            NotificationManager.IMPORTANCE_LOW,
        ).apply {
            description = context.getString(R.string.channel_live_desc)
            setShowBadge(false)
            enableVibration(false)
            setSound(null, null)
        }
        manager.createNotificationChannel(channel)
    }

    /** 系统是否允许本应用发布 Live Update（用户可能在设置里关掉）。 */
    fun canPromote(context: Context): Boolean = runCatching {
        context.getSystemService(NotificationManager::class.java)
            ?.canPostPromotedNotifications() == true
    }.getOrDefault(false)

    /** 跳转到系统的"实时活动/通知晋升"授权页。 */
    fun requestedPermissionIntent(context: Context): Intent =
        Intent(Settings.ACTION_APP_NOTIFICATION_PROMOTION_SETTINGS)
            .setData(Uri.parse("package:${context.packageName}"))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

    fun build(
        context: Context,
        sample: BatterySample,
        displayWatts: Double,
        /** 这一场到目前为止的最高功率（熄屏/亮屏取大），第二行用它。 */
        peakWatts: Double,
        /** 已经充了多久，由调用方用墙钟差算好传进来。 */
        elapsedMs: Long,
        /** 是否以流体云（Live Update）形式呈现；关了开关就退化成普通通知，但照样刷新。 */
        promote: Boolean = true,
    ): Notification {
        ensureChannel(context)

        val state = when {
            sample.isFull -> context.getString(R.string.hero_full)
            sample.isCharging -> context.getString(R.string.hero_charging)
            sample.isPlugged -> context.getString(R.string.hero_discharging)
            else -> context.getString(R.string.hero_waiting)
        }

        // 胶囊上看到的就是 contentTitle，所以功率必须放在这里。
        // 当前值是随时在变的那个，它就该占最高优先级的位置。
        val title = when {
            sample.isCharging || sample.isFull -> "$state ${watt(displayWatts)} W"
            else -> state
        }

        // 第二行：只放两个"会变"的值 —— 充了多久、现在多少电。
        // 之前这行塞了"峰值 / 温度 / 电量"三个语义完全不同的数字，
        // 视觉权重一样，扫一眼根本分不出哪个是重点。
        val body = buildString {
            if (sample.isCharging || sample.isFull) {
                append(elapsedLabel(context, elapsedMs))
                append(" · ")
            }
            append(sample.soc)
            append('%')
        }

        // 第三行：历史峰值 + 状态词 + 预计充满，温度只在偏高时才出现。
        //
        // 电压已经从这张卡片上永久删掉了 —— 双电芯机型上它既不是输入电压，
        // 也不能判断充电器好坏，却占了整行最显眼的位置。
        //
        // 温度也从"常驻"改成"异常才出现"：平时 31°C 这种数字没有任何决策价值，
        // 只有超过 40°C（会触发降功率）那一刻它才是唯一线索。
        val subText = buildString {
            append(context.getString(R.string.live_peak, watt(peakWatts)))
            stateLabel(context, sample, displayWatts, peakWatts)?.let {
                append(" · ")
                append(it)
            }
            // 系统能给出剩余充电时间就接在后面；给不出（返回 -1）就整段不显示，
            // 而不是硬塞一个自己估的、80% 之后必然失准的数字。
            val remain = chargeTimeRemainingMs(context)
            if (remain > 0L) {
                append(" · ")
                append(
                    context.getString(
                        R.string.live_eta,
                        formatClock(context, System.currentTimeMillis() + remain),
                    ),
                )
            }
            if (sample.tempC >= TEMP_WARN_C) {
                append(" · ")
                append(context.getString(R.string.live_temp_high, temp(sample.tempC)))
            }
        }

        val builder = Notification.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_bolt)
            .setContentTitle(title)
            .setContentText(body)
            .setSubText(subText)
            .setContentIntent(openAppIntent(context))
            .setOngoing(true)              // 硬性要求
            .setOnlyAlertOnce(true)
            .setShowWhen(false)
            .setCategory(Notification.CATEGORY_PROGRESS)
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .setColorized(false)           // 硬性要求：colorized 不能晋升
            // when 指向未来：系统会把"已过期的 when"当成无效更新直接丢掉，
            // 通知就会永远停在第一次的数字上。不显示时间，但必须给它一个未来值。
            .setWhen(System.currentTimeMillis() + FUTURE_WHEN_MS)

        if (promote) {
            // 硬性要求：主动请求晋升为 Live Update（流体云）
            builder.setRequestPromotedOngoing(true)
        }

        if (promote) applyLiveUpdate(context, builder, sample, displayWatts)

        return builder.build()
    }

    /**
     * 拔电后的收尾通知：告诉用户"这次冲到了多少"。
     *
     * 它不带 ongoing、不请求晋升 —— 不是进行中的事，就不该占着流体云的位置。
     *
     * **刻意不设 setTimeoutAfter**：最早写的 8 秒是我拍的，实际场景是"锁屏充电、
     * 过一会儿才拔线"，等用户拿起手机解锁，那 8 秒早就过了，等于没发。
     * 现在让它一直留着，直到用户划掉、或者下一次充电被同 ID 覆盖（不会堆）。
     */
    fun postSummary(context: Context, session: ChargeSession) {
        ensureChannel(context)
        val manager = context.getSystemService(NotificationManager::class.java) ?: return

        val title = context.getString(R.string.summary_title, watt(session.bestPeak))
        val body = buildString {
            append(
                context.getString(
                    R.string.summary_body,
                    session.startSoc,
                    session.endSoc,
                    watt(session.avgWatts),
                    session.sampleCount,
                ),
            )
            // 中途被系统冻结时，把"其实只测到一小段"说出来，别让人以为曲线就是全程
            if (session.coverage < 0.5) {
                append(" · ")
                append(context.getString(R.string.summary_partial, session.coveredMs / 1000))
            }
        }

        val notification = Notification.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_bolt)
            .setContentTitle(title)
            .setContentText(body)
            .setContentIntent(openAppIntent(context))
            .setAutoCancel(true)
            .setOnlyAlertOnce(true)
            .setShowWhen(false)
            .setCategory(Notification.CATEGORY_STATUS)
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .build()

        runCatching { manager.notify(SUMMARY_ID, notification) }
    }

    private fun applyLiveUpdate(
        context: Context,
        builder: Notification.Builder,
        sample: BatterySample,
        displayWatts: Double,
    ) {
        // 状态栏胶囊上的短文本，让功率不用展开就能看到
        runCatching {
            builder.setShortCriticalText("${watt(displayWatts)} W")
        }

        // 进度条就是电量本身：一条填充 + 末端滑块，外加三个刻度节点。
        //
        // 这三个点（30 / 80 / 90）**只是刻度，不承载任何语义**。
        // 上一版我试过把它们解释成"恒流结束 / 缓降 / 涓流"，但用户的两条记录
        // 直接推翻了这种说法：同样是 73%，一次已降到本场峰值的 44%，一次还有 89%。
        // 降功率的拐点由充电器、温度、电池状态共同决定，系统并不对外提供这个信息，
        // 所以"哪些电量段进入缓降"根本无从得知。既然不知道，就只画刻度、不下结论。
        //
        // "现在处于什么状态"交给第三行的状态词回答，那个词由实测比值算出来，
        // 不依赖任何关于电量的假设。
        val points = listOf(
            Notification.ProgressStyle.Point(30),
            Notification.ProgressStyle.Point(80),
            Notification.ProgressStyle.Point(90),
        )

        val style = Notification.ProgressStyle()
            .setStyledByProgress(false)
            .setProgress(sample.soc.coerceIn(0, 100))
            .setProgressPoints(points)

        runCatching {
            style.setProgressTrackerIcon(
                Icon.createWithResource(context, R.drawable.ic_bolt),
            )
        }

        builder.setStyle(style)
    }

    /**
     * 充电状态词。**只用实测比值，不用任何电量假设。**
     *
     * 判据是"当前功率 ÷ 本场峰值"：这是物理事实，换了充电器、换了温度条件
     * 都自动成立，不需要重新校准边界。而"电量到 80% 就会降速"那种说法在
     * 用户的两台设备上并不成立，所以不能拿电量当判据。
     *
     * 阈值说明：85% / 40% 是从用户两条实测样本上取的值
     * （12.6W 峰值那场 73% 时仍在 89% → 满速；44.4W 峰值那场 75% 时只剩 44% → 已降速）。
     * 样本攒到 5 条以上时，可以扫历史曲线把真正的拐点分布拟合出来替换这两个数。
     */
    private fun stateLabel(
        context: Context,
        sample: BatterySample,
        displayWatts: Double,
        peakWatts: Double,
    ): String? {
        // 充满之后没有"速度"可言，涓流也不该被标成降速
        if (sample.isFull || !sample.isCharging) return null
        if (peakWatts <= 0.0 || displayWatts <= 0.0) return null

        val ratio = displayWatts / peakWatts
        return when {
            ratio >= FULL_SPEED_RATIO -> context.getString(R.string.live_state_full_speed)
            ratio >= REDUCING_RATIO -> context.getString(R.string.live_state_reducing)
            else -> context.getString(R.string.live_state_trickle)
        }
    }

    private fun openAppIntent(context: Context): PendingIntent =
        PendingIntent.getActivity(
            context,
            0,
            Intent(context, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

    private fun watt(value: Double): String =
        String.format(Locale.US, "%.1f", value.coerceAtLeast(0.0))

    private fun temp(value: Float): String =
        String.format(Locale.US, "%.1f", value)

    /**
     * 已充多久。
     *
     * **只精确到分钟，不显示秒。** 通知刷新间隔在 AUTO 模式下随电量变化
     * （3 / 5 / 15 / 60 秒），到 95% 以上是 60 秒一刷 —— 如果显示 mm:ss，
     * 用户会看到 12:05 直接跳到 13:05，比不显示还糟。
     *
     * 分钟级的话，最坏误差就是当前刷新间隔，而分钟本来就该在跳，感知不到。
     */
    private fun elapsedLabel(context: Context, ms: Long): String {
        val seconds = (ms / 1_000L).coerceAtLeast(0L)
        return when {
            seconds < 60L -> context.getString(R.string.live_elapsed_seconds, seconds)
            seconds < 3_600L -> context.getString(R.string.live_elapsed_minutes, seconds / 60L)
            else -> context.getString(
                R.string.live_elapsed_hours,
                seconds / 3_600L,
                (seconds % 3_600L) / 60L,
            )
        }
    }

    /**
     * 系统算的剩余充电时间。
     *
     * 比自己拿"剩余电量 ÷ 当前功率"估准得多：快充是非线性的，80% 之后
     * 断崖式降速，线性估算会差出半小时以上。
     *
     * 返回 -1 表示系统给不出（未在充电、数据不足、厂商未实现），此时整段不显示。
     */
    private fun chargeTimeRemainingMs(context: Context): Long = runCatching {
        context.getSystemService(BatteryManager::class.java)
            ?.computeChargeTimeRemaining() ?: -1L
    }.getOrDefault(-1L).let { if (it in 1L..MAX_ETA_MS) it else -1L }

    /** 按系统设置走 12/24 小时制。 */
    private fun formatClock(context: Context, atMs: Long): String =
        runCatching { DateFormat.getTimeFormat(context).format(Date(atMs)) }
            .getOrDefault("--:--")

    /** 15 分钟后：只要不越过它，就不会触发"when 已过期 → 更新被丢弃"。 */
    private const val FUTURE_WHEN_MS = 15 * 60_000L

    /** 系统给出的剩余时间超过这个值就当它不靠谱（充一晚上也用不到 12 小时）。 */
    private const val MAX_ETA_MS = 12 * 3_600_000L

    /** 当前功率 ≥ 峰值的这个比例，算还在满速跑。 */
    private const val FULL_SPEED_RATIO = 0.85

    /** 低于这个比例算涓流（已经在做最后的小电流收尾）。 */
    private const val REDUCING_RATIO = 0.40

    /** 温度超过这个值才在卡片上提示，平时不占位置。 */
    private const val TEMP_WARN_C = 40.0f
}
