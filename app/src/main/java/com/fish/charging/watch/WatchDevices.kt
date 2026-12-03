package com.fish.charging.watch

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothManager
import android.content.Context
import android.content.pm.PackageManager
import androidx.core.content.ContextCompat

/**
 * 已配对设备列表。
 *
 * **刻意不做扫描。** 手表必然已经和手机配对过（不然健康同步根本用不了），
 * 而 `getBondedDevices()` 只需要 BLUETOOTH_CONNECT，不需要 BLUETOOTH_SCAN。
 * 少一个运行时权限，就少一次用户犹豫。
 */
object WatchDevices {

    /** 名字与地址。名字可能为空（部分设备没广播名称），此时用地址兜底。 */
    @SuppressLint("MissingPermission")
    fun bonded(context: Context): List<Pair<String, String>> {
        if (!hasPermission(context)) return emptyList()
        val adapter = context.getSystemService(BluetoothManager::class.java)?.adapter ?: return emptyList()
        if (!adapter.isEnabled) return emptyList()
        return runCatching {
            adapter.bondedDevices.orEmpty().map { d ->
                val name = runCatching { d.name }.getOrNull()?.takeIf { it.isNotBlank() } ?: d.address
                name to d.address
            }
        }.getOrDefault(emptyList())
    }

    /**
     * 自动挑一只手表。
     *
     * 优先级：名字含 watch → 名字含 OPPO/OnePlus（同厂穿戴）→ 空。
     * 名字里带 "watch" 的设备通常只有一块，所以这条命中率很高；
     * 命不中就让用户自己选，不猜。
     */
    fun autoPick(context: Context): String? {
        val list = bonded(context)
        val byWatch = list.firstOrNull { it.first.contains("watch", ignoreCase = true) }
        val byBrand = list.firstOrNull {
            it.first.contains("OPPO", ignoreCase = true) ||
                it.first.contains("OnePlus", ignoreCase = true) ||
                it.first.contains("一加", ignoreCase = true)
        }
        return (byWatch ?: byBrand)?.second
    }

    fun hasPermission(context: Context): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.BLUETOOTH_CONNECT) ==
            PackageManager.PERMISSION_GRANTED
}
