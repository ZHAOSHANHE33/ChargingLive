package com.fish.charging.core

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import java.io.File
import kotlin.math.abs

/** 诊断页的一行：一个数据来源的原始读数。 */
data class ProbeRow(
    val label: String,
    val raw: String,
    val ok: Boolean,
)

/**
 * 电池侧功率读取。
 *
 * 这条链路上有四个厂商差异必须处理，任何一个错了功率就会归零或差一倍：
 *
 * 1. **电压源**：Android 没有 `BATTERY_PROPERTY_VOLTAGE` 这个属性（那是常见误记），
 *    电压只有 `EXTRA_VOLTAGE` 和 sysfs 两条路。部分 ColorOS 机型两条都返回 0，
 *    这时退到标称电压推算，保证功率数量级不掉。
 * 2. **电流单位**：`CURRENT_NOW` 规范是 µA，但部分厂商按 mA 上报。
 * 3. **电流方向**：有的机型放电为正，需要归一化成"充电为正"。
 * 4. **电芯数**：串联双电芯机型往往只上报单芯电压，`V×I` 只能算出一半功率。
 *
 * 所有来源都失败时，退到能量计数器的微分（`ENERGY_COUNTER` / `CHARGE_COUNTER`），
 * 给出的是分钟级平均值，标注为估算 —— 有数字总比 0.0 好，但必须诚实告知。
 */
class PowerReader(private val context: Context) {

    private val batteryManager: BatteryManager? =
        context.getSystemService(Context.BATTERY_SERVICE) as? BatteryManager

    private val filter = IntentFilter(Intent.ACTION_BATTERY_CHANGED)

    // ── 微分兜底状态 ──────────────────────────────────────────────────────────
    private var lastEnergyUwh = Long.MIN_VALUE
    private var lastEnergyAt = 0L
    private var energyWatts = 0.0

    private var lastChargeUah = Long.MIN_VALUE
    private var lastChargeAt = 0L
    private var chargeMicroAmps = 0L

    companion object {
        /** 单芯锂电满电 4.2-4.5V，双芯串联会到 8.4-9.0V。 */
        private const val PACK_VOLTAGE_MIN_MV = 7_000

        /** 超过这个电流还只有单芯电压，基本可以断定是串联双电芯。 */
        private const val DUAL_CELL_CURRENT_HINT_UA = 6_000_000L

        /** 电压通道读不到时的推算基准（单芯），只用来保证功率数量级正确。 */
        private const val NOMINAL_CELL_MV = 3_850

        private const val UNSUPPORTED_INT = Int.MIN_VALUE
        private const val UNSUPPORTED_LONG = Long.MIN_VALUE

        /** 输入侧节点报的是充电器侧电压电流，不是电池侧，必须排除。 */
        private val EXTERNAL_NODES =
            setOf("usb", "usb_pd", "ac", "wireless", "dc", "pc_port", "mains", "otg")

        /** sysfs 扫描时的优先级，越靠前越可信。 */
        private val PREFERRED_NODES = listOf("battery", "bms", "batt", "main_chg", "charger")
    }

    fun read(cellMultiplier: Double, screenOn: Boolean, nowMs: Long): BatterySample? {
        val intent = context.registerReceiver(null, filter) ?: return null

        val status = intent.getIntExtra(
            BatteryManager.EXTRA_STATUS,
            BatteryManager.BATTERY_STATUS_UNKNOWN,
        )
        val plugged = intent.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0)
        val level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, 0)
        val scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, 100).coerceAtLeast(1)
        val soc = (level * 100 / scale).coerceIn(0, 100)
        val tempC = intent.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 0) / 10f

        // sticky 广播的 status 在部分 ROM 上拔线后不会立刻复位，
        // 所以"正在充电"必须以插着电为前提，否则会算出假功率
        val charging = plugged != 0 && (
            status == BatteryManager.BATTERY_STATUS_CHARGING ||
                status == BatteryManager.BATTERY_STATUS_FULL
            )

        updateDerived(nowMs)

        val voltage = probeVoltage(intent)
        val current = probeCurrent()
        var voltageMv = voltage.value.toInt()
        var currentUa = abs(current.value)
        var estimated = current.source.contains("微分")

        // 只有电压落在单芯区间时才需要乘倍率；pack 电压已经包含两节电芯
        val effectiveMultiplier = if (voltageMv >= PACK_VOLTAGE_MIN_MV) 1.0 else cellMultiplier

        var watts = 0.0
        var voltageEstimated = false

        // 未充电时不算功率。放电电流乘电压会得到 0.5-1W 的假数字，
        // 用户看到的就是"没充电却在充电"。功率只在充电时才有意义。
        if (charging) {
            when {
                // 理想情况：电压和电流都是真实读数
                voltageMv > 0 && currentUa > 0 ->
                    watts = voltageMv / 1000.0 * (currentUa / 1_000_000.0) * effectiveMultiplier

                // 电压通道全废但电流读得到：用标称电压推算，误差 10–15%
                currentUa > 0 && energyWatts <= 0 -> {
                    voltageMv = NOMINAL_CELL_MV * (if (cellMultiplier >= 1.5) 2 else 1)
                    voltageEstimated = true
                    estimated = true
                    watts = voltageMv / 1000.0 * (currentUa / 1_000_000.0)
                }

                // 两样都读不到，退到能量计数器微分（分钟级平均值）
                energyWatts > 0 -> {
                    watts = energyWatts
                    estimated = true
                    if (voltageMv > 0 && currentUa == 0L) {
                        currentUa = (watts / (voltageMv / 1000.0) * 1_000_000).toLong()
                    }
                }
            }
        }

        // 归一化：充电为正、放电为负
        if (!charging) currentUa = -currentUa

        return BatterySample(
            timestampMs = nowMs,
            watts = watts,
            voltageMv = voltageMv,
            currentUa = currentUa,
            soc = soc,
            tempC = tempC,
            status = status,
            plugged = plugged,
            screenOn = screenOn,
            voltageSource = if (voltageEstimated) "标称 ${NOMINAL_CELL_MV / 1000.0}V 推算" else voltage.source,
            currentSource = when {
                current.source == "未取到" && estimated -> "energy_counter 微分"
                estimated -> "${current.source}（估算）"
                else -> current.source
            },
            estimated = estimated,
        )
    }

    /**
     * 双电芯自检线索：电压还在单芯水平，电流却已经是大电流了。
     * 单芯 80W 意味着接近 19A，现实中不会出现，所以这是串联双芯的强信号。
     */
    fun suggestsDualCells(voltageMv: Int, currentUa: Long): Boolean =
        voltageMv in 3_400..5_000 && abs(currentUa) > DUAL_CELL_CURRENT_HINT_UA

    // ── 电压 ──────────────────────────────────────────────────────────────────

    private data class Resolved(val value: Long, val source: String)

    private fun probeVoltage(intent: Intent): Resolved {
        // 1. sticky intent 的 extra。Android 没有 BATTERY_PROPERTY_VOLTAGE 这个属性，
        //    电压只有这一条官方通路；部分 ColorOS 机型这里会返回 0
        toMillivolts(intent.getIntExtra(BatteryManager.EXTRA_VOLTAGE, 0).toLong())
            ?.let { return Resolved(it.toLong(), "EXTRA_VOLTAGE") }

        // 2. sysfs，逐节点扫描
        sysfsValue(listOf("voltage_now", "batt_vol", "vbat"))?.let { (file, raw) ->
            toMillivolts(raw)?.let { return Resolved(it.toLong(), "sysfs ${nodePath(file)}") }
        }

        return Resolved(0, "未取到")
    }

    // ── 电流 ──────────────────────────────────────────────────────────────────

    private fun probeCurrent(): Resolved {
        val intNow = runCatching {
            batteryManager?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CURRENT_NOW)
        }.getOrNull()
        if (intNow != null && intNow != UNSUPPORTED_INT && intNow != 0) {
            return Resolved(toMicroamps(intNow.toLong()), "getIntProperty(CURRENT_NOW)")
        }

        val longNow = runCatching {
            batteryManager?.getLongProperty(BatteryManager.BATTERY_PROPERTY_CURRENT_NOW)
        }.getOrNull()
        if (longNow != null && longNow != UNSUPPORTED_LONG && longNow != 0L) {
            return Resolved(toMicroamps(longNow), "getLongProperty(CURRENT_NOW)")
        }

        val avg = runCatching {
            batteryManager?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CURRENT_AVERAGE)
        }.getOrNull()
        if (avg != null && avg != UNSUPPORTED_INT && avg != 0) {
            return Resolved(toMicroamps(avg.toLong()), "getIntProperty(CURRENT_AVERAGE)")
        }

        sysfsValue(listOf("current_now", "batt_current_now", "current_avg", "batt_current_avg"))
            ?.let { (file, raw) ->
                return Resolved(toMicroamps(raw), "sysfs ${nodePath(file)}")
            }

        // 都拿不到时，用充电电量计数器微分得到平均电流
        if (chargeMicroAmps != 0L) {
            return Resolved(chargeMicroAmps, "charge_counter 微分")
        }

        return Resolved(0, "未取到")
    }

    /** 能量 / 电量计数器的微分，给读不到实时值的情况兜底。 */
    private fun updateDerived(nowMs: Long) {
        val energy = runCatching {
            batteryManager?.getLongProperty(BatteryManager.BATTERY_PROPERTY_ENERGY_COUNTER)
        }.getOrNull()
        if (energy != null && energy != UNSUPPORTED_LONG && energy > 0) {
            val prev = lastEnergyUwh
            val dt = nowMs - lastEnergyAt
            // 间隔太短分辨率不够，太长就失去实时性；只接受 3s-120s
            if (prev != UNSUPPORTED_LONG && dt in 3_000..120_000) {
                val delta = energy - prev
                // µWh / ms → W ：P = ΔE * 3.6 / Δt(ms)
                if (delta > 0) energyWatts = delta * 3.6 / dt
            }
            lastEnergyUwh = energy
            lastEnergyAt = nowMs
        }

        val charge = runCatching {
            batteryManager?.getLongProperty(BatteryManager.BATTERY_PROPERTY_CHARGE_COUNTER)
        }.getOrNull()
        if (charge != null && charge != UNSUPPORTED_LONG && charge > 0) {
            val prev = lastChargeUah
            val dt = nowMs - lastChargeAt
            if (prev != UNSUPPORTED_LONG && dt in 3_000..120_000) {
                val delta = charge - prev
                // µAh / ms → µA：I = ΔQ * 3_600_000 / Δt(ms)
                if (delta > 0) chargeMicroAmps = (delta * 3_600_000.0 / dt).toLong()
            }
            lastChargeUah = charge
            lastChargeAt = nowMs
        }
    }

    // ── 诊断：把每个源的原始值都摊开，出问题时一拍就能定位 ───────────────────

    fun diagnostics(): List<ProbeRow> {
        val intent = context.registerReceiver(null, filter)
        val rows = mutableListOf<ProbeRow>()

        val extra = intent?.getIntExtra(BatteryManager.EXTRA_VOLTAGE, 0) ?: 0
        rows += ProbeRow(
            "EXTRA_VOLTAGE",
            "$extra mV",
            toMillivolts(extra.toLong()) != null,
        )

        val chargingStatus = intent?.getIntExtra(BatteryManager.EXTRA_CHARGING_STATUS, -1) ?: -1
        if (chargingStatus >= 0) {
            // 这组常量在不同 SDK 快照里编号不稳，只透出原始值
            rows += ProbeRow(
                "EXTRA_CHARGING_STATUS",
                chargingStatus.toString(),
                false,
            )
        }

        val iInt = runCatching {
            batteryManager?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CURRENT_NOW)
        }.getOrNull()
        rows += ProbeRow(
            "getIntProperty(CURRENT_NOW)",
            describeInt(iInt),
            iInt != null && iInt != UNSUPPORTED_INT && iInt != 0,
        )

        val iLong = runCatching {
            batteryManager?.getLongProperty(BatteryManager.BATTERY_PROPERTY_CURRENT_NOW)
        }.getOrNull()
        rows += ProbeRow(
            "getLongProperty(CURRENT_NOW)",
            describeLong(iLong),
            iLong != null && iLong != UNSUPPORTED_LONG && iLong != 0L,
        )

        val iAvg = runCatching {
            batteryManager?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CURRENT_AVERAGE)
        }.getOrNull()
        rows += ProbeRow(
            "getIntProperty(CURRENT_AVERAGE)",
            describeInt(iAvg),
            iAvg != null && iAvg != UNSUPPORTED_INT && iAvg != 0,
        )

        val energy = runCatching {
            batteryManager?.getLongProperty(BatteryManager.BATTERY_PROPERTY_ENERGY_COUNTER)
        }.getOrNull()
        rows += ProbeRow(
            "getLongProperty(ENERGY_COUNTER)",
            describeLong(energy),
            energy != null && energy != UNSUPPORTED_LONG && energy > 0,
        )

        val charge = runCatching {
            batteryManager?.getLongProperty(BatteryManager.BATTERY_PROPERTY_CHARGE_COUNTER)
        }.getOrNull()
        rows += ProbeRow(
            "getLongProperty(CHARGE_COUNTER)",
            describeLong(charge),
            charge != null && charge != UNSUPPORTED_LONG && charge > 0,
        )

        val nodes = batteryNodes()
        rows += ProbeRow(
            "sysfs 电池节点",
            if (nodes.isEmpty()) "不可读（SELinux 拒绝）"
            else nodes.joinToString("、") { it.name },
            nodes.isNotEmpty(),
        )

        val v = probeVoltageOrNull()
        val c = probeCurrent()
        rows += ProbeRow(
            "实际采用 · 电压",
            if (v == null) "未取到" else "${v.value} mV  ← ${v.source}",
            v != null,
        )
        rows += ProbeRow(
            "实际采用 · 电流",
            if (c.value == 0L) "未取到" else "${c.value / 1000} mA  ← ${c.source}",
            c.value != 0L,
        )

        // 把系统电池广播里的所有字段摊出来。
        // 厂商有时把电压塞在非标准 key 里，这里能直接看见，不用猜。
        intent?.extras?.let { extras ->
            rows += ProbeRow("广播字段数", "${extras.keySet().size} 项", true)
            extras.keySet().sorted().forEach { key ->
                val value = runCatching { extras.get(key)?.toString() }.getOrNull() ?: "?"
                rows += ProbeRow("· $key", value, false)
            }
        }

        return rows
    }

    private fun probeVoltageOrNull(): Resolved? {
        val intent = context.registerReceiver(null, filter) ?: return null
        val resolved = probeVoltage(intent)
        return if (resolved.value == 0L) null else resolved
    }

    private fun describeInt(value: Int?): String = when {
        value == null -> "抛异常"
        value == UNSUPPORTED_INT -> "不支持 (MIN_VALUE)"
        else -> value.toString()
    }

    private fun describeLong(value: Long?): String = when {
        value == null -> "抛异常"
        value == UNSUPPORTED_LONG -> "不支持 (MIN_VALUE)"
        else -> value.toString()
    }

    // ── sysfs ─────────────────────────────────────────────────────────────────

    private var cachedNodes: List<File>? = null

    private fun batteryNodes(): List<File> {
        cachedNodes?.let { return it }
        val dirs = runCatching {
            File("/sys/class/power_supply").listFiles()?.filter { it.isDirectory }
        }.getOrNull() ?: emptyList()
        val result = dirs.filterNot { it.name in EXTERNAL_NODES }
            .sortedBy {
                val index = PREFERRED_NODES.indexOf(it.name)
                if (index >= 0) index else PREFERRED_NODES.size
            }
        cachedNodes = result
        return result
    }

    private fun sysfsValue(fileNames: List<String>): Pair<File, Long>? {
        for (node in batteryNodes()) {
            for (name in fileNames) {
                val file = File(node, name)
                val value = readSysfs(file.absolutePath) ?: continue
                if (value != 0L) return file to value
            }
        }
        return null
    }

    private fun nodePath(file: File): String =
        "${file.parentFile?.name ?: "?"}/${file.name}"

    /** 单位启发式：µV 是六位数，mV 是四位数，中间区间不可信直接丢弃。 */
    private fun toMillivolts(raw: Long): Int? = when {
        raw <= 0 -> null
        raw >= 100_000 -> (raw / 1_000).toInt()
        raw in 1_000..20_000 -> raw.toInt()
        else -> null
    }

    /**
     * µA 与 mA 的启发式判别：真实充电电流 1A = 1_000_000µA。
     * 若读到 20_000 以下又不为 0，按 µA 解释只有 20mA，充电时不可能出现，
     * 所以更可能是厂商按 mA 上报。
     */
    private fun toMicroamps(raw: Long): Long {
        val magnitude = abs(raw)
        return when {
            magnitude == 0L -> 0L
            magnitude < 20_000L -> raw * 1_000L
            else -> raw
        }
    }

    private fun readSysfs(path: String): Long? = runCatching {
        val text = File(path).readText().trim()
        // 部分节点返回 "4500000\n" 或 "4321 0"，取第一段数字
        text.split(Regex("\\s+")).firstOrNull()?.toLong()
    }.getOrNull()
}
