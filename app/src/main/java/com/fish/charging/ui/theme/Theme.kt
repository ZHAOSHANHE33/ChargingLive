package com.fish.charging.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import com.fish.charging.core.AppSettings
import com.itos.coui.theme.LocalCouiDarkTheme

/**
 * COUI（ColorOS 17「凝光视效」）只在这一个文件里被直接引用。
 *
 * 依赖坐标以本机已成功编译的 LumaGA 工程为准：
 *   io.github.itoseo:coui / coui-material3 / coui-icons
 * 包名是 `com.itos.coui.*`。库本身没有 `ThemeController` 那种一键 Monet 开关，
 * 正确做法是：**自己产出 Material3 的 [ColorScheme]，再用 `CouiMaterial3Style` 让
 * COUI 从它反推配色**。所以壁纸取色（Material You）在这一层完成，
 * COUI 组件会自动跟着变色。
 */

/** 关闭取色时用的固定种子色，避免界面掉回系统默认蓝。 */
private val FallbackSeed = Color(0xFF3482FF)

private fun tint(base: Color, factor: Float): Color = Color(
    red = (base.red * factor).coerceIn(0f, 1f),
    green = (base.green * factor).coerceIn(0f, 1f),
    blue = (base.blue * factor).coerceIn(0f, 1f),
    alpha = base.alpha,
)

private fun blend(a: Color, b: Color, t: Float): Color = Color(
    red = a.red + (b.red - a.red) * t,
    green = a.green + (b.green - a.green) * t,
    blue = a.blue + (b.blue - a.blue) * t,
    alpha = a.alpha + (b.alpha - a.alpha) * t,
)

private fun Color.luminance(): Float = 0.2126f * red + 0.7152f * green + 0.0722f * blue

/**
 * 从单一强调色派生整套 MD3 色板：中性灰底 + 一个强调色。
 *
 * [tintBackground] 是动态取色的关键 —— 只换 primary 是不够的，底色也要带上
 * 壁纸主色的极浅色相，否则「整个界面跟着壁纸变色」这件事在观感上根本看不出来。
 */
private fun scheme(accent: Color, dark: Boolean, tintBackground: Boolean): ColorScheme {
    val onAccent = if (accent.luminance() > 0.5f && !dark) Color(0xFF141414) else Color.White
    val container = if (dark) tint(accent, 0.28f) else blend(accent, Color.White, 0.82f)
    val onContainer =
        if (dark) blend(accent, Color.White, 0.85f)
        else tint(accent, 0.35f).copy(alpha = 1f).let { blend(it, Color.Black, 0.25f) }

    return if (dark) {
        darkColorScheme(
            primary = accent,
            onPrimary = onAccent,
            primaryContainer = container,
            onPrimaryContainer = onContainer,
            secondary = blend(accent, Color(0xFF9AA0A6), 0.6f),
            tertiary = blend(accent, Color(0xFFEFB8C8), 0.5f),
            background = if (tintBackground) blend(Color(0xFF0A0A0C), accent, 0.16f) else Color(0xFF000000),
            onBackground = Color(0xFFF2F2F2),
            surface = if (tintBackground) blend(Color(0xFF1E1E1E), accent, 0.10f) else Color(0xFF1E1E1E),
            onSurface = Color(0xFFF2F2F2),
            surfaceBright = Color(0xFF2A2A2A),
            surfaceDim = Color(0xFF121212),
            surfaceVariant = Color(0xFF2A2A2A),
            onSurfaceVariant = Color(0xFFA8ACB2),
            surfaceContainerLowest = Color(0xFF0A0A0A),
            surfaceContainerLow = Color(0xFF161616),
            surfaceContainer = Color(0xFF1E1E1E),
            surfaceContainerHigh = Color(0xFF2A2A2A),
            surfaceContainerHighest = Color(0xFF333333),
            outline = Color(0xFF4A4D52),
            outlineVariant = Color(0xFF33363A),
        )
    } else {
        lightColorScheme(
            primary = accent,
            onPrimary = onAccent,
            primaryContainer = container,
            onPrimaryContainer = onContainer,
            secondary = blend(accent, Color(0xFF6B6F76), 0.55f),
            tertiary = blend(accent, Color(0xFFB36B7F), 0.5f),
            background = if (tintBackground) blend(Color(0xFFFFFFFF), accent, 0.15f) else Color(0xFFF0F1F2),
            onBackground = Color(0xFF1A1A1A),
            surface = if (tintBackground) blend(Color(0xFFFFFFFF), accent, 0.06f) else Color(0xFFFFFFFF),
            onSurface = Color(0xFF1A1A1A),
            surfaceBright = Color(0xFFFFFFFF),
            surfaceDim = Color(0xFFE4E6E9),
            surfaceVariant = Color(0xFFF0F1F2),
            onSurfaceVariant = Color(0xFF6B6F76),
            surfaceContainerLowest = Color(0xFFFFFFFF),
            surfaceContainerLow = Color(0xFFF7F8F9),
            surfaceContainer = Color(0xFFF0F1F2),
            surfaceContainerHigh = Color(0xFFE9EAEC),
            surfaceContainerHighest = Color(0xFFE1E3E5),
            outline = Color(0xFFD5D8DC),
            outlineVariant = Color(0xFFE4E6E9),
        )
    }
}

@Composable
fun ChargingTheme(
    monet: Boolean,
    darkMode: Int,
    content: @Composable () -> Unit,
) {
    val dark = when (darkMode) {
        AppSettings.DARK_LIGHT -> false
        AppSettings.DARK_DARK -> true
        else -> isSystemInDarkTheme()
    }

    val context = LocalContext.current
    // 壁纸取色：直接问系统要 Material You 的配色，取它的 primary 当强调色。
    // 其余层级仍由 scheme() 派生，这样明暗对比与层级关系不会被系统配色打乱。
    val dynamicAccent = if (monet) {
        val system = if (dark) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
        system.primary
    } else {
        null
    }

    val accent = dynamicAccent ?: FallbackSeed
    val colors = scheme(accent, dark, tintBackground = dynamicAccent != null)

    MaterialTheme(colorScheme = colors) {
        // COUI 不会从色板猜深浅，需要显式告诉它当前是不是深色。
        CompositionLocalProvider(LocalCouiDarkTheme provides dark) {
            content()
        }
    }
}
