package com.fish.charging.core

import kotlinx.coroutines.flow.MutableStateFlow

/**
 * 采样服务与 UI 之间唯一的桥。
 *
 * 服务写、界面读，避免 UI 自己再去轮询 BatteryManager —— 那样会让
 * "亮屏看功率"实际上变成"亮屏多采样一次"，读到的还是掉档后的值。
 */
object PowerBus {

    val store = SampleStore()

    /** 平滑后的展示功率，供胶囊和首页大数字使用。 */
    val displayWatts = MutableStateFlow(0.0)

    /** 最新原始采样。 */
    val latest = MutableStateFlow<BatterySample?>(null)

    /** 采样服务是否在跑。 */
    val running = MutableStateFlow(false)

    /** 是否检测到"疑似串联双电芯"（用于自检提示）。 */
    val dualCellSuspect = MutableStateFlow(false)

    /**
     * 通知刷新自检：已经刷了多少次、最后一次是什么时候。
     *
     * 用户能直接看到这两个数 —— 数字在涨但胶囊不动，问题就在系统渲染；
     * 数字不涨，问题在我们的采样循环。省掉一轮猜。
     */
    val notifyCount = MutableStateFlow(0)
    val lastNotifyAt = MutableStateFlow(0L)
    val lastNotifyElapsed = MutableStateFlow(0L)
}
