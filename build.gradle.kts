buildscript {
    repositories {
        google()
        mavenCentral()
    }
    dependencies {
        // AGP 9 自带一个 Kotlin 插件版本；这里显式钉住项目实际使用的 Kotlin，
        // 否则内置 Kotlin 支持与 Compose 编译器插件会解析到两个不同版本。
        classpath("org.jetbrains.kotlin:kotlin-gradle-plugin:2.4.21")
    }
}

plugins {
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.kotlin.compose) apply false
}
