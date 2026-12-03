package com.fish.charging.ui

import androidx.compose.foundation.clickable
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
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.fish.charging.BuildConfig
import com.fish.charging.R
import com.fish.charging.core.AppSettings
import com.fish.charging.core.PowerReader
import com.fish.charging.core.SamplingMode
import com.fish.charging.core.SampleRate
import com.fish.charging.update.AppUpdate
import com.fish.charging.update.UpdateModel
import com.fish.charging.update.UpdateState
import com.fish.charging.watch.WatchConnection
import com.fish.charging.watch.WatchDevices
import com.fish.charging.watch.WatchJobService
import com.fish.charging.watch.WatchMonitor
import com.fish.charging.watch.WatchState
import com.itos.coui.layout.CouiPageDefaults
import com.itos.coui.segmentbutton.SegmentedControl
import com.itos.coui.switch.Switch
import java.util.Locale

@Composable
fun SettingsScreen(
    settings: AppSettings,
    contentPadding: PaddingValues,
    onOpenPromotedSettings: () -> Unit,
) {
    val colors = CouiPageDefaults.themeColors()
    val modes = listOf(SamplingMode.ECO, SamplingMode.AUTO, SamplingMode.PRECISE)
    val modeLabels = listOf("省电", "自动", "精准")

    val context = LocalContext.current

    var showDevicePicker by remember { mutableStateOf(false) }
    var showThresholdEdit by remember { mutableStateOf(false) }
    var thresholdDraft by remember { mutableStateOf("") }
    var showUpdate by remember { mutableStateOf(false) }

    // 单例：下载不能跟着这个页面一起死，切到底栏再回来还得接着下
    val updateModel = remember { UpdateModel.get(context) }

    // 设备列表只在弹窗打开时读一次：每次重组都去翻一遍已配对设备没必要
    val bonded = remember(showDevicePicker) { WatchDevices.bonded(context) }

    if (showDevicePicker) {
        AlertDialog(
            onDismissRequest = { showDevicePicker = false },
            title = { Text("选择手表") },
            text = {
                Column {
                    if (bonded.isEmpty()) {
                        Text(
                            stringResource(R.string.watch_no_device),
                            style = MaterialTheme.typography.bodyMedium,
                            color = colors.summary,
                        )
                    }
                    bonded.forEach { (name, address) ->
                        val selected = settings.watchAddress == address
                        Text(
                            text = if (selected) "$name · 当前" else name,
                            style = MaterialTheme.typography.bodyLarge.copy(fontSize = 16.sp),
                            color = if (selected) MaterialTheme.colorScheme.primary else colors.title,
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable {
                                    settings.setWatchAddress(address)
                                    // 换了设备必须把旧的 GATT 连接丢掉，否则会一直
                                    // 连着上一只表，读到的还是旧数据
                                    WatchMonitor.resetLink()
                                    showDevicePicker = false
                                }
                                .padding(vertical = 14.dp),
                        )
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showDevicePicker = false }) { Text("关闭") }
            },
        )
    }

    if (showThresholdEdit) {
        AlertDialog(
            onDismissRequest = { showThresholdEdit = false },
            title = { Text("低电量阈值") },
            text = {
                Column {
                    OutlinedTextField(
                        value = thresholdDraft,
                        onValueChange = { raw ->
                            thresholdDraft = raw.filter { it.isDigit() }.take(2)
                        },
                        singleLine = true,
                        suffix = { Text("%") },
                        label = { Text("电量低于此值就提醒") },
                    )
                    Spacer(Modifier.height(8.dp))
                    Text(
                        "可填 1–50，默认 20。同一个低电量周期只提醒一次，" +
                            "充回阈值以上才会重新武装。",
                        style = MaterialTheme.typography.bodySmall.copy(fontSize = 11.sp),
                        color = colors.summary,
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    thresholdDraft.toIntOrNull()?.let { settings.setWatchLowThreshold(it) }
                    showThresholdEdit = false
                }) { Text("确定") }
            },
            dismissButton = {
                TextButton(onClick = { showThresholdEdit = false }) { Text("取消") }
            },
        )
    }

    if (showUpdate) {
        UpdateDialog(model = updateModel, onDismiss = { showUpdate = false })
    }

    LazyColumn(
        contentPadding = PaddingValues(
            start = 16.dp,
            end = 16.dp,
            top = contentPadding.calculateTopPadding() + 4.dp,
            bottom = contentPadding.calculateBottomPadding() + 20.dp,
        ),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        // ── 采样 ──────────────────────────────────────────────────────────────
        item {
            SectionTitle("采样", colors.summary)
        }

        item {
            GroupCard {
                Column(Modifier.padding(horizontal = 16.dp, vertical = 14.dp)) {
                    Text(
                        "采样模式",
                        style = MaterialTheme.typography.bodyLarge.copy(fontSize = 16.sp),
                        color = colors.title,
                    )
                    Spacer(Modifier.height(4.dp))
                    Text(
                        "自动模式按电量分段调节，一次完整充电约 " +
                            "${SampleRate.estimateSampleCount(settings.samplingMode)} 次采样",
                        style = MaterialTheme.typography.bodySmall.copy(fontSize = 11.sp),
                        color = colors.summary,
                    )
                    Spacer(Modifier.height(12.dp))
                    SegmentedControl(
                        modifier = Modifier.fillMaxWidth(),
                        labels = modeLabels,
                        selectedIndex = modes.indexOf(settings.samplingMode),
                        onSelected = { settings.setSamplingMode(modes[it]) },
                    )
                    Spacer(Modifier.height(10.dp))
                    Text(
                        when (settings.samplingMode) {
                            SamplingMode.ECO -> "省电优先：5 秒一次，曲线会变粗"
                            SamplingMode.AUTO -> "默认：握手期 0.5 秒，之后随电量放慢"
                            SamplingMode.PRECISE -> "精准：全程 1 秒，用来验证充电器与线材"
                        },
                        style = MaterialTheme.typography.bodySmall.copy(fontSize = 11.sp),
                        color = colors.summary,
                    )
                }
            }
        }

        // ── 修正 ──────────────────────────────────────────────────────────────
        item {
            SectionTitle("功率修正", colors.summary)
        }

        item {
            GroupCard {
                SettingRow(
                    title = "双电芯修正",
                    subtitle = "串联双电芯机型（如 Find X9 Pro）不开启会只显示一半功率",
                    trailing = {
                        Switch(
                            checked = settings.dualCell,
                            onCheckedChange = { settings.setDualCell(it) },
                        )
                    },
                )
            }
        }

        // ── 流体云 ────────────────────────────────────────────────────────────
        item {
            SectionTitle("流体云", colors.summary)
        }

        item {
            GroupCard {
                SettingRow(
                    title = "实时活动",
                    subtitle = "在状态栏胶囊与锁屏显示实时功率",
                    trailing = {
                        Switch(
                            checked = settings.liveUpdateEnabled,
                            onCheckedChange = { settings.setLiveUpdateEnabled(it) },
                        )
                    },
                )
                RowDivider()
                SettingRow(
                    title = "允许实时活动",
                    subtitle = "系统里若关掉，通知会退化成普通通知",
                    onClick = onOpenPromotedSettings,
                    trailing = {
                        Icon(
                            painterResource(R.drawable.ic_chevron_right),
                            contentDescription = null,
                            tint = colors.summary,
                            modifier = Modifier.size(18.dp),
                        )
                    },
                )
            }
        }

        // ── 手表 ──────────────────────────────────────────────────────────────
        item {
            SectionTitle(stringResource(R.string.settings_watch), colors.summary)
        }

        item {
            GroupCard {
                SettingRow(
                    title = stringResource(R.string.watch_monitor),
                    subtitle = stringResource(R.string.watch_monitor_desc),
                    trailing = {
                        Switch(
                            checked = settings.watchEnabled,
                            onCheckedChange = {
                                settings.setWatchEnabled(it)
                                // 开关一改就把连接整个丢掉重建，否则关掉再打开
                                // 会复用一个状态已经错乱的 gatt 对象
                                WatchMonitor.resetLink()
                                if (it) WatchJobService.schedule(context) else WatchJobService.cancel(context)
                            },
                        )
                    },
                )
            }
        }

        if (settings.watchEnabled) {
            item {
                val deviceName = bonded.firstOrNull { it.second == settings.watchAddress }?.first
                val status by WatchState.statusText.collectAsStateWithLifecycle()
                GroupCard {
                    SettingRow(
                        title = stringResource(R.string.watch_device),
                        subtitle = deviceName ?: stringResource(R.string.watch_device_none),
                        onClick = { showDevicePicker = true },
                        trailing = {
                            Icon(
                                painterResource(R.drawable.ic_chevron_right),
                                contentDescription = null,
                                tint = colors.summary,
                                modifier = Modifier.size(18.dp),
                            )
                        },
                    )
                    RowDivider()
                    SettingRow(
                        title = stringResource(R.string.watch_test),
                        subtitle = status,
                        onClick = { WatchMonitor.probe(context) },
                    )
                }
            }

            item {
                GroupCard {
                    SettingRow(
                        title = stringResource(R.string.watch_low_alert),
                        subtitle = stringResource(R.string.watch_low_alert_desc),
                        trailing = {
                            Switch(
                                checked = settings.watchLowEnabled,
                                onCheckedChange = { settings.setWatchLowEnabled(it) },
                            )
                        },
                    )
                    if (settings.watchLowEnabled) {
                        RowDivider()
                        SettingRow(
                            title = stringResource(R.string.watch_low_threshold),
                            subtitle = "电量 ≤ ${settings.watchLowThreshold}% 时提醒",
                            onClick = {
                                thresholdDraft = settings.watchLowThreshold.toString()
                                showThresholdEdit = true
                            },
                            trailing = {
                                Text(
                                    "${settings.watchLowThreshold}%",
                                    style = MaterialTheme.typography.bodyMedium.copy(fontSize = 14.sp),
                                    color = MaterialTheme.colorScheme.primary,
                                )
                            },
                        )
                    }
                }
            }

            item { WatchDiagnosticsCard(colors.summary) }
        }

        // ── 外观 ──────────────────────────────────────────────────────────────
        item {
            SectionTitle("外观", colors.summary)
        }

        item {
            GroupCard {
                Column(Modifier.padding(horizontal = 16.dp, vertical = 14.dp)) {
                    Text(
                        "配色模式",
                        style = MaterialTheme.typography.bodyLarge.copy(fontSize = 16.sp),
                        color = colors.title,
                    )
                    Spacer(Modifier.height(12.dp))
                    val darkLabels = listOf("跟随系统", "浅色", "深色")
                    SegmentedControl(
                        modifier = Modifier.fillMaxWidth(),
                        labels = darkLabels,
                        selectedIndex = settings.darkMode.coerceIn(0, 2),
                        onSelected = { settings.setDarkMode(it) },
                    )
                    Spacer(Modifier.height(10.dp))
                    Row(
                        Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(
                                "壁纸取色",
                                style = MaterialTheme.typography.bodyLarge.copy(fontSize = 16.sp),
                                color = colors.title,
                            )
                            Text(
                                "用系统 Material You 配色，整套界面跟着壁纸变",
                                style = MaterialTheme.typography.bodySmall.copy(fontSize = 11.sp),
                                color = colors.summary,
                            )
                        }
                        Switch(
                            checked = settings.monetColors,
                            onCheckedChange = { settings.setMonetColors(it) },
                        )
                    }
                }
            }
        }

        // ── 读取诊断 ──────────────────────────────────────────────────────────
        item {
            SectionTitle("读取诊断", colors.summary)
        }

        item {
            val reader = remember { PowerReader(context.applicationContext) }
            var rows by remember { mutableStateOf(reader.diagnostics()) }

            GroupCard {
                Column(Modifier.padding(horizontal = 16.dp, vertical = 14.dp)) {
                    Text(
                        "各通道原始返回值",
                        style = MaterialTheme.typography.bodyLarge.copy(fontSize = 16.sp),
                        color = colors.title,
                    )
                    Spacer(Modifier.height(4.dp))
                    Text(
                        "厂商对电池接口的开放程度差别很大。插上充电器后再刷新，这里能看出来" +
                            "到底哪一条通道是通的。绿色=可用。",
                        style = MaterialTheme.typography.bodySmall.copy(fontSize = 11.sp),
                        color = colors.summary,
                    )
                    Spacer(Modifier.height(10.dp))
                    rows.forEach { row ->
                        Row(
                            Modifier.fillMaxWidth().padding(vertical = 3.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                row.label,
                                style = MaterialTheme.typography.bodySmall.copy(fontSize = 11.sp),
                                color = colors.summary,
                                modifier = Modifier.weight(1f),
                            )
                            Spacer(Modifier.size(8.dp))
                            Text(
                                row.raw,
                                style = MaterialTheme.typography.bodySmall.copy(fontSize = 11.sp),
                                color = if (row.ok) {
                                    MaterialTheme.colorScheme.primary
                                } else {
                                    colors.title.copy(alpha = 0.55f)
                                },
                            )
                        }
                    }
                    Spacer(Modifier.height(4.dp))
                    TextButton(onClick = { rows = reader.diagnostics() }) {
                        Text("重新读取")
                    }
                }
            }
        }

        // ── 关于 ──────────────────────────────────────────────────────────────
        item {
            SectionTitle("关于", colors.summary)
        }

        item {
            GroupCard {
                SettingRow(
                    title = "检查更新",
                    subtitle = "当前版本 ${BuildConfig.VERSION_NAME}",
                    onClick = {
                        showUpdate = true
                        updateModel.check()
                    },
                    trailing = {
                        Icon(
                            painterResource(R.drawable.ic_chevron_right),
                            contentDescription = null,
                            tint = colors.summary,
                            modifier = Modifier.size(18.dp),
                        )
                    },
                )
                RowDivider()
                Column(Modifier.padding(horizontal = 16.dp, vertical = 14.dp)) {
                    Text(
                        "充电功率",
                        style = MaterialTheme.typography.bodyLarge.copy(fontSize = 16.sp),
                        color = colors.title,
                    )
                    Spacer(Modifier.height(4.dp))
                    Text(
                        "显示的是电池侧功率，不是墙插功率。有线链路损耗约 10–15%，" +
                            "无线 30–40%，所以和充电器铭牌、USB 电流表对不上是正常的。\n\n" +
                            "亮屏时功率必然下降，这是固件策略加温控的结果，App 无法干预；" +
                            "所以真正有意义的是熄屏峰值，它在你不看屏幕的时候就被记下来了。",
                        style = MaterialTheme.typography.bodySmall.copy(fontSize = 11.sp),
                        color = colors.summary,
                    )
                }
            }
        }
    }
}

@Composable
private fun SectionTitle(text: String, color: androidx.compose.ui.graphics.Color) {
    Text(
        text,
        style = MaterialTheme.typography.labelMedium.copy(fontSize = 12.sp),
        color = color,
        modifier = Modifier.padding(start = 8.dp, top = 4.dp),
    )
}

/**
 * 手表诊断卡。
 *
 * 这张卡不只是装饰 —— 它是"这条路到底通不通"的唯一证据。
 * 如果 `0x180F` 是灰的，说明 OPPO 把标准电池服务裁掉了，
 * 后面所有推算、通知都失去意义，用户也不用再折腾权限和设置。
 *
 * 所以它把最原始的三件事都摆出来：连到哪一步、读到什么、服务在不在。
 */
@Composable
private fun WatchDiagnosticsCard(summaryColor: androidx.compose.ui.graphics.Color) {
    val colors = CouiPageDefaults.themeColors()
    val conn by WatchState.connection.collectAsStateWithLifecycle()
    val status by WatchState.statusText.collectAsStateWithLifecycle()
    val reading by WatchState.reading.collectAsStateWithLifecycle()
    val watts by WatchState.watts.collectAsStateWithLifecycle()
    val diag by WatchState.diag.collectAsStateWithLifecycle()

    GroupCard {
        Column(Modifier.padding(horizontal = 16.dp, vertical = 14.dp)) {
            Text(
                stringResource(R.string.watch_diag),
                style = MaterialTheme.typography.bodyLarge.copy(fontSize = 16.sp),
                color = colors.title,
            )
            Spacer(Modifier.height(4.dp))
            Text(
                stringResource(R.string.watch_diag_desc),
                style = MaterialTheme.typography.bodySmall.copy(fontSize = 11.sp),
                color = summaryColor,
            )
            Spacer(Modifier.height(10.dp))

            DiagRow(
                label = "连接状态",
                value = status,
                highlight = conn == WatchConnection.READY,
                summaryColor = summaryColor,
                titleColor = colors.title,
            )

            reading?.let { r ->
                DiagRow(
                    label = "电量",
                    value = "${r.soc}%",
                    highlight = true,
                    summaryColor = summaryColor,
                    titleColor = colors.title,
                )
                DiagRow(
                    label = "估算功率",
                    // null 时明确写"样本不足"，不写 0 W —— 0 会被读成"没在充"
                    value = watts?.let { String.format(Locale.US, "约 %.1f W", it) } ?: "样本不足",
                    highlight = watts != null,
                    summaryColor = summaryColor,
                    titleColor = colors.title,
                )
                DiagRow(
                    label = "状态",
                    value = when {
                        r.full -> "已充满"
                        r.charging -> "充电中"
                        else -> "未在充电"
                    },
                    highlight = r.charging,
                    summaryColor = summaryColor,
                    titleColor = colors.title,
                )
            }

            if (diag.isNotEmpty()) {
                Spacer(Modifier.height(8.dp))
                diag.forEach { row ->
                    DiagRow(
                        label = row.label,
                        value = row.value,
                        highlight = row.ok,
                        summaryColor = summaryColor,
                        titleColor = colors.title,
                    )
                }
            }

            if (conn == WatchConnection.FAILED || diag.isEmpty()) {
                Spacer(Modifier.height(8.dp))
                Text(
                    "连不上时先确认：系统蓝牙里这只表是\"已配对\"状态、" +
                        "手表戴在手上或放在充电座上（离开范围会断），以及" +
                        "OPPO 健康 App 没独占连接。",
                    style = MaterialTheme.typography.bodySmall.copy(fontSize = 11.sp),
                    color = summaryColor,
                )
            }
        }
    }
}

@Composable
private fun DiagRow(
    label: String,
    value: String,
    highlight: Boolean,
    summaryColor: androidx.compose.ui.graphics.Color,
    titleColor: androidx.compose.ui.graphics.Color,
) {
    Row(
        Modifier.fillMaxWidth().padding(vertical = 3.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            label,
            style = MaterialTheme.typography.bodySmall.copy(fontSize = 11.sp),
            color = summaryColor,
            modifier = Modifier.weight(1f),
        )
        Spacer(Modifier.size(8.dp))
        Text(
            value,
            style = MaterialTheme.typography.bodySmall.copy(fontSize = 11.sp),
            color = if (highlight) MaterialTheme.colorScheme.primary else titleColor.copy(alpha = 0.55f),
        )
    }
}

/**
 * 检查更新的弹窗。
 *
 * 状态机直接映射到 [UpdateState]，每个状态只给一个"下一步"，
 * 不摆一排按钮让人选 —— 更新这件事没有分支决策，只有先后顺序。
 */
@Composable
private fun UpdateDialog(model: UpdateModel, onDismiss: () -> Unit) {
    val state by model.state.collectAsStateWithLifecycle()
    val colors = CouiPageDefaults.themeColors()

    AlertDialog(
        // 下载中不让点外部关掉：关掉不等于停止，容易让人误会
        onDismissRequest = { if (!model.isBusy) onDismiss() },
        title = {
            val s = state
            Text(
                when (s) {
                    is UpdateState.UpToDate -> "已是最新"
                    is UpdateState.Available -> "发现新版本 ${s.release.version}"
                    is UpdateState.Downloaded, is UpdateState.NeedsPermission -> "下载完成"
                    is UpdateState.Failed -> "检查失败"
                    else -> "检查更新"
                },
                style = MaterialTheme.typography.titleMedium,
            )
        },
        text = {
            val s = state
            Column {
                when (s) {
                    is UpdateState.Idle, is UpdateState.Checking -> {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(18.dp),
                                strokeWidth = 2.dp,
                            )
                            Spacer(Modifier.size(10.dp))
                            Text("正在连接 GitHub…", style = MaterialTheme.typography.bodyMedium)
                        }
                    }

                    is UpdateState.UpToDate -> Text(
                        "当前 ${s.version}，已经是最新的了。",
                        style = MaterialTheme.typography.bodyMedium,
                    )

                    is UpdateState.Available -> {
                        Text(
                            s.release.title,
                            style = MaterialTheme.typography.bodyMedium,
                            color = colors.title,
                        )
                        if (s.release.notes.isNotBlank()) {
                            Spacer(Modifier.height(8.dp))
                            Text(
                                s.release.notes,
                                style = MaterialTheme.typography.bodySmall.copy(fontSize = 11.sp),
                                color = colors.summary,
                                maxLines = 8,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }

                    is UpdateState.Downloading -> {
                        val pct = s.fraction?.let { (it * 100).toInt() }
                        LinearProgressIndicator(
                            progress = { s.fraction ?: 0f },
                            modifier = Modifier.fillMaxWidth(),
                        )
                        Spacer(Modifier.height(8.dp))
                        Text(
                            buildString {
                                if (pct != null) append("$pct%  ·  ") else append("下载中  ·  ")
                                append(mb(s.downloaded))
                                append(" / ")
                                append(if (s.total > 0) mb(s.total) else "未知")
                            },
                            style = MaterialTheme.typography.bodySmall.copy(fontSize = 11.sp),
                            color = colors.summary,
                        )
                        Text(
                            "源：${s.source}",
                            style = MaterialTheme.typography.bodySmall.copy(fontSize = 11.sp),
                            color = colors.summary,
                        )
                    }

                    is UpdateState.Downloaded -> Text(
                        "已下载 ${s.release.version}（${mb(s.file.length())}），点「安装」交给系统。",
                        style = MaterialTheme.typography.bodyMedium,
                    )

                    is UpdateState.NeedsPermission -> Text(
                        "系统还没允许本应用安装应用。去设置里打开「允许安装未知应用」再回来。",
                        style = MaterialTheme.typography.bodyMedium,
                    )

                    is UpdateState.Failed -> Text(
                        "${s.message}\n\n也可以直接去 Releases 页面手动下载：\n${AppUpdate.releasesPage}",
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
            }
        },
        confirmButton = {
            val s = state
            when (s) {
                is UpdateState.Available -> TextButton(onClick = { model.download(s.release) }) {
                    Text("下载")
                }
                is UpdateState.Downloading -> TextButton(onClick = {
                    model.reset()
                    onDismiss()
                }) { Text("取消下载") }
                is UpdateState.Downloaded -> TextButton(onClick = {
                    model.install(s.release, s.file)
                }) { Text("安装") }
                is UpdateState.NeedsPermission -> TextButton(onClick = {
                    model.openInstallPermissionSettings()
                }) { Text("去授权") }
                is UpdateState.Failed -> TextButton(onClick = { model.check() }) {
                    Text("重试")
                }
                else -> TextButton(onClick = onDismiss) { Text("关闭") }
            }
        },
        dismissButton = {
            val s = state
            when (s) {
                is UpdateState.Available -> TextButton(onClick = onDismiss) { Text("取消") }
                is UpdateState.Downloaded, is UpdateState.NeedsPermission ->
                    TextButton(onClick = onDismiss) { Text("稍后") }
                is UpdateState.Failed -> TextButton(onClick = onDismiss) { Text("关闭") }
                // 下载中 / 检查中 / 已最新：confirmButton 已经是唯一出口，不再重复给按钮
                else -> Unit
            }
        },
    )
}

private fun mb(bytes: Long): String =
    String.format(Locale.US, "%.1f MB", bytes / 1024.0 / 1024.0)
