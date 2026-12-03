package com.fish.charging.watch

import android.content.Context
import com.fish.charging.core.AppSettings
import com.fish.charging.core.PowerBus

/**
 * 手表监控的编排层。
 *
 * 不新开前台服务 —— 现有的 [com.fish.charging.service.PowerSamplerService]
 * 本来就每 10 秒跑一轮 tick（插电时更快），手表借这趟车就够了。
 * 再加一个前台服务只会多一条常驻通知，收益为零。
 *
 * 代价是：手机采样服务被系统杀掉时手表也一起停。这与现有架构一致
 * （服务是 START_STICKY，通常会被拉回来），不值得为它单独做保活。
 */
object WatchMonitor {

    private var link: WatchLink? = null
    private val estimator = WatchEstimator()

    private var lastTickAt = 0L

    /** 上一次是否以流体云形式发过，用来判断"该不该撤"。 */
    private var promotedLast = false

    fun tick(context: Context) {
        val settings = AppSettings.get(context)
        if (!settings.watchEnabled) {
            release(context)
            return
        }

        // 地址还没配过就自动挑一只，挑不到就等用户在设置页手动选
        var address = settings.watchAddress
        if (address.isNullOrBlank()) {
            address = WatchDevices.autoPick(context)
            if (address != null) settings.setWatchAddress(address)
        }
        if (address.isNullOrBlank()) {
            WatchState.connection.value = WatchConnection.IDLE
            WatchState.statusText.value = "还没选手表"
            return
        }

        val now = System.currentTimeMillis()
        if (now - lastTickAt < TICK_MS) return
        lastTickAt = now

        val app = context.applicationContext
        val active = link ?: WatchLink(app) { soc, atMs -> onReading(app, soc, atMs) }
            .also { link = it }
        active.tick(address)
    }

    /**
     * 设置页"测试连接"用：跳过节流，并且**清掉退避**立刻重连。
     *
     * 只清读取间隔是不够的：上一次连接失败后 nextAttemptAt 还压在退避里
     * （最长 3 分钟），点下去什么都不会发生，界面一直停在旧的"操作超时"。
     */
    fun probe(context: Context) {
        lastTickAt = 0L
        link?.forceReconnect()
        tick(context)
    }

    private fun onReading(context: Context, soc: Int, atMs: Long) {
        val estimate = estimator.push(atMs, soc)
        WatchState.reading.value = WatchReading(
            soc = soc,
            charging = estimate.charging,
            full = soc >= 100,
            atMs = atMs,
        )
        WatchState.watts.value = estimate.watts

        val settings = AppSettings.get(context)
        val name = WatchState.deviceName.value

        if (estimate.charging) {
            // 手机自己在充电时，流体云的位置让给手机 —— 同时升两条，
            // 系统只会显示后到的那条，用户会以为手机的卡片丢了。
            val phoneBusy = PowerBus.latest.value?.isPlugged == true
            val promote = settings.liveUpdateEnabled && !phoneBusy
            promotedLast = promote
            WatchNotifier.postCharging(
                context = context,
                soc = soc,
                watts = estimate.watts,
                deviceName = name,
                promote = promote,
            )
        } else if (promotedLast) {
            promotedLast = false
            WatchNotifier.cancelCharging(context)
        }

        WatchNotifier.maybeLowBattery(
            context = context,
            soc = soc,
            deviceName = name,
            threshold = settings.watchLowThreshold,
            enabled = settings.watchLowEnabled,
        )
    }

    fun release(context: Context) {
        link?.close()
        link = null
        estimator.reset()
        promotedLast = false
        WatchNotifier.cancelCharging(context)
        WatchState.reading.value = null
        WatchState.watts.value = null
        WatchState.statusText.value = "手表监控已关闭"
    }

    /** 换了设备或改了设置后调用，强制下一次 tick 立刻重连。 */
    fun resetLink() {
        link?.close()
        link = null
        estimator.reset()
        lastTickAt = 0L
        promotedLast = false
    }

    /** 每 30 秒驱动一次，实际读取间隔由 [WatchLink] 内部控制在 60 秒。 */
    private const val TICK_MS = 30_000L
}
