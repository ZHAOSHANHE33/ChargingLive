package com.fish.charging.watch

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.os.Handler
import android.os.Looper
import com.fish.charging.core.AppSettings

/**
 * 手表监控的兜底唤醒。
 *
 * 为什么要它：手机没插电时，[com.fish.charging.service.PowerSamplerService]
 * 只是一个普通后台服务，ColorOS 随时可能把它冻掉 —— 那样手表监控就断了，
 * 低电量提醒也就跟着失效。而低电量恰恰是"不能漏"的那一类通知。
 *
 * JobScheduler 的周期任务最小 15 分钟，精度也就那样（Doze 下会推迟），
 * 但用来兜住"漏掉整段"已经够了：15 分钟粒度对"该充电了"这种提醒完全够用。
 *
 * 主路径仍然是服务的 ticker（30 秒节流）。这里只在服务已经不在时才真正干活 ——
 * [WatchMonitor] 自己的节流会把重复调用挡掉。
 */
class WatchJobService : JobService() {

    private val handler = Handler(Looper.getMainLooper())
    private val drain = Runnable { finishPending() }

    private var params: JobParameters? = null

    override fun onStartJob(job: JobParameters?): Boolean {
        val app = applicationContext

        // 用户关掉了手表监控就把这个任务也撤掉，别让它在后台空转
        if (!AppSettings.get(app).watchEnabled) {
            runCatching { getSystemService(JobScheduler::class.java)?.cancel(JOB_ID) }
            return false
        }

        params = job
        runCatching { WatchMonitor.tick(app) }

        // GATT 连接 + 服务发现 + 读一次，实测在 2-4 秒之间。
        // 给 8 秒余量，然后主动结束 —— 不主动结束的话系统会按"超时"处理，
        // 那条任务会被降级调度，下次要等更久。
        handler.postDelayed(drain, DRAIN_MS)
        return true
    }

    override fun onStopJob(job: JobParameters?): Boolean {
        // 返回 true 表示"请重新排我"，因为这次可能没读完
        handler.removeCallbacks(drain)
        params = null
        return true
    }

    private fun finishPending() {
        val p = params ?: return
        params = null
        runCatching { jobFinished(p, false) }
    }

    companion object {
        private const val JOB_ID = 0x10C1
        private const val DRAIN_MS = 8_000L
        private const val PERIOD_MS = 15 * 60_000L

        fun schedule(context: Context) {
            val scheduler = context.getSystemService(JobScheduler::class.java) ?: return
            if (scheduler.getPendingJob(JOB_ID) != null) return
            val job = JobInfo.Builder(JOB_ID, ComponentName(context, WatchJobService::class.java))
                .setPeriodic(PERIOD_MS)
                .setPersisted(true) // 重启后自动恢复，不需要再开一次 App
                .setRequiredNetworkType(JobInfo.NETWORK_TYPE_NONE)
                .build()
            runCatching { scheduler.schedule(job) }
        }

        /** 用户关掉手表监控时调用，避免周期任务继续空转。 */
        fun cancel(context: Context) {
            runCatching {
                context.getSystemService(JobScheduler::class.java)?.cancel(JOB_ID)
            }
        }
    }
}
