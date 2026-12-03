package com.fish.charging.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/**
 * 插电时把采样服务拉起来。
 *
 * 只在 ACTION_POWER_CONNECTED 上动手：拔电不需要外部通知，
 * 服务自己在采样循环里就能发现没插电并撤掉通知。
 *
 * 用清单形式注册，是为了应用进程已经被系统回收时也能收到 ——
 * 否则"插上就走人"这个最常见的用法会一条数据都采不到。
 */
class PowerReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == Intent.ACTION_POWER_CONNECTED) {
            PowerSamplerService.start(context)
        }
    }
}
