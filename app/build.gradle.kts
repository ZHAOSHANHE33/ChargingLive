plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
}

android {
    namespace = "com.fish.charging"

    // COUI 0.0.1-alpha17 要求 compileSdk 37（minor API level 1），并且以 AGP 9.1.0 为下限。
    // 本机 SDK 只装了 android-37.0 / 37.1 两个平台，正好匹配。
    compileSdk {
        version = release(37) {
            minorApiLevel = 1
        }
    }

    defaultConfig {
        applicationId = "com.fish.charging"
        // 只支持 Android 16（API 36）及以上：
        // 1) 流体云走原生 Live Updates（POST_PROMOTED_NOTIFICATIONS 从 36 才有）
        // 2) 不用为老系统写降级分支，代码里可以放心用新 API
        minSdk = 36
        targetSdk = 37
        // 每次改完都要动这两个数，否则安装后设置里永远显示上一个版本
        versionCode = 1_082
        versionName = "1.8.2"

        // 只打 arm64：ColorOS 16/17 的机器（Find X9 Pro / Pad mini）全是 arm64，
        // 留着 armeabi-v7a / x86 只会让包白白变大
        ndk {
            abiFilters += listOf("arm64-v8a")
        }
    }

    signingConfigs {
        // 仓库里固化了一份 debug keystore，本机与 CI 共用。
        //
        // 不这么做会出两个问题：
        // 1) CI runner 上没有 ~/.android/debug.keystore，AGP 会自己现生成一个，
        //    签名与本机那份不同 → 手机上覆盖安装直接失败（提示"应用未安装"），
        //    只能卸载重装，历史记录跟着一起没。
        // 2) release 也复用这段配置，保证两个渠道出包签名完全一致。
        getByName("debug") {
            storeFile = rootProject.file("keystore/debug.keystore")
            storePassword = "android"
            keyAlias = "androiddebugkey"
            keyPassword = "android"
        }
    }

    buildTypes {
        debug {
            // 去掉包名后缀，否则 debug 和 release 会并存成两个应用，
            // 用户会看到「充电功率」和「充电功率.debug」两个图标
            versionNameSuffix = "-debug"
        }
        release {
            // 自用包也用 debug 签名：这样能直接覆盖安装现有的 debug 版，
            // 不用先卸载（卸载会把历史记录一起清掉）
            signingConfig = signingConfigs.getByName("debug")
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
            )
        }
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    // 源码放在 src/main/java（Kotlin 文件放这里也是 AGP 的标准做法），
    // 不需要额外的 sourceSets 配置。
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    packaging {
        resources.excludes += "/META-INF/{AL2.0,LGPL2.1}"
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.activity.compose)
    implementation(libs.kotlinx.coroutines.android)

    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.compose.material3)
    // 刻意不引 material-icons-extended：它会给 APK 塞进约 40 MB 的图标类。
    // 界面只用几个图标，全部换成了 res/drawable 里的矢量图。

    // COUI 需要三件套：组件本体、M3 桥接（让 MaterialTheme 的配色反推 COUI 配色）、图标。
    implementation(libs.coui)
    implementation(libs.coui.material3)
    implementation(libs.coui.icons)

    debugImplementation(libs.androidx.compose.ui.tooling)
}
