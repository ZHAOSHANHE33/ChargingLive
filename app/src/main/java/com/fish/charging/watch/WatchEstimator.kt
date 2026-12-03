package com.fish.charging.watch

/**
 * 用手表电量反推充电功率。
 *
 * 这一套阈值不是拍脑袋定的，是从三个硬约束倒推出来的：
 *
 *  1. **电量只有整数位**。手表通过 GATT 报的是 0-100 的 uint8，没有小数。
 *     这就是整个方案的分辨率上限，任何算法都绕不过去。
 *  2. **1% 很便宜**。OPPO Watch X3 是 646 mAh、标称 3.87 V，
 *     约 2.50 Wh，于是 1% ≈ 0.025 Wh。
 *  3. **不同档位的时间尺度差 7 倍**。满速 4.5 W 时 1% 只用 20 秒；
 *     涓流 0.6 W 时要 150 秒。同一个窗口不可能同时照顾两头。
 *
 * 所以窗口取 [MIN_WINDOW_MS] = 3 分钟：
 *  - 满速段窗口内跳 9%，量化误差 1/9 ≈ ±11%
 *  - 中速 2 W 段跳 4%，误差 ±25%，判断"是不是满速"仍然够用
 *  - 涓流转 1% 都费劲，直接返回 null，卡片上就不显示瓦数
 *
 * **宁可不说，也不说错。** 涓流时硬算出来的 0.3 W 会让人以为手表
 * 出了问题，而真相只是分辨率不够。
 */
class WatchEstimator(private val capacityWh: Double = DEFAULT_CAPACITY_WH) {

    private data class Point(val atMs: Long, val soc: Int)

    private val history = ArrayDeque<Point>()

    private var lastSoc = -1
    private var lastChangeAt = 0L
    private var seenAny = false

    /**
     * 是否**亲眼看到过电量上升**。
     *
     * 这是充电判定的前置条件，不能省。只靠"最近 12 分钟没变化就算在充"
     * 会有一个致命误判：刚连上的那一刻 lastChangeAt 就是现在，
     * 于是接下来 12 分钟都会报"充电中"，哪怕手表只是戴在手上。
     *
     * 必须真的看到一次 +1%，才算证据。
     */
    private var everRose = false

    /** 一次推算的结果。[watts] 为 null 表示样本不足，不是 0 瓦。 */
    data class Estimate(val watts: Double?, val charging: Boolean)

    fun reset() {
        history.clear()
        lastSoc = -1
        lastChangeAt = 0L
        seenAny = false
        everRose = false
    }

    fun push(atMs: Long, soc: Int): Estimate {
        val first = !seenAny
        seenAny = true

        if (first) {
            // 首次读数没有"变化"可参照，不能立刻断言在充电。
            // 但也不能把 lastChangeAt 设成 0，否则第一次 staleness 判断会爆掉。
            lastSoc = soc
            lastChangeAt = atMs
        } else if (soc != lastSoc) {
            // 涨了 → 在充；跌了 → 明确在放电，立刻撤销充电认定。
            // 少了"跌就撤销"这一条，拔下手表戴着走会一直误报充电中。
            everRose = soc > lastSoc
            lastSoc = soc
            lastChangeAt = atMs
        }

        history.addLast(Point(atMs, soc))
        // 只留最近 MAX_AGE_MS 的点，但至少保留两个，否则算不了差值
        while (history.size > 2 && atMs - history.first().atMs > MAX_AGE_MS) {
            history.removeFirst()
        }

        return Estimate(watts = computeWatts(atMs, soc), charging = computeCharging(atMs, soc))
    }

    /**
     * 取"跨度已经够长"的最早一个点做基准。
     *
     * 不用固定窗口长度，是因为采样间隔本身会漂（服务被冻结、系统调度延迟）。
     * 只要求基准点距今 ≥ 3 分钟，实际跨度可能更长 —— 跨度越长量化误差越小，
     * 代价是跟不上功率的实时变化。这个取舍对"判断有没有满速"是合算的。
     */
    private fun computeWatts(atMs: Long, soc: Int): Double? {
        if (soc >= 100) return null
        val base = history.firstOrNull { atMs - it.atMs >= MIN_WINDOW_MS } ?: return null
        val deltaSoc = soc - base.soc
        // 涨得不够多时不报数：1-2 个百分点的差值全被量化噪声吃掉
        if (deltaSoc < MIN_DELTA_SOC) return null

        val hours = (atMs - base.atMs) / 3_600_000.0
        if (hours <= 0.0) return null
        val watts = deltaSoc / 100.0 * capacityWh / hours
        // 上限截断：一次读数的跳变叠加采样延迟可能算出离谱的值
        return watts.coerceIn(0.0, MAX_WATTS).takeIf { it > 0.0 }
    }

    /**
     * 充电判定。
     *
     * 判据有两个，必须同时成立：
     *  1. **亲眼见过电量上升**（[everRose]）—— 这是唯一的硬证据，
     *     没有它就只是"没变化"，而"没变化"既可能是没充，也可能是刚连上。
     *  2. 最近 [STALL_MS] 内还有变化 —— 满速 20 秒一跳、涓流 150 秒一跳，
     *     12 分钟一次都不跳，基本可以确定已经拔掉了。
     *
     * 一旦超过 [STALL_MS] 没变化，就把 [everRose] 也清掉，避免手表摘下后
     * 电量静止不动却一直挂着"充电中"。
     *
     * 不依赖 0x2A1B 的 power state 位：实测多数手表压根不实现这个特征。
     * 诊断里会显示它到底存不存在，但判定不能建在它上面。
     */
    private fun computeCharging(atMs: Long, soc: Int): Boolean {
        if (!seenAny) return false
        if (soc >= 100) return false
        if (!everRose) return false
        if (atMs - lastChangeAt >= STALL_MS) {
            everRose = false
            return false
        }
        return true
    }

    companion object {
        /** 646 mAh × 3.87 V ≈ 2.50 Wh。换表的话改这里。 */
        const val DEFAULT_CAPACITY_WH = 2.50

        /** 窗口下限：3 分钟。低于这个，量化噪声会盖过信号。 */
        private const val MIN_WINDOW_MS = 3 * 60_000L

        /** 窗口上限：超过 12 分钟的点不再参与，避免拿半小时前的数据算"当前"功率。 */
        private const val MAX_AGE_MS = 12 * 60_000L

        /** 至少涨 2% 才报数。1% 的差值约等于量化误差本身。 */
        private const val MIN_DELTA_SOC = 2

        /** 12 分钟电量纹丝不动 → 判定不在充电。 */
        private const val STALL_MS = 12 * 60_000L

        /** 7.5 W 是充电头规格，手表实际跑不到；超过这个值一定是算错了。 */
        private const val MAX_WATTS = 8.0
    }
}
