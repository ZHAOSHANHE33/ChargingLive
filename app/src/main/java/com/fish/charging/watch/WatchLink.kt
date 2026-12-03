package com.fish.charging.watch

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattService
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.content.Context
import android.content.pm.PackageManager
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.core.content.ContextCompat
import java.util.UUID

/**
 * 手表电量的 BLE 读取通道。
 *
 * 走的是蓝牙**标准**电池服务：
 *  - `0x180F` Battery Service
 *  - `0x2A19` Battery Level（1 字节，0-100）
 *
 * 不用 OPPO 的私有服务：那条链路要配对密钥 + 加密握手，协议没公开，
 * 而且随固件变。标准服务是已配对设备之间的通用通道，只要手表没把它裁掉就能读。
 *
 * 设计上刻意保持"一次只做一件事"：BLE 的 GATT 操作必须串行，
 * 并发下发 read 会被协议栈直接丢弃，表现为"偶发读不到值"，很难查。
 * 所以用 [busy] 做闸门，配合 [timeoutTask] 兜住"回调永远不来"的情况。
 *
 * **失败必须留证据。** 真机上最常见的是"什么都没发生"——回调不来、
 * 或者来了一个非 0 的 status 被吞掉。用户只看到"操作超时"，无从判断是
 * 被 OPPO 健康占了链路、手表不在范围、还是服务被裁掉。
 * 所以每次失败都把「卡在哪一步 + 错误码 + 尝试次数」写进诊断卡。
 */
class WatchLink(
    private val context: Context,
    /** 读到新值时的回调，在主线程执行。 */
    private val onReading: (soc: Int, atMs: Long) -> Unit,
) {

    private val handler = Handler(Looper.getMainLooper())

    private var gatt: BluetoothGatt? = null
    private var levelChar: BluetoothGattCharacteristic? = null

    /** GATT 操作闸门：上一次没回来，这一次不许发。 */
    private var busy = false

    private var lastReadAt = 0L
    private var failCount = 0
    private var nextAttemptAt = 0L

    /** 累计连接次数。autoConnect 的切换、诊断展示都要用。 */
    private var connectAttempts = 0

    /** 上一次失败停在哪一步：连接 / 发现服务 / 读取。 */
    private var lastStage = "未开始"

    private val timeoutTask = Runnable {
        val stage = when (WatchState.connection.value) {
            WatchConnection.CONNECTING -> "连接"
            WatchConnection.DISCOVERING -> "发现服务"
            else -> "读取"
        }
        // 超时说明系统连回调都没给，status 只能记为"无回调"
        fail("$stage 超时（没有任何回调）", null, stage)
    }

    private val adapter: BluetoothAdapter?
        get() = context.getSystemService(BluetoothManager::class.java)?.adapter

    private val callback = object : BluetoothGattCallback() {

        override fun onConnectionStateChange(g: BluetoothGatt, status: Int, newState: Int) {
            handler.post {
                // dropGatt() 之后 gatt 已置空，旧连接的回调直接丢掉，避免误报
                if (gatt !== g) return@post

                if (newState == BluetoothProfile.STATE_CONNECTED && status == BluetoothGatt.GATT_SUCCESS) {
                    WatchState.connection.value = WatchConnection.DISCOVERING
                    WatchState.statusText.value = "已连接，正在发现服务"
                    cancelTimeout()
                    startTimeout(DISCOVER_TIMEOUT_MS)
                    if (!g.discoverServices()) fail("服务发现指令下发失败", null, "发现服务")
                    return@post
                }

                if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                    fail("连接断开（status=$status）", status, "连接")
                    return@post
                }

                // 这里以前是空洞：CONNECTED 但 status 不是 SUCCESS 时，
                // 上面两个分支都不进，只能白等 10 秒超时，
                // 真正的错误码（多是 133 = GATT 被占用）被整个吞掉。
                fail("连接失败（status=$status, state=$newState）", status, "连接")
            }
        }

        override fun onServicesDiscovered(g: BluetoothGatt, status: Int) {
            handler.post {
                if (gatt !== g) return@post
                cancelTimeout()
                if (status != BluetoothGatt.GATT_SUCCESS) {
                    fail("服务发现失败（status=$status）", status, "发现服务")
                    return@post
                }
                bindBatteryService(g)
            }
        }

        override fun onCharacteristicRead(
            g: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic,
            value: ByteArray,
            status: Int,
        ) {
            handler.post {
                if (gatt !== g) return@post
                cancelTimeout()
                busy = false
                if (characteristic.uuid != BATTERY_LEVEL_UUID) return@post
                if (status != BluetoothGatt.GATT_SUCCESS) {
                    fail("读取电量失败（status=$status）", status, "读取")
                    return@post
                }
                val soc = value.firstOrNull()?.toInt()?.and(0xFF) ?: return@post
                if (soc !in 0..100) {
                    fail("电量值异常：$soc", null, "读取")
                    return@post
                }
                failCount = 0
                WatchState.connection.value = WatchConnection.READY
                WatchState.statusText.value = "已连接 · 电量 $soc%"
                runCatching { onReading(soc, System.currentTimeMillis()) }
            }
        }
    }

    /**
     * 设置页"测试连接"用：把退避整个清掉，下一次 tick 立刻重连。
     *
     * 之前这里只清了 lastReadAt —— 连接失败后 nextAttemptAt 还压在最长 10 分钟的
     * 退避里，点"测试连接"其实什么都不会发生，界面就一直是上一次的"操作超时"。
     */
    fun forceReconnect() {
        connectAttempts = 0
        failCount = 0
        nextAttemptAt = 0L
        lastReadAt = 0L
        cancelTimeout()
        dropGatt()
        WatchState.connection.value = WatchConnection.IDLE
        WatchState.statusText.value = "正在重连…"
        WatchState.diag.value = emptyList()
    }

    /**
     * 由外部定时驱动。所有状态推进都从这里进，回调只负责改状态。
     */
    @SuppressLint("MissingPermission")
    fun tick(address: String?) {
        val now = System.currentTimeMillis()

        if (!hasPermission()) {
            WatchState.connection.value = WatchConnection.FAILED
            WatchState.statusText.value = "缺少蓝牙权限"
            return
        }
        if (address.isNullOrBlank()) {
            WatchState.connection.value = WatchConnection.IDLE
            WatchState.statusText.value = "还没选手表"
            return
        }

        when (WatchState.connection.value) {
            WatchConnection.READY -> {
                if (!busy && now - lastReadAt >= READ_INTERVAL_MS) readBattery()
            }
            WatchConnection.CONNECTING, WatchConnection.DISCOVERING -> Unit
            WatchConnection.IDLE, WatchConnection.FAILED -> {
                if (now >= nextAttemptAt) connect(address)
            }
        }
    }

    @SuppressLint("MissingPermission")
    private fun connect(address: String) {
        val a = adapter
        if (a == null || !a.isEnabled) {
            WatchState.connection.value = WatchConnection.FAILED
            WatchState.statusText.value = "蓝牙未开启"
            nextAttemptAt = System.currentTimeMillis() + RETRY_IDLE_MS
            return
        }
        val device = runCatching { a.getRemoteDevice(address) }.getOrNull() ?: run {
            WatchState.statusText.value = "找不到这只手表，可能已取消配对"
            nextAttemptAt = System.currentTimeMillis() + RETRY_IDLE_MS
            return
        }

        dropGatt()
        connectAttempts += 1
        lastStage = "连接"
        WatchState.deviceName.value = runCatching { device.name }.getOrNull()
        WatchState.connection.value = WatchConnection.CONNECTING
        WatchState.statusText.value = "正在连接…（第 ${connectAttempts} 次）"

        // 前几次用 autoConnect=false 直连，快；连续失败说明链路被别人占着，
        // 改成 autoConnect=true 让系统排队等空闲 —— 硬抢在 ColorOS 上
        // 经常连回调都不给，而排队至少能在 OPPO 健康同步完的间隙连上。
        val auto = connectAttempts >= AUTO_CONNECT_AFTER
        val ok = runCatching {
            gatt = device.connectGatt(
                context,
                auto,
                callback,
                android.bluetooth.BluetoothDevice.TRANSPORT_LE,
            )
        }.getOrNull() != null

        if (!ok || gatt == null) {
            fail("建立连接失败（connectGatt 返回空）", null, "连接")
            return
        }
        startTimeout(if (auto) AUTO_CONNECT_TIMEOUT_MS else CONNECT_TIMEOUT_MS)
    }

    private fun bindBatteryService(g: BluetoothGatt) {
        val service = g.getService(BATTERY_SERVICE_UUID)
        if (service == null) {
            publishDiag(g, service = null, char = null)
            fail("手表没有暴露标准电池服务 0x180F", null, "发现服务")
            return
        }
        val char = service.getCharacteristic(BATTERY_LEVEL_UUID)
        if (char == null) {
            publishDiag(g, service, char = null)
            fail("0x180F 里没有 0x2A19 电量特征", null, "发现服务")
            return
        }
        levelChar = char
        publishDiag(g, service, char)
        WatchState.connection.value = WatchConnection.READY
        WatchState.statusText.value = "已连接"
        readBattery()
    }

    /**
     * 探测结果的落点。这几个字段决定了这条路到底通不通 ——
     * 用户扫一眼就能知道该不该继续折腾。
     */
    private fun publishDiag(
        g: BluetoothGatt,
        service: BluetoothGattService?,
        char: BluetoothGattCharacteristic?,
    ) {
        val services = runCatching { g.services }.getOrNull().orEmpty()
        val statusChar = service?.getCharacteristic(BATTERY_STATUS_UUID)

        WatchState.diag.value = listOf(
            WatchDiag("设备名称", WatchState.deviceName.value ?: "未知", true),
            WatchDiag("发现服务数", "${services.size} 个", services.isNotEmpty()),
            WatchDiag(
                "电池服务 0x180F",
                if (service != null) "有" else "没有",
                service != null,
            ),
            WatchDiag(
                "电量特征 0x2A19",
                when {
                    char == null -> "没有"
                    char.properties and BluetoothGattCharacteristic.PROPERTY_NOTIFY != 0 -> "有 · 支持推送"
                    else -> "有 · 仅读取"
                },
                char != null,
            ),
            WatchDiag(
                "状态特征 0x2A1B",
                if (statusChar != null) "有（未使用）" else "没有",
                statusChar != null,
            ),
        )
    }

    /**
     * 失败诊断。连不上时最需要的就是这张表 ——
     * 没有它，用户只能看到"操作超时"四个字，完全无法判断下一步该干什么。
     */
    private fun publishFailureDiag(stage: String, status: Int?, reason: String) {
        WatchState.diag.value = listOf(
            WatchDiag("设备", WatchState.deviceName.value ?: "未知", true),
            WatchDiag("卡在", stage, false),
            WatchDiag("错误码", status?.let { statusLabel(it) } ?: "无回调", false),
            WatchDiag("尝试次数", "${connectAttempts} 次", false),
            WatchDiag("提示", hintFor(status), false),
            WatchDiag("原始信息", reason, false),
        )
    }

    private fun statusLabel(s: Int): String = when (s) {
        0 -> "0 成功"
        8 -> "8 连接超时"
        19 -> "19 对端主动断开"
        133 -> "133 GATT 错误"
        137 -> "137 连接被占用"
        257 -> "257 未知错误"
        else -> s.toString()
    }

    private fun hintFor(status: Int?): String = when (status) {
        null -> "连回调都没有：链路很可能被别的 App 占着"
        133, 137 -> "被占用：先在系统里强行停止 OPPO 健康"
        8 -> "超时：确认手表在附近、戴在手上"
        19 -> "对端断开：手表把连接抢回去了"
        else -> "按错误码判断"
    }

    @SuppressLint("MissingPermission")
    private fun readBattery() {
        val g = gatt ?: return
        val ch = levelChar ?: return
        busy = true
        lastReadAt = System.currentTimeMillis()
        lastStage = "读取"
        startTimeout(READ_TIMEOUT_MS)
        if (!g.readCharacteristic(ch)) {
            busy = false
            cancelTimeout()
            fail("读取指令下发失败", null, "读取")
        }
    }

    /** 断开并清理。可重复调用。 */
    @SuppressLint("MissingPermission")
    fun close() {
        cancelTimeout()
        dropGatt()
        connectAttempts = 0
        failCount = 0
        nextAttemptAt = 0L
        WatchState.connection.value = WatchConnection.IDLE
    }

    @SuppressLint("MissingPermission")
    private fun dropGatt() {
        val g = gatt
        gatt = null
        levelChar = null
        busy = false
        if (g != null) {
            runCatching { g.disconnect() }
            runCatching { g.close() }
        }
    }

    private fun fail(reason: String, status: Int? = null, stage: String = lastStage) {
        cancelTimeout()
        dropGatt()
        failCount += 1
        lastStage = stage
        WatchState.connection.value = WatchConnection.FAILED
        WatchState.statusText.value = reason
        publishFailureDiag(stage, status, reason)
        // 退避要短一些：ColorOS 上被占用是常态，等 10 分钟等于整天读不到数。
        // 连续失败时靠 autoConnect 排队，不再靠拉长间隔。
        val backoff = (RETRY_BASE_MS * failCount).coerceAtMost(RETRY_MAX_MS)
        nextAttemptAt = System.currentTimeMillis() + backoff
        Log.w(TAG, "手表链路失败：$reason（第 $failCount 次，${backoff / 1000}s 后重试）")
    }

    private fun startTimeout(ms: Long) {
        cancelTimeout()
        handler.postDelayed(timeoutTask, ms)
    }

    private fun cancelTimeout() {
        handler.removeCallbacks(timeoutTask)
    }

    private fun hasPermission(): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.BLUETOOTH_CONNECT) ==
            PackageManager.PERMISSION_GRANTED

    companion object {
        private const val TAG = "WatchLink"

        val BATTERY_SERVICE_UUID: UUID = UUID.fromString("0000180f-0000-1000-8000-00805f9b34fb")
        val BATTERY_LEVEL_UUID: UUID = UUID.fromString("00002a19-0000-1000-8000-00805f9b34fb")
        val BATTERY_STATUS_UUID: UUID = UUID.fromString("00002a1b-0000-1000-8000-00805f9b34fb")

        /** 60 秒一次。太频繁会明显吃掉手表续航，太慢则跟不上充电曲线。 */
        private const val READ_INTERVAL_MS = 60_000L

        private const val CONNECT_TIMEOUT_MS = 12_000L
        private const val DISCOVER_TIMEOUT_MS = 12_000L
        private const val READ_TIMEOUT_MS = 8_000L

        /** autoConnect 模式下系统可能等很久才回调，超时给足。 */
        private const val AUTO_CONNECT_TIMEOUT_MS = 120_000L

        /** 连续失败这么多次后切到 autoConnect 排队。 */
        private const val AUTO_CONNECT_AFTER = 3

        private const val RETRY_BASE_MS = 20_000L
        private const val RETRY_IDLE_MS = 5 * 60_000L
        private const val RETRY_MAX_MS = 3 * 60_000L
    }
}
