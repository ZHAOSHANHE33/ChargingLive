package com.fish.charging.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * 手绘功率曲线。
 *
 * 刻意做成纯 Canvas：不引图表库，省掉一个依赖和一套版本约束，
 * 而这里需要的东西（折线、渐变填充、峰位标注）用 Canvas 十几行就够。
 *
 * 传入的 [values] 已经由 [com.fish.charging.core.SampleStore.curve] 做过峰值保留
 * 降采样，所以图上不会出现"峰值被平均掉"的假象。
 */
@Composable
fun PowerChart(
    values: List<Float>,
    modifier: Modifier = Modifier,
    height: Dp = 132.dp,
    lineColor: Color = MaterialTheme.colorScheme.primary,
    showGrid: Boolean = true,
    /**
     * 每个点相对曲线起点的秒数。
     *
     * 传了就按**真实时间**映射横轴；不传才退回按点数均分。
     * 这个区别不是细节：采样间隔从 500ms 变到 2 秒、中间还可能被系统冻结几分钟，
     * 按点数均分会把"其实只测了 30 秒"画成一条铺满 5 分钟的完整曲线。
     */
    times: List<Float>? = null,
) {
    val gridColor = MaterialTheme.colorScheme.outlineVariant

    Canvas(
        modifier
            .fillMaxWidth()
            .height(height),
    ) {
        if (values.size < 2) return@Canvas

        val peak = values.maxOrNull()?.coerceAtLeast(1f) ?: 1f
        val maxValue = peak * 1.12f
        val bottom = size.height
        val width = size.width

        // 有可信时间轴就按时间铺，否则按序号铺（老记录没有时间戳）
        val useTime = times != null && times.size == values.size
        val t0 = if (useTime) times!!.first() else 0f
        val tSpan = if (useTime) (times!!.last() - t0).takeIf { it > 0.001f } ?: 1f else 1f
        val stepX = width / (values.size - 1).toFloat()

        fun xAt(index: Int): Float =
            if (useTime) ((times!![index] - t0) / tSpan) * width else index * stepX

        if (showGrid) {
            // 三条参考线：1/4、1/2、3/4 高度，弱到不抢曲线
            listOf(0.25f, 0.5f, 0.75f).forEach { fraction ->
                val y = bottom * fraction
                drawLine(
                    color = gridColor.copy(alpha = 0.35f),
                    start = Offset(0f, y),
                    end = Offset(width, y),
                    strokeWidth = 1f,
                )
            }
        }

        fun yAt(value: Float): Float = bottom - (value / maxValue) * bottom

        val line = Path()
        val fill = Path()
        values.forEachIndexed { index, value ->
            val x = xAt(index)
            val y = yAt(value)
            if (index == 0) {
                line.moveTo(x, y)
                fill.moveTo(x, bottom)
                fill.lineTo(x, y)
            } else {
                line.lineTo(x, y)
                fill.lineTo(x, y)
            }
        }
        fill.lineTo(width, bottom)
        fill.close()

        drawPath(
            path = fill,
            brush = Brush.verticalGradient(
                colors = listOf(lineColor.copy(alpha = 0.26f), lineColor.copy(alpha = 0f)),
            ),
        )
        drawPath(
            path = line,
            color = lineColor,
            style = Stroke(width = 2.4f),
        )

        // 峰位小圆点：这是整张图最该被看到的地方
        val peakIndex = values.indexOfFirst { it >= peak }
        if (peakIndex >= 0) {
            drawCircle(
                color = lineColor,
                radius = 3.6f,
                center = Offset(xAt(peakIndex), yAt(peak)),
            )
        }
    }
}
