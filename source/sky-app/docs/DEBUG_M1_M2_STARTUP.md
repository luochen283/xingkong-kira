# 星空 (`dev.planetarium.sky`) M1 + M2 真机冷启动闪退排查与架构优化记录

- **更新时间**：2026-11-21 (`Asia/Shanghai`)
- **目标真机**：`HUAWEI Mate 40 Pro` (`OCE-AN10`)，HarmonyOS `4.2.0`（Android 12 / API 31 兼容层，Kirin 9000 `arm64-v8a`，无 GMS）
- **故障现象**：
  - 点击桌面图标后，HarmonyOS 窗口动画刚展开 `#04060D` 深空底色启动窗口（见 `/home/user/uploads/dccfc9535b32db0176417e41e1ef520a.jpg`），首帧尚未渲染完成即崩溃退回桌面，系统弹出 **「星空票券屡次停止运行」**（见 `/home/user/uploads/68f30c0c081215bfe1dd4d7736550d30.jpg`）。
- **关键二分锚点**：
  1. **M0 (`5ec8373`)**：同台真机完全正常运行。
  2. **M1 (`146547d`)**：首次出现冷启动必现闪退，且 **Debug 包与签名 Release 包均复现**。
  3. **M2 (`319ceb6`)**：继承 M1 冷启动闪退。
  4. **范围边界**：本轮严禁推进 M3，专注根治 M1 冷启动崩溃并对 M0 + M1 + M2 遗留代码与架构做系统性排查优化。

---

## Step 0 — 环境与实时预览恢复
- [x] 检查后台进程与监听端口，确认无残留僵死 JVM 进程。
- [x] 在 `0.0.0.0:8080` 恢复 `/home/user/planetarium` 实时预览服务（`Planetarium Web Preview`）。
- [x] 建立本持久化排查日志 `/home/user/sky-app/docs/DEBUG_M1_M2_STARTUP.md`，每完成一步即时落盘，防止网络波动丢失进度。

---

## Step 1 — 二分法 + DEX 字节码取证：直接崩溃真凶（100% 实锤定位）

### 1.1 二分法比对 (`5ec8373` M0 -> `146547d` M1) 与 DEX 符号表验证
通过对 `releases/planetarium-sky-m1-release-signed.apk` 与 `releases/planetarium-sky-m2-release-signed.apk` 解包并进行二进制 `classes.dex` 类表/方法表解析，结合 `git diff 5ec8373..146547d` 逐行核对，**直接导致 M1 与 M2（含 Debug 与 Release 双包）冷启动首帧崩溃的唯一直接根因已 100% 锁定**：

- **直接根因 `[BUG-P0-01]`：`:app` 模块漏配 `kotlin.serialization` 编译器插件，导致冷启动首帧 `PlanetariumWebShell` 抛出未捕获 `SerializationException` 主线程致命异常**
  1. **为什么 M0 (`5ec8373`) 正常**：
     - M0 阶段唯一的 `@Serializable` 类 `DeviceProbeReport` 位于 `:kernel:compat` 模块，该模块在 `kernel/compat/build.gradle.kts` 中正确声明了 `alias(libs.plugins.kotlin.serialization)`。
     - M0 的 `:app` 模块仅使用了 `Json.parseToJsonElement(rawJson).jsonObject`（无类型 JSON 语法树解析，不依赖编译器插件生成序列化器），`:app` 内没有任何 `@Serializable` 类。
  2. **为什么 M1 (`146547d`) 与 M2 (`319ceb6`) 的 Debug 包和签名 Release 包全部必现黑屏闪退**：
     - M1 在 `app/src/main/kotlin/dev/planetarium/sky/shell/PlanetariumWebShell.kt` 中新增了 3 个 `@Serializable` 桥接 DTO：
       - `BridgeHomeEntryDto`
       - `BridgePluginDto`
       - `BridgeKernelSnapshotDto`
     - 并在 `PlanetariumWebShell` 首帧组合（`remember(kernelSnapshots)`，第 179 行）**同步调用**了 `shellJson.encodeToString(dto)`（基于 reified 泛型反射查找编译期生成的 `Companion.serializer()` / `$$serializer`）。
     - 然而 `app/build.gradle.kts` 仅配置了 `id("mk.android.application")` 与 `id("mk.compose")`，**漏配了 `alias(libs.plugins.kotlin.serialization)`**！（`:kernel/build.gradle.kts` 同样依赖了 `kotlinx-serialization-json` 却未挂载该编译器插件。）
     - 由于 `@Serializable` 本身只是普通运行时注解，编译期完全不报错，但生成的字节码中**根本不存在 `BridgeKernelSnapshotDto$$serializer`、`BridgePluginDto$$serializer`、`BridgeHomeEntryDto$$serializer`**（已在 M1 与 M2 的 `classes.dex` 类定义表中直接验证：仅存在 `DeviceProbeReport$$serializer`、`PluginPermissionRecord$$serializer`、`AppLockConfigState$$serializer`，完全缺失 `:app` 内的 3 个 DTO 序列化器！）。
     - 结果：无论 Debug 还是 Release，点击图标后系统刚拉起 `#04060D` 深空背景窗口，`MainActivity.onCreate -> setContent -> PlanetariumWebShell` 首帧即在 UI 主线程抛出：
       `kotlinx.serialization.SerializationException: Serializer for class 'BridgeKernelSnapshotDto' is not found. Please ensure that class is marked as '@Serializable' and that the serialization compiler plugin is applied.`
       主线程未捕获异常直接杀死进程，连续触发两次即弹出 HarmonyOS 的「星空票券屡次停止运行」。

---

## Step 2 — 关联问题与 M0/M1/M2 全链路架构隐患深挖（共 8 项一并根治）

遵照「先查直接触发原因，再查关联问题并对 M1/M2 整体优化」原则，对全仓源码与 DEX 链接表进行全量审计后，发现以下 **8 项关联缺陷与真机性能/稳定性隐患**，本轮全部重构修复：

1. **`[BUG-P0-01 + 编译期防复发门禁]` 全仓 `kotlinx.serialization` 插件对齐 + 显式序列化器 + 字节码门禁**
   - 在 `:app/build.gradle.kts` 与 `:kernel/build.gradle.kts` 补齐 `alias(libs.plugins.kotlin.serialization)`。
   - 所有 `encodeToString` / `decodeFromString` 调用统一改为显式传入编译期序列化器（如 `BridgeKernelSnapshotDto.serializer()`），彻底消除 reified 反射查找开销与 R8 裁剪盲区；同时对桥接序列化增加容错兜底，绝不允许非致命桥接序列化异常击穿 UI 主线程。
   - 新增自动化校验门禁（Gradle 字节码任务 / 单元测试 `ColdStartBootstrapAndBridgeTest`）：扫描所有含 `@kotlinx.serialization.Serializable` 注解的类，强制断言其编译产物中存在对应 `$$serializer` 或 `Companion.serializer()`，并实跑冷启动 `PluginIndex` -> `BridgeKernelSnapshotDto` JSON 编码闭环。

2. **`[OPT-P1-02]` 消除 M2 冷启动主线程重复 Keystore Binder IPC 与全盘递归扫描阻塞**
   - **现状问题**：`SkyApplication.onCreate()`、`SkyKernelBootstrap.buildSecurityRuntime()`、`SkyKernelBootstrap.initializeWithContext()` 以及 `MainActivity.setContent` 在冷启动主线程上**连续触发了 3 次 `envelopeKeyManager.initializeAndVerify()`**（每次均包含对鸿蒙 `keystore2/HUKS` 硬件服务的同步 Binder IPC 与 `walkTopDown()` 目录遍历），并在主线程同步读取日志文件与初始化全部 Tink 注册表，存在拖慢首帧甚至触发华为启动看门狗（Launch Watchdog）的风险。
   - **架构优化**：
     - `EnvelopeKeyManager.initializeAndVerify(forceRecheck = false)` 增加进程内幂等快速通道（已处于 `Healthy` 且非演练退出重检时 O(1) 直接返回，0 次多余 Keystore IPC）。
     - 当 `master_canary.bin` 已存在时直接校验证书哨兵，仅在哨兵异常或进入恢复模式需要统计受保护文件数时才执行 `walkTopDown()` 递归计数。
     - `performStartupTmpCleanup()` 同样改为进程冷启动仅执行一次，且移至后台 `Dispatchers.IO` 异步清扫，彻底释放主线程首帧耗时。

3. **`[BUG-P1-03]` 修复 M2 安全模式（Safe Mode）切换导致的插件协程泄漏与停用状态丢失**
   - **现状问题**：M2 的 `MainActivity` 在切换 `safeModeActive` 时直接调用 `SkyKernelBootstrap.initializeWithContext(..., forceSafeMode = safeModeActive)` 覆盖全局 `activeManager`：(a) 未先 `deactivateAllPlugins()` 导致已激活插件的 `SupervisorJob` 泄漏；(b) 用户在安全模式中关闭的故障插件 `disabledIds` 仅保存在内存，退出安全模式或重启 App 后全部丢失，违背 `PLAN.md` 4.4 安全模式排障本意！
   - **架构优化**：
     - 新增内核级持久化插件控制账本（`filesDir/kernel/plugin_control_state.json`，记录 `disabledIds` 与 `quarantinedIds`，通过 `AtomicFileIo` 原子落盘；即使在 Keystore Recovery Mode 下亦可读，确保安全模式随时可用）。
     - 切换进入/退出安全模式时先优雅停用旧 `PluginManager` 的活动插件协程，并继承持久化的 `disabledIds` / `quarantinedIds`。

4. **`[OPT-P1-04]` 移除 `PlanetariumWebShell` 冗余的 `View.LAYER_TYPE_HARDWARE` 离屏纹理层与生命周期竞态**
   - **现状问题**：M1 在全屏 `WebView` 上额外设置了 `setLayerType(View.LAYER_TYPE_HARDWARE, null)`。在硬件加速窗口下，Chromium WebView 本身已通过 GPU Tile Compositor 直接向窗口表面光栅化；强加 `LAYER_TYPE_HARDWARE` 会迫使 Android RenderNode 额外分配约 **15 MB (`2772×1344×4B`) 全屏离屏 FBO 纹理**并在 90/120Hz 每帧做整屏二次拷贝，在折叠屏/分屏或软键盘 `adjustResize` 高度跳变时还可能触发 `Layer exceeds max. dimensions` 导致黑屏。
   - **架构优化**：恢复 `View.LAYER_TYPE_NONE`（保留窗口级硬件加速与 Chromium 原生 GPU 分块合成，与正常运行过的 M0 一致），修复首帧 `wv.onResume()` 在页面未加载完成前的多余调用，并对 `evaluateJavascript` 注入做 `\u2028/\u2029` 安全转义；同步更新 `host-bridge.js` 动态显示当前里程碑标识（`M2`）。

5. **`[BUG-P1-05]` 修复 `SqlCipherPluginDatabase` 口令清零重开隐患与无参 `query(sql)` 重载**
   - **现状问题**：`SupportOpenHelperFactory(passBytes, null, true)`（`clearPassphrase = true`）在首次打开连接后会将内部口令数组清零；若连接池重建或重新打开，将因全零口令报 `file is not a database`。同时 `query(sql, emptyList())` 传入了空 `Object[0]` 而非调用单参 `db.query(sql)`。
   - **架构优化**：改为由 `SqlCipherPluginDatabase` 安全管理口令副本并在 `close()` 时显式擦除，无绑定参数时走 `db.query(sql)`，且仅在 `System.loadLibrary("sqlcipher")` 真正成功后再标记 `nativeLoaded = true`。

6. **`[BUG-P1-06]` 修复 `PluginHostScreen.kt` 外层无界 `verticalScroll` 嵌套崩溃陷阱**
   - **现状问题**：`PluginHostOverlay` 在外层容器直接包裹了 `.verticalScroll(rememberScrollState())`，一旦任意插件页面内部使用 `LazyColumn`（后续里程碑必然用到），Compose 将立即因无限高度约束抛出 `IllegalStateException: Vertically scrollable component was measured with an infinity maximum height constraints` 闪退。
   - **架构优化**：移除插件宿主外层对插件 `screenComposable` 的强行 `verticalScroll` 包裹，仅在内置静态面板（安全模式面板、安全中心面板、不可用拦截页）及 `SamplePlugin` 自身 `Column` 上按需滚动，使插件可自由选择 `LazyColumn` 或 `verticalScroll`。

7. **`[OPT-P1-07]` 对齐 AndroidX Fragment / Biometric / SavedState 跨代依赖版本与敏感剪贴板华为后台容错**
   - **现状问题**：`appcompat:1.8.0` 与 `biometric:1.1.0` 传递拉取了 2022 年的旧版 `androidx.fragment:fragment:1.5.4`，与 2026 年的 `activity:1.13.0` / `lifecycle:2.11.1` / `savedstate:1.5.0` 跨代混用；同时华为 HarmonyOS 在后台 60 秒触发 `ClipboardManager.clearPrimaryClip()` 时可能抛 `SecurityException`。
   - **架构优化**：显式对齐新版稳定 `androidx.fragment:fragment-ktx`，确保 `AppCompatActivity` + `BiometricPrompt` 生命周期注册器完全同代；敏感剪贴板自动清理增加 `clearPrimaryClip()` 失败时回退覆写空 `ClipData` 并捕获全部后台焦点异常。

8. **`[ARCH-P1-08]` 新增冷启动分级探针与零黑屏崩溃护盾 (`SkyStartupCrashShield`)**
   - 在 `SkyApplication` -> `MainActivity` 植入轻量级冷启动阶段打点（`APP_ON_CREATE` -> `SECURITY_INIT` -> `KERNEL_BOOTSTRAP` -> `ACTIVITY_ON_CREATE` -> `COMPOSE_SET_CONTENT` -> `WEBSHELL_READY`）与全局 `UncaughtExceptionHandler` 脱敏落盘记录（`filesDir/logs/last_startup_crash.txt`）。
   - 若检测到上次启动在首帧就绪前异常中断，下次点击图标将**自动拉起原生「启动异常诊断与安全恢复面板」**（直接展示脱敏后的异常栈、失败阶段与一键进入安全模式/复制诊断报告/重试正常启动），从架构上彻底终结无日志环境下的「黑屏盲猜」。

---

## Step 3 — 工具链就绪、代码重构与自动化回归验证进度
- [x] Step 3.1：在 `/home/user/.local` 与 `/home/user/.cache`（快照排除目录）恢复 JDK 21 (`21.0.13.1`)、Android SDK (`android-37.2` + `build-tools/37.0.0`) 与 `gitleaks` (`8.24.2`)，并对齐最新稳定版 `androidx.fragment:fragment-ktx:1.9.1`。
- [x] Step 3.2：完成全部 8 项根治与架构优化改动（`app/build.gradle.kts` & `kernel/build.gradle.kts` 补齐 `kotlin.serialization`、编译期字节码门禁 `CheckKotlinxSerializersTask`、`EnvelopeKeyManager` 冷启动单次 IPC 快速通道 + Tink 懒加载、`PluginControlStore` 安全模式持久化、`SkyStartupCrashShield` 冷启动分级打点与脱敏崩溃诊断面板、`PlanetariumWebShell` 移除冗余 15MB 离屏 `LAYER_TYPE_HARDWARE` 与生命周期防重入、`SqlCipherPluginDatabase` 口令安全保活与无参 `query`、`PluginHostScreen` 移除外层无界 `verticalScroll` 嵌套风险）。
- [x] Step 3.3：新增 `ColdStartBridgeAndCrashShieldTest` 覆盖冷启动 `BridgeKernelSnapshotDto` 编译期序列化闭环、安全模式停用持久化、崩溃护盾敏感信息脱敏及 Keystore 单次验证快速通道。
- [x] Step 3.4：运行全量单元测试、`deferredReport`、`:app:lintVitalRelease`、Debug APK + 签名 Release APK 构建、16 KB `.so` 对齐校验、DEX 序列化器完整性核验与 `gitleaks` 扫描：
  - `checkDebugKotlinxSerializers` + `:app:checkReleaseKotlinxSerializers`：**全模块通过**（共 9 个 `@Serializable` 类：`BridgeHomeEntryDto`、`BridgePluginDto`、`BridgeKernelSnapshotDto`、`PluginControlState`、`StartupCrashReport`、`StartupProgressMarker`、`DeviceProbeReport`、`AppLockConfigState`、`PluginPermissionRecord`，编译产物与 R8 混淆后 DEX 均 100% 包含对应 `$$serializer`）。
  - 全量单元测试（`:capabilities:{security,storage,permission}:testDebugUnitTest`、`:kernel:testDebugUnitTest`、`:app:testDebugUnitTest` 含 `ColdStartBridgeAndCrashShieldTest` 4 项回归测试）：**100% PASS**。
  - `:app:lintVitalRelease`、`:app:checkReleaseMergedManifestSecurity`、`:app:checkForceDarkDisabled`、`:plugins:plugin-sample:checkReleasePluginForbiddenApis`、`:plugins:plugin-sample:checkPluginManifestPermissions`：**100% PASS**。
  - Debug 包 (`planetarium-sky-v0.3.1-m2-debug.apk`) 与签名 Release 包 (`planetarium-sky-v0.3.1-m2-release-signed.apk`, `versionCode = 4`, `versionName = "0.3.1-m2"`, `8.5 MB`) 均通过 `zipalign -c -P 16 4`（16 KB 原生库页对齐）与 `apksigner verify` 验签；临时签名密钥库位于工作区外创建并经 `shred -u -z -n 3` 彻底销毁。
- [x] Step 3.5：清理旧里程碑崩溃包，保留当前修复版 `v0.3.1-m2` APK 产物，完成 Git 提交、`gitleaks` 零泄漏扫描，并将补丁产物归档至 Google Drive（不覆盖既有里程碑目录）。
