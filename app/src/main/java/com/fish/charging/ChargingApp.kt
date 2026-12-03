package com.fish.charging

import android.app.Application
import com.fish.charging.service.LiveUpdateNotifier
import com.itos.coui.material3.CouiMaterial3Style
import com.itos.coui.theme.Coui

class ChargingApp : Application() {

    override fun onCreate() {
        super.onCreate()

        // COUI 的默认样式必须在本进程渲染任何 Compose UI 之前设置，且只能调用一次。
        // CouiMaterial3Style 会在组件作用域内读取当前 MaterialTheme 反推 COUI 配色，
        // 所以壁纸取色仍然由 ui/theme/Theme.kt 单独控制。
        Coui.initialize(defaultStyle = CouiMaterial3Style())

        // 渠道要在任何通知之前建好，否则首次前台服务通知会被系统丢掉
        LiveUpdateNotifier.ensureChannel(this)
    }
}
