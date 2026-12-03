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
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.fish.charging.core.ChargeSession
import com.itos.coui.layout.CouiPageDefaults
import java.util.Locale

/** 单次会话详情：完整曲线 + 参数 + 给这套充电器命名。 */
@Composable
fun SessionDetailScreen(
    session: ChargeSession?,
    contentPadding: PaddingValues,
    onRename: (String?) -> Unit,
    onDelete: () -> Unit,
) {
    val colors = CouiPageDefaults.themeColors()

    if (session == null) {
        Column(Modifier.padding(contentPadding)) {
            EmptyHint("这条记录已被删除")
        }
        return
    }

    var nameDraft by remember(session.id) { mutableStateOf(session.label.orEmpty()) }

    LazyColumn(
        contentPadding = PaddingValues(
            start = 16.dp,
            end = 16.dp,
            top = contentPadding.calculateTopPadding() + 4.dp,
            bottom = contentPadding.calculateBottomPadding() + 24.dp,
        ),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        // 峰值：这一条记录的全部意义
        item {
            Column(
                Modifier
                    .fillMaxWidth()
                    .clip(CouiPageDefaults.shape)
                    .background(colors.card)
                    .padding(horizontal = 20.dp, vertical = 20.dp),
            ) {
                Text(
                    session.displayName,
                    style = MaterialTheme.typography.labelLarge.copy(fontSize = 13.sp),
                    color = colors.summary,
                )
                Spacer(Modifier.height(6.dp))
                Row(verticalAlignment = Alignment.Bottom) {
                    Text(
                        String.format(Locale.US, "%.1f", session.bestPeak),
                        style = MaterialTheme.typography.displaySmall.copy(
                            fontSize = 44.sp,
                            fontWeight = FontWeight.SemiBold,
                        ),
                        color = colors.title,
                    )
                    Spacer(Modifier.size(6.dp))
                    Text(
                        // 标签必须跟着大字那个数值的来源走。
                        // 之前按"有没有熄屏数据"判断、却按 max(熄屏, 亮屏) 显示数值，
                        // 熄屏只采到 15W、亮屏 19.4W 时会写成"19.4 W 熄屏峰值"。
                        "W ${session.peakSourceLabel}",
                        style = MaterialTheme.typography.labelLarge.copy(fontSize = 12.sp),
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.padding(bottom = 8.dp),
                    )
                }
                Spacer(Modifier.height(4.dp))
                Text(
                    "${formatTime(session.startMs)} · ${formatDuration(session.durationMs)}",
                    style = MaterialTheme.typography.bodySmall.copy(fontSize = 11.sp),
                    color = colors.summary,
                )
                if (!session.hasScreenOffData) {
                    Spacer(Modifier.height(6.dp))
                    Text(
                        "这次全程亮屏，没采到熄屏数据 —— 想看真实峰值，" +
                            "插上后锁屏放几分钟再回来。",
                        style = MaterialTheme.typography.bodySmall.copy(fontSize = 11.sp),
                        color = MaterialTheme.colorScheme.primary,
                    )
                } else if (session.coverage < 0.5 && session.coveredMs > 0) {
                    // 插了 5 分钟、实际只测到 30 秒 —— 这不是 App 画错了，
                    // 是 ColorOS 把后台冻结了。必须说出来，否则数据看着像假的。
                    Spacer(Modifier.height(6.dp))
                    Text(
                        "实际只测到 ${session.coveredMs / 1000} 秒（插了 " +
                            "${session.durationMs / 1000} 秒）。后半段被系统冻结了，" +
                            "曲线只代表开头那段 —— 到系统设置里允许本应用后台活动可改善。",
                        style = MaterialTheme.typography.bodySmall.copy(fontSize = 11.sp),
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
            }
        }

        item {
            Column(
                Modifier
                    .fillMaxWidth()
                    .clip(CouiPageDefaults.shape)
                    .background(colors.card)
                    .padding(16.dp),
            ) {
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        "本次曲线",
                        style = MaterialTheme.typography.titleSmall.copy(fontSize = 14.sp),
                        color = colors.title,
                    )
                    // 横轴按真实时间画之后，空白会自己显出来；再补一句数字更明确
                    if (session.coveredMs > 0 && session.coverage < 0.95) {
                        Text(
                            "仅 ${session.coveredMs / 1000}s 数据",
                            style = MaterialTheme.typography.labelSmall.copy(fontSize = 11.sp),
                            color = MaterialTheme.colorScheme.primary,
                        )
                    }
                }
                Spacer(Modifier.height(12.dp))
                if (session.curve.size < 2) {
                    EmptyHint("这次记录没有采到足够多的点")
                } else {
                    PowerChart(
                        values = session.curve,
                        height = 150.dp,
                        // 老记录没有时间戳，传 null 会退回按序号均分
                        times = session.curveTs.takeIf {
                            it.size == session.curve.size && it.size >= 2
                        },
                    )
                }
            }
        }

        item {
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                MetricCard(
                    label = "亮屏峰值",
                    value = if (session.peakScreenOn > 0) {
                        String.format(Locale.US, "%.1f", session.peakScreenOn)
                    } else {
                        // 全程熄屏就没采到亮屏值，写 0.0 会被当成"亮屏只能跑 0W"
                        "—"
                    },
                    unit = "W",
                    modifier = Modifier.weight(1f),
                )
                MetricCard(
                    label = "平均功率",
                    value = String.format(Locale.US, "%.1f", session.avgWatts),
                    unit = "W",
                    modifier = Modifier.weight(1f),
                )
            }
        }

        item {
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                MetricCard(
                    label = "充入电量",
                    value = "${session.startSoc}→${session.endSoc}",
                    unit = "%",
                    modifier = Modifier.weight(1f),
                )
                MetricCard(
                    label = "采样点",
                    value = session.sampleCount.toString(),
                    // 拆出熄屏采样数：一眼看出"熄屏那段时间到底记没记"
                    unit = "个 · 熄 ${session.screenOffSamples}",
                    modifier = Modifier.weight(1f),
                )
            }
        }

        // 充电器命名：命名一次，同一套器材以后自动套用
        item {
            Column(
                Modifier
                    .fillMaxWidth()
                    .clip(CouiPageDefaults.shape)
                    .background(colors.card)
                    .padding(16.dp),
            ) {
                Text(
                    "给这套充电器起个名字",
                    style = MaterialTheme.typography.titleSmall.copy(fontSize = 14.sp),
                    color = colors.title,
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    "同样的连接方式与功率档位，以后会自动套用这个名字",
                    style = MaterialTheme.typography.bodySmall.copy(fontSize = 11.sp),
                    color = colors.summary,
                )
                Spacer(Modifier.height(12.dp))
                OutlinedTextField(
                    value = nameDraft,
                    onValueChange = { nameDraft = it },
                    singleLine = true,
                    placeholder = { Text(session.autoLabel) },
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.height(8.dp))
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End,
                ) {
                    TextButton(onClick = onDelete) {
                        Text("删除记录", color = MaterialTheme.colorScheme.error)
                    }
                    TextButton(onClick = { onRename(nameDraft.ifBlank { null }) }) {
                        Text("保存名字")
                    }
                }
            }
        }
    }
}
