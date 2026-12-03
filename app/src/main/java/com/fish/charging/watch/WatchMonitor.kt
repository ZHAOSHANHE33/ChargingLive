package com.fish.charging.watch

import android.content.Context
import com.fish.charging.core.AppSettings

/**
 * 手表诊断的编排层 —— **只服务于设置页那个手动「测试连接」，不再自动轮询**。
 *
 * 为什么砍掉自动读取（1.9）：
 *
 * 实测 OPPO Watch X3 的系统蓝牙页只显示「已连接」、没有电量百分比，
 * 说明连系统蓝牙栈自己都没从这个表上读到电池服务。第三方 App 走同一条
 * 标准 GATT 通道，自然也读不到；实测连接直接超时（错误码 133）—— 链路被
 * OPPO 健康长期占着，而它自己的数据全在私有加密通道里。
 *
 * 即使强行停止 OPPO 健康后能抢到连接，代价也是手表收不到消息提醒、
 * 健康数据不自动同步。为读一个电量付这个价不值，所以这里只保留一个
 * **点了才动**的探测入口：以后换表或者 OPPO 固件放开标准服务，随时能验，
 * 成本为零。
 *
 * 由此带来的两个确定性收益：
 *  - 不再有 60 秒一次的后台 BLE 连接（原来为此还让采样服务常驻不停）
 *  - 不再有 15 分钟一次的守护 Job（原来的 WatchJobService 已删除）
 */
object WatchMonitor {

    private var link: WatchLink? = null
    private val estimator = WatchEstimator()

    /**
     * 手动探测：连一次、读一次，然后就不再主动连。
     *
     * 没有重试循环 —— 失败就是失败，结果（含错误码）留在诊断卡上。
     */
    fun probe(context: Context) {
        val settings = AppSettings.get(context)

        // 地址还没配过就自动挑一只，挑不到就让用户去设置页手动选
        var address = settings.watchAddress
        if (address.isNullOrBlank()) {
            address = WatchDevices.autoPick(context)
            if (address != null) settings.setWatchAddress(address)
        }
        if (address.isNullOrBlank()) {
            WatchState.connection.value = WatchConnection.IDLE
            WatchState.statusText.value = "还没选手表"
            WatchState.diag.value = emptyList()
            return
        }

        val app = context.applicationContext
        val active = link ?: WatchLink(app) { soc, atMs -> onReading(soc, atMs) }
            .also { link = it }
        active.forceReconnect()
        active.tick(address)
    }

    private fun onReading(soc: Int, atMs: Long) {
        val estimate = estimator.push(atMs, soc)
        WatchState.reading.value = WatchReading(
            soc = soc,
            charging = estimate.charging,
            full = soc >= 100,
            atMs = atMs,
        )
        WatchState.watts.value = estimate.watts
    }

    /** 关掉诊断时把连接整个丢掉，别留一个悬着的 gatt 对象。 */
    fun release() {
        link?.close()
        link = null
        estimator.reset()
        WatchState.reading.value = null
        WatchState.watts.value = null
        WatchState.connection.value = WatchConnection.IDLE
        WatchState.statusText.value = "未开始"
        WatchState.diag.value = emptyList()
    }

    /** 换了设备后调用，强制下一次探测重建连接。 */
    fun resetLink() {
        link?.close()
        link = null
        estimator.reset()
    }
}
