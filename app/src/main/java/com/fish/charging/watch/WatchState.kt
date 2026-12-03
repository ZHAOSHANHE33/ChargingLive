package com.fish.charging.watch

import kotlinx.coroutines.flow.MutableStateFlow

/**
 * 手表的一次读数。
 *
 * [charging] 不是从蓝牙直接读到的。标准 GATT 的电池服务只给电量百分比，
 * "在不在充"由电量趋势推断 —— 原因见 [WatchEstimator] 的注释。
 */
data class WatchReading(
    val soc: Int,
    val charging: Boolean,
    val full: Boolean,
    val atMs: Long,
)

/** GATT 连接的四个阶段。UI 上直接显示这个，比"已连接/未连接"更有诊断价值。 */
enum class WatchConnection {
    IDLE,
    CONNECTING,
    DISCOVERING,
    READY,
    FAILED,
}

/** 设置页"手表诊断"里的一行。 */
data class WatchDiag(
    val label: String,
    val value: String,
    val ok: Boolean,
)

object WatchState {

    val reading = MutableStateFlow<WatchReading?>(null)

    val connection = MutableStateFlow(WatchConnection.IDLE)

    /**
     * 由电量反推的功率。
     *
     * **null 不是 0**：null 表示"这个窗口内电量没跳够，算不出来"。
     * 涓流阶段的真实功率只有 0.6 W，1% 要充 150 秒，3 分钟窗口里根本
     * 凑不满一个台阶 —— 这时候给个数字纯属编造。空着比说错好。
     */
    val watts = MutableStateFlow<Double?>(null)

    /** 给人看的连接状态说明。 */
    val statusText = MutableStateFlow("未连接")

    /** 诊断行，含 0x180F / 0x2A19 / 0x2A1B 的探测结果。 */
    val diag = MutableStateFlow<List<WatchDiag>>(emptyList())

    /** 当前绑定的手表名，设置页显示用。 */
    val deviceName = MutableStateFlow<String?>(null)
}
