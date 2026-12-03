package com.fish.charging.core

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/**
 * 设置项。**单例** —— 采样服务和界面必须共享同一份状态，
 * 否则在设置页改了采样模式，后台服务读到的还是旧值。
 *
 * 用 Compose 的 mutableStateOf 持有，改一下就立刻重组。
 *
 * 注意：对外暴露的是只读属性 + 显式 setter，而不是直接暴露 `var`。
 * 因为 `var x by mutableStateOf()` 生成的 `setX(...)` 与自定义的
 * `setX(...)` 在 JVM 上是同一个签名，会直接编译失败（platform declaration clash）。
 */
class AppSettings private constructor(context: Context) {

    private val sp = context.applicationContext
        .getSharedPreferences("charging_settings", Context.MODE_PRIVATE)

    private var samplingModeState by mutableStateOf(
        runCatching { SamplingMode.valueOf(sp.getString(KEY_MODE, null) ?: "") }
            .getOrDefault(SamplingMode.AUTO),
    )
    private var dualCellState by mutableStateOf(sp.getBoolean(KEY_DUAL_CELL, false))
    private var liveUpdateState by mutableStateOf(sp.getBoolean(KEY_LIVE_UPDATE, true))
    private var monetState by mutableStateOf(sp.getBoolean(KEY_MONET, true))
    private var darkModeState by mutableIntStateOf(sp.getInt(KEY_DARK_MODE, DARK_SYSTEM))

    // ── 手表 ──────────────────────────────────────────────────────────────────
    private var watchEnabledState by mutableStateOf(sp.getBoolean(KEY_WATCH, true))
    private var watchAddressState by mutableStateOf(sp.getString(KEY_WATCH_ADDR, null))
    private var watchLowEnabledState by mutableStateOf(sp.getBoolean(KEY_WATCH_LOW, true))
    private var watchLowThresholdState by mutableIntStateOf(sp.getInt(KEY_WATCH_LOW_TH, DEFAULT_LOW_THRESHOLD))

    val samplingMode: SamplingMode get() = samplingModeState
    val dualCell: Boolean get() = dualCellState
    val liveUpdateEnabled: Boolean get() = liveUpdateState
    val monetColors: Boolean get() = monetState
    val darkMode: Int get() = darkModeState

    val watchEnabled: Boolean get() = watchEnabledState
    val watchAddress: String? get() = watchAddressState
    val watchLowEnabled: Boolean get() = watchLowEnabledState
    val watchLowThreshold: Int get() = watchLowThresholdState

    fun setSamplingMode(value: SamplingMode) {
        samplingModeState = value
        sp.edit().putString(KEY_MODE, value.name).apply()
    }

    fun setDualCell(value: Boolean) {
        dualCellState = value
        sp.edit().putBoolean(KEY_DUAL_CELL, value).apply()
    }

    fun setLiveUpdateEnabled(value: Boolean) {
        liveUpdateState = value
        sp.edit().putBoolean(KEY_LIVE_UPDATE, value).apply()
    }

    fun setMonetColors(value: Boolean) {
        monetState = value
        sp.edit().putBoolean(KEY_MONET, value).apply()
    }

    fun setDarkMode(value: Int) {
        darkModeState = value
        sp.edit().putInt(KEY_DARK_MODE, value).apply()
    }

    fun setWatchEnabled(value: Boolean) {
        watchEnabledState = value
        sp.edit().putBoolean(KEY_WATCH, value).apply()
    }

    fun setWatchAddress(value: String?) {
        watchAddressState = value
        sp.edit().putString(KEY_WATCH_ADDR, value).apply()
    }

    fun setWatchLowEnabled(value: Boolean) {
        watchLowEnabledState = value
        sp.edit().putBoolean(KEY_WATCH_LOW, value).apply()
    }

    /** 阈值夹在 1..50：低于 1 没意义，高于 50 就不叫"低电量"了。 */
    fun setWatchLowThreshold(value: Int) {
        val clamped = value.coerceIn(1, 50)
        watchLowThresholdState = clamped
        sp.edit().putInt(KEY_WATCH_LOW_TH, clamped).apply()
    }

    val cellMultiplier: Double
        get() = if (dualCellState) 2.0 else 1.0

    companion object {
        const val DARK_SYSTEM = 0
        const val DARK_LIGHT = 1
        const val DARK_DARK = 2

        private const val KEY_MODE = "sampling_mode"
        private const val KEY_DUAL_CELL = "dual_cell"
        private const val KEY_LIVE_UPDATE = "live_update"
        private const val KEY_MONET = "monet"
        private const val KEY_DARK_MODE = "dark_mode"
        private const val KEY_WATCH = "watch_enabled"
        private const val KEY_WATCH_ADDR = "watch_address"
        private const val KEY_WATCH_LOW = "watch_low_enabled"
        private const val KEY_WATCH_LOW_TH = "watch_low_threshold"

        /** 默认 20%：OPPO 手表在 20% 会提示切长续航模式，这个点有实际意义。 */
        const val DEFAULT_LOW_THRESHOLD = 20

        @Volatile
        private var instance: AppSettings? = null

        fun get(context: Context): AppSettings =
            instance ?: synchronized(this) {
                instance ?: AppSettings(context.applicationContext).also { instance = it }
            }
    }
}
