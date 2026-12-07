---
doc_id: KIRA-OPS-DEVICE
title: 真机适配矩阵与鸿蒙/Android 实机血泪排障结论库
status: As-Built
owner_scope: ops
normative: true
last_verified: 2026-12-07
baseline_ref: sky-app@5d9097d+20261207-worktree
---

# 真机适配矩阵与鸿蒙/Android 实机排障结论库

> **合并说明**：本文档整合了原 `docs/DEVICE_NOTES.md`、`docs/DEBUG_M1_M2_STARTUP.md`、`VOCAB_MAIN_TICKET_HTML.md` §1/§4 与 `SAF_PICKER_FIX_20261206.md` 中的全部真机实测数据与根因防复发规范。

---

## 1. 已登记真机与模拟器基准矩阵 `[As-Built]`

| 厂商 / 机型 | 系统版本 | API 级别 | GMS | WebView 包名与版本 | 密钥硬件位置 | 后台任务实测 | 关键发现与已固化对策 |
|---|---|---|---|---|---|---|---|
| **HUAWEI Mate 40 Pro (`OCE-AN10`)**（主力验收真机） | HarmonyOS `4.2.0`（Android 12 兼容层，Kirin 9000 `arm64-v8a`） | API 31 | **无 GMS** | 华为系统 WebView / Chromium 兼容内核 | **TEE**（无独立 StrongBox，已验证自动平滑回退 TEE + `keystore2/HUKS`） | WorkManager 延迟任务与精确闹钟自测通过；锁屏受鸿蒙启动管理管控，已配 `vendor_settings.json` 跳转引导 | 1. 无 GMS 时选图器平滑回退系统 `ACTION_OPEN_DOCUMENT`；<br>2. 检出 `enableSlowWholeDocumentDraw`、序列化插件漏配、`TRIM_MEMORY_UI_HIDDEN(20)` 杀 SAF、ICU 裸 `}` 正则崩溃四大真机问题并已全部根治。 |
| **Android Emulator 矩阵**（`scripts/emulator-matrix.toml`） | Android 9 / 11 / 13 / 14 / 15 / 最新稳定版（含折叠屏与无 Play 镜像） | API 28–37 | 有 / 无双测 | AOSP / Google WebView | 软件 / TEE 模拟 | `m3-kill-stress-test.sh` 100 次 `am kill` / `force-stop` 后 `PRAGMA integrity_check = ok` | 折叠屏双栏、200% 最大字号无截断、厂商空 Intent 回退应用详情页全部通过。 |

---

## 2. 五大真机级致命陷阱与永久防复发红线 `[As-Built]`

以下每一条均在 `HUAWEI Mate 40 Pro (OCE-AN10)` 真机实测踩坑并完成字节码/单测级固化，**后续任何重构严禁回退**：

### 陷阱 1：Android ICU 正则引擎拒绝未转义的右花括号 `}`
- **故障现象**：点击导入 `.apkg` 瞬间在 `COMPOSE_SET_CONTENT` / `ApkgImportOps.summarizeApkg` 抛出 `ExceptionInInitializerError -> PatternSyntaxException: Syntax error in regexp pattern near index 28 (\{\{c\d+::(.*?)(?:::[^}]*)?}})`。
- **根因**：JVM 桌面单测使用 OpenJDK `java.util.regex` 容忍裸 `}}`，而 Android / HarmonyOS 运行时底层为 **ICU 正则引擎**，对字符类 `[^}]` 以外的任何裸 `}` 直接语法报错！
- **永久红线**：全仓所有 Kotlin `Regex(...)` 中的字面右花括号一律转义为 `\}`（如 `\}\}`）。

### 陷阱 2：拉起系统文件选择器（SAF）触发 `TRIM_MEMORY_UI_HIDDEN (20)` 杀断导入协程
- **故障现象**：点击「选择 `.apkg` 文件」弹出系统文件管理器，选完返回页面毫无反应，日志每 10~20 秒循环打印 `onTrimMemory(level=20) deactivated 1 plugin(s): vocab`。
- **根因**：系统 `DocumentsUI` 盖住 `MainActivity` 时必然触发 `level = 20 (UI_HIDDEN)`；旧代码写了 `forceAll = level >= 20 || level == 15`，误把「界面被遮挡」当成内存危急，当场取消 `pluginScope` 导致 `pickAndImport()` 静默抛 `CancellationException`，并销毁池化活跃 WebView。
- **永久红线**：`PluginManager` 与 `MainActivity` 强制只对 **`level == 15 || level >= 40`** 强回收当前可见插件；`level == 20` 仅回收非可见后台插件并由 `PluginWebViewPool.liveGeneration` 保护在用实例。

### 陷阱 3：严禁调用 `WebView.enableSlowWholeDocumentDraw()` 与全屏 `LAYER_TYPE_HARDWARE`
- **根因**：初版设计稿（2026-11-20 `星空.md`）曾设想用 `enableSlowWholeDocumentDraw()` 截长图，但在 `OCE-AN10` 高分屏真机上会导致全局 Chromium 光栅化性能断崖劣化与巨额内存开销；同时对全屏壳层 WebView 强开 `View.LAYER_TYPE_HARDWARE` 会额外占用 ~15 MB 离屏纹理并在窗口尺寸跳变时黑屏。
- **永久红线**：全仓严禁调用 `enableSlowWholeDocumentDraw()`；壳层 WebView 依靠 Chromium 原生 GPU Tile Compositor 直绘，不叠加硬件离屏层。

### 陷阱 4：模块漏配 `kotlin.serialization` 编译器插件导致首帧主线程必崩
- **根因**：`@Serializable` 仅是普通注解，若模块 `build.gradle.kts` 漏写 `alias(libs.plugins.kotlin.serialization)`，编译期零报错，但运行期首帧调用 `encodeToString` 时反射找不到 `$$serializer` 直接杀死进程（曾导致 `FW-M1/M2` 真机冷启动黑屏闪退）。
- **永久红线**：所有含 `@Serializable` 的模块必须挂载序列化编译器插件、显式传入 `XxxDto.serializer()`，并由 `CheckKotlinxSerializersTask` 在 Debug/Release 构建期强校验字节码。

### 陷阱 5：冷启动主线程重复触发鸿蒙 `keystore2/HUKS` Binder IPC
- **根因**：冷启动阶段多次重复调用 `EnvelopeKeyManager.initializeAndVerify()` 与全盘 `walkTopDown()` 容易逼近华为系统启动看门狗（Launch Watchdog）阈值。
- **永久红线**：保持 `EnvelopeKeyManager` 进程内幂等 `O(1)` 快路径，临时文件清理统一放 `Dispatchers.IO` 异步执行。
