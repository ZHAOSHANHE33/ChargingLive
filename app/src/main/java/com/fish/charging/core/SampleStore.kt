package com.fish.charging.core

/**
 * 曲线上的一个点：采样时刻 + 功率。
 *
 * 必须带时刻。只传功率的话横轴只能按点的序号均分，而实际采样间隔是变化的
 * （握手期 500ms、稳定后 2 秒、被系统冻结时更久），均分会让图形彻底失真。
 */
data class CurvePoint(val tMs: Long, val watts: Float)

/**
 * 采样环 + 会话统计。
 *
 * 这里做了一件很关键的事：**把熄屏峰值和亮屏峰值分开统计**。
 * 亮屏必然掉功率（固件策略 + 温控），所以"熄屏峰值"才是这台设备真实能跑到的功率，
 * 也是用户最想看的那个数字。
 */
class SampleStore(private val capacity: Int = 2_400) {

    /** 一次会话的统计快照，用于落盘成 [ChargeSession]。 */
    data class SessionStats(
        val startMs: Long,
        val startSoc: Int,
        val peakScreenOff: Double,
        val peakScreenOn: Double,
        val avgWatts: Double,
        val sampleCount: Int,
        /** 熄屏 / 亮屏各采到多少个点 —— 判断"峰值是 0"到底是没采到还是没熄屏。 */
        val screenOffCount: Int,
        val screenOnCount: Int,
        val plugged: Int,
    )

    private val lock = Any()
    private val ring = ArrayDeque<BatterySample>(capacity)
    private val smoothWindow = ArrayDeque<Double>(SMOOTH_SIZE)

    private var latestSample: BatterySample? = null

    private var peakOff = 0.0
    private var peakOn = 0.0

    private var sessionStartMs = 0L
    private var sessionStartSoc = 0
    private var sessionMode = 0
    private var chargingSum = 0.0
    private var chargingCount = 0
    private var offCount = 0
    private var onCount = 0

    val latest: BatterySample?
        get() = synchronized(lock) { latestSample }

    val peakScreenOff: Double
        get() = synchronized(lock) { peakOff }

    val peakScreenOn: Double
        get() = synchronized(lock) { peakOn }

    val hasSession: Boolean
        get() = synchronized(lock) { sessionStartMs != 0L }

    /** 当前这场会话是哪种充电方式；服务被系统杀掉重建时用它判断"是不是同一段"。 */
    val sessionPlugged: Int
        get() = synchronized(lock) { sessionMode }

    /** 写入一个采样点，返回平滑后的展示值。 */
    fun add(sample: BatterySample): Double = synchronized(lock) {
        latestSample = sample
        ring.addLast(sample)
        while (ring.size > capacity) ring.removeFirst()

        if (sessionStartMs == 0L && sample.isPlugged) {
            sessionStartMs = sample.timestampMs
            sessionStartSoc = sample.soc
            sessionMode = sample.plugged
        }

        if (sample.isCharging) {
            if (sample.screenOn) {
                onCount++
                if (sample.watts > peakOn) peakOn = sample.watts
            } else {
                offCount++
                if (sample.watts > peakOff) peakOff = sample.watts
            }
            // 平均值只统计充电中的点，否则拔掉之后的放电点会把均值拉低
            chargingSum += sample.watts
            chargingCount++
        }

        smoothWindow.addLast(sample.watts)
        while (smoothWindow.size > SMOOTH_SIZE) smoothWindow.removeFirst()
        // 峰值保持比平均值更贴近"现在能跑多快"，也避免胶囊上的数字每秒抖动
        smoothWindow.maxOrNull() ?: sample.watts
    }

    /** 插上充电器的瞬间调用，把会话起点钉死在插上的那一刻。 */
    fun beginSession(startMs: Long, startSoc: Int, plugged: Int) = synchronized(lock) {
        sessionStartMs = startMs
        sessionStartSoc = startSoc
        sessionMode = plugged
    }

    fun sessionStats(): SessionStats? = synchronized(lock) {
        if (sessionStartMs == 0L) return null
        SessionStats(
            startMs = sessionStartMs,
            startSoc = sessionStartSoc,
            peakScreenOff = peakOff,
            peakScreenOn = peakOn,
            avgWatts = if (chargingCount == 0) 0.0 else chargingSum / chargingCount,
            sampleCount = chargingCount,
            screenOffCount = offCount,
            screenOnCount = onCount,
            plugged = sessionMode,
        )
    }

    fun recent(seconds: Int, nowMs: Long = System.currentTimeMillis()): List<BatterySample> =
        synchronized(lock) {
            val from = nowMs - seconds * 1_000L
            ring.filter { it.timestampMs >= from }
        }

    fun all(): List<BatterySample> = synchronized(lock) { ring.toList() }

    /**
     * 曲线用的降采样。
     *
     * **取每段的最大值而不是平均值**：充电曲线里的峰值往往只持续几秒，
     * 一平均就把它抹平了，而峰值恰恰是这张图最该保住的形状。
     *
     * 横坐标取该段里功率最大的那一刻，而不是段的起点 —— 否则峰值点会画在
     * 一段平缓区间的开头，看着像"提前冲到峰值"。
     */
    fun curve(limit: Int = CURVE_POINTS): List<CurvePoint> = synchronized(lock) {
        if (ring.isEmpty()) return emptyList()
        val points = ring.toList()
        if (points.size <= limit) {
            return points.map { CurvePoint(it.timestampMs, it.watts.toFloat()) }
        }

        val bucketSize = points.size.toDouble() / limit
        buildList {
            for (i in 0 until limit) {
                val from = (i * bucketSize).toInt().coerceIn(0, points.size - 1)
                val to = (((i + 1) * bucketSize).toInt()).coerceIn(from + 1, points.size)
                val slice = points.subList(from, to)
                val maxWatts = slice.maxOf { it.watts }
                val at = slice.firstOrNull { it.watts >= maxWatts } ?: slice[0]
                add(CurvePoint(at.timestampMs, maxWatts.toFloat()))
            }
        }
    }

    /** 换一次充电会话（拔插/换充电方式）时清空，避免峰值被上一次污染。 */
    fun resetSession() = synchronized(lock) {
        ring.clear()
        smoothWindow.clear()
        peakOff = 0.0
        peakOn = 0.0
        sessionStartMs = 0L
        sessionStartSoc = 0
        sessionMode = 0
        chargingSum = 0.0
        chargingCount = 0
        offCount = 0
        onCount = 0
        latestSample = null
    }

    private companion object {
        const val SMOOTH_SIZE = 3
        const val CURVE_POINTS = 160
    }
}
