package com.fish.charging.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.itos.coui.layout.CouiPageDefaults
import com.itos.coui.layout.Item
import com.itos.coui.layout.Scaffold
import com.itos.coui.topappbar.TopAppBar

/**
 * COUI 的页面容器集中在这一个文件里。
 *
 * 为什么不用 Material3 的 `Scaffold`：COUI 的 Scaffold 会把正文视口录成背景源，
 * 顶栏/底栏在采样层之外绘制，才有 ColorOS 17 的渐进模糊与轮廓光；M3 的容器
 * 不提供背景源，直接用会丢掉这套效果。
 */

@Composable
fun CouiPage(
    title: String,
    modifier: Modifier = Modifier,
    navigationIcon: @Composable () -> Unit = {},
    actions: @Composable RowScope.() -> Unit = {},
    bottomBar: @Composable () -> Unit = {},
    floatingActionButton: (@Composable BoxScope.() -> Unit)? = null,
    content: @Composable (PaddingValues) -> Unit,
) {
    Scaffold(
        modifier = modifier,
        topBar = {
            TopAppBar(
                title = { Text(title, fontWeight = FontWeight.SemiBold) },
                navigationIcon = navigationIcon,
                actions = actions,
            )
        },
        bottomBar = bottomBar,
        containerColor = MaterialTheme.colorScheme.background,
        floatingActionButton = floatingActionButton,
        content = content,
    )
}

/** 分组卡片：用 COUI 的平滑圆角与卡片底色替代 M3 的 Surface。 */
@Composable
fun GroupCard(
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    val colors = CouiPageDefaults.themeColors()
    Column(
        modifier
            .fillMaxWidth()
            .clip(CouiPageDefaults.shape)
            .background(colors.card),
    ) {
        content()
    }
}

/**
 * 设置行。[trailing] 最多放一个配件：开关或箭头。
 */
@Composable
fun SettingRow(
    title: String,
    subtitle: String? = null,
    onClick: (() -> Unit)? = null,
    trailing: (@Composable () -> Unit)? = null,
) {
    val colors = CouiPageDefaults.themeColors()
    val summary = subtitle
    Item(
        onClick = onClick,
        title = {
            Text(
                title,
                style = MaterialTheme.typography.bodyLarge.copy(fontSize = 16.sp),
                color = colors.title,
            )
        },
        summary = if (summary != null) {
            {
                Text(
                    summary,
                    style = MaterialTheme.typography.bodyMedium.copy(fontSize = 12.sp),
                    color = colors.summary,
                )
            }
        } else {
            null
        },
        trailing = { trailing?.invoke() },
    )
}

/** 指标卡：数值 + 标签，可选强调色。 */
@Composable
fun MetricCard(
    label: String,
    value: String,
    unit: String,
    modifier: Modifier = Modifier,
    highlighted: Boolean = false,
) {
    val colors = CouiPageDefaults.themeColors()
    val accent = MaterialTheme.colorScheme.primary
    Column(
        modifier
            .clip(CouiPageDefaults.shape)
            .background(if (highlighted) MaterialTheme.colorScheme.primaryContainer else colors.card)
            .padding(horizontal = 16.dp, vertical = 14.dp),
    ) {
        Text(
            label,
            style = MaterialTheme.typography.labelMedium.copy(fontSize = 12.sp),
            color = if (highlighted) MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.7f)
            else colors.summary,
        )
        Spacer(Modifier.height(6.dp))
        Row(verticalAlignment = Alignment.Bottom) {
            Text(
                value,
                style = MaterialTheme.typography.headlineSmall.copy(
                    fontSize = 22.sp,
                    fontWeight = FontWeight.SemiBold,
                ),
                color = if (highlighted) MaterialTheme.colorScheme.onPrimaryContainer else colors.title,
            )
            Spacer(Modifier.size(4.dp))
            Text(
                unit,
                style = MaterialTheme.typography.labelSmall.copy(fontSize = 11.sp),
                color = accent,
                modifier = Modifier.padding(bottom = 3.dp),
            )
        }
    }
}

/** 空状态占位。 */
@Composable
fun EmptyHint(text: String, modifier: Modifier = Modifier) {
    Box(
        modifier.fillMaxWidth().padding(vertical = 48.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

/** 分隔线，和 COUI 卡片同色系但淡一档。 */
@Composable
fun RowDivider(color: Color = MaterialTheme.colorScheme.outlineVariant) {
    Box(
        Modifier
            .fillMaxWidth()
            .padding(start = 16.dp)
            .height(0.6.dp)
            .background(color.copy(alpha = 0.5f)),
    )
}
