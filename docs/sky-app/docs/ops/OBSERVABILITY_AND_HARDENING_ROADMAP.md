---
doc_id: KIRA-OPS-OBSERVABILITY-ROADMAP
title: kira 综合日志、追踪、错误反馈与安全性能分阶段执行路线
status: Mixed
owner_scope: ops
normative: true
last_verified: 2026-12-07
baseline_ref: source/sky-app-history.bundle@7a18d1b+kira-docs-governed-20261207
---

# kira 综合日志、追踪、错误反馈与安全性能分阶段执行路线

> **本文件是执行约束，不是“以后再看”的建议清单。** 用户已要求恢复运行反馈闭环，并将安全、性能、文件拓扑检查纳入同一工程。执行必须按 `OBS-P0 → OBS-P8` 顺序分块；每块单独变更、单独验收、单独保留回滚点。不得将全仓机械插入日志、跨阶段混合重构或通过降低现有门禁赶进度。
>
> **基线边界：** 本库中的最新治理文档快照为 2026-12-07；`source/sky-app/` 是 2026-12-06 交接源码工作树。源码历史 bundle 中的 `main` 与 `legacy-m0-m2` 是不同历史根，不可假定为一条连续提交链。历史代码只用来逐项核对，不可整包覆盖当前树。本文件记录的是目标，不宣称目标已实现。

## 0. 当前代码基线与问题定义 `[As-Built]`

### 0.1 代码拓扑

源码根：`source/sky-app/`。

| 区域 | 当前职责 | 本工程涉及面 |
|---|---|---|
| `app` | Application、Activity、启动组合根、主票 Web 壳、Compose 诊断/恢复页 | `SkyApplication.kt`、`MainActivity.kt`、`kernel/SkyKernelBootstrap.kt`、`shell/PlanetariumWebShell.kt`、`ui/DiagnosticsAndBackgroundGuideScreens.kt`、`ui/SecurityCenterAndRecoveryScreens.kt`、`ui/ReliabilityAndBackupComponents.kt` |
| `plugin-api` | 插件上下文与稳定公开契约 | `pluginapi/PluginContext.kt` 中的 `PluginLogger` / `PluginContext`；`testing/PluginTestHarness.kt` 的假实现 |
| `kernel` | 插件生命周期、异常回调、崩溃归因 | `PluginManager.kt`、`PluginRouter.kt`、`SkyStartupCrashShield.kt`、`CrashAttributionEngine.kt`、`KernelPipelineBroker.kt`、`PluginResourceLedger.kt` |
| `plugin-loader` | 外部插件发现、验签、解包与加载 | `ExternalPluginSource.kt`、`SkypkgVerifier.kt`、`SkypkgManifest.kt`、`DexClassScanner.kt` |
| `capabilities/security` | 脱敏、运行日志、原子文件与密钥安全 | `LogSanitizerAndStore.kt`、`AtomicFileIo.kt`、`EnvelopeKeyManager.kt`、`AppLockAndClipboard.kt` |
| `capabilities/storage` | 加密 KV/文件/数据库、迁移、备份、快照静默 | `KernelStorageCoordinator.kt`、`EncryptedPluginStorage.kt`、`EncryptedPluginKeyValueStore.kt`、`SqlCipherPluginDatabase.kt`、`PluginDataVersionAndMigration.kt`、`BackupAndMigrationManager.kt`、`SnapshotQuiesceRegistry.kt` |
| `capabilities/media` | SAF、网页沙箱、媒体和音频运行时 | `KernelDocumentPicker.kt`、`PluginWebViewSandboxAndPool.kt`、`KernelAssetService.kt`、`EncryptedPluginMediaStore.kt`、`WarmAudioEngineHub.kt` |
| `capabilities/permission`, `scheduler`, `notify`, `network` | 权限、后台任务、通知、禁用网络 | 各模块 `src/main/kotlin/...` 的单一能力实现文件 |
| `plugins/*` | 业务层 | `plugin-vocab`（导入导出/学习复习/FSRS/媒体）、`plugin-audio`、`plugin-connections`；`plugins/_isolated/plugin-variables/` 不在活动模块中，不得误纳入运行时改造 |
| `build-logic` / `.github` | 构建插件、静态安全/资源门禁、CI | 新增检查必须是增量约束，不得放宽已有检查 |

### 0.2 已有日志不是完整闭环

当前源码已有 `LogRedactor`、`RotatingSanitizedLogStore`、插件 `PluginLogger`、`SkyStartupCrashShield`、`CrashAttributionEngine`，并在安全中心显示/导出部分记录。可定位的实现入口为：

- `source/sky-app/capabilities/security/src/main/kotlin/dev/planetarium/sky/capabilities/security/LogSanitizerAndStore.kt`
- `source/sky-app/kernel/src/main/kotlin/dev/planetarium/sky/kernel/SkyStartupCrashShield.kt`
- `source/sky-app/kernel/src/main/kotlin/dev/planetarium/sky/kernel/CrashAttributionEngine.kt`
- `source/sky-app/kernel/src/main/kotlin/dev/planetarium/sky/kernel/PluginManager.kt`
- `source/sky-app/app/src/main/kotlin/dev/planetarium/sky/kernel/SkyKernelBootstrap.kt`
- `source/sky-app/app/src/main/kotlin/dev/planetarium/sky/ui/SecurityCenterAndRecoveryScreens.kt`
- `source/sky-app/app/src/main/kotlin/dev/planetarium/sky/ui/ReliabilityAndBackupComponents.kt`

现有插件日志 API 是 `d/i/w/e(message, throwable?)`，能表达级别和文本，但没有稳定的事件码、操作 ID、阶段关系或结构化结果。日志存储已有轮转和近期记录；**不能据此推断**每个操作都产生了日志、所有异常都到达同一出口、每项失败都有用户反馈，或某条记录能关联到完整操作链。逐项差距由 `OBS-P0` 的覆盖矩阵确认，不在实施前把待查项写成已证实缺陷。

### 0.3 `OBS-P0` 首个盘查切片：冷启动与崩溃归因 `[As-Built]`

**本切片范围**：只检查“进程启动 → 启动阶段标记 → 未捕获异常 → 崩溃报告/崩溃账本 → 安全模式/诊断 UI”。不代表其他模块已完成盘查。

**历史对照**：检查 `source/sky-app-history.bundle` 中 `v0.4.0-m3`、`v0.6.0-m5`、`v0.7.2-kira`、`5d9097d` 与归档快照 `7a18d1b`。`SkyStartupCrashShield` 与 `CrashAttributionEngine` 在早期 M3/M5 已存在；`LogSanitizerAndStore` 同样已存在。`v0.4.0-m3 → v0.6.0-m5` 这三份核心实现未变。`v0.7.2-kira` 的主要变化是应用组合根搬到 `:app`、启动崩溃屏蔽层改为 sink/hook 注入；`CrashAttributionEngine` 与日志 Store 沿用。`5d9097d → 7a18d1b` 未发现上述崩溃/日志文件变化。**结论：**历史上并非完全没有崩溃和日志设施；这条链长期保留的是“最后阶段指针 + 崩溃记录 + 日志 sink”，不是端到端操作 trace。

| ID | 观察到的现状（代码指针） | P0 判定 / 后续验证 |
|---|---|---|
| START-01 | `app/SkyApplication.kt` 先 `install()` 再 `initializeWithContext()`；`MainActivity.kt` 标记 `ACTIVITY_ON_CREATE`、`COMPOSE_SET_CONTENT`；`SkyKernelBootstrap.kt` 标记 `SECURITY_VERIFY`、`KERNEL_BOOTSTRAP`；`PlanetariumWebShell.kt` 标记 `WEBSHELL_MOUNTED` 与首帧健康窗口。 | **部分有阶段点，但非阶段事件流。** `SkyStartupCrashShield.currentStage` 是单个可覆写值，marker 只保存 `lastStage`；没有同一次启动的有序阶段列表、阶段耗时或关联 ID。P3 应把它作为 boot trace 的起点，不能重复造一套启动状态机。 |
| START-02 | `SkyApplication.onCreate()` 安装默认未捕获异常处理器；`install()` 中先初始化启动 marker，随后设置 handler。`CrashAttributionEngine` 是在 `SkyKernelBootstrap.initializeWithContext()` 构建 security runtime 后才 attach。 | **有明确归因窗口。** handler 已安装、但 attribution engine 尚未 attach 时发生未捕获异常，`recordUncaughtCrash()` 会得到 `outcome == null`；启动报告仍可能写入，但此异常不会经该 engine 进入崩溃账本/插件归因。需加启动故障注入测试，确认恢复策略，而非假设所有冷启动崩溃都入同一本账。 |
| START-03 | 默认异常处理器以 `runCatching { recordUncaughtCrash(...) }` 包住记录流程；`recordUncaughtCrash()` 首先调用 `CrashAttributionEngine.recordCrashAndEvaluateQuarantine()`，其账本 `FileOutputStream` 写入未在该层捕获；只有后续才写 `last_startup_crash.json`、更新 marker、调用日志 sink。 | **存在单点失败传播风险。** 若崩溃账本写入在该处抛错，控制流会跳过之后的启动报告/marker/sink，外层 `runCatching` 将其吞掉后才调用原始 handler。后续修复必须保证“账本失败不阻断最小启动报告”，并分别记录诊断存储失败状态；用不可写目录/短写注入验证。 |
| START-04 | `CrashAttributionEngine.readCounters()` 对解析失败返回空计数；`writeCounters()` 忽略写入异常；`appendLedgerWithFsync()` 的 ledger 压缩也用 `runCatching`。读取 recent ledger 使用 `readLines()`，压缩阈值按行数而非字节数。 | **结果可能缺少反馈，输入边界待测。** ledger 事件与 quarantine counter 有机会不一致；JSON 损坏/磁盘失败会退化为默认值但没有独立诊断状态；崩溃账本只有“最多 120 行”的压缩意图，没有单条/总字节硬限。检查项进入 P2/P3 的边界与存储切片；不得在 P0 直接改实现。 |
| START-05 | 已有 `ColdStartBridgeAndCrashShieldTest.startupCrashShieldPersistsStageAndRedactsSensitiveTokens`、`M3CrashQuarantineSafeModeAndMigrationTest` 中的归因/隔离/安全模式用例；`MainActivity` 展示 `pendingCrashReport` 横幅。 | **已有基础回归，不覆盖上述全部失败窗口。** 需要新增：engine 未 attach、marker 写失败、crash ledger 写失败、计数写失败、损坏/超大 ledger、报告落盘失败和正常退出/低内存退出区分。UI 侧确认崩溃报告显示失败本身时不会把“无记录”误报为“无异常”。 |

**本切片结论**：存在且长期保留的启动崩溃设施；缺口集中在阶段历史串联、engine attach 前后覆盖、崩溃记录失败时的后续保障和持久化错误可见性。以上是静态代码盘查结果，不是已复现运行时故障。

### 0.4 `OBS-P0` 第二个盘查切片：日志 Store 写入与轮转 `[As-Built]`

**本切片范围**：只检查 `RotatingSanitizedLogStore` 的构造、追加、轮转、内存近期视图和导出/清除；不检查谁调用 logger、各业务操作是否产生日志，也不修改实现。

**历史对照**：`LogSanitizerAndStore.kt` 在 `v0.4.0-m3`、`v0.6.0-m5`、`v0.7.2-kira`、`5d9097d`、`7a18d1b` 的 SHA-256 完全相同。历史提交轨迹显示其在 M2 安全/日志基础工作中进入源码（`319ceb6`），此后本文件未演进。由此确定：以下 Store 层缺口不是最新快照回退造成，而是长期未修整的共用实现。

| ID | 观察到的现状（代码指针） | P0 判定 / 后续验证 |
|---|---|---|
| STORE-01 | `append()` 在 `synchronized(lock)` 内更新内存队列、复制最近记录列表，并同步执行 `appendBytes()`；入队 API 实际是同步磁盘写。 | **调用可能阻塞调用线程。** Store 本身不能保证调用方不在主线程；是否已经影响 UI 需下一切片核对 `PluginLogger` / `logStore.append` 的调用线程。P2 目标为普通事件有界快速入队、后台单写者。 |
| STORE-02 | 先更新 `_recentEntries`，再写盘；`appendBytes()` 若抛错会从 `append()` 传播，跳过后续 `platformSink()`。 | **同一事件可能呈现为“内存有、磁盘无、平台出口无”，且日志失败可能反向抛入业务调用者。** P2 需使日志出口故障不替换业务结果，并暴露非递归的 Store 健康/丢弃状态。 |
| STORE-03 | `rotateLocked()` 对最旧文件执行 `delete()`、其余文件用 `renameTo()`，均忽略布尔返回值/异常；之后不核对目标文件或磁盘总量。 | **轮转成功是假设，不是已验证结果。** 删除/重命名失败后可能残留旧文件或超出容量目标。需要注入删失败、改名失败、目标已存在、只读目录、磁盘满，逐一断言保留文件顺序、容量和可诊断状态。 |
| STORE-04 | 轮转只在 `active.length + bytes.size > maxBytesPerFile` 时触发；未限制事件行长度。构造参数 `maxBytesPerFile`、`maxFiles`、`maxRecentInMemory` 未校验。 | **单条超长日志可突破单文件上限；非法参数会破坏边界。** 例如 `maxRecentInMemory=0` 时 `removeFirst()` 可在空队列抛错。P2 必须在写盘前限制编码后字节数，并拒绝非正容量/文件数/内存项数。 |
| STORE-05 | `loadTailFromDiskLocked()` 对活动文件调用 `readLines()` 后才 `takeLast(maxRecentInMemory)`；仅从 `sky-log-0.log` 恢复内存近期项。 | **恢复读取先整体分配；近期 UI 和导出语义不一致。** 文件正常受限时风险较小，但超长/旧版异常文件仍会无界读取。重启后 UI 不展示旧轮转文件，而 `exportAllScrubbedText()` 会导出所有轮转文件。后续需按字节上限读取尾部，并明确“近期视图”定义/排序。 |
| STORE-06 | 导出在同一锁内对每个轮转文件 `readText()` 并合并全部内容；`clearLogs()` 忽略 `delete()` 结果/异常但立即清空内存视图。 | **导出时长/内存由磁盘真实尺寸决定；清理失败会造成 UI 与磁盘不一致。** P2 需导出总量硬上限、后台执行，清除结果要可确认；如果部分文件删除失败，诊断不能显示“已清空”。 |
| STORE-07 | `platformSink()` 在锁外同步执行且异常未由 Store 隔离；当前 `SkyKernelBootstrap` 的 Android `Log.*` 包装有 `runCatching`，但 Store 接口本身没有 sink 失败合同。 | **当前宿主配置可吞掉平台出口异常，但 Store 通用契约不自保。** P2 需保证平台 sink 失败不影响持久化/调用方，并避免 sink 和文件写入的事件顺序被误认为严格一致。 |
| STORE-08 | 当前测试 `EnvelopeAndLogSecurityTest` 覆盖脱敏、release 丢弃 DEBUG、多条写入后导出及粗略总字节断言；没有针对单文件边界、轮转移动失败、异常参数、并发、超长单条、磁盘故障、重启恢复尾读、清除失败的 Store 测试。 | **现有测试证明基础行为，不足以证明轮转与故障闭环。** P2 测试清单按左列补齐；每个故障需验证：调用方不被日志故障拖垮、日志健康状态可见、真实磁盘占用受限。 |

**本切片结论**：Store 已具备脱敏、同步串行追加、固定数量轮转和内存近期列表，但目前容量安全依赖“每条记录正常且文件操作成功”，且同步 I/O 与业务调用共享调用线程。

### 0.5 `OBS-P0` 第三个盘查切片：PluginLogger 注入、调用线程与业务覆盖 `[As-Built]`

**本切片范围**：检查 `PluginLogger` 契约、`PluginManager` 注入、活动源码直接调用点和 `SkyKernelBootstrap` Store sink；不检查所有能力层 catch、不补日志、不改 API。

**历史对照**：`PluginLogger` 四个同步方法 (`d/i/w/e`) 从 `v0.4.0-m3` 到 `7a18d1b` 未变；早期插件调用很少，v0.6/v0.7.2 的活动插件路径未搜到直接调用，`5d9097d` 有 18 个直接调用，`7a18d1b` 有 19 个。日志 API 本身长期保持为同步自由文本接口，没有随插件业务规模演进成操作/阶段结果契约。

| ID | 观察到的现状（代码指针） | P0 判定 / 后续验证 |
|---|---|---|
| LOGGER-01 | `plugin-api/PluginContext.kt` 的 `PluginLogger` 是同步 `fun`。`PluginManager.createPluginContext()` 中四个方法直接调用 `logSink`；`SkyKernelBootstrap` 的 `logSink` 直接调用 `RotatingSanitizedLogStore.append()`，没有队列/dispatcher 边界。 | **日志 I/O 发生在调用线程。** `plugin-vocab/ui/SearchScreen.kt` 和 `DeckDetailScreen.kt` 在 Compose `LaunchedEffect`/`rememberCoroutineScope` 回调内调用 logger；这些回调在 UI dispatcher 恢复后同步调用 Store。启动时 `buildSecurityRuntime()` 的 Bootstrap INFO 也由 `SkyApplication.onCreate()` 调用。故至少存在主线程同步日志写路径，STORE-01 已从“可能”确认到具体路径；耗时/卡帧仍需 P2 设备测量。 |
| LOGGER-02 | `PluginManager` 注入的插件 logger 和自身 Kernel `logSink` 都没有保护 Store 失败的边界。插件 logger 的异常会同步回到调用者；例如 `PluginManager.activatePlugin()` 的异常清理分支先调用 `logSink(ERROR, ...)`，然后才 `publishSnapshots()`。 | **日志写失败可改变被观察业务的控制流。** 若 sink 因 I/O 抛错，可能覆盖原异常或中止日志调用之后的状态发布。须在 Store 故障注入下测试激活、隔离、UI 和后台任务；目标是诊断故障不能改变已完成/失败的业务结果。 |
| LOGGER-03 | 活动源码共搜到 19 个插件 logger 调用表达式，全部位于 `plugin-vocab`；`plugin-audio`、`plugin-connections`、`plugin-sample` 的活动源码为 0 个。调用集中于激活、提醒、APKG 清理、发音句柄/文件、管道回执、词书详情和搜索。 | **插件层日志覆盖高度偏斜。** 不能把“Kernel 自身有不少 logSink”算作业务覆盖。APKG 导入主流程 `ApkgImportOps` 的取消/解析/部分提交 catch 会更新 `ApkgJobState.Failed`，但主异常分支未调用 logger；`VocabUi.guarded()` 对 `VocabException`、参数错误和 `OutOfMemoryError` 走 UI 反馈但不写日志，对其他异常才记 warning。后续需按操作矩阵判断哪些预期业务拒绝只需 UI、哪些系统/数据失败需要事件。 |
| LOGGER-04 | `PluginLogger.e(message, throwable)` 在 `PluginManager` 中只拼接经脱敏的 `throwable.message`，不记录异常类型、cause 链或受限栈摘要；`message` 和 throwable message 还可能在 manager/store 两层重复脱敏。 | **接口接受 throwable，却丢失主要诊断身份；同时重复正则增加热路径成本。** P1/P2 设计时需确定 throwable 的分层归属和一次脱敏的责任边界；普通插件错误不得因此记录无界完整堆栈。 |
| LOGGER-05 | `plugin-vocab/ui/SearchScreen.kt` 以 INFO 文本记录完整用户搜索词 `$query`；通用 `LogRedactor` 只识别若干 PII/凭据模式，不会移除普通搜索内容。`VocabService.requestAudio()` 还写入 note ID 与相对存储路径。 | **存在非必要业务内容进入持久日志的风险。** 搜索词可包含用户自定义词句；正则脱敏不等于数据最小化。P1/P5 应改为稳定 operation code 和数量/结果等 allowlist 字段；在未验证必要性前，移除原始 query、词条 ID 和路径。 |
| LOGGER-06 | 唯一 Fake Logger 在 `plugin-api/testing/PluginTestHarness.kt`，只收集 level/message/throwable；当前 `VocabPluginTest` 断言激活消息。没有看到真实 `PluginManager → logSink → Store` 故障/线程集成用例。 | **有测试 logger 用法，没有证明生产链路。** P2/P3 要增加同步 sink 失败、插件上下文敏感标记、异常信息裁剪和线程隔离测试；P5 对业务操作断言事件码/trace 与 UI result 对齐，而不是匹配中文日志句子。 |

**本切片结论**：`PluginLogger` 能把插件文本送到集中 Store，但它是同步、可抛错的自由文本通道；实际直接调用只覆盖词卡插件的一小部分操作，有 UI 主线程调用和原始查询词入盘路径。业务失败反馈与日志覆盖并不等价：有些失败只回 UI，有些只写日志，没有一致的 trace/终态契约。

### 0.6 `OBS-P0` 顶层操作 × 反馈出口覆盖矩阵（P0 结项）`[As-Built]`

> 矩阵范围是所有活动模块的**顶层操作类别与责任路径**，用于决定下一步先改哪条链；不是把每一个 `catch` 都提前重写。方法级失败分支在 P4/P5 对相应切片逐条核对，不能据本表推断每个分支已经验证。

| 领域 / 顶层操作 | 活动入口与主要代码路径 | 当前结果/日志出口 | P0 缺口归属 |
|---|---|---|---|
| 启动 / 健康启动 / 崩溃恢复 | `app/SkyApplication.kt` → `SkyKernelBootstrap.kt` → `MainActivity.kt` → `PlanetariumWebShell.kt`；`kernel/SkyStartupCrashShield.kt` / `CrashAttributionEngine.kt` | last-stage marker、崩溃 JSON/ledger、经 `logStore` 的摘要、启动崩溃 banner、安全模式入口 | 详 §0.3：阶段是单值指针、engine attach 窗口、账本失败可中断报告写入；纳入 P3。
| 内核插件注册 / 激活 / 迁移 / 停用 / 隔离 / 后台任务 / 壳层动作 | `kernel/PluginManager.kt`：`registerSinglePluginRecord`、`activatePlugin`、`teardownActiveLocked`、`executePluginBackgroundTask`、`dispatchPluginShellAction`；结果发布为 `PluginRuntimeSnapshot` | 部分异常、慢注册、后台任务失败和停用失败走 `logSink`；状态快照/`lastError` 提供 UI 状态 | 有些注册失败分支只改状态/`lastError`，未写日志；现有信息没有共同 operation/trace；sink 失败可反向打断原流程。纳入 P3。
| 外部插件扫描 / 预览 / 导入 / 删除 / 重启加载 | `plugin-loader/ExternalPluginSource.kt` 的 `ScanResult`、`ImportResult`、`FolderImportReport`；`app/ui/ExternalPluginImportSection.kt` | 导入结果同步显示 UI；上次扫描诊断单独持久化并显示最近条目；验签/扫描有 loader 单测 | 有独立诊断模型，但不经过统一日志 Store；文件名和原始拒绝 reason 进入诊断 UI 的隐私/长度需核对。纳入 P3/P6。
| SAF 文档选取 / 导入 / 另存 / 分享 | `plugin-api/DocumentContracts.kt`：`DocumentPickResult`、`DocumentSaveResult`、`DocumentShareResult`；宿主 `capabilities/media/KernelDocumentPicker.kt`；业务调用方在词卡导入/备份 UI | 类型结果区分 Cancelled/Busy/Unavailable/TooLarge/Failed；部分词卡操作进一步转换为页面状态 | 有类型化结果，不等于已有日志/trace；取消、配额、文件写入与业务提交间尚无共同操作 ID。纳入 P4/P5。
| 文件、KV、数据库、迁移、热/冷备份、恢复 | `capabilities/storage/{EncryptedPluginStorage,EncryptedPluginKeyValueStore,SqlCipherPluginDatabase,PluginDataVersionAndMigration,BackupAndMigrationManager}.kt` | 多数通过返回值、异常、备份摘要或 UI 状态反馈；临时文件/事务有既有原子和回滚实现 | 未统一接 `PluginLogger`/Store；当前有哪些 catch 仅降级、哪些保证提交需要逐切片追踪。纳入 P4，再由 P5 串业务 UI。
| 权限请求 / 撤销 | `capabilities/permission/KernelPermissionGateManager.kt`；API `PermissionGrantState` | `GRANTED/PARTIAL/DENIED/PERMANENTLY_DENIED` 状态供 UI 处理；安全 warning callback 送入 Store | 授权结果是结构化状态，但没有贯穿请求/OS 返回/页面提示的 trace；敏感权限状态不可把用户选择细节写入普通日志。纳入 P4/P6。
| 调度 / 通知 / 后台自测 | `capabilities/scheduler/KernelTaskSchedulerManager.kt`、`capabilities/notify/KernelNotificationManager.kt`、`PluginManager.executePluginBackgroundTask()` | scheduler 有自己的 `logSink`（失败、跳过、自测里程碑等）；任务返回 `TaskResult`；通知返回 `NotificationSendResult`，首次系统禁用会有 Store warning；UI 有后台自测报告 | 多套结果出口并存，任务触发 trace 尚未与插件执行/通知结果串联；重复执行、错过和取消的归属需按 P4 单独审计。
| 图片 / 资源 / HTML-WebView / 快照 / 音频 | `capabilities/media/KernelAssetService.kt`、`PluginWebViewSandboxAndPool.kt`、`KernelImageLoader.kt`、`WarmAudioEngineHub.kt` | 有 `HtmlSnapshotDiagnostic`、能力可用性/状态结果；部分错误由返回 null/false 或回调状态表示 | 没有统一的 Store 事件出口（本轮只确认活跃源码直接 Android `Log.*` 仅出现在 `SkyKernelBootstrap` logcat adapter）；部分 null/false 难区分正常不可用与真实故障。纳入 P4。
| Event-Pipe / 连接配置 / 音频请求与完成 | `kernel/KernelPipelineBroker.kt`、`KernelScopedBlobBroker.kt`、`plugins/plugin-connections/ConnectionsPlugin.kt`、`plugins/plugin-audio/AudioPlugin.kt`；结果包括 `PipeDeliveryReceipt`、`PipelineConfigResult`、音频 Pipe 状态包 | 连接 UI 显示保存/冲突/不可用；音频 Pipe 反馈 accepted/reason/status/request ID；词卡少量调用 `logger.d/w` 记录 receipt | 结果在不同协议/页面中可见，但 audio/connections 插件没有 `PluginLogger` 调用点；不应将 Pipe payload 当日志，需后续只记录安全的码/状态。纳入 P4/P5/P6。
| 词卡业务操作（APKG/文本导入、学习、复习、搜索、提醒、发音、统计/导出） | `plugins/plugin-vocab/core`、`compat`、`session`、`ui` | APKG/文本有类型状态与页面失败文案；学习/复习/设置由 `VocabUi.guarded()` 映射异常；19 个 logger 调用仅覆盖激活、提醒、清理、搜索/词书、发音与 Pipe 等少数点 | 用户操作结果和日志不一致；搜索 query、note id/path 不应原文落盘；顶层成功/失败/取消没有共同 operation ID。第一条串联样板选 APKG 导入，纳入 P5/P6。
| 诊断 / 日志查看 / 导出 / 兼容性报告 | `app/ui/SecurityCenterAndRecoveryScreens.kt`、`ReliabilityAndBackupComponents.kt`、`DiagnosticsAndBackgroundGuideScreens.kt` | 已有近期日志、崩溃账本、外部扫描诊断、设备兼容报告和用户确认导出 | 多个数据源各自成形，没有 trace 聚合、队列丢弃/Store 故障视图；纳入 P6。
| Gradle / CI / 静态门禁 | `build-logic/`、`source/sky-app/.github/workflows/ci.yml` | Gradle logger 与 CI job 输出；失败由构建任务/报告定位 | **不属于运行时日志**，不得混进 app Store；保留现有构建失败报告与门禁，性能/静态分析优化纳入 P7/P8。

**P0 结项判定**

- 覆盖范围已逐项对应到当前活动的 `app`、`kernel`、`plugin-loader`、`plugin-api`、全部 `capabilities`、活动插件、UI 与构建门禁；隔离的 `plugins/_isolated/plugin-variables` 不计入活动运行时覆盖。
- 旧版本已有日志事实与当前扩张后的调用覆盖已登记；现行日志出口分为至少五类：启动 marker/崩溃账本、普通本地 Store、plugin/kernel/scheduler sink、外部插件独立扫描诊断、业务 UI/typed result，以及独立的 Gradle/CI 输出。当前只有其中一部分共享 Store。
- 缺口归属和顺序已确定：先 P1 收敛错误码/trace 契约，再 P2 保证日志通道有界、非阻塞且失败隔离；其后按 P3（启动/插件/加载器）、P4（能力）、P5（业务）、P6（UI）逐片串联。P7 做测量后的优化，P8 做全链路验收。
- 本结项是**静态盘查完成**，不是运行时故障已复现、也不是所有 catch 已逐行判定。实现阶段每个操作切片仍必须逐个审查其具体成功/失败/取消分支；不得把本矩阵当作已打完日志。

## 1. 全局执行约束 `[Approved-Target]`

### 1.1 分层边界

统一数据流必须是：

```text
用户入口 / 启动入口
  → 创建 TraceContext（不含业务数据）
  → 阶段代码传递同一个 traceId，并为子操作产生 operationId / parentOperationId
  → 业务或能力层返回有类型的结果；失败点记录稳定 eventCode / errorCode
  → 宿主日志适配器统一脱敏、裁剪并送入有界队列
  → 本地轮转日志 + 必要的崩溃账本；debug logcat 仅作镜像，不作真值
  → UI 显示成功/失败/取消/恢复建议；诊断导出可用 traceId 定位相关事件
```

**边界：** 插件不得拿到 Android `Context`、文件、WebView、网络或内核实现。`plugin-api` 只增加纯 Kotlin 数据/API 契约；平台出口与持久化由宿主能力负责；插件日志继续由 `PluginManager` 注入。不得新增联网遥测。

### 1.2 结构化事件最小字段

每个新事件包含：`timestampUtc`、单调时钟耗时（仅阶段结束事件）、`traceId`、`operationId`、可选 `parentOperationId`、稳定 `operationCode`、稳定 `stageCode`、`eventCode`、`severity`、`outcome`、可重试标记、稳定 `errorCode`、`sourceModule`、可选 `pluginId` 与插件 `sessionEpoch`。错误栈只进入受限的异常/崩溃记录，不放入一般 UI 文案。

- ID 使用随机/单调生成值；不得由词卡、文件名、手机号、用户输入或秘密派生。
- 普通事件仅接受枚举/数值/固定码等 allowlist 字段；禁止任意 Map、任意对象 `toString()`、原始文件 URI/路径、文档内容、字段值、密钥、口令、访问令牌。
- `traceId` 表示一次端到端操作；`operationId` 表示该操作内可独立验收的子操作；阶段事件引用同一 `operationId`。入口创建、子层显式传递，不依赖 ThreadLocal、全局可变变量或不受控的协程隐式传播。
- 取消属于正常控制流：记录取消结果（若用户可见或对恢复有意义），保留并重新抛出 `CancellationException`，不得误报成系统错误。

### 1.3 错误反馈合同

每个顶层操作必须且只允许一个终态：`SUCCESS`、`FAILURE`、`CANCELLED`、`PARTIAL`。所有失败至少包含 `errorCode`、失败阶段、用户可读摘要、是否可重试、恢复动作；内部异常不能被空 `catch`、`getOrNull()` 或默认值静默抹掉。

- 可恢复的底层错误转换为稳定错误码后返回调用层；调用层负责终态事件和 UI 反馈，避免各层重复弹错/重复记同一异常。
- 数据提交已经成功但后续清理失败时，错误要表达“主操作已成功、清理待处理”，不可把已提交结果伪报失败或反向回滚。
- 权限拒绝、用户取消、配额超限、数据格式不支持、完整性/验签失败、I/O 故障、迁移失败、内部缺陷分别编码，不能都映射成“未知错误”。

### 1.4 容量、隐私和开销硬限制

首期保持当前磁盘轮转默认值：**128 KiB/文件 × 3 文件 = 384 KiB**，近期内存视图最多 200 项。补齐明确上限：

- 单条结构化普通日志编码后最多 4 KiB；异常摘要、字段总长和 stack preview 分别限长，超出部分裁剪并记录 `truncated=true`，不允许一条记录突破轮转预算。
- 写入队列固定上限 512 项；队列满时按 `DEBUG → INFO → WARN` 次序丢弃，保留错误/崩溃专用通道；可用但受限的 `droppedCount` 显示丢弃量。不得通过无限队列把存储背压转化为 OOM。
- 崩溃账本保留最多 120 条；每条限制 4 KiB，总文件限制 480 KiB；写入后校验并安全裁剪。清理/轮转失败必须可观察，但不得递归记录日志写入器自身失败。
- 任何普通日志磁盘写入不得运行在主线程；同步刷盘仅限崩溃账本等明确定义的致命路径。
- 本地日志不外传、不进入 Android 自动备份；导出需用户主动确认，导出内容再次脱敏并限长。
- 安全修复优先于阶段顺序：一旦发现可利用的路径越界、敏感信息泄漏、无界内存读或数据损坏风险，先暂停依赖该路径的后续阶段并修复/回归。

## 2. 原子阶段与先后依赖 `[Approved-Target]`

每阶段都是一个独立 PR/变更批次。除 `OBS-P0` 外，开始下一阶段前，上一阶段验收必须通过并在交接记录中留有提交/测试指针。一个 PR 不得同时改公共 API、业务功能、UI 和无关性能热点。

### OBS-P0：版本考古与覆盖基线（只调查，不改运行时代码）

**先于所有代码阶段。**

**检查范围**
1. 读取 `source/sky-app-history.bundle` 的 refs、tag 与提交，不假定历史根连续；对比早期 M0–M6、`v0.7.x`、`5d9097d` 前后和 12-06 归档树中日志/诊断文件的增删与行为变化。
2. 静态扫描活动源码中的 `PluginLogger`、`Log.*`、`println`、`runCatching`、`catch`、`getOrDefault`、返回 `null`/空列表等吞错风险；脚本结果只当候选，人工逐个确认。
3. 盘点所有顶层用户动作和异步入口：启动、开插件、权限、SAF 导入/导出、数据库/迁移/备份、调度/通知、媒体/WebView、外部包导入、词卡学习/复习/音频、主票桥接。
4. 每条操作登记“入口函数 → 子阶段/能力 → 结果类型 → 现有日志出口 → UI 结果 → 测试位置 → 缺口/历史依据”。

**本阶段输出**：提交版覆盖矩阵、历史行为差异表、关键操作清单、风险排序（Critical/High/Normal/Low）及第一轮优先切片；不得在本阶段顺手改日志。

**验收**
- 所有上表所列活动模块都有检查结论；每个未检查项列出文件路径与原因，不以“全仓扫描完成”代替人工核验。
- 所有关键操作至少有一个可定位入口，并明确正常/失败/取消终态由哪层负责。
- 历史结论标注具体 ref/commit/path；不同历史根明确分开；禁止把历史方案标作现行实现。
- 无源码行为变化；治理检查通过。

### OBS-P1：事件与错误契约（先定标准，不改 UI/业务埋点）

**修改边界**：新增纯契约文件 `source/sky-app/plugin-api/src/main/kotlin/dev/planetarium/sky/pluginapi/Diagnostics.kt`；最小调整 `pluginapi/PluginContext.kt` 与 `pluginapi/testing/PluginTestHarness.kt`。对 `PluginLogger` 保持现有 `d/i/w/e` 兼容，增加稳定事件记录入口和不可变的 `TraceContext` / `DiagnosticEvent` / `DiagnosticOutcome` / `DiagnosticError` 等纯数据类型。字段按 §1.2 allowlist 限制；不得引入 Android、文件、协程全局状态或第三方库依赖。

**步骤**
1. 按 P0 覆盖矩阵把错误类型归并成有限的枚举，不把每个异常类名都变成公开错误码。
2. 定义 trace/operation/parent ID 生命周期，ID 生成器留在宿主侧；插件只接收和传递纯值。
3. 定义事件唯一终态规则与责任层，补 Fake Logger 收集事件的能力。
4. 写接口契约测试、编码限长测试、禁止敏感属性测试；确认已有插件默认实现不会因兼容入口而崩溃。
5. 完成 API 影响说明，确认 ABI/API 变更与外部 `.skypkg` 插件兼容策略；未经用户确认该影响前，不进入实现阶段。

#### P1 兼容策略与实施状态（决策已确认；验收未完成）`[Decision-Approved / Verification-Pending]`

**本批已实现的契约（编译/运行验收待执行）：**

- `TraceContext`：只含不透明 `traceId`、`operationId`、可空 `parentOperationId`；由宿主生成，限定字符集/长度；插件显式传递，不提供 ThreadLocal、自动协程上下文或 ID 生成入口。
- `DiagnosticOutcome`：`SUCCESS/FAILURE/CANCELLED/PARTIAL`；`DiagnosticSeverity`：`DEBUG/INFO/WARN/ERROR`。
- `DiagnosticErrorCode`：有限分类，首批覆盖 `PERMISSION_DENIED`、`UNSUPPORTED_FORMAT`、`INTEGRITY_FAILURE`、`QUOTA_EXCEEDED`、`IO_FAILURE`、`MIGRATION_FAILURE`、`BUSY`、`UNAVAILABLE`、`CONFLICT`、`TIMEOUT`、`INTERNAL`；错误同时携带 `retryable` 与有限 `DiagnosticRecoveryAction`，UI 按码映射本地化摘要/恢复说明。取消用 outcome 表达，不伪装为异常。具体枚举必须由 P0 矩阵细化后冻结，不公开原始异常类名。
- `DiagnosticEvent`：仅含 `TraceContext`、稳定 operation/stage/event code、severity/outcome/errorCode、retryable/recovery action、source/plugin 标识与 session epoch；不含 message、任意 Map、Throwable、路径、URI、用户内容或秘密。墙钟时间与阶段单调耗时由宿主包络/阶段计时器产生，不接受插件传入时间。长度/字符集在构造边界拒绝非法值；任何序列化裁剪显式提供 `truncated`，不静默放宽上限。
- `PluginLogger.d/i/w/e` 保持原接口签名和行为；为不向既有 `PluginLogger`/`PluginContext` 增加抽象成员，新增独立的 `StructuredDiagnosticLogger` 子接口与 `PluginLogger.record(event)` 扩展入口。入口只负责提交契约事件，不承诺 P1 就写 Store；无该能力的 logger 显式失败，schema 2 required-feature gate 必须先阻止旧宿主误加载。`FakePluginLogger` 以线程安全不可变快照收集旧文本记录和新事件；终态唯一性由调用方/后续宿主切片执行，单靠 API 类型无法保证。

**已核对的影响面：**

| 项目 | 事实与影响 |
|---|---|
| API / 实现 | `plugin-api/PluginContext.kt` 定义四个旧 logger 方法，`PluginManager.createPluginContext()` 有宿主实现，`plugin-api/testing/PluginTestHarness.kt` 有 `FakePluginLogger`；新类型落在纯 Kotlin `Diagnostics.kt`。为保持旧接口 ABI，不给 `PluginLogger`/`PluginContext` 增加成员，改由新子接口 `StructuredDiagnosticLogger` + `PluginLogger.record(event)` 扩展提供能力，并更新宿主及 Fake 实现。 |
| `.skypkg` 加载门 | `PluginApi.ABI` 保持 1，`apiVersion` 仍严格相等；当前 parser 已同时接受 schema 1/2，schema 2 校验 `requiredFeatures`，DEX scanner 检查结构化诊断 API 类型引用是否声明 feature。旧 schema 1 宿主拒绝 schema 2，因此旧 API 1 包仍可由新宿主接收；没有最低宿主版本字段，使用新事件 API 的包须明确声明 `structured-diagnostics-v1`。 |
| 兼容边界 | 保留旧 `PluginLogger` 与 `PluginContext` 的 JVM/DEX 成员集合；事件入口是新子接口及顶层扩展，不要求旧插件实现者添加方法。新调用方仍必须 schema 2 声明 feature，旧宿主应先拒绝该包。要证明“不改旧调用行为”仍需旧版 API 编译的 `.skypkg` fixture 在目标 Android/DexClassLoader 上实测；静态源码兼容不是二进制验收。 |
| 构建与测试 | plugin-api 当前依赖 coroutines-core 与 okio；新契约不需要新依赖或 Android 类型。P1 需覆盖旧 `d/i/w/e` 调用、父子 ID、枚举约束、非法字段/过长字段拒绝及旧包加载；计划中的 API 影响门通过后才能改 API 并跑 `:plugin-api`、kernel、活动插件测试。 |

**兼容策略决策（用户已选择 A）：**

- **ABI 1 原位扩展**：保持 `PluginApi.ABI == 1`、旧 `d/i/w/e` 和既有 API 1/schema 1 `.skypkg` 可继续工作。
- 为避免旧宿主在同为 API 1 时误收调用新事件符号的插件，扩展包清单版本而不改插件 ABI：新宿主接受 schema 1（旧包）和 schema 2；schema 2 的 `requiredFeatures` 仅接受宿主明确支持的稳定 feature code（本切片为 `structured-diagnostics-v1`）。声明新事件能力的包必须用 schema 2；现存 schema 1 宿主按既有严格规则拒绝 schema 2。schema 1 不得声明任何 required feature。新宿主拒绝未知 schema 版本及不支持的 required feature。该 feature 锁定本批全部枚举符号；未来新增需要新符号的能力必须另发版本化 feature，不得静默复用 v1。
- 对旧插件二进制的边界是“新宿主加载旧包、旧 logger 方法仍工作”；必须用旧 API 编译产物或兼容性 fixture 验证。新增事件成员不得改变旧方法签名/语义，且新增调用方需在 manifest 明确声明 feature。
- 用户已授权按此策略进入实现；不升级 PluginApi ABI，不要求现有 API 1/schema 1 包重签发。P1 将必要的 manifest feature gate 纳入本批次，属于相对原修改边界的明确扩展；不改 UI/业务埋点或 Store 写入实现。

**当前状态：**用户已选择 A；已实现纯契约草案、Fake Logger、宿主插件 logger 的兼容文本桥接、`.skypkg` schema 1/2 required-feature 门、DEX API 类型引用缺失声明检查及相应测试源码。新增公开成员放在新 `StructuredDiagnosticLogger` 子接口与扩展函数，旧 `PluginLogger`/`PluginContext` 成员集合保持不变。静态比对已确认旧 `PluginLogger` 成员文本与 `PluginApi.ABI == 1` 未变；仍未完成构建/测试验收：本环境无 `java`/`JAVA_HOME`，`bash gradlew ...` 在启动阶段失败，故不能声称 API、kernel、loader 或插件编译通过。旧 API 编译的 `.skypkg` 在目标 Android/DexClassLoader 上的二进制回归仍为待验项；在该回归和 Gradle 测试通过前，P1 不标记完成。

**验收**
- API 单测覆盖所有结果枚举、ID 父子关系、裁剪标记、非法字段拒绝/过滤；loader 单测确认旧 schema 1 接受、schema 2 feature 校验、未知 feature 拒绝，以及 DEX 引用新诊断类型却漏声明时拒载。
- 插件旧 `d/i/w/e` 调用行为不变；新增类型不暴露平台类型、不含自由文本字段集合。
- `:plugin-api`、依赖它的内核和所有活动插件编译/测试通过；`@Stable`、`Deferred` 登记和 API 兼容检查无回归。

### OBS-P2：集中日志写入、轮转与诊断数据结构

**修改顺序**：先 `capabilities/security/.../LogSanitizerAndStore.kt`，然后 `app/kernel/SkyKernelBootstrap.kt` 的适配，再测试。不得先在各插件新增埋点。

**实施内容**
1. 将结构化事件适配到统一 Store；遗留文本日志保留兼容解析/呈现，不破坏既有报告。
2. 写入前完成长度限制与脱敏；只允许 schema 字段和 allowlist 值进入 Store。logcat sink 接收同一脱敏事件的摘要，不另造未脱敏旁路。
3. 引入容量 512 的有界队列和单写入者；Store API 快速入队，后台串行写盘/轮转；队列饱和按 §1.4 策略丢弃并计数。崩溃同步通道独立，不能等待普通队列排空。
4. 对文件不存在、拒绝、磁盘满、短写、轮转失败、损坏行和并发入队定义错误策略。日志系统错误写入受限的原子计数/健康状态，不通过同一 logger 递归记录。
5. 限制每条和总容量；导出时按固定文件清单顺序读取，处理截断/损坏，导出前再次脱敏，不在主线程读取。

**重点文件/测试**
- `source/sky-app/capabilities/security/src/main/kotlin/dev/planetarium/sky/capabilities/security/LogSanitizerAndStore.kt`
- `source/sky-app/capabilities/security/src/test/kotlin/dev/planetarium/sky/capabilities/security/EnvelopeAndLogSecurityTest.kt`
- 新增独立 Store 单测：并发、队列饱和、极长输入、轮转边界、文件系统故障、日志递归故障。
- `source/sky-app/app/src/main/kotlin/dev/planetarium/sky/kernel/SkyKernelBootstrap.kt`

**验收**
- 500 个并发生产者下无死锁、无越界、内存记录不超过 200 项、队列不超过 512 项、总普通日志磁盘占用不超过 384 KiB。
- 单事件序列化后不超过 4 KiB；轮转后每个文件不超过 128 KiB；队列满时丢弃计数可见，错误/崩溃通道仍可写。
- 主线程调用入队路径无文件 I/O；设备基准测试入队 P95 < 1 ms，基准设备/构建变体写入报告并纳入后续对比。
- 注入权限拒绝、磁盘满、短写和损坏日志，应用主流程可继续或给出可诊断降级，不崩溃、不无限重试。
- 手机号、邮箱、令牌、身份号、密钥样式字符串、路径和测试业务内容在内存、文件、logcat sink、导出物均无原文残留。

### OBS-P3：启动、内核、插件状态机和外部加载追踪

**依赖**：OBS-P1、OBS-P2。

**实施顺序**
1. `SkyApplication.kt` / `MainActivity.kt` / `SkyKernelBootstrap.kt`：生成 boot trace；记录 Application/Activity/Compose/WebShell 稳定阶段、密钥检查、恢复/安全模式决策、启动健康提交。标记失败所在阶段，不把健康窗口计时当作成功事件。
2. `PluginManager.kt` / `PluginRouter.kt`：为每次状态变更记录 `from → to`、原因码、触发来源和 session epoch；激活、迁移、路由、停用、隔离、卸载分别有明确阶段终态。生命周期异常交给既有异常归因路径，不重复记三份堆栈。
3. `CrashAttributionEngine.kt` / `SkyStartupCrashShield.kt`：崩溃事件关联 boot/operation trace；保留最小栈帧和崩溃时效写入；账本损坏/压缩失败不得静默伪装为空记录。
4. `plugin-loader/.../ExternalPluginSource.kt` / `SkypkgVerifier.kt`：只记录阶段码与拒绝原因码（发现、manifest、签名、兼容、解包、注册），不记录包体/密钥/用户选择路径。
5. 在对应 kernel、app、plugin-loader 测试模块添加状态转换和注入异常测试。

**验收**
- 每种合法状态转换有一个且仅一个终态；激活/迁移/回调抛错均能找到 `pluginId + sessionEpoch + stageCode + errorCode`。
- 启动关键故障可从同一个 boot trace 还原“最后成功阶段—失败阶段—恢复模式/隔离决策”。
- 外部包拒绝原因用户可读，诊断中有稳定拒绝码；路径和包内容不泄漏。
- 安全模式、恢复模式、正常启动和旧外部包兼容测试通过。

### OBS-P4：能力层读写、权限、媒体与异步任务追踪

**依赖**：OBS-P3。按能力拆分 PR，不得一次改完全部 `capabilities/`。

**切片及文件**
1. **文档/SAF**：`capabilities/media/.../KernelDocumentPicker.kt`。记录选择/打开/读取/配额/解析/提交/取消/清理，进度只记字节计数区间，不记文档名/内容；取消必须保留协程取消语义。
2. **存储/原子写/数据库**：`capabilities/security/.../AtomicFileIo.kt`、`capabilities/storage/.../EncryptedPluginStorage.kt`、`EncryptedPluginKeyValueStore.kt`、`SqlCipherPluginDatabase.kt`、`KernelStorageCoordinator.kt`、`PluginDataVersionAndMigration.kt`、`BackupAndMigrationManager.kt`、`SnapshotQuiesceRegistry.kt`。在事务/原子交换边界记录开始、提交、回滚、恢复，不记 SQL 参数和数据行。
3. **权限/调度/通知**：`KernelPermissionGateManager.kt`、`KernelTaskSchedulerManager.kt`、`KernelNotificationManager.kt`。记录权限四态、任务注册/触发/错过/重试和通知拒绝；不记录通知正文或系统原始隐私数据。
4. **媒体/WebView/音频/管道**：`KernelAssetService.kt`、`PluginWebViewSandboxAndPool.kt`、`WarmAudioEngineHub.kt`、`KernelPipelineBroker.kt`、`KernelScopedBlobBroker.kt`、`PluginResourceLedger.kt`。记录加载/池借还/资源拦截/音频播放/投递/释放结果，`BlobRef` 只记是否有效/拒绝码，不记录令牌。
5. **网络禁用能力**：`DisabledPluginHttp.kt`。将调用记为稳定 `NETWORK_DISABLED` 失败，保持清单禁止 INTERNET 的门禁，不增加网络访问。

**每个切片必须先做**：列出输入边界、资源上限、错误返回、已有 finally/rollback、活跃句柄/FD、调用方 UI；再改实现；最后加成功、失败、取消、超限、并发和中断测试。

**验收**
- 所有外部 I/O 操作路径有明确结果；每个 `catch` 都归入“转换并返回、恢复后成功、降级并可见、致命上抛”之一，取消不被吞。
- 原子写/数据库事务具有提交或回滚终态；故障注入后原数据仍可读或进入明确恢复流程。
- 不新增无界 `readBytes()`、整文件复制/解析、无限重试、无界协程/队列；导入和媒体读取继续使用固定块流和既有配额。
- SAF 取消、内存回收、UI_HIDDEN、权限拒绝等既有回归用例不退化。

### OBS-P5：业务插件端到端操作闭环

**依赖**：OBS-P4。按插件/功能分别交付。

**第一顺位 `plugin-vocab`**
- 重点路径：`plugins/plugin-vocab/src/main/kotlin/dev/planetarium/sky/plugin/vocab/core/ApkgImportOps.kt`、`ApkgExportOps.kt`、`FileImportOps.kt`、`ImportExportOps.kt`、`LearnOps.kt`、`ReviewOps.kt`、`VocabService.kt`、对应 `compat/` 与 `ui/` 调用点。
- 导入/导出各自生成 trace；阶段至少区分文件选取、检查、解析、数据提交、媒体处理、清理、输出。用户取消、格式拒绝、大小/条目/压缩比超限、部分导入、提交失败均有不同结果码。
- 学习/复习围绕一次答题/评分生成 operation；FSRS 更新、日志追加、会话检查点若处于同一事务，统一表达其原子提交结果；不得把正确答案、卡片正文或用户输入写入日志。

**随后其他活动插件**
- `plugins/plugin-audio/.../AudioPlugin.kt`：请求入队、抢占、播放、取消、完成/失败及 request ID 与上游 trace 关联。
- `plugins/plugin-connections/.../ConnectionsPlugin.kt`：配置修改、用户连线、管道投递失败/成功和持久化结果。
- `plugin-sample` 只更新为示例配方，不得当成运行时主路径；`_isolated/plugin-variables` 只作为历史/隔离代码，不接回编译或依赖图。

**验收**
- 每个业务顶层操作在任何返回路径有唯一终态，UI 状态由该结果驱动，不由散落的日志字符串推断。
- `.apkg` 与词表失败注入后，数据库无半提交；失败报告能指向稳定阶段/错误码；临时数据清理不覆盖原始异常或取消。
- 音频和管道跨模块仍能关联同一 trace，但不会跨插件会话泄露旧 trace/句柄。
- 所有成功路径不产生重复终态；错误路径不重复弹窗、不重复提交。

### OBS-P6：统一用户反馈、诊断查看和导出

**依赖**：OBS-P2 至 OBS-P5 至少完成一个端到端业务切片后开始。

**修改范围**
- `app/ui/SecurityCenterAndRecoveryScreens.kt`：查看/导出运行日志、用户确认、导出失败反馈。
- `app/ui/ReliabilityAndBackupComponents.kt`：崩溃账本、插件隔离原因、运行日志摘要和恢复入口。
- `app/ui/DiagnosticsAndBackgroundGuideScreens.kt`：兼容性报告与诊断动作。
- `app/MainActivity.kt`、`app/ui/PluginHostScreen.kt`、`plugins/plugin-vocab/.../ui/`：由操作结果呈现加载、成功、失败、取消、部分完成和下一步建议。
- `app/shell/PlanetariumWebShell.kt` 与 `app/src/main/shell-assets/planetarium/bridge/host-bridge.js`：只把宿主自有、schema 校验且限长的 UI 错误摘要送入受限诊断流；不将插件 WebView console/堆栈直接桥接给宿主，不新增 JS 任意调用能力。

**验收**
- 操作失败时用户能看到“哪一步失败、数据是否已提交、可否重试、下一步做什么”；正常取消不会显示红色系统故障。
- 诊断 UI 可按 traceId 过滤一项操作，并呈现有序阶段及终态；文件名、业务正文、token、内部堆栈不展示给普通用户。
- 日志导出仍需用户确认；导出含 trace/event 键、过滤敏感字段、声明记录可能不完整；共享/SAF 导出失败有可见反馈。
- App 在无日志、日志损坏、队列丢弃、崩溃账本不可读时显示“诊断数据不完整/不可用”，不显示误导性的“无异常”。

### OBS-P7：安全、存储边界、性能与模块拓扑专项修整

**依赖**：OBS-P0 风险矩阵；实现上可与 P3–P6 分支交错，但任何 High/Critical 安全修复优先于业务功能扩展。

**检查项与执行顺序**
1. **内存与越界**：对 P0 清单中的外部输入逐个确认长度/条目数/解压总量/膨胀比/整数溢出/数组边界；未知长度文件采用流式处理和硬配额；任何乘法、偏移、长度累加先用溢出安全校验。错误必须发生在分配/写入前。
2. **存储与路径**：检查规范化路径和 sandbox root 包含关系、防 Zip Slip/符号链接逃逸、私有目录和备份排除、原子写/rollback/目录 fsync、数据库 WAL/快照一致性。日志目录专门验证不可被插件直接读取或覆盖。
3. **资源生命周期**：流/FD/数据库句柄/WebView/音频解码池/协程订阅必须存在成对释放；取消、异常、插件 deactivate/quarantine 三条路径逐一测泄漏。
4. **性能测量**：以固定测试数据测 Store enqueue P50/P95/P99、磁盘写入延迟、导入吞吐、内存峰值、数据库事务时间、Compose 重组/主线程帧超时；先保存基线，再优化实测热点。无基线不得以“性能提升”结案。
5. **拓扑审查**：以 Gradle project dependency 和实际 import 为依据绘制依赖图；`plugin-api` 不依赖 Android/能力实现，`kernel` 不承载文件/平台出口实现，`app` 只做组装和 UI，业务代码留在插件。新增跨模块引用必须先解释不能使用现有 capability/API 的原因。
6. **构建门禁**：新增必要的静态规则/回归测试，覆盖日志敏感字段、禁止网络、日志大小上限、敏感文件备份和插件禁止 API；绝不关闭/放宽既有门禁。

**验收**
- 输入边界测试覆盖 0、1、上限-1、上限、上限+1、负数/非法编码、累加溢出、截断流、并发冲突和取消点。
- 路径穿越、恶意归档、符号链接、短写、断电窗口、数据库恢复、日志目录权限测试均通过。
- 相对同一设备/构建/数据集，所有已优化热点有 P50/P95/P99 与内存前后数据；不得以吞吐提升交换掉数据完整性、主线程流畅度或容量硬限制。
- 模块依赖无新环、插件无新增禁用 API，依赖图差异逐项说明。

### OBS-P8：全链路验收、交接与发版门禁

**依赖**：P0–P7 完成，安全 High/Critical 风险关闭。

**端到端必测清单**
1. 冷启动成功、初始化失败、连续失败进入安全模式、崩溃归因和日志/崩溃账本损坏。
2. 插件打开、迁移成功/失败、禁用/卸载、协程异常、自动隔离和恢复。
3. SAF 成功导入、用户取消、无权限、损坏包、超限包、进程中断及清理。
4. 数据库写入/事务中断、备份快照、恢复与版本降级拒绝。
5. 权限拒绝/永久拒绝、后台任务触发失败、通知关闭。
6. WebView/桥接输入异常、资源不存在、音频解码/焦点失败、管道接收端缺失。
7. 日志队列满、磁盘满、轮转失败、连续并发写入、用户查看与导出。

**全局发布门禁**
- 每个操作清单项都映射到自动化测试或明确的设备手工测试；失败项有事件 trace、稳定错误码、用户结果和对应代码指针。
- 扫描所有 `catch`/`runCatching`：每处要有结果策略和测试；不得有新增静默吞错。
- 所有事件都先脱敏/限长，再进入任一 sink；日志容量/线程/备份/离线约束全部通过。
- 执行仓库要求的文档治理、`check`、`deferredReport`、模块测试、Release 关键安全门禁和 Gitleaks；遵循 `docs/ops/BUILD_AND_VERIFY.md` 的单 JVM/串行构建限制。
- 真机测试覆盖至少一个受支持的 Android 设备环境；日志导出使用合成敏感数据验证无残留。
- 输出本阶段变更清单、失败注入记录、性能对比、未解决风险、回滚点和对应 commit SHA。未通过者不以“已修复”结案。

## 3. “综合串联日志”实施方法与核对表

以“词卡 `.apkg` 导入”作为第一个端到端样板，其他能力复制经过验证的模式，不复制实现细节：

```text
UI 选择“导入”
  traceId=T1 / operationId=O1 / operationCode=vocab.apkg.import
  ├─ document.pick       O1.1 → success | user_cancel | permission_error
  ├─ archive.preflight    O1.2 → success | invalid_archive | quota_exceeded
  ├─ archive.parse        O1.3 → success | unsupported_schema | corrupt_input
  ├─ db.commit            O1.4 → success | transaction_failed
  ├─ media.commit         O1.5 → success | media_write_failed
  └─ cleanup              O1.6 → success | cleanup_pending

一次 O1 只发一个最终结果；每个阶段用同一个 T1 和父子 ID；UI 消费返回的 ImportResult 并显示结果；日志按 T1 过滤可还原阶段。
```

具体落地顺序：
1. 从 UI handler 入口生成 `TraceContext`；生成与导入业务内容无关的随机 traceId。
2. 业务协调层创建 operationId，将上下文显式传给 `ApkgImportOps`，再传给每个 I/O 子步骤；禁止在子层重新生成新的 trace。
3. 每个子步骤记录 `STARTED`，仅在结果确定处记录 `SUCCEEDED/FAILED/CANCELLED`；同一异常只在最接近责任边界处编码一次，调用层只补充操作终态。
4. 解析层返回有限类型结果，不把原始异常 message/路径作为稳定 API；UI 将结果映射为面向用户的摘要和下一步。
5. Store 脱敏/限长/排队；诊断页按 traceId 聚合。即使日志写入失败，业务结果仍按真实存储提交状态显示，并报告诊断通道降级。
6. 故障注入覆盖每个箭头/阶段；确认事务回滚、临时数据清理、取消语义及同一 T1 下的阶段顺序。
7. 样板验收后，把模式迁移到备份、SAF、音频和插件生命周期；每迁移一个切片就运行相应回归，不允许一次性全仓替换。

## 4. 首轮实施顺序与停止条件

```text
OBS-P0（历史+覆盖矩阵，无代码）
  → OBS-P1（事件/错误契约与兼容方案）
  → OBS-P2（Store/脱敏/限长/有界队列）
  → OBS-P3（启动/内核/加载器）
  → OBS-P4（按能力拆片）
  → OBS-P5（词卡先行，再音频/连接）
  → OBS-P6（用户反馈与诊断 UI）
  → OBS-P7（全量安全/性能/拓扑审计与测量优化）
  → OBS-P8（E2E/真机/发版）
```

- P0 未交付覆盖矩阵，不得开始“补日志”。
- P1 未完成 API/外置插件兼容审查，不得改 `plugin-api`；核心模块改动须在阶段 PR 描述中明确范围与回滚方式。
- P2 的 Store 限额、错误处理和存储故障测试未通过，不得扩散埋点。
- 任一阶段失败，停止后续依赖阶段；修复或回滚该原子切片后重新验收。
- 任何安全 High/Critical 风险、静默数据损坏、崩溃报告敏感信息泄漏，立即停止功能/性能工作，先关闭风险。
- 速度优化必须有测量基线；拓扑调整必须有依赖图；安全修复必须有边界测试；没有这些证据的改动不得标为完成。
