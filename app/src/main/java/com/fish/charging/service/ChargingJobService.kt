package com.fish.charging.service

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.util.Log

/**
 * "插电就开工"的兜底任务。
 *
 * 原来靠清单里注册 `ACTION_POWER_CONNECTED` 接收器，那是错的：
 * 从 Android 8.0 起隐式广播不再投递给清单接收器，而这个 action 不在豁免名单里
 * （官方文档甚至拿它当反例，建议改用 JobScheduler）。所以插电后进程没被拉起过，
 * 用户必须先手动打开 App 才会开始采样。
 *
 * 这里用 `setRequiresCharging(true)`：插电时系统主动唤醒进程跑这个 job，
 * 拔电后条件不再满足、job 自然停下，不会空转耗电。
 */
class ChargingJobService : JobService() {

    override fun onStartJob(params: JobParameters?): Boolean {
        if (!PowerSamplerService.isPlugged(this)) {
            Log.d(TAG, "当前没在充电，不启动采样")
            return false
        }

        PowerSamplerService.start(this)

        // 充电期间每 2 分钟确认一次：服务被冻结或杀掉时能重新拉起来。
        // 不重排的话 job 执行一次就结束，后续再被冻结就没人管了。
        schedule(this, CONFIRM_DELAY_MS)
        return false
    }

    override fun onStopJob(params: JobParameters?): Boolean = false

    companion object {
        private const val TAG = "ChargingJob"
        private const val JOB_ID = 0x0C41

        /** 充电期间的复查间隔。太短会显得费电，太长则服务被冻死后空窗久。 */
        private const val CONFIRM_DELAY_MS = 2 * 60_000L

        /**
         * 排一个"充电时执行"的任务。
         *
         * [minLatencyMs] 为 0 表示只要插着电就尽快跑（首次插电用这个）。
         */
        fun schedule(context: Context, minLatencyMs: Long = 0L) {
            val scheduler = context.getSystemService(JobScheduler::class.java) ?: return
            val component = ComponentName(context.applicationContext, ChargingJobService::class.java)

            val job = JobInfo.Builder(JOB_ID, component)
                .setRequiresCharging(true)
                .apply { if (minLatencyMs > 0L) setMinimumLatency(minLatencyMs) }
                // 重启后重新排一次没意义，也省掉一个开机广播依赖
                .setPersisted(false)
                .build()

            runCatching { scheduler.schedule(job) }
                .onFailure { Log.e(TAG, "调度充电任务失败", it) }
        }
    }
}
