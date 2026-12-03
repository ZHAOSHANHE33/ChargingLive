package com.fish.charging.core

import android.os.BatteryManager

/**
 * 一次电池采样。
 *
 * [watts] 是**电池侧**功率（真正进出电芯的部分），不是墙插功率。
 * 正数=充电，负数=放电。和充电器铭牌、USB 电流表对不上是正常的：
 * 有线链路损耗约 10-15%，无线 30-40%，屏幕/SoC/基带还会先分走一部分。
 */
data class BatterySample(
    val timestampMs: Long,
    val watts: Double,
    val voltageMv: Int,
    val currentUa: Long,
    val soc: Int,
    val tempC: Float,
    val status: Int,
    val plugged: Int,
    val screenOn: Boolean,
    /** 电压是从哪个通道读到的，出问题时用来定位。 */
    val voltageSource: String = "",
    /** 电流是从哪个通道读到的。 */
    val currentSource: String = "",
    /** 数值由计数器微分推算，不是实时读数。 */
    val estimated: Boolean = false,
) {
    val isPlugged: Boolean
        get() = plugged != 0

    /**
     * 正在充电。
     *
     * 必须带上 [isPlugged] 这个条件：`ACTION_BATTERY_CHANGED` 是 sticky 广播，
     * 拔掉充电器后 status 可能还停在 CHARGING 上（厂商定制 ROM 尤其常见），
     * 只看 status 就会出现"没插充电器却显示正在充电"。
     */
    val isCharging: Boolean
        get() = isPlugged && (
            status == BatteryManager.BATTERY_STATUS_CHARGING ||
                status == BatteryManager.BATTERY_STATUS_FULL
            )

    /** 已充满：同样以"插着电"为前提。 */
    val isFull: Boolean
        get() = isPlugged && (status == BatteryManager.BATTERY_STATUS_FULL || soc >= 100)

    /** 读到了电压和电流（或至少有一套可用的数据），功率才有意义。 */
    val hasReading: Boolean
        get() = voltageMv > 0 && currentUa != 0L
}
