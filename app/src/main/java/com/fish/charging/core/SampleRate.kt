package com.fish.charging.core

import android.os.BatteryManager

/** 采样模式。默认 AUTO，PRECISE 留给"测充电器 / 测线"的场景。 */
enum class SamplingMode {
    ECO,
    AUTO,
    PRECISE,
}

/**
 * 采样节流策略。
 *
 * 关键约束：**采样频率 ≠ 通知刷新频率**。
 * 通知侧有系统节流，刷太快会被丢弃（logcat: Package enqueue rate is X. Shedding），
 * 所以采样可以 1 秒一次，通知必须 ≥2 秒一次。
 */
object SampleRate {

    private const val SETTLING_WINDOW_MS = 30_000L

    fun sampleIntervalMs(
        mode: SamplingMode,
        soc: Int,
        isCharging: Boolean,
        msSincePlugged: Long,
    ): Long = when (mode) {
        SamplingMode.ECO -> if (isCharging) 5_000L else 15_000L
        SamplingMode.PRECISE -> 1_000L
        SamplingMode.AUTO -> when {
            !isCharging -> 10_000L
            // 握手期是唯一值得高频的窗口：协议协商的峰值只在这几秒出现
            msSincePlugged in 0 until SETTLING_WINDOW_MS -> 500L
            soc < 40 -> 1_000L
            soc < 80 -> 2_000L
            soc < 95 -> 5_000L
            else -> 30_000L
        }
    }

    fun notifyIntervalMs(mode: SamplingMode, soc: Int, isCharging: Boolean): Long =
        when (mode) {
            SamplingMode.ECO -> 15_000L
            SamplingMode.PRECISE -> 2_000L
            SamplingMode.AUTO -> when {
                !isCharging -> 10_000L
                soc < 40 -> 3_000L
                soc < 80 -> 5_000L
                soc < 95 -> 15_000L
                else -> 60_000L
            }
        }

    /** 一次 0→100% 充电，全程 1s 采样约 3600 次，自适应后约 800 次。 */
    fun estimateSampleCount(mode: SamplingMode): Int = when (mode) {
        SamplingMode.PRECISE -> 3_600
        SamplingMode.ECO -> 720
        SamplingMode.AUTO -> 800
    }
}
