package com.fish.charging.core

import android.os.BatteryManager
import java.util.Locale

/**
 * 一次完整的充电会话（插上 → 拔掉）。
 *
 * 这是整个 App 里最有价值的数据：单次功率只是瞬时值，而"这套充电器
 * 在这台手机上到底能跑多快"只有攒成会话才看得出来。
 */
data class ChargeSession(
    val id: Long,
    val startMs: Long,
    val endMs: Long,
    val startSoc: Int,
    val endSoc: Int,
    /** 熄屏峰值：设备的真实能力，只在熄屏时出现。 */
    val peakScreenOff: Double,
    /** 亮屏峰值：亮屏时的残值，通常明显低于前者。 */
    val peakScreenOn: Double,
    val avgWatts: Double,
    val sampleCount: Int,
    /** BatteryManager.BATTERY_PLUGGED_* 位标志。 */
    val plugged: Int,
    /** 用户给这套充电器起的名字；空则用 [autoLabel]。 */
    val label: String?,
    /** 峰值保留降采样后的功率序列，用于详情页画曲线。 */
    val curve: List<Float>,
    /** 熄屏 / 亮屏各采到多少个点。用来解释"熄屏峰值为什么是 0"。 */
    val screenOffSamples: Int = 0,
    val screenOnSamples: Int = 0,
    /**
     * 曲线每个点相对 [startMs] 的秒数。
     *
     * 之前横轴按数据点索引均分，一旦采样不均匀（握手期 500ms 一次、之后 2 秒一次，
     * 中间还可能被系统冻结）整张图就被拉平了 —— 5 分钟里其实只有 30 秒数据，
     * 画出来却是一整条曲线。老记录没有这个字段，界面会退回按索引均分。
     */
    val curveTs: List<Float> = emptyList(),
    /**
     * 实际采到数据的时长（首末采样点之差）。
     *
     * [durationMs] 是"插了多久"，这个是"真正测了多久"。两者差得远说明中途被冻结，
     * 详情页要把这句话说出来，否则用户会以为曲线缺失是 App 画错了。
     */
    val coveredMs: Long = 0L,
) {
    val durationMs: Long get() = (endMs - startMs).coerceAtLeast(0L)

    val socDelta: Int get() = (endSoc - startSoc).coerceAtLeast(0)

    val isWireless: Boolean
        get() = plugged and BatteryManager.BATTERY_PLUGGED_WIRELESS != 0

    val isUsb: Boolean
        get() = plugged and BatteryManager.BATTERY_PLUGGED_USB != 0

    /**
     * 真正的峰值。
     *
     * 熄屏峰值只在有熄屏采样时存在；全程亮屏的那次充电（用户一直在看屏幕）
     * 不等于"这套充电器只有 0W"，所以档位必须退到亮屏峰值上去。
     */
    val bestPeak: Double get() = maxOf(peakScreenOff, peakScreenOn)

    /** 这次到底有没有熄屏采样。没有的话详情页不能只甩一个 0.0。 */
    val hasScreenOffData: Boolean get() = peakScreenOff > 0.0

    /**
     * 大字那个数值到底来自哪一个峰值 —— 标签必须跟着它走。
     *
     * 之前用 [hasScreenOffData] 判断标签、却用 [bestPeak] 显示数值：熄屏只采到 15W、
     * 亮屏跑到 19.4W 时，界面会理直气壮地写"19.4 W 熄屏峰值"，把亮屏的功劳记到熄屏头上。
     */
    val peakSourceLabel: String
        get() = when {
            peakScreenOn > peakScreenOff -> "亮屏峰值"
            hasScreenOffData -> "熄屏峰值"
            else -> "峰值"
        }

    /**
     * 采样覆盖率：真正测了多久 / 插了多久。
     *
     * 小于 0.5 就说明这一场大半时间服务是冻结的，曲线只能代表开头那一小段。
     */
    val coverage: Double
        get() = if (durationMs <= 0L) 1.0 else (coveredMs.toDouble() / durationMs).coerceIn(0.0, 1.0)

    /** 峰值落在哪个常见档位，用来做「这套是几瓦的充电器」的粗分类。 */
    val tier: Int get() = chargerTier(bestPeak)

    val displayName: String get() = label ?: autoLabel

    val autoLabel: String
        get() {
            val prefix = when {
                isWireless -> "无线"
                isUsb -> "USB"
                else -> "有线"
            }
            return "$prefix ${tier}W 档"
        }

    /** 充电器的匹配键：同一种连接方式 + 同一档位，认定是同一套器材。 */
    val chargerKey: String get() = "$plugged:$tier"

    fun peakText(): String = String.format(Locale.US, "%.1f W", bestPeak)

    companion object {
        /** 市面上实际的充电档位，用于把实测峰值吸附到最近的标称值。 */
        private val TIERS = intArrayOf(
            10, 18, 20, 25, 30, 33, 45, 50, 55, 65, 67, 80, 90, 100, 120, 150, 240,
        )

        /**
         * 把实测峰值映射到标称档位。
         *
         * 电池侧功率永远低于充电器标称（链路损耗 10–15%），所以取"第一个不高于
         * 实测值 1.15 倍的档位" —— 78.4W 会落到 80W 档，而不是 90W。
         */
        fun chargerTier(peakWatts: Double): Int {
            if (peakWatts <= 0.0) return 0
            val withTolerance = peakWatts * 1.15
            return TIERS.firstOrNull { it >= peakWatts && it <= withTolerance }
                ?: TIERS.lastOrNull { it <= peakWatts }
                ?: peakWatts.toInt()
        }
    }
}
