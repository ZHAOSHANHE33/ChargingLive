package com.fish.charging.service

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent

/**
 * 充电期间的"自检闹钟"。
 *
 * 为什么需要它：ColorOS 会把后台进程冻结，冻结期间既收不到拔电广播、
 * 也不会执行采样，等到拔线那一刻自然就没人发汇报了。
 * 而 **AlarmManager 的闹钟能穿透冻结把进程叫醒** —— 这是唯一不依赖
 * "服务一直活着"的唤醒途径。
 *
 * 用 `setAndAllowWhileIdle` 而不是精确闹钟：充电时系统本来就不进 Doze，
 * 非精确闹钟一样准，还省掉 `SCHEDULE_EXACT_ALARM` 这个敏感权限。
 * 代价是每 5 分钟才检查一次，最坏情况汇报会晚 5 分钟 —— 但总比丢了好。
 */
object ChargingAlarm {

    private const val REQUEST_CODE = 0x0A11

    /** 自检间隔。太短会频繁唤醒显得耗电，太长则汇报延迟明显。 */
    private const val INTERVAL_MS = 5 * 60_000L

    fun schedule(context: Context) {
        val manager = context.getSystemService(AlarmManager::class.java) ?: return
        runCatching {
            manager.setAndAllowWhileIdle(
                AlarmManager.RTC_WAKEUP,
                System.currentTimeMillis() + INTERVAL_MS,
                pendingIntent(context),
            )
        }
    }

    fun cancel(context: Context) {
        val manager = context.getSystemService(AlarmManager::class.java) ?: return
        runCatching { manager.cancel(pendingIntent(context)) }
    }

    private fun pendingIntent(context: Context): PendingIntent {
        // 显式 Intent：不靠 action 匹配，所以不受"隐式广播不能唤醒清单接收器"的限制
        val intent = Intent(context.applicationContext, ChargingAlarmReceiver::class.java)
        return PendingIntent.getBroadcast(
            context.applicationContext,
            REQUEST_CODE,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }
}
