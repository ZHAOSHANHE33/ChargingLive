# ChargingLive · 充电功率

[![Build APK](https://github.com/ZHAOSHANHE33/ChargingLive/actions/workflows/build-apk.yml/badge.svg)](https://github.com/ZHAOSHANHE33/ChargingLive/actions/workflows/build-apk.yml)

把**充电功率**显示到 ColorOS 流体云（Live Update）上的 Android App。

手表那块（OPPO Watch X3）试过、走不通，1.9 已收敛为一个手动诊断入口 —— 原因见
[手表这一侧](#手表这一侧oppo-watch-x3为什么只留诊断)。

COUI 17 组件 + Material You 壁纸取色，只支持 Android 16（API 36）及以上 ——
流体云走的是原生 Android Live Updates，`POST_PROMOTED_NOTIFICATIONS` 从 36 才有，
所以没有为老系统写降级分支。

| 项目 | 值 |
|---|---|
| 包名 | `com.fish.charging` |
| 当前版本 | 1.9（versionCode 1090） |
| compileSdk / minSdk / targetSdk | 37.1 / 36 / 37 |
| AGP / Kotlin / Gradle | 9.5.2 / 2.4.21 / 9.8.2 |
| 安装包 | 约 4.2 MB（R8 + 只保留 arm64-v8a） |

下载：直接去 [Releases](https://github.com/ZHAOSHANHE33/ChargingLive/releases) 拿最新的
`ChargingLive-x.y.apk`，或者直接在 App 内「检查更新」。

---

## 手机这一侧

### 为什么要把采样和查看解耦

充电时亮屏，功率必然掉档 —— 这是固件策略加温控的结果，App 改不了。
所以这个 App 的做法是**把"采样"和"查看"彻底解耦**：

- 前台服务在熄屏时照常采样（充电时系统不进 Doze，因此不需要 wakelock）；
- 每个采样点都带上"当时屏幕是亮还是灭"，于是可以分出**熄屏峰值**与**亮屏峰值**；
- 你点亮屏幕时看到的峰值，是在你没看屏幕的时候就已经记下来的。

**熄屏峰值才是这台设备真实能跑到的功率**，亮屏峰值只是残值。首页把两者的视觉权重
刻意做成了不一样的。

### 流体云卡片的硬约束

ColorOS 16 起完整接入原生 Live Updates，所以走标准通知即可，不需要 OPPO 泛在服务白名单。
系统对"晋升"有硬性准入条件，**缺一条就退化成普通通知**：

- 声明 `POST_PROMOTED_NOTIFICATIONS`（非运行时权限）
- `setRequestPromotedOngoing(true)` —— 用平台 API，不要手工拼 extras 键
- `setOngoing(true)`、必须有 `setContentTitle`
- 样式限 Standard / BigText / CallStyle / ProgressStyle / MetricStyle
- 渠道 importance 不能是 `IMPORTANCE_MIN`
- 不能 `setCustomContentView`、不能 `setColorized(true)`、不能是 group summary
- 小图标必须是单色 VectorDrawable

> 由此推出两条设计红线：
> **通知里画不出波形**（`setCustomContentView` 会直接失去晋升资格），
> **进度条填充色不能自定义**（`setColorized(true)` 同样是硬否决）。
> 所以进度条上的 30% / 80% / 90% 三个点只是刻度，不承载"档位"语义。

### 采样频率

| 阶段 | 条件 | 采样 | 通知 |
|---|---|---|---|
| 握手期 | 插上后 0–30 s | 500 ms | 2 s |
| 峰值平台 | < 40% | 1 s | 3 s |
| 缓降 | 40–80% | 2 s | 5 s |
| 涓流 | 80–95% | 5 s | 15 s |
| 充满 | > 95% | 30 s | 仅状态变化 |
| 放电 | 未充电 | 10 s | 10 s |

三档预设：省电 / 自动 / 精准。`精准` 是给"测充电器、测线"用的。

**通知刷新和采样频率必须分开**：系统对同一个包的通知派发有节流，刷太快会被丢弃
（logcat 里是 `Package enqueue rate is X. Shedding`）。采样 1 秒，通知 ≥ 2 秒。

---

## 手表这一侧（OPPO Watch X3）：为什么只留诊断

**结论先行：这条路走不通，1.9 已停用自动读取。**

### 查到哪里、为什么不通

| 尝试 | 结果 |
|---|---|
| 标准 BLE `0x180F` / `0x2A19` 读电量 | `connectGatt` 直接超时，错误码 133 |
| 系统蓝牙详情页有没有电量 | 只有「已连接」，**没有电量百分比** |
| 强行停止 OPPO 健康后重连 | 能连上，但代价是手表收不到消息提醒、健康数据不自动同步 |

关键证据是第二行：**系统蓝牙栈自己都读不到**。Android 读蓝牙设备电量走的就是
`0x180F`，和第三方 App 完全同一条通道 —— 系统读不到，第三方不可能读到。
数据全在 OPPO 健康的私有加密链路里，只经它的进程渲染到桌面组件，不对外暴露。

> 由此也否掉了三条"借道"思路：AppWidget 内容只归 launcher 读；
> OPPO 健康没有导出电量的 ContentProvider；Health Connect 只有步数心率睡眠，不含电量。

### 现在的做法

只保留一个**点了才连一次**的探测入口（设置 → 手表 → 测试连接），诊断卡会明确给出
卡在哪一步、错误码多少。不轮询、不重试、不发通知 —— 换表或固件放开标准服务时，
点一下就能验证，成本为零。

同时删掉了两处纯耗电的东西：60 秒一次的后台 BLE 连接、15 分钟一次的守护 Job。
采样服务也改回**只在插电时启动**（之前为了手表才无条件常驻）。

### 想要手表数据的两条现实路径

- **低电量提醒**：手表自带（20% / 10% 两档），OPPO 健康里也有电量卡片，不需要 App 再做。
- **充电功率**：几十块的 USB 功率计串在磁吸线和充电头之间，读数比任何推算都准。
  手表端自建 App 读 `/sys/class/power_supply/` 是唯一能拿真实瓦数的路，但要赌
  ColorOS Watch 还开放 adb 侧载，工程量远大于收益。

### 留下的通用结论（对以后接别的设备有用）

- 蓝牙标准里**没有"充电功率"服务**，必须先有电压和电流再相乘，而这两项从来不是标准特征；
- `0x180F` 是**可选项**，厂家裁掉是合法的；
- Android 的 `BluetoothDevice.getBatteryLevel()` 是 `@SystemApi`，第三方直接调用抛异常，
  只能老实用 GATT；
- 电量只能反推**窗口平均功率**，永远得不到瞬时瓦数：1% 是分辨率上限，满速 1% 只要 20 秒，
  涓流 1% 要 150 秒。推算代码（[WatchEstimator](app/src/main/java/com/fish/charging/watch/WatchEstimator.kt)）留着，
  换了表可以直接复用。

---

## 应用内检查更新

读本仓库的 `releases/latest`（**只返回正式版，跳过 prerelease**），
按点分段比较版本号后提示更新。下载走多源加速：

```
ghfast.top / ghproxy.net / gh-proxy.com / moeyy.xyz  →  GitHub 直连兜底
```

镜像按实测吞吐并行探测排序，慢的自动换下一个；断点续传走 `.part` 文件。

实现上只用 `HttpURLConnection` + `org.json` —— 这个 App 连 OkHttp 都没引，
为一次版本检查塞个网络库进来不划算，也让包白白变大。

---

## 构建

### 云端（推荐）

推到 `main` 就自动编译并发 Release，本地不用装任何东西：

```bash
git push origin main
```

workflow 在 `.github/workflows/build-apk.yml`，做四件事：装 SDK、编译 release、
上传 artifact、用 `versionName` 当 tag 发 Release。
**同一版本号重复 push 只会更新同一个 Release 的资产**，不会堆出一串重复版本。

发新版本要改 `app/build.gradle.kts` 里两个数：

```kotlin
versionCode = 1_080   // 每次 +1
versionName = "1.8"   // tag 会变成 v1.8
```

### 本地

```bash
export JAVA_HOME="<your jdk17>"
export ANDROID_HOME="<your sdk>"   # 需要 platforms;android-37.1
./gradlew :app:assembleRelease
```

产物：`app/build/outputs/apk/release/app-release.apk`

### 签名（重要，别乱改）

`keystore/debug.keystore` 是**固化进仓库**的，`signingConfigs.debug` 显式指向它，
release 也复用它。这不是图省事，是为了避开两个真实的坑：

- CI runner 每次都是全新环境，AGP 会**重新生成** `~/.android/debug.keystore`，
  签名每次都变 → 手机上覆盖安装直接失败（提示"应用未安装"），
  只能卸载重装，**历史记录跟着一起没**；App 内自更新下载的包同样装不上。
- 固定之后，本机和 CI 出的包签名完全一致，随便覆盖装。

> 代价：仓库是公开的，这份 debug 签名也就是公开的。
> 对自用包无所谓（Android 的默认 debug key 本来就是公开的），但**不要拿它上架**。

---

## 这里踩过的坑（改 CI 前请先读）

| 坑 | 现象 | 正确做法 |
|---|---|---|
| runner 自带的 `cmdline-tools` 太旧 | `sdkmanager` 索引里没有 `android-37.1`，报"找不到包" | 自己下 `commandlinetools-linux-16111833`，别用 `android-actions/setup-android` |
| CI 自动生成 debug keystore | 每次构建签名都不同，覆盖安装失败 | 固定 keystore 进仓库 + 显式 `signingConfigs` |
| `grep -oP` 解析版本号 | CI 的 PCRE 支持不稳，解析为空 → tag 变成光秃秃的 `v` | 用 `sed -n 's/.*versionName *= *"\([^"]*\)".*/\1/p'` 并校验非空 |
| `GITHUB_TOKEN` push 不触发 workflow | 机器人提交后 CI 不跑 | 需要 `workflow_dispatch` 显式触发，或用 PAT 推送 |
| 清单注册 `ACTION_POWER_CONNECTED` | Android 8+ 收不到隐式广播，服务压根没起来 | 用 JobScheduler `setRequiresCharging(true)` |
| 启动优化把接收器/入口改名 | 运行时 `ClassNotFoundException` | R8 规则保留 `com.fish.charging.service.**` 与入口类 |

---

## 代码结构

```
app/src/main/java/com/fish/charging/
├── core/
│   ├── PowerReader.kt        电流单位 / 方向 / 电芯数 三重归一化
│   ├── SampleStore.kt        双峰值统计 + 峰值保留降采样
│   ├── ChargeSession.kt      一次充电会话（档位吸附、覆盖率、自动命名）
│   ├── SessionRepository.kt  会话落盘（SharedPreferences + JSON，零依赖）
│   ├── AppSettings.kt        设置单例
│   └── PowerBus.kt           服务 ↔ 界面的桥
├── service/
│   ├── PowerSamplerService.kt  熄屏照常采样 + 会话起止 + 草稿落盘
│   ├── LiveUpdateNotifier.kt   流体云通知，晋升硬条件全在这
│   ├── ChargingJobService.kt   插电唤醒（替代失效的静态广播）
│   └── ChargingAlarm.kt        5 分钟自检闹钟，穿透冻结
├── watch/                 只服务于手动诊断，不轮询
│   ├── WatchLink.kt       标准 GATT 读取（串行闸门 + 超时兜底）
│   ├── WatchEstimator.kt  电量 → 功率推算（留着复用，换表即用）
│   ├── WatchMonitor.kt    手动探测（连一次、读一次）
│   └── WatchDevices.kt    已配对设备（不扫描）
├── update/
│   ├── AppUpdate.kt       版本检查 + 多源下载
│   └── UpdateModel.kt     下载状态机
└── ui/
    ├── CouiKit.kt            COUI 容器 / 列表行 / 指标卡集中处
    ├── HomeScreen.kt         大数字 + 双峰值 + 曲线
    ├── SettingsScreen.kt     采样 / 修正 / 流体云 / 手表 / 更新
    ├── PowerChart.kt         Canvas 手绘曲线（按真实时间映射横轴）
    └── theme/Theme.kt        MD3 取色 + COUI 深浅色注入
```

---

## 已知边界

- 显示的是**电池侧功率**，不是墙插功率。有线链路损耗 10–15%，无线 30–40%，
  和充电器铭牌、USB 电流表对不上是正常的。
- 读不到充电器型号。Android 只暴露 AC / USB / 无线 / 底座四种类型，
  所以自动标签只能是"有线 80W 档"这种档位描述。
- **手表自动读取已停用**（1.9）：X3 不暴露标准电池服务，见[手表这一侧](#手表这一侧oppo-watch-x3为什么只留诊断)。
  即使以后能读，手表瓦数也只是**窗口平均功率**，永远得不到"此刻瞬时瓦数"。
- 峰值取原始最大值，可能被插上瞬间的握手尖峰抬高，导致状态词偏"慢"。

---

## 依赖：COUI 的正确坐标

```kotlin
implementation("io.github.itoseo:coui:0.0.1-alpha17")
implementation("io.github.itoseo:coui-material3:0.0.1-alpha17")
implementation("io.github.itoseo:coui-icons:0.0.1-alpha17")
```

包名是 `com.itos.coui.*`，**不是** `io.github.suqi8.coui.kmp`（那是另一套 KMP 移植版，
API 完全不同，用错会满屏报红）。初始化只有一行，必须在任何 Compose UI 之前：

```kotlin
Coui.initialize(defaultStyle = CouiMaterial3Style())
```

COUI 没有"一键 Monet"开关：自己产出 Material3 的 `ColorScheme`，
再用 `CouiMaterial3Style` 让它反推配色 —— 见 `ui/theme/Theme.kt`。
