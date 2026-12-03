package com.fish.charging

import android.Manifest
import android.content.pm.PackageManager
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.vectorResource
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.fish.charging.core.AppSettings
import com.fish.charging.core.SessionRepository
import com.fish.charging.service.ChargingJobService
import com.fish.charging.service.LiveUpdateNotifier
import com.fish.charging.service.PowerSamplerService
import com.fish.charging.ui.CouiPage
import com.fish.charging.ui.HomeScreen
import com.fish.charging.ui.SessionDetailScreen
import com.fish.charging.ui.SessionsScreen
import com.fish.charging.ui.SettingsScreen
import com.fish.charging.ui.theme.ChargingTheme
import com.fish.charging.watch.WatchDevices
import com.fish.charging.watch.WatchJobService
import com.itos.coui.backdrop.couiBackdrop
import com.itos.coui.backdrop.rememberCouiBackdrop
import com.itos.coui.navigation.CouiNavigationItem
import com.itos.coui.navigation.NavigationBar

class MainActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        val settings = AppSettings.get(this)
        val repository = SessionRepository.get(this)

        setContent {
            ChargingTheme(monet = settings.monetColors, darkMode = settings.darkMode) {
                var page by remember { mutableIntStateOf(0) }
                var detailId by remember { mutableStateOf<Long?>(null) }

                val sessions by repository.sessions.collectAsStateWithLifecycle()
                val detail = detailId?.let { id -> sessions.firstOrNull { it.id == id } }

                // 导航图标用矢量资源转 ImageVector。COUI 的 CouiIcon 会带着颜色参数
                // 重新着色，所以资源 XML 里填什么色都不影响最终效果。
                val bolt = ImageVector.vectorResource(R.drawable.ic_bolt)
                val history = ImageVector.vectorResource(R.drawable.ic_history)
                val gear = ImageVector.vectorResource(R.drawable.ic_settings)
                val navItems = remember(bolt, history, gear) {
                    listOf(
                        CouiNavigationItem("功率", bolt, bolt),
                        CouiNavigationItem("记录", history, history),
                        CouiNavigationItem("设置", gear, gear),
                    )
                }

                // 背景采样源。页面内容挂在 `.couiBackdrop(backdrop)` 这个节点上，
                // 底栏是它的**兄弟节点**，消费同一份画布做实时模糊 —— 这就是那层
                // 通透感的来源。两者必须保持兄弟关系：底栏若挂进内容的子树里，
                // 就会采到自己，出来是一团糊。
                // 另外底色必须和 couiBackdrop 挂在同一节点，否则采到空图层会出黑块。
                val backdrop = rememberCouiBackdrop()

                Box(Modifier.fillMaxSize()) {
                    Box(
                        Modifier
                            .fillMaxSize()
                            .couiBackdrop(backdrop)
                            .background(MaterialTheme.colorScheme.background),
                    ) {
                        if (detailId != null) {
                            CouiPage(
                                title = detail?.displayName ?: "充电记录",
                                navigationIcon = {
                                    IconButton(onClick = { detailId = null }) {
                                        Icon(
                                            painterResource(R.drawable.ic_arrow_back),
                                            contentDescription = "返回",
                                        )
                                    }
                                },
                            ) { padding ->
                                SessionDetailScreen(
                                    session = detail,
                                    contentPadding = padding,
                                    onRename = { name -> detailId?.let { repository.rename(it, name) } },
                                    onDelete = {
                                        detailId?.let { repository.delete(it) }
                                        detailId = null
                                    },
                                )
                            }
                        } else {
                            CouiPage(title = titles[page]) { padding: PaddingValues ->
                                // 底栏已经从 Scaffold 里挪出去了，它占的高度不再自动
                                // 算进 contentPadding。这里手动补上，否则最后一张卡
                                // 会被悬浮栏压住。
                                val direction = LocalLayoutDirection.current
                                val padded = PaddingValues(
                                    start = padding.calculateStartPadding(direction),
                                    top = padding.calculateTopPadding(),
                                    end = padding.calculateEndPadding(direction),
                                    bottom = padding.calculateBottomPadding() + BOTTOM_BAR_SPACE,
                                )
                                when (page) {
                                    0 -> HomeScreen(
                                        settings = settings,
                                        contentPadding = padded,
                                        onEnableDualCell = { settings.setDualCell(true) },
                                    )

                                    1 -> SessionsScreen(
                                        repository = repository,
                                        contentPadding = padded,
                                        onOpen = { detailId = it },
                                    )

                                    else -> SettingsScreen(
                                        settings = settings,
                                        contentPadding = padded,
                                        onOpenPromotedSettings = { openPromotedSettings() },
                                    )
                                }
                            }
                        }
                    }

                    // 消费者：悬浮底栏，叠在内容之上、在采样源之外
                    if (detailId == null) {
                        NavigationBar(
                            modifier = Modifier
                                .align(Alignment.BottomCenter)
                                .padding(bottom = 12.dp),
                            backdrop = backdrop,
                            items = navItems,
                            selectedIndex = page,
                            onSelection = { page = it },
                        )
                    }
                }
            }
        }

        ensurePermissions()
        // 插电自启的任务要排一次才会存在（用户装完必然会打开一次 App 授权通知）
        ChargingJobService.schedule(this)
        // 手表监控的 15 分钟兜底，保证服务被冻住时低电量提醒还能到
        WatchJobService.schedule(this)
        // 无条件启动采样服务。
        //
        // 手表监控挂在它的 ticker 上，如果只在插电时启动，用户不插手机电就
        // 永远读不到手表 —— 而那恰恰是最常见的场景（手表在桌上充电，手机在手里）。
        // 未插电时服务会立刻 goBackground 撤掉通知，不会留下一条 0.0 W 的常驻卡片。
        PowerSamplerService.start(this)
        if (!PowerSamplerService.isPlugged(this)) {
            // 上次拔电那一刻进程可能已经被冻结，收尾汇报一直没发出去，现在补上
            reportPending()
        }
    }

    /**
     * 补发"上次充电结束"的通知。
     *
     * 只在最近 6 小时内才弹：隔了一夜再打开 App 时记录里本来就能看到，
     * 这时候再弹一条旧通知纯属打扰。
     */
    private fun reportPending() {
        val repository = SessionRepository.get(this)
        val pending = repository.pendingReport() ?: return
        if (System.currentTimeMillis() - pending.endMs > STALE_REPORT_MS) {
            repository.clearPendingReport()
            return
        }
        runCatching { LiveUpdateNotifier.postSummary(this, pending) }
            .onSuccess { repository.clearPendingReport() }
    }

    private fun openPromotedSettings() {
        runCatching {
            startActivity(LiveUpdateNotifier.requestedPermissionIntent(this))
        }
    }

    /**
     * 通知与蓝牙权限。
     *
     * BLUETOOTH_CONNECT 从 Android 12 起是运行时权限，读已配对设备列表和
     * 走 GATT 都要它。没有这个权限时 `getBondedDevices()` 直接返回空，
     * 表现是"找不到手表"，很容易被误判成协议不通。
     *
     * 两个权限合并成一次申请：分两次弹会让用户觉得这 App 很烦。
     */
    private fun ensurePermissions() {
        val need = mutableListOf<String>()

        if (ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            need += Manifest.permission.POST_NOTIFICATIONS
        }
        if (!WatchDevices.hasPermission(this)) {
            need += Manifest.permission.BLUETOOTH_CONNECT
        }

        if (need.isNotEmpty()) {
            requestPermissions(need.toTypedArray(), REQ_PERMISSIONS)
        }
    }

    private companion object {
        const val REQ_PERMISSIONS = 1001
        const val STALE_REPORT_MS = 6 * 60 * 60_000L

        /** 悬浮底栏占的高度：栏体约 64dp + 离底边 12dp，再留一点余量。 */
        val BOTTOM_BAR_SPACE = 88.dp

        val titles = listOf("充电功率", "充电记录", "设置")
    }
}
