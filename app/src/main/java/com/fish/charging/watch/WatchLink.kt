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

    private val timeoutTask = Runnable {
        Log.w(TAG, "GATT 操作超时，断开重来")
        fail("操作超时")
    }

    private val adapter: BluetoothAdapter?
        get() = context.getSystemService(BluetoothManager::class.java)?.adapter

    private val callback = object : BluetoothGattCallback() {

        override fun onConnectionStateChange(g: BluetoothGatt, status: Int, newState: Int) {
            handler.post {
                if (newState == BluetoothProfile.STATE_CONNECTED && status == BluetoothGatt.GATT_SUCCESS) {
                    WatchState.connection.value = WatchConnection.DISCOVERING
                    WatchState.statusText.value = "已连接，正在发现服务"
                    cancelTimeout()
                    startTimeout(DISCOVER_TIMEOUT_MS)
                    if (!g.discoverServices()) fail("服务发现指令下发失败")
                } else if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                    // 主动断开（close 之后）也会走到这里，此时 gatt 已经是 null，
                    // fail 里的状态更新会被忽略，不会误报
                    if (gatt === g) fail("连接已断开（$status）")
                }
            }
        }

        override fun onServicesDiscovered(g: BluetoothGatt, status: Int) {
            handler.post {
                cancelTimeout()
                if (status != BluetoothGatt.GATT_SUCCESS) {
                    fail("服务发现失败，状态码 $status")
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
                cancelTimeout()
                busy = false
                if (characteristic.uuid != BATTERY_LEVEL_UUID) return@post
                if (status != BluetoothGatt.GATT_SUCCESS) {
                    WatchState.statusText.value = "读取电量失败，状态码 $status"
                    return@post
                }
                val soc = value.firstOrNull()?.toInt()?.and(0xFF) ?: return@post
                if (soc !in 0..100) {
                    WatchState.statusText.value = "电量值异常：$soc"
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
     * 设置页"测试连接"用：把读取时间戳清零，下一次 tick 立刻发一次 read，
     * 不用等满 60 秒。
     */
    fun forceRead() {
        lastReadAt = 0L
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
        WatchState.deviceName.value = runCatching { device.name }.getOrNull()
        WatchState.connection.value = WatchConnection.CONNECTING
        WatchState.statusText.value = "正在连接…"

        val ok = runCatching {
            // autoConnect=false：直接连，不排队等广播，超时我们自己管
            gatt = device.connectGatt(context, false, callback, android.bluetooth.BluetoothDevice.TRANSPORT_LE)
        }.getOrNull() != null

        if (!ok || gatt == null) {
            fail("建立连接失败")
            return
        }
        startTimeout(CONNECT_TIMEOUT_MS)
    }

    private fun bindBatteryService(g: BluetoothGatt) {
        val service = g.getService(BATTERY_SERVICE_UUID)
        if (service == null) {
            publishDiag(g, service = null, char = null)
            fail("手表没有暴露标准电池服务 0x180F")
            return
        }
        val char = service.getCharacteristic(BATTERY_LEVEL_UUID)
        if (char == null) {
            publishDiag(g, service, char = null)
            fail("0x180F 里没有 0x2A19 电量特征")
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

    @SuppressLint("MissingPermission")
    private fun readBattery() {
        val g = gatt ?: return
        val ch = levelChar ?: return
        busy = true
        lastReadAt = System.currentTimeMillis()
        startTimeout(READ_TIMEOUT_MS)
        if (!g.readCharacteristic(ch)) {
            busy = false
            cancelTimeout()
            fail("读取指令下发失败")
        }
    }

    /** 断开并清理。可重复调用。 */
    @SuppressLint("MissingPermission")
    fun close() {
        cancelTimeout()
        dropGatt()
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

    private fun fail(reason: String) {
        cancelTimeout()
        dropGatt()
        failCount += 1
        WatchState.connection.value = WatchConnection.FAILED
        WatchState.statusText.value = reason
        // 指数退避但要设上限：手表离开范围几小时后回来，不该等一小时才重连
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

        private const val CONNECT_TIMEOUT_MS = 10_000L
        private const val DISCOVER_TIMEOUT_MS = 10_000L
        private const val READ_TIMEOUT_MS = 8_000L

        private const val RETRY_BASE_MS = 60_000L
        private const val RETRY_IDLE_MS = 5 * 60_000L
        private const val RETRY_MAX_MS = 10 * 60_000L
    }
}
