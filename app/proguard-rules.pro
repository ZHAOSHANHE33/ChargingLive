# COUI 组件库：内部大量依赖 Compose 的组合函数与资源反射式查找，
# R8 一旦重命名就可能在运行时找不到资源或 Composable，整体保下来最稳。
# （之前写的是 io.github.suqi8.coui，那是另一套 KMP 移植包，早就没用了）
-keep class com.itos.coui.** { *; }
-dontwarn com.itos.coui.**

# Compose 的运行时通过反射查找部分 @Composable 目标，保留注解信息
-keepattributes RuntimeVisibleAnnotations,RuntimeVisibleParameterAnnotations,Signature,InnerClasses,EnclosingMethod

# 通知里的 PendingIntent 目标与 BroadcastReceiver 由系统按类名实例化
-keep class com.fish.charging.service.** { *; }
-keep class com.fish.charging.ChargingApp { *; }
