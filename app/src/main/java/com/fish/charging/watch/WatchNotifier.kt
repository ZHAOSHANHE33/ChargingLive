package com.fish.charging.watch

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.graphics.drawable.Icon
import com.fish.charging.MainActivity
import com.fish.charging.R
import java.util.Locale

/**
 * 手表的两条通知。
 *
 * 1. **充电中**（可进流体云）：与手机那条共用一套晋升规则，但不常驻 ——
 *    手表充电时才算"进行中的事"。
 * 2. **低电量**：普通高优先级通知，会响会震，可划掉。
 *
 * 两者刻意分开渠道：低电量必须能响，充电中必须安静。
 * 塞进同一个渠道就只能二选一，无论选哪个都不对。
 */
object WatchNotifier {

    const val LIVE_ID = 0x10AF
    const val LOW_ID = 0x10B0

    private const val CHANNEL_LIVE = "watch_live"
    private const val CHANNEL_LOW = "watch_low"

    fun ensureChannels(context: Context) {
        val manager = context.getSystemService(NotificationManager::class.java) ?: return

        if (manager.getNotificationChannel(CHANNEL_LIVE) == null) {
            manager.createNotificationChannel(
                NotificationChannel(
                    CHANNEL_LIVE,
                    context.getString(R.string.watch_channel_live),
                    // 与手机充电渠道一致：不能是 MIN，否则没有晋升资格
                    NotificationManager.IMPORTANCE_LOW,
                ).apply {
                    description = context.getString(R.string.watch_channel_live_desc)
                    setShowBadge(false)
                    enableVibration(false)
                    setSound(null, null)
                },
            )
        }

        if (manager.getNotificationChannel(CHANNEL_LOW) == null) {
            manager.createNotificationChannel(
                NotificationChannel(
                    CHANNEL_LOW,
                    context.getString(R.string.watch_channel_low),
                    NotificationManager.IMPORTANCE_HIGH,
                ).apply {
                    description = context.getString(R.string.watch_channel_low_desc)
                    setShowBadge(true)
                },
            )
        }
    }

    /**
     * 手表充电中的卡片。
     *
     * [watts] 为 null 时整段不显示功率 —— 宁可只说"68%"，也不给一个
     * 从 1% 量化噪声里硬凑出来的假数字（涓流阶段就是这样）。
     */
    fun postCharging(
        context: Context,
        soc: Int,
        watts: Double?,
        deviceName: String?,
        /** 手机自己也在充电时，把流体云的位置让给手机那条，这里退成普通通知。 */
        promote: Boolean,
    ) {
        ensureChannels(context)
        val manager = context.getSystemService(NotificationManager::class.java) ?: return

        val title = if (watts != null) {
            context.getString(R.string.watch_charging_with_power, watt(watts))
        } else {
            context.getString(R.string.watch_charging)
        }

        val body = buildString {
            deviceName?.let {
                append(it)
                append(" · ")
            }
            append(soc)
            append('%')
        }

        val builder = Notification.Builder(context, CHANNEL_LIVE)
            .setSmallIcon(R.drawable.ic_bolt)
            .setContentTitle(title)
            .setContentText(body)
            .setContentIntent(openAppIntent(context))
            .setOnlyAlertOnce(true)
            .setShowWhen(false)
            .setCategory(Notification.CATEGORY_PROGRESS)
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .setColorized(false) // 硬性要求：colorized 不能晋升
            .setWhen(System.currentTimeMillis() + FUTURE_WHEN_MS)

        if (promote) {
            builder.setOngoing(true)                 // 晋升硬性要求
            builder.setRequestPromotedOngoing(true)
            builder.setSubText(context.getString(R.string.watch_power_hint))
            runCatching { builder.setShortCriticalText("$soc%") }
            runCatching {
                val style = Notification.ProgressStyle()
                    .setStyledByProgress(false)
                    .setProgress(soc.coerceIn(0, 100))
                style.setProgressTrackerIcon(Icon.createWithResource(context, R.drawable.ic_bolt))
                builder.setStyle(style)
            }
        }

        runCatching { manager.notify(LIVE_ID, builder.build()) }
    }

    fun cancelCharging(context: Context) {
        runCatching {
            context.getSystemService(NotificationManager::class.java)?.cancel(LIVE_ID)
        }
    }

    /**
     * 低电量提醒。
     *
     * 用"武装/解除武装"而不是单纯看阈值，是为了避免同一次低电量反复弹：
     * 掉到 15% 响一次，之后一直停在 15% 就不该每分钟响一次。
     * 只有电量重新升回阈值以上、再掉下来，才算新的一轮。
     */
    fun maybeLowBattery(
        context: Context,
        soc: Int,
        deviceName: String?,
        threshold: Int,
        enabled: Boolean,
    ) {
        if (!enabled) return

        val sp = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val now = System.currentTimeMillis()

        if (soc > threshold) {
            sp.edit().putBoolean(KEY_ARMED, true).apply()
            return
        }
        if (soc <= 0) return

        val armed = sp.getBoolean(KEY_ARMED, true)
        val lastAt = sp.getLong(KEY_LAST_AT, 0L)
        if (!armed) return
        if (now - lastAt < COOLDOWN_MS) return

        ensureChannels(context)
        val manager = context.getSystemService(NotificationManager::class.java) ?: return

        val name = deviceName ?: context.getString(R.string.watch_default_name)
        val notification = Notification.Builder(context, CHANNEL_LOW)
            .setSmallIcon(R.drawable.ic_bolt)
            .setContentTitle(context.getString(R.string.watch_low_title))
            .setContentText(context.getString(R.string.watch_low_body, name, soc))
            .setContentIntent(openAppIntent(context))
            .setAutoCancel(true)
            .setCategory(Notification.CATEGORY_REMINDER)
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .build()

        runCatching { manager.notify(LOW_ID, notification) }
        sp.edit()
            .putBoolean(KEY_ARMED, false)
            .putLong(KEY_LAST_AT, now)
            .apply()
    }

    private fun openAppIntent(context: Context): PendingIntent =
        PendingIntent.getActivity(
            context,
            0,
            Intent(context, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

    private fun watt(value: Double): String = String.format(Locale.US, "%.1f", value)

    private const val PREFS = "watch_runtime"
    private const val KEY_ARMED = "low_armed"
    private const val KEY_LAST_AT = "low_last_at"

    /** 6 小时内不重复提醒，即使电量一直没充上去。 */
    private const val COOLDOWN_MS = 6 * 3_600_000L

    private const val FUTURE_WHEN_MS = 15 * 60_000L
}
