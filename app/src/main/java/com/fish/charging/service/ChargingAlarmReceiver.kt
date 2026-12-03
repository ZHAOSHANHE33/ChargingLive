package com.fish.charging.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import com.fish.charging.core.SessionRepository

/**
 * 自检闹钟的执行体：充电时被系统叫醒，检查"现在还插着吗"。
 *
 * 三种结局：
 *  - 还插着 → 续上下一次自检，顺便把采样服务拉起来（服务若被冻死，这里能复活它）
 *  - 已经拔了、有正式记录没汇报 → 补发通知
 *  - 已经拔了、连正式记录都没有（进程被强杀）→ 用草稿补一条记录再汇报
 */
class ChargingAlarmReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        if (PowerSamplerService.isPlugged(context)) {
            // 还在充：继续盯，并把服务叫起来接着采（被冻结时这是唯一的复活手段）
            ChargingAlarm.schedule(context)
            PowerSamplerService.start(context)
            return
        }

        ChargingAlarm.cancel(context)
        val repository = SessionRepository.get(context)

        val pending = repository.pendingReport()
        if (pending != null) {
            runCatching { LiveUpdateNotifier.postSummary(context, pending) }
                .onSuccess {
                    repository.clearPendingReport()
                    Log.d(TAG, "闹钟补发了收尾汇报：${pending.sampleCount} 点")
                }
                .onFailure { Log.e(TAG, "闹钟补发失败", it) }
            return
        }

        // 没有正式记录，但可能有草稿 —— 进程被直接杀掉时不会走 onDestroy，
        // 数据只留在 60 秒一份的草稿里。这里把它转成正式记录再汇报。
        val draft = repository.takeDraft() ?: return
        if (draft.sampleCount < MIN_DRAFT_SAMPLES) {
            repository.clearDraft()
            return
        }
        val saved = draft.copy(label = repository.rememberedName(draft.chargerKey))
        repository.add(saved)
        repository.clearDraft()
        runCatching { LiveUpdateNotifier.postSummary(context, saved) }
            .onSuccess { Log.d(TAG, "用草稿补发了收尾汇报：${saved.sampleCount} 点") }
            .onFailure { Log.e(TAG, "草稿补发失败", it) }
    }

    private companion object {
        const val TAG = "ChargingAlarm"
        const val MIN_DRAFT_SAMPLES = 5
    }
}
