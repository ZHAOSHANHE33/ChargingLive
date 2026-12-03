package com.fish.charging.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.fish.charging.core.AppSettings
import com.fish.charging.core.BatterySample
import com.fish.charging.core.PowerBus
import com.itos.coui.layout.CouiPageDefaults
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private val TIME_FMT = SimpleDateFormat("HH:mm:ss", Locale.US)

private fun fmt(value: Double): String = String.format(Locale.US, "%.1f", value)

private fun statusText(sample: BatterySample?): String = when {
    sample == null || !sample.isPlugged -> "等待连接充电器"
    sample.isFull -> "已充满"
    sample.isCharging -> "正在充电"
    else -> "已连接，未充电"
}

/**
 * 主数值只在"确实在充电"时给数字。
 *
 * 未插电 / 插着但没在充（已满、限流、被温控掐了）一律显示破折号：
 * 那时读到的电流是放电电流，乘上电压会编出一个 0.5–1W 的假功率，
 * 用户看到的就是"没充电却在充电"。
 */
private fun mainValue(sample: BatterySample?, display: Double): String = when {
    sample == null || !sample.isCharging -> "—"
    else -> fmt(display)
}

private fun peakValue(value: Double): String = if (value <= 0.0) "—" else fmt(value)

private fun footerText(running: Boolean, sample: BatterySample?): String = when {
    !running -> "采样服务未运行"
    sample == null || !sample.isPlugged -> "未在充电 · 插上后自动开始记录，通知栏不常驻"
    else -> "采样服务运行中 · 熄屏也在记录"
}

@Composable
fun HomeScreen(
    settings: AppSettings,
    contentPadding: PaddingValues,
    onEnableDualCell: () -> Unit,
) {
    val latest by PowerBus.latest.collectAsStateWithLifecycle()
    val display by PowerBus.displayWatts.collectAsStateWithLifecycle()
    val suspect by PowerBus.dualCellSuspect.collectAsStateWithLifecycle()
    val running by PowerBus.running.collectAsStateWithLifecycle()
    val notifyCount by PowerBus.notifyCount.collectAsStateWithLifecycle()
    val lastNotifyAt by PowerBus.lastNotifyAt.collectAsStateWithLifecycle()

    // 采样点每次变化都会重算曲线；降采样在存储层做，这里只负责画
    val curvePoints = remember(latest) { PowerBus.store.curve(120) }
    val curve = remember(curvePoints) { curvePoints.map { it.watts } }
    // 实时图同样按真实时间画：握手期 500ms 一个点、稳定后 2 秒一个点、
    // 被系统冻结时更久，按序号均分会把密集段拉得跟稀疏段一样宽
    val curveTs = remember(curvePoints) {
        if (curvePoints.size < 2) null else {
            val t0 = curvePoints.first().tMs
            curvePoints.map { ((it.tMs - t0) / 1000.0).toFloat() }
        }
    }
    val peakOff = PowerBus.store.peakScreenOff
    val peakOn = PowerBus.store.peakScreenOn
    val offSamples = remember(latest) { PowerBus.store.sessionStats()?.screenOffCount ?: 0 }
    val lastNotifyText = if (lastNotifyAt == 0L) "—" else TIME_FMT.format(Date(lastNotifyAt))

    val colors = CouiPageDefaults.themeColors()
    val sample = latest

    LazyColumn(
        contentPadding = PaddingValues(
            start = 16.dp,
            end = 16.dp,
            top = contentPadding.calculateTopPadding() + 4.dp,
            bottom = contentPadding.calculateBottomPadding() + 20.dp,
        ),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        // ── 主数值 ────────────────────────────────────────────────────────────
        item {
            Column(
                Modifier
                    .fillMaxWidth()
                    .clip(CouiPageDefaults.shape)
                    .background(colors.card)
                    .padding(horizontal = 20.dp, vertical = 22.dp),
            ) {
                Text(
                    statusText(sample),
                    style = MaterialTheme.typography.labelLarge.copy(fontSize = 13.sp),
                    color = colors.summary,
                )
                Spacer(Modifier.height(6.dp))
                Row(verticalAlignment = Alignment.Bottom) {
                    Text(
                        mainValue(sample, display),
                        style = MaterialTheme.typography.displayMedium.copy(
                            fontSize = 56.sp,
                            fontWeight = FontWeight.SemiBold,
                        ),
                        color = colors.title,
                    )
                    if (sample?.isCharging == true) {
                        Spacer(Modifier.size(6.dp))
                        Text(
                            "W",
                            style = MaterialTheme.typography.titleLarge.copy(fontSize = 18.sp),
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.padding(bottom = 10.dp),
                        )
                    }
                }
                Spacer(Modifier.height(2.dp))
                Text(
                    when {
                        sample == null || !sample.isPlugged -> "插上充电器后自动开始测量"
                        !sample.isCharging -> "已连接，当前没有充电"
                        sample.estimated -> "电池侧功率 · 由计数器推算，为近期平均值"
                        else -> "电池侧功率 · 与充电器铭牌不同是正常的"
                    },
                    style = MaterialTheme.typography.bodySmall.copy(fontSize = 11.sp),
                    color = colors.summary,
                )
            }
        }

        // ── 读取失败提示 ──────────────────────────────────────────────────────
        if (sample != null && sample.isPlugged && !sample.hasReading) {
            item {
                Column(
                    Modifier
                        .fillMaxWidth()
                        .clip(CouiPageDefaults.shape)
                        .background(MaterialTheme.colorScheme.errorContainer)
                        .padding(horizontal = 16.dp, vertical = 14.dp),
                ) {
                    Text(
                        "这台机器没开放电压 / 电流读取",
                        style = MaterialTheme.typography.titleSmall.copy(fontSize = 14.sp),
                        color = MaterialTheme.colorScheme.onErrorContainer,
                    )
                    Spacer(Modifier.height(4.dp))
                    Text(
                        "电量和温度能读到，但功率需要的两个量被系统挡住了。" +
                            "去「设置 → 读取诊断」能看到每个通道的原始返回值，" +
                            "把那页截图发给本鲸就能对症处理。",
                        style = MaterialTheme.typography.bodySmall.copy(fontSize = 12.sp),
                        color = MaterialTheme.colorScheme.onErrorContainer.copy(alpha = 0.8f),
                    )
                }
            }
        }

        // ── 双峰值 ────────────────────────────────────────────────────────────
        item {
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                MetricCard(
                    label = "熄屏峰值",
                    value = peakValue(peakOff),
                    unit = "W",
                    modifier = Modifier.weight(1f),
                    highlighted = true,
                )
                MetricCard(
                    label = "亮屏峰值",
                    value = peakValue(peakOn),
                    unit = "W",
                    modifier = Modifier.weight(1f),
                )
            }
        }

        // ── 曲线 ──────────────────────────────────────────────────────────────
        item {
            Column(
                Modifier
                    .fillMaxWidth()
                    .clip(CouiPageDefaults.shape)
                    .background(colors.card)
                    .padding(horizontal = 16.dp, vertical = 16.dp),
            ) {
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        "功率曲线",
                        style = MaterialTheme.typography.titleSmall.copy(fontSize = 14.sp),
                        color = colors.title,
                    )
                    Text(
                        "峰值只在熄屏时出现",
                        style = MaterialTheme.typography.labelSmall.copy(fontSize = 11.sp),
                        color = colors.summary,
                    )
                }
                Spacer(Modifier.height(12.dp))
                if (curve.size < 2) {
                    EmptyHint("插上充电器后开始记录")
                } else {
                    PowerChart(values = curve, times = curveTs)
                }
            }
        }

        // ── 实时参数 ──────────────────────────────────────────────────────────
        item {
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                MetricCard(
                    label = "电量",
                    value = (sample?.soc ?: 0).toString(),
                    unit = "%",
                    modifier = Modifier.weight(1f),
                )
                MetricCard(
                    label = "温度",
                    value = fmt((sample?.tempC ?: 0f).toDouble()),
                    unit = "°C",
                    modifier = Modifier.weight(1f),
                )
                MetricCard(
                    label = "电压",
                    value = if ((sample?.voltageMv ?: 0) > 0) {
                        String.format(Locale.US, "%.2f", (sample?.voltageMv ?: 0) / 1000.0)
                    } else {
                        "—"
                    },
                    unit = "V",
                    modifier = Modifier.weight(1f),
                )
            }
        }

        // ── 双电芯自检 ────────────────────────────────────────────────────────
        if (suspect && !settings.dualCell) {
            item {
                Column(
                    Modifier
                        .fillMaxWidth()
                        .clip(CouiPageDefaults.shape)
                        .background(MaterialTheme.colorScheme.secondaryContainer)
                        .padding(horizontal = 16.dp, vertical = 14.dp),
                ) {
                    Text(
                        "疑似串联双电芯",
                        style = MaterialTheme.typography.titleSmall.copy(fontSize = 14.sp),
                        color = MaterialTheme.colorScheme.onSecondaryContainer,
                    )
                    Spacer(Modifier.height(4.dp))
                    Text(
                        "电流已超过 6 A，而电压仍是单芯水平。若峰值看起来只有标称的一半，开启双电芯修正。",
                        style = MaterialTheme.typography.bodySmall.copy(fontSize = 12.sp),
                        color = MaterialTheme.colorScheme.onSecondaryContainer.copy(alpha = 0.8f),
                    )
                    Spacer(Modifier.height(6.dp))
                    TextButton(onClick = onEnableDualCell) {
                        Text("开启双电芯修正")
                    }
                }
            }
        }

        item {
            Column {
                Text(
                    footerText(running, sample),
                    style = MaterialTheme.typography.labelSmall.copy(fontSize = 11.sp),
                    color = colors.summary,
                    modifier = Modifier.padding(top = 4.dp),
                )
                val sample0 = sample
                if (sample0 != null && sample0.voltageSource.isNotEmpty()) {
                    Spacer(Modifier.height(2.dp))
                    Text(
                        "电压源 ${sample0.voltageSource} · 电流源 ${sample0.currentSource}",
                        style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.sp),
                        color = colors.summary.copy(alpha = 0.7f),
                    )
                }
                if (running) {
                    Spacer(Modifier.height(2.dp))
                    // 通知刷新自检：数字在涨说明推送链路是通的，
                    // 胶囊若还不动就是系统渲染的事，一眼能把责任分清楚
                    Text(
                        "通知已刷新 $notifyCount 次 · 最后 $lastNotifyText" +
                            " · 本次熄屏采样 $offSamples 点",
                        style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.sp),
                        color = colors.summary.copy(alpha = 0.7f),
                    )
                }
            }
        }
    }
}
