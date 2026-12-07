# kira / planetarium-sky 重构与性能优化计划

**版本**：REFACTOR-PLAN v1
**分析基准**：`星空（已归档）/kira-main-ticket-source-update.zip` 内 `sky-app/`（2026-11-29，`versionCode 13` / `versionName 0.8.0`）
**交叉参考**：`星空.md`(PLAN.md)、`kira_架构定位与下一次交付方案.md`、`变量框架.md`、`kira-v0.7.2-kira-source.tar.gz`、Drive 根目录散放的 `app.js` / `styles.css` / `national_planetarium_deep_sky_ticket.html`
**状态**：方案稿。未修改云盘任何文件。

---

## 0. 本文件的约束（继承 PLAN.md 第 0 节）

1. 本文件**不是**需求来源。`PLAN.md`（`星空.md`）仍是唯一需求来源。本文件与其冲突时以 `PLAN.md` 为准。
2. 本文件不触碰 `[延后·不可压缩]` 条目（D-01 网络、D-02 公开仓库）的范围与验收标准。所有建议都在"不解禁 INTERNET 权限、不引入运行时动态加载"的前提下成立。
3. 本文件不替代 `kira_架构定位与下一次交付方案.md` 中已确认的职责分层决策（框架 / 内置插件 / 外置插件）。两者是正交的：那份文档管**职责归属**，本文件管**实现质量与性能**。
4. 每条建议都标注了**证据**（文件:行 或可复现的度量）与**风险**。没有证据的猜测单独放在第 9 节。

---

## 1. 先说结论：真实瓶颈不在你以为的地方

我原本预期 Web 星图渲染是性能大头。**实测不是。** 前端 canvas 层已经做得相当扎实：

| 已经做对的事 | 证据 |
|---|---|
| 静态星图烘焙进离屏位图，不逐帧重画 | `app.js:3125` `ensureChartBitmap(chartId)` + `drawImage` |
| 星点 / 标签 Sprite 图集缓存 | `starSpriteCache` / `starLabelCache` / `brightBreathingSprite`（`app.js:2167-2175`） |
| 放弃慢速 `ctx.filter`，改用多级双线性金字塔模糊 | `app.js:2498-2512` |
| 毛玻璃背板有脏键短路 | `app.js:1106-1107` `key === this.lastFrostedKey → return` |
| 擦雾层 IDLE 直接 early-out + 局部包络区重绘 | `app.js:1959-1966`、`1986-1992` |
| 空闲自动停 rAF、宿主切后台 purge GPU 缓存 | `app.js:3912-3915`、`3673-3687` |
| 分级渲染档位（fluent / ultra / extreme）驱动 DPR | `PlanetariumCacheHub.normalizeTier` |
| CSS 里 `backdrop-filter` 已清零，`@keyframes` 仅 2 处 | 实测 `styles.css` 计数 |

**真正的瓶颈按影响力排序是：冷启动 → Compose 重组 → 构建耗时 → 包体 → 代码可维护性。** 下面逐条给证据。

---

## 2. P0｜冷启动：主线程上串了一整条加密与磁盘链路

### 2.1 现象与证据

`SkyApplication.onCreate()`（`app/src/main/kotlin/dev/planetarium/sky/SkyApplication.kt:26`）**同步**调用 `SkyKernelBootstrap.initializeWithContext(...)`。该函数整体包在 `synchronized(this)` 里（`SkyKernelBootstrap.kt:173`），在主线程上依次执行：

| 步骤 | 位置 | 主线程代价 |
|---|---|---|
| `buildSecurityRuntime(appCtx)` | `SkyKernelBootstrap.kt:178 → 322` | 构造 7 个子系统 |
| `envelopeKeyManager.initializeAndVerify()` | `:363` | **Android Keystore 取密钥 + AEAD 解密哨兵文件** |
| `KernelStorageCoordinator` 构造 | `:365` | SQLCipher 协调器 |
| `KernelMediaRuntime` 构造 | `:372` | WebView 池 / 资源渲染器 |
| `pluginControlStore.loadAndInitializeDefaults(entries)` | `:225` | **读 JSON 文件** |
| `dataVersionStore.readVersionMap()` | `:229` | **再读一次磁盘** |
| `PluginManager(...)` 构造 + `bootstrap()` | `:236` | 遍历全部插件条目 |

`initializeAndVerify` 本身有 `verifiedOnce` 记忆化（`EnvelopeKeyManager.kt:297`），所以 `:189` 的第二次调用是廉价的——`SkyApplication` 注释里"single-pass Keystore canary verification"的说法**成立**，这点不用改。但**第一次**调用仍是实打实的 Keystore IPC + 文件解密，发生在 `Application.onCreate` 里，直接计入 TTID。

雪上加霜：`MainActivity.kt:134` 在 **`setContent {}` 组合作用域内**又调了一次：

```kotlin
val (kernelManager, securityRuntime) = remember(safeModeActive) {
    SkyKernelBootstrap.initializeWithContext(...)   // 阻塞调用放在 composition 里
}
var renderQualityMode by remember(securityRuntime) {
    mutableStateOf(securityRuntime.pluginControlStore.load().renderQualityMode)  // composition 里读磁盘
}
```

`pluginControlStore.load()` 是一次同步文件读，发生在首帧组合期间。

### 2.2 重构方案

**R2.1 把 Application.onCreate 瘦成三行**

`onCreate` 只保留：崩溃盾安装、`launcherActivityClass` 赋值、启动一个 `CoroutineScope(Dispatchers.IO)` 的 `Deferred<Pair<PluginManager, SkySecurityRuntime>>`。把这个 `Deferred` 暴露为 `SkyKernelBootstrap.runtimeAsync`。

**R2.2 引入三级启动门**

```
Gate-0 (同步, <5ms)：崩溃盾 + 主题/窗口配置 → 立刻 setContent 画骨架票面
Gate-1 (IO, 并行)：Keystore 校验 + control store + dataVersion map
Gate-2 (Default, 依赖 Gate-1)：PluginManager 构造 + bootstrap + 插件注册
```

UI 侧用 `securityRuntime` 的 `StateFlow<BootPhase>` 驱动：Gate-1 未完成时票面壳层照常渲染（WebView 可以先 `loadUrl` 预热），插件槽位显示占位。这不是"假加载"——票面壳层本来就不依赖插件数据。

**R2.3 WebView 预热前移**

`PlanetariumWebShell` 的 `factory` 里才 `WebView(ctx)` + `loadUrl`（`PlanetariumWebShell.kt:346,503`）。WebView 首次实例化在国产 ROM 上普遍 200–600ms（Chromium 内核加载）。建议在 Gate-0 之后、Gate-2 之前，于后台 `Handler(Looper.getMainLooper()).post {}` 里先 `WebView.startSafeBrowsing` 之外做一次空 `WebView` 预创建并复用（`KernelMediaRuntime.webViewPool` 已有池，复用它即可，不要新建机制）。

**R2.4 Baseline Profile（本项目当前完全没有）**

实测：仓库内不存在任何 `baseline-prof.txt` / `startup-prof` / macrobenchmark 模块。对一个 **Compose + 1.35 MB Kotlin + WebView** 的应用，这是目前**投入产出比最高的单项**。

- 新增 `:benchmark` 模块（`com.android.test`）+ `androidx.benchmark:benchmark-macro-junit4`
- 录制 `startup` + `首次拉开毛玻璃` + `打开副票` 三条轨迹
- 产物落到 `app/src/main/baseline-prof.txt`，CI 里用 `baselineProfile` Gradle 插件校验未过期

> 注意：当前 `gradle.properties` 的 `-Xmx832m` + `UseSerialGC` + `workers.max=1` 跑不动 macrobenchmark。需要给 benchmark 单独一套 profile（见 R4.1）。

**R2.5 验收标准**

- `adb shell am start -W` 的 `TotalTime` 在主力机（鸿蒙 4.1）上冷启动 P50 下降 ≥ 35%
- `SkyStartupCrashShield.markStage` 已有阶段埋点，补齐 `Trace.beginSection` 并用 Perfetto 出一份 before/after
- `Application.onCreate` 自身耗时 ≤ 10ms（systrace 实测，不靠估算）
- **不得**为了达标把 Keystore 校验改成惰性——那会破坏 `PLAN.md` 的恢复模式语义。它必须在首次读写任何密文前完成，只是不必在主线程。

---

## 3. P0｜Compose：一个 483 行的 `setContent` 吞掉了所有重组隔离

### 3.1 现象与证据

实测 `MainActivity.kt`：

```
setContent { ... } 跨越 113–595 行 = 483 行单个 composable lambda
  内含 remember x22、rememberSaveable x5、mutableStateOf x13
       collectAsState x7、DisposableEffect x4、LaunchedEffect x3
       by 委托读取 x20、if 分支 x30
```

全仓 `derivedStateOf` = **0**，`@Stable` = **0**，`@Immutable` = **0**，`key(` = 2，不可变集合 = 0。

这意味着：**上述 20 处状态中任意一个变化，整个 483 行 lambda 全量重组**，连带重算 `PlanetariumWebShell` 的全部入参。

其他 God-Composable（实测行跨度）：

| 行数 | Composable | 文件 |
|---:|---|---|
| 305 | `ColdBackupSafCard` | `ReliabilityAndBackupComponents.kt` |
| 269 | `OverlayMainPane` | `PluginHostScreen.kt` |
| 204 | `RuntimeDiagnosticsSubScreen` | `DiagnosticsAndBackgroundGuideScreens.kt` |
| 117 | `BackgroundKeepAliveGuideSubScreen` | 同上 |

### 3.2 重构方案

**R3.1 状态上提到 ViewModel，MainActivity 退化为纯装配**

新增 `ShellViewModel : ViewModel()`，持有 `safeModeActive / securityCenterActive / securityCenterSection / darkTheme / renderQualityMode / selectedMainRoute / selectedSubRoute / subTicketSession` 等 13 个 `mutableStateOf`，对外只暴露一个 `StateFlow<ShellUiState>`（`data class`，全字段不可变）。`setContent` 目标 ≤ 60 行。

这同时解决一个隐性 bug：当前这些状态用 `rememberSaveable` 存在 Activity 重建的 Bundle 里，而 `kernelManager` 用 `remember(safeModeActive)` —— 配置变更（折叠屏展开、字号切换）会触发 `calculateWindowSizeClass` 重算并可能重跑整个 remember 链。`PLAN.md` 第 9 节明确要求"不锁定屏幕方向"，所以配置变更是常态而非边缘情况。

**R3.2 给跨模块数据类打稳定性标记**

`PluginRuntimeSnapshot`（`PluginManager.kt:67`）是 `data class`，这点做对了——`StateFlow` 会按 `equals` 去重，所以 `publishSnapshots()`（全文件被调用 15 次，每次全量重建 list）**不会**造成虚假重发。这个我一开始判断错了，更正在此。

但它持有 `List<HomeEntrySpec>` / `Set<String>`。Compose 编译器对 `List`/`Set` 接口类型一律判为 **unstable**，所以 `PlanetariumWebShell(kernelSnapshots: List<PluginRuntimeSnapshot>, ...)` 这个 composable **永远无法跳过重组**。

修法（二选一，推荐前者）：
- `kotlinx.collections.immutable` + `ImmutableList<PluginRuntimeSnapshot>`
- 或给 `PluginRuntimeSnapshot` 和 `HomeEntrySpec` 加 `@Immutable`，并在 `:app` 的 `composeCompiler { stabilityConfigurationFile }` 里声明外部类型稳定

**R3.3 打开 Compose 编译器报告，用数据而不是直觉验证**

```kotlin
composeCompiler {
    reportsDestination = layout.buildDirectory.dir("compose_reports")
    metricsDestination = layout.buildDirectory.dir("compose_metrics")
}
```
验收：`*-composables.txt` 里 `restartable skippable` 的比例 ≥ 85%，当前预计极低。

**R3.4 把 `ColdBackupSafCard`(305行) / `OverlayMainPane`(269行) 拆到 ≤ 80 行**

拆分原则按**状态读取边界**，不是按视觉区块。每个子 composable 只接收它真正读的字段（slot API 传 lambda，不传整个 state 对象）。

### 3.3 验收标准

- Compose 编译器报告：skippable 比例 ≥ 85%
- Layout Inspector 重组计数：拉动毛玻璃手柄时，`PlanetariumWebShell` 重组次数 = 0（当前预计每帧 1 次）
- `setContent` ≤ 60 行，无 composable 超过 120 行
- 新增 detekt 规则（见 R6.2）守住这条线

---

## 4. P1｜构建：12 个自定义 Task 全部不可缓存 + Gradle 被按在地上摩擦

### 4.1 现象与证据

**（a）`gradle.properties` 是为 2 GiB CI 容器调的，但开发机也在用这套参数：**

```properties
org.gradle.jvmargs=-Xmx832m -XX:MaxMetaspaceSize=352m -XX:+UseSerialGC
kotlin.daemon.jvmargs=-Xmx320m ... -XX:+UseSerialGC
org.gradle.parallel=false
org.gradle.workers.max=1
org.gradle.caching=true
```

- 13 个 Gradle 模块 + `includeBuild("build-logic")`，`parallel=false` + `workers.max=1` 等于强制全串行
- `UseSerialGC` 在 832 MB 堆上会频繁 full GC
- **没有 `org.gradle.configuration-cache=true`**。13 模块 + 自定义插件的配置阶段每次全跑

**（b）12 个自定义 Task 的输入输出标注是齐的**（`@get:Input` x21、`@get:OutputFile` x10、`@get:PathSensitive` x18），增量判定能工作。**但没有任何一个标了 `@CacheableTask`**：

```
not-cacheable  ProcessPluginAssetsTask.kt          ← 最贵的一个，跑资源管线
not-cacheable  CheckPluginForbiddenApisTask.kt     ← 要扫 .class 常量池
not-cacheable  GeneratePluginIndexTask.kt
not-cacheable  VerifyAndStageShellAssetsTask.kt
...（共 12 个）
```

结果：`org.gradle.caching=true` 对这 12 个任务**完全无效**。CI 每次全新 checkout、本地每次 `clean`、切分支之后，全部从零重跑。

**（c）6 处 `PathSensitivity.NONE` 用在 `@get:InputFile` 上**（`ProcessPluginAssetsTask.kt:43`、`CheckMergedManifestSecurityTask.kt:31/35/39` 等）。对 `asset-spec.toml` 这类只看内容的文件是正确的；但要配合 `@CacheableTask` 一起用才有意义。

**（d）CI 把三件事串成一条**（`.github/workflows/ci.yml`）：`deferredReport + testDebugUnitTest` → `lintVitalRelease` → `assembleRelease + 16KB 校验`，全部 `--no-daemon`，无 Gradle remote cache。

### 4.2 重构方案

**R4.1 参数分层**

| 文件 | 用途 | 关键设置 |
|---|---|---|
| `gradle.properties` | 开发机默认 | `-Xmx4g -XX:+UseG1GC`、`parallel=true`、`workers.max=4`、`configuration-cache=true` |
| `gradle-ci.properties`（`-Dorg.gradle.project.…` 或 CI 覆盖） | 2 GiB 容器 | 保留现有保守值 |

**不要**直接把现有值删掉——注释里写明"与 build-logic/gradle.properties 保持相同 Kotlin Daemon 参数以复用同一守护进程"，这个约束是真实存在的，改的时候两边要同步。

**R4.2 给 12 个 Task 全部加 `@CacheableTask`**

前置检查（必须逐个做，不能批量贴）：
- 任务输出是否**确定性**（同样输入 → 字节级相同输出）。`GeneratePluginIndexTask` / `GeneratePluginManifestTask` 生成 Kotlin 源码，要确认遍历顺序已排序（`settings.gradle.kts` 里插件发现已经 `.sortedBy { it.name }`，这点是对的，但生成器内部的 Map 遍历要再查一遍）
- 输出里**不能含绝对路径**。`ProcessPluginAssetsTask` 产出 `outputSummaryReport`，报告里如果写了构建机路径就会污染缓存

**R4.3 开配置缓存**

12 个 Task 都用 `abstract val ... : Property<T>` 风格，没有在 `@TaskAction` 里碰 `project`（实测 grep `project\.` 在 tasks 目录下 0 命中）——**配置缓存兼容性基础很好**。阻塞点可能在 `KernelPluginConventionPlugin` / `AndroidApplicationConventionPlugin` 的配置期逻辑。先跑 `--configuration-cache` 看报告，大概率只需要修几处。

**R4.4 CI 加远端缓存 + 拆并行 job**

- `gradle/actions/setup-gradle@v4` 自带 cache，替掉 `actions/setup-java` 的 `cache: gradle`
- 三步拆成 3 个并行 job（`test` / `lint` / `release-verify`），共享 build cache
- 去掉 `--no-daemon`（配合 `setup-gradle` 的 daemon 复用）

**R4.5 验收标准**

- 本地 `clean` 后二次构建（build cache 命中）：`:app:assembleDebug` 耗时下降 ≥ 50%
- `./gradlew assembleDebug --configuration-cache` 第二次运行报告 "Reusing configuration cache"
- CI 总 wall time 下降 ≥ 40%

---

## 5. P1｜包体：Debug 51 MiB 的根因 + Release 还能砍一半

### 5.1 现象与证据

云盘实测产物大小：

| 产物 | 字节 | |
|---|---:|---|
| `kira-v0.7.2-kira-debug.apk` | 53,497,200 | **51.0 MiB** |
| `kira-v0.7.2-kira-release-signed.apk` | 10,383,745 | 9.9 MiB |

5.2 倍差距来自 `AndroidApplicationConventionPlugin.kt`：

```kotlin
// debug（:56-59）
abiFilters += listOf("arm64-v8a", "armeabi-v7a", "x86_64")   // 3 个 ABI
// release（:62-67）
isMinifyEnabled = true
isShrinkResources = true
abiFilters += listOf("arm64-v8a", "armeabi-v7a")              // 2 个 ABI
```

debug 带 3 份 SQLCipher + Tink 的 `.so`、无 R8、加 LeakCanary。

### 5.2 重构方案

**R5.1 Release 砍掉 `armeabi-v7a`（最大单项）**

`minSdk 28`（Android 9，2018）。2026 年能跑 Android 9+ 且仍是 32 位的主流机型**基本不存在**——`PLAN.md` 第 1 节列的鸿蒙 4.x / 荣耀 / 小米 / OPPO / 一加 / vivo / 三星全线 arm64。SQLCipher + Tink 的 native 库是包体大头，去掉 v7a 预计省 **3–4 MiB（约 35%）**。

风险：极少数老设备装不上。缓解——用 ABI splits 出两个 APK（`app-arm64-v8a-release.apk` / `app-armeabi-v7a-release.apk`），主力分发 arm64，v7a 作为兜底挂在同一个 Release 页。这和 D-02 的 GitHub Releases 分发方式天然契合，不需要 AAB（AAB 要上架商店，属于 `PLAN.md` 明确的非目标）。

**R5.2 Debug 默认只出 `arm64-v8a`**

x86_64 只有模拟器需要。改成 Gradle property 开关：

```kotlin
val includeEmulatorAbi = providers.gradleProperty("emulatorAbi").orNull == "true"
abiFilters += buildList {
    add("arm64-v8a")
    if (includeEmulatorAbi) add("x86_64")
    if (providers.gradleProperty("legacyAbi").orNull == "true") add("armeabi-v7a")
}
```
预计 debug APK 从 51 MiB 降到 **~25 MiB**，同时显著加快 `installDebug`（真机调试每次 push 51 MiB 是实打实的等待）。

**R5.3 Shell 资源**

`app/src/main/shell-assets/` 下 JS 共 **212,003 字节**未压缩未混淆：

```
app.js                    151,755  (3925 行)
host-bridge.js             40,869
subticket-template.js      19,379
styles.css                 32,446
subticket-template.css     19,305
fonts/*.ttf + *.woff       43,209   ← ttf 和 woff 两套都打进去了
```

- **字体双份**：`AstralObservatory.ttf`(15,164) + `.woff`(8,272)、`AstralTicket.ttf`(12,632) + `.woff`(7,144)。WebView 全系支持 woff/woff2，`.ttf` 可以删，省 27,796 字节。更进一步转 woff2 再省 ~40%。
- **JS/CSS 未压缩**：`VerifyAndStageShellAssetsTask` 已经在做 staging，在它里面加一道 esbuild/terser minify（release-only，debug 保留可读源码）。预计 212 KB → ~90 KB。
- 注意：这会和 `PlanetariumWebShell.kt:339` 的 `versionedEtag`（`"sky-shell-v$appVersionCode-sub-ticket-1"`）交互。minify 后内容变了但 versionCode 可能没变——必须把 etag 改成**内容哈希**而不是版本号拼接，否则缓存里的旧 bridge 会赢。这个风险代码注释里已经意识到了，但当前解法（手工加 `-sub-ticket-1` 后缀）不可靠。

**R5.4 验收标准**

- Release(arm64) ≤ 6.5 MiB
- Debug(arm64) ≤ 26 MiB
- 保持 `checkReleaseNativeLib16KbAlignment` 通过（这个校验很有价值，别动）

---

## 6. P1｜架构与可维护性：God Class + 两套禁令事实源 + 一份死配置

### 6.1 死配置：detekt 从未运行

`config/detekt/plugin-detekt.yml`（3,452 字节）定义了完整的 `ForbiddenImport` / `ForbiddenMethodCall` 规则集。

**实测：**
- `libs.versions.toml` 里**没有** detekt
- 全仓 `.gradle.kts` / build-logic 里**零处** apply detekt
- 唯一引用它的地方是 `docs/PLAN.md:628-629` 两行文档

实际生效的是 `CheckPluginForbiddenApisTask.kt`（14,657 字节，AST 扫源码 + 扫 `.class` 常量池）。它的 `FORBIDDEN_IMPORT_PREFIXES`（`:42`）和 `FORBIDDEN_BINARY_CLASS_PREFIXES`（`:78`）**手工重复**了 yml 里的清单。

**后果**：禁令清单有三份事实源（yml、Task 的源码列表、Task 的字节码列表），改一处漏两处。而 `PLAN.md` 第 0 节第 5 条说"构建检查失败时修改代码，不得放宽检查规则"——前提是检查规则本身可信。

**R6.1 单一事实源**

把禁令清单抽到 `build-logic/forbidden-apis.toml`：

```toml
[[forbidden]]
import = "java.net"
binary = "java/net"
reason = "D-01 / Sec 7.5：插件禁止直接网络访问"
```

`CheckPluginForbiddenApisTask` 读它（作为 `@get:InputFile` + `PathSensitivity.NONE`），`plugin-detekt.yml` 由一个 `GenerateDetektConfigTask` 从同一份 toml 生成。然后**要么真的接上 detekt，要么删掉 yml**——留一份永不执行的配置文件比没有更糟，它会让人以为规则生效了。

> 我的倾向：**删 yml，保留自研 Task**。自研 Task 做了 detekt 做不到的字节码常量池扫描（能抓到反射和跨模块间接引用），能力更强。只需要在 `PLAN.md:628-629` 把"detekt 规则"改成"CheckPluginForbiddenApisTask"。但这是 `PLAN.md` 的内容，按第 0 节第 1 条，**需要你来改，我不改**。

### 6.2 God Class 清单（实测字节数）

| 字节 | 行 | 文件 | 问题 |
|---:|---:|---|---|
| 50,352 | 1,111 | `kernel/.../PluginManager.kt` | 一个类管生命周期+隔离+检疫+管道+内存回收+迁移+路由+后台任务 |
| 45,553 | — | `capabilities/storage/.../BackupAndMigrationManager.kt` | 备份 + 迁移 + 回滚三件事 |
| 41,250 | — | `app/.../ui/ReliabilityAndBackupComponents.kt` | 仅 3 个 @Composable，其中一个 305 行 |
| 40,333 | — | `capabilities/scheduler/.../KernelTaskSchedulerManager.kt` | |
| 37,391 | — | `build-logic/.../AssetPipelineEngine.kt` | |
| 35,951 | — | `plugin-api/.../testing/PluginTestHarness.kt` | 测试夹具进了 `plugin-api` 的主产物 |
| 34,776 | — | `kernel/.../KernelServiceLocator.kt` | |
| 33,349 | 602 | `app/.../MainActivity.kt` | 见第 3 节 |

**R6.2 `PluginManager` 按职责拆分（最高优先级）**

当前单类承担 7 类职责，`publishSnapshots()` 被 15 处调用。建议拆成：

```
PluginManager（门面，~250 行）
├── PluginLifecycleController   activate / deactivate / setEnabled / bootstrap
├── PluginIsolationGuard        quarantine / unquarantine / lockPluginData / 崩溃归因接线
├── PluginRegistryStore         records / snapshots / publishSnapshots / 端口注册表
├── PluginMemoryGovernor        onTrimMemory / scheduleIdleDeactivation / cancelIdleTimer
└── PluginRouteResolver         getScreenComposable / buildScreenContext / dispatchShellAction
```

`createPluginContext`（`:1021-1083`，63 行、13 个 `override val`）单独抽成 `PluginContextFactory`。

**拆分纪律**：这是纯机械重构，**一次只搬一个职责，每次保证 149 个 `@Test` 全绿**。`kernel` 模块有 14 个测试文件，覆盖面在全仓最好（`VariableSessionDrainTest` 20KB、`KernelOpennessPipelineAndUninstallTest` 18KB、`M3CrashQuarantineSafeModeAndMigrationTest` 16KB），这给了拆分足够的安全网。

**R6.3 把 `PluginTestHarness` 移出主产物**

`plugin-api/src/main/.../testing/PluginTestHarness.kt` 35,951 字节打进了 release APK（虽然 R8 可能剪掉大部分，但 `-keep` 规则里 `dev.planetarium.sky.**` 的 serializer 保留可能连带）。改成独立模块 `:plugin-api-testing`，插件模块用 `testImplementation` 依赖。

### 6.3 Drive 根目录的前端副本已经漂移

`星空（已归档）/` 根目录散放的三个文件和仓库里的 shell-assets **不是同一份**：

| | Drive 根（旧原型） | 仓库 shell-assets（在用） |
|---|---:|---:|
| `app.js` | 109,520 B | 151,755 B |
| `styles.css` | 40,597 B | 32,446 B |
| HTML | `national_planetarium_deep_sky_ticket.html` 21,897 B | `index.html` 11,065 B |
| `backdrop-filter` | **8 处** | **0 处** |
| `filter:` | 15 处 | 6 处 |
| `box-shadow` | 22 处 | 15 处 |
| `SettingsPluginController` 类 | 存在 | 已迁出到 `host-bridge.js` |

旧原型那 8 处 `backdrop-filter` 是移动端 WebView 最贵的合成操作之一——**仓库版本已经清掉了，这是一次成功的优化**。但旧文件还躺在云盘根目录，下次有人（或 AI）照着它改，就会把 `backdrop-filter` 带回来。

`kira_架构定位与下一次交付方案.md` 第 3 节已经点名要求"同步 `/home/user/planetarium` 与 `app/src/main/shell-assets/planetarium/` 的对应文件"——这个问题是已知的，但没落地。

**R6.4** 删除 / 归档 Drive 根目录那三个文件，或明确重命名为 `_deprecated_prototype_v0.6_*`。仓库里只保留 `app/src/main/shell-assets/planetarium/` 一份。`VerifyAndStageShellAssetsTask` 增加一条检查：仓库内不得存在第二份 `app.js`。

---

## 7. P2｜Web 层：已经很好，剩下的是边际收益

把这节放在 P2 是因为**前面六节没做完之前，动这里性价比很低**。

### 7.1 主循环仍有一次无条件全场景重绘

`PlanetariumApp.tick()`（`app.js:3879-3917`）：

```javascript
this.starfield.renderMainSky(now);              // ← 无条件全量
this.glassController.renderFrostedBackdrop();   // ← 有脏键，OK
this.frostController.render(now);               // ← 有 early-out，OK

if (shouldSleepIdle && !isInteractive) return;  // ← 判定在渲染之后
```

两点：
1. `isInteractive` 的判定放在三次渲染**之后**，所以每次进入休眠都多渲染一整帧。把判定提到渲染前，加一个 `needsRedraw` 脏标记。
2. `renderSceneToContext`（`:3114`）里有 4 个全列表遍历（breathing stars / minorConstellations / starNodes / 标签），culling 是在循环体内做的，意味着**离屏星点也要先算坐标再被丢弃**。

### 7.2 一个真实的 O(n·m)

`app.js:3296-3315`：

```javascript
for (let p = 0; p < this.pulseWaves.length; p++) {
  for (let i = 0; i < starNodes.length; i++) {   // ← 嵌套
    if (st.mag > 1 || st.unlocked === false) continue;
    ...
  }
}
```

每个脉冲波都要扫全部星点，`mag > 1` 的过滤在内层。预计算一个 `brightStarNodes` 子集（`mag <= 1 && unlocked`）在 `chartStarLookup` 里缓存即可，内层循环规模直接降一个量级。

### 7.3 可选：数据布局 SoA 化

`starNodes` 是 `Array<{ref, sx, sy}>` 的对象数组。改成 `Float32Array` 的 SoA（`sxArr` / `syArr` / `magArr`）能让 V8 走单态快路径并减少 GC 压力。**但**：当前只注册了 3 个星图，星点规模不大，收益有限。**建议先用 Chrome DevTools Performance 录一帧，确认 scripting 时间真的是瓶颈再做。** 不要为了优化而优化。

### 7.4 不建议做的事

- **不要**上 OffscreenCanvas + Worker。国产 ROM 的 WebView 版本碎片化严重，`PLAN.md` 要求"有没有 GMS 都必须能完整运行"，引入 Worker 会增加一整套降级路径，收益不抵复杂度。
- **不要**重写票面几何 / 毛玻璃拖动 / 星图。`kira_架构定位与下一次交付方案.md` 第 3 节明确写了"**前端补全，不是重构**"、"不重写票面几何、毛玻璃拖动、星图或通用联票模板"。本计划遵守这条。

---

## 8. P2｜桥接层：两个具体缺陷

### 8.1 手工拼 JSON（`PlanetariumWebShell.kt:180-182`）

```kotlin
internal fun pushJsonToShell(type: String, rawPayloadJson: String) {
    val envelope = """{"type":"$type","payload":$rawPayloadJson}"""
```

`type` 未转义。当前所有调用点的 `type` 都是硬编码字面量（`"KERNEL_SNAPSHOT"` 等），所以**现在不会炸**。但这是一个等着被踩的坑——任何一次把动态字符串传进 `type` 就会产生畸形 JSON，在 fallback 分支里还会变成 `evaluateJavascript` 的注入点（`:189-192` 只处理了 U+2028/2029）。

**R8.1** 改用 `shellJson.encodeToString(BridgeEnvelopeDto.serializer(), ...)`，`payload` 字段用 `JsonElement` 承载避免二次序列化。Fallback 分支改走 `WebView.postWebMessage` 或至少做完整 JS 字符串转义。

### 8.2 快照 JSON 全量重推

`PlanetariumWebShell.kt:231` + `:248`：任何一个插件状态变化 → 全量重新序列化整张快照 → 整包推给 WebView → `host-bridge.js:810 syncPluginsIntoShellSlots` 里用 `JSON.stringify(...)` 算签名比对再决定是否重建 DOM。

前端已经有签名去重（`host-bridge.js:759`、`:814`），所以**不会造成多余的 DOM 重建**——这点设计是对的。但序列化 + IPC + 反序列化 + 再 stringify 算签名这条链路是纯浪费。

**R8.2**（低优先级）：Kotlin 侧对 `snapshotPayloadJson` 做一次 `String` 相等比较再决定是否 `postMessage`。两行代码的事。

---

## 9. 我无法验证的部分（不要当结论用）

诚实标注，避免你照着假设去改：

1. **没有跑过真机**。所有启动/帧率数字都是基于代码路径的推断，不是实测。第 2 节的"下降 ≥ 35%"是目标值不是预测值。
2. **没能拿到 `kira_源码收尾与AI交接_0.8.0_最终版.zip`**（6 MB，下载失败）。分析基于 `kira-main-ticket-source-update.zip`（723 KB，2026-11-29，更新），两者是否完全一致未验证。
3. **没有读完 1.35 MB Kotlin 的全部实现**。重点读了启动链路、PluginManager、WebShell、构建逻辑。`BackupAndMigrationManager`(45 KB)、`KernelTaskSchedulerManager`(40 KB)、`EnvelopeKeyManager`(30 KB) 只看了接口和关键函数。
4. **APK 内部构成是推断的**。51 MiB vs 9.9 MiB 的差值归因到「3 ABI + 无 R8 + LeakCanary」是基于 `AndroidApplicationConventionPlugin` 的配置，没有真的 `unzip` APK 核对 `lib/` 目录实际占比。
5. **R8 对 `PluginTestHarness` 的实际剪枝效果未验证**。`proguard-rules.pro` 里 `-keep,includedescriptorclasses class dev.planetarium.sky.**$$serializer { *; }` 的影响范围需要看 `mapping.txt` 才能确认。
6. **配置缓存兼容性只做了静态检查**（tasks 目录下 `project.` 零命中）。两个 convention plugin 的配置期逻辑没逐行看，实际开启可能还有报错。

---

## 10. 执行顺序与排期建议

按「风险低 → 收益高 → 依赖关系」排：

| 批次 | 内容 | 预计 | 风险 | 可独立验收 |
|---|---|---|---|---|
| **B1** | R4.1 构建参数分层 · R4.2 `@CacheableTask` · R4.3 配置缓存 | 0.5–1 天 | 低 | 构建耗时 |
| **B2** | R5.1/R5.2 ABI 收敛 · R5.3 字体去重 | 0.5 天 | 低 | 包体 |
| **B3** | R3.3 开 Compose 报告 · R3.2 稳定性标记 · R6.4 清理漂移副本 | 0.5 天 | 低 | 报告数据 |
| **B4** | R2.1–R2.3 启动三级门 | 2–3 天 | **中** | 冷启动耗时 |
| **B5** | R2.4 Baseline Profile + `:benchmark` 模块 | 1–2 天 | 低 | 启动耗时 |
| **B6** | R3.1 ViewModel 上提 · R3.4 拆 God-Composable | 2–3 天 | **中** | 重组计数 |
| **B7** | R6.2 `PluginManager` 拆分 | 3–5 天 | **高** | 149 个测试全绿 |
| **B8** | R6.1 禁令单一事实源 · R8.1 桥接 JSON | 1 天 | 低 | 构建检查 |
| **B9** | R7.1/R7.2 Web 层边际优化 | 1 天 | 低 | DevTools 录帧 |

**B1–B3 先做**，因为它们让后面每一步的反馈循环都变快，而且几乎零回归风险。

**B7 放最后**，因为它是唯一一个可能破坏运行时行为的大改。做之前先确认 B4/B6 已经稳定，避免多个大改同时在飞。

---

## 11. 必须守住的红线

重构过程中以下任何一条被破坏，都应当停下来而不是继续：

1. 合并后的 `AndroidManifest` **不得**出现 `android.permission.INTERNET`（`PLAN.md` D-01）
2. `CheckPluginForbiddenApisTask` / `CheckMergedManifestSecurityTask` / `checkReleaseNativeLib16KbAlignment` 全部保持通过。失败时改代码，不改规则（`PLAN.md` 第 0 节第 5 条）
3. `D-01..D-06` 的 `@Deferred` 登记表与 `deferredReport` 输出保持一致
4. Keystore 恢复模式语义不变：主密钥缺失但存在密文数据时，**拒绝生成新密钥并完整保留数据**（`EnvelopeKeyManager.kt:308-313`）
5. 插件实时事务持久化不依赖 `deactivate()`
6. 149 个 `@Test` 全绿。`capabilities/network` 和 `default-assets` 当前 0 测试文件，重构若触及这两个模块需先补测试
7. 签名 keystore 不进仓库，gitleaks pre-commit hook 保持启用

---

*本文件仅为方案，未对云盘内容做任何修改。*
