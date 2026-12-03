# ChargingLive · 充电功率

[![Build APK](https://github.com/ZHAOSHANHE33/ChargingLive/actions/workflows/build-apk.yml/badge.svg)](https://github.com/ZHAOSHANHE33/ChargingLive/actions/workflows/build-apk.yml)

把**充电功率**显示到 ColorOS 流体云（Live Update）上的 Android App，
顺带接管 OPPO Watch X3 的电量与低电量提醒。

COUI 17 组件 + Material You 壁纸取色，只支持 Android 16（API 36）及以上 ——
流体云走的是原生 Android Live Updates，`POST_PROMOTED_NOTIFICATIONS` 从 36 才有，
所以没有为老系统写降级分支。

| 项目 | 值 |
|---|---|
| 包名 | `com.fish.charging` |
| 当前版本 | 1.8.2（versionCode 1082） |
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

## 手表这一侧（OPPO Watch X3）

### 能力边界先说清楚

手表**不暴露功率**，也拿不到电压和电流 —— 蓝牙标准里压根没有这两个服务。
所以这个模块给出的是**推算值**，不是实测值。

读的是标准 BLE 电池服务：

- `0x180F` Battery Service
- `0x2A19` Battery Level（1 字节，0–100）
- `0x2A1B` Battery Level State（只在诊断里探测，**不参与判定** —— 多数手表不实现它）

不走 OPPO 私有 GATT：那条链路要配对密钥 + 加密握手，协议没公开，而且随固件变。

### 瓦数是怎么推出来的

X3 是 646 mAh、标称 3.87 V，约 2.50 Wh，于是 **1% ≈ 0.025 Wh**：

```
P = (ΔSOC% × 0.025) / Δt 小时
```

窗口取 **3 分钟**，这个数是被三个硬约束倒逼出来的：

1. 电量只有整数位（uint8），这就是分辨率上限，任何算法都绕不过去；
2. 满速 4.5 W 时 1% 只用 20 秒，涓流 0.6 W 时要 150 秒，两头差 7 倍；
3. 同一个窗口不可能同时照顾两头。

| 档位 | 3 分钟窗口内涨 | 推算误差 | 能不能用 |
|---|---|---|---|
| 满速 4.5 W | 9% | ±11% | 准 |
| 中速 2 W | 4% | ±25% | 够判断"是不是满速" |
| 涓流 0.6 W | 1% | ±100% | **不显示瓦数** |

**宁可不说，也不说错。** 涓流时硬算出来的 0.3 W 会让人以为手表坏了，
而真相只是分辨率不够 —— 所以那种情况卡片上只显示电量，不显示瓦数。

### "在不在充电"怎么判断

不看 `0x2A1B`（多数设备没有这个特征），只看**最近 12 分钟内电量有没有变化**。
满速 20 秒一跳、涓流 150 秒一跳，12 分钟一次都没跳，基本可以确定不在充。

### 低电量提醒

- 阈值**自己填**（1–50，默认 20），存在 SharedPreferences 里；
- 同一个低电量周期**只提醒一次**，充回阈值以上才重新武装（否则每 30 秒响一次）；
- 用独立的高优先级渠道，会响会震；充电中那条走静默渠道，两条刻意分开；
- 手机自己也在充电时，流体云的位置让给手机，手表那条退成普通通知。

兜底：手机没插电时采样服务只是普通后台服务，ColorOS 随时可能冻掉它。
所以另有一个 **15 分钟周期的 JobScheduler** 任务，只在服务已经不在时干活。
15 分钟粒度对"该充电了"完全够用，主路径仍然是服务的 30 秒 ticker。

### 首次使用

1. 设置 → 手表监控，打开开关（默认开）；
2. 点「选择手表」，从**已配对设备**里挑 —— 刻意不做扫描，`getBondedDevices()`
   只需要 `BLUETOOTH_CONNECT`，少一个运行时权限就少一次犹豫；
3. 点「测试连接」看诊断：会列出 `0x180F` / `0x2A19` / `0x2A1B` 到底存不存在。

如果诊断里 `0x180F` 那行是空的，说明 X3 的固件把标准电池服务裁掉了，
这条路就走不通（此时只能靠 USB 功率计，几十块，比逆向协议省事）。

> 现实障碍：OPPO 健康 App 可能一直占着 GATT 连接。
> 遇到 read 超时，先把它从最近任务里划掉再试。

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
│   ├── AppSettings.kt        设置单例（含手表开关与阈值）
│   └── PowerBus.kt           服务 ↔ 界面的桥
├── service/
│   ├── PowerSamplerService.kt  熄屏照常采样 + 会话起止 + 草稿落盘
│   ├── LiveUpdateNotifier.kt   流体云通知，晋升硬条件全在这
│   ├── ChargingJobService.kt   插电唤醒（替代失效的静态广播）
│   └── ChargingAlarm.kt        5 分钟自检闹钟，穿透冻结
├── watch/
│   ├── WatchLink.kt       标准 GATT 读取（串行闸门 + 超时兜底）
│   ├── WatchEstimator.kt  电量 → 功率推算（3 分钟窗口）
│   ├── WatchMonitor.kt    编排层，搭采样服务的 tick 顺风车
│   ├── WatchNotifier.kt   充电中（可晋升）+ 低电量（会响）两条通知
│   ├── WatchJobService.kt 15 分钟兜底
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
- 手表瓦数是**窗口平均功率**，永远得不到"此刻瞬时瓦数"。
- 手表 SOC 曲线可能被厂商改写（为了显示"充得稳"故意放慢 90% 以上），
  那时按 ΔSOC 算出来的降速是假的。
- 亮屏、发热超过阈值时手表会把功率降到 1W 甚至暂停，电量不涨 ——
  会被误判成"不在充电"。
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
