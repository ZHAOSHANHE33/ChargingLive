package com.fish.charging.ui

import androidx.compose.foundation.background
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
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.fish.charging.R
import com.fish.charging.core.ChargeSession
import com.fish.charging.core.SessionRepository
import com.itos.coui.layout.CouiPageDefaults
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** 会话列表：回答"这套充电器到底能跑多快"。 */
@Composable
fun SessionsScreen(
    repository: SessionRepository,
    contentPadding: PaddingValues,
    onOpen: (Long) -> Unit,
) {
    val sessions by repository.sessions.collectAsStateWithLifecycle()

    LazyColumn(
        contentPadding = PaddingValues(
            start = 16.dp,
            end = 16.dp,
            top = contentPadding.calculateTopPadding() + 4.dp,
            bottom = contentPadding.calculateBottomPadding() + 20.dp,
        ),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        if (sessions.isEmpty()) {
            item {
                GroupCard {
                    EmptyHint("还没有记录\n插上充电器拔掉后，这里会出现一条")
                }
            }
        }

        items(sessions.size) { index ->
            val session = sessions[index]
            SessionRow(
                session = session,
                isLatest = index == 0,
                onClick = { onOpen(session.id) },
            )
        }
    }
}

@Composable
private fun SessionRow(
    session: ChargeSession,
    isLatest: Boolean,
    onClick: () -> Unit,
) {
    val colors = CouiPageDefaults.themeColors()
    val accent = MaterialTheme.colorScheme.primary

    Row(
        Modifier
            .fillMaxWidth()
            .clip(CouiPageDefaults.shape)
            .background(colors.card)
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    formatTime(session.startMs),
                    style = MaterialTheme.typography.titleSmall.copy(fontSize = 14.sp),
                    color = colors.title,
                )
                if (isLatest) {
                    Spacer(Modifier.size(6.dp))
                    Text(
                        "最近",
                        style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.sp),
                        color = accent.copy(alpha = 0.9f),
                    )
                }
            }
            Spacer(Modifier.height(3.dp))
            Text(
                buildString {
                    append(session.displayName)
                    append(" · ")
                    append(formatDuration(session.durationMs))
                    append(" · ")
                    append("${session.startSoc}%→${session.endSoc}%")
                },
                style = MaterialTheme.typography.bodySmall.copy(fontSize = 11.sp),
                color = colors.summary,
            )
        }

        Column(horizontalAlignment = Alignment.End) {
            Text(
                String.format(Locale.US, "%.1f W", session.bestPeak),
                style = MaterialTheme.typography.titleMedium.copy(
                    fontSize = 17.sp,
                    fontWeight = FontWeight.SemiBold,
                ),
                color = if (session.bestPeak > 0) accent else colors.summary,
            )
            Spacer(Modifier.height(2.dp))
            Text(
                "熄屏峰值",
                style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.sp),
                color = colors.summary,
            )
        }

        Spacer(Modifier.size(8.dp))
        Icon(
            painterResource(R.drawable.ic_chevron_right),
            contentDescription = null,
            tint = colors.summary,
            modifier = Modifier.size(16.dp),
        )
    }
}

internal fun formatTime(ms: Long): String =
    SimpleDateFormat("MM-dd HH:mm", Locale.getDefault()).format(Date(ms))

internal fun formatDuration(ms: Long): String {
    val minutes = ms / 60_000L
    return when {
        minutes < 1 -> "不到 1 分钟"
        minutes < 60 -> "$minutes 分钟"
        else -> "${minutes / 60} 小时 ${minutes % 60} 分"
    }
}
