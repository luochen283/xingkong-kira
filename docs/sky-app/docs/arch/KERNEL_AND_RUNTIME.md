---
doc_id: KIRA-ARCH-KERNEL
title: 微内核、7态插件状态机、内存回收与跨模块管道架构
status: Mixed
owner_scope: arch
normative: true
last_verified: 2026-12-07
baseline_ref: sky-app@5d9097d+20261207-worktree
---

# 微内核、插件生命周期与跨模块管道架构

> **职责边界**：本文档为 `:kernel`、`:kernel:compat`、`:plugin-api`（核心契约）及 `:app` 启动装配层（`SkyKernelBootstrap`）的唯一架构权威参考。

---

## 1. 模块依赖拓扑与纯化微内核 `[As-Built]`

自 `v0.7.1`（参见 [`ADR-001`](../adr/ADR-001-app-rename-and-bootstrap-relocation.md)）起，仓库严格执行**微内核零业务/零能力实现耦合**：

```text
:app (宿主壳层 + SkyKernelBootstrap 唯一装配根)
 ├── :kernel (纯状态机、路由、崩溃归因、管道代理、备份编排；零 Android UI/能力实现耦合)
 │    ├── :plugin-api
 │    └── :kernel:compat (设备能力探测、OEM 设置回退表)
 ├── :plugin-loader (.skypkg 静态校验、TOFU 锚点、DexClassLoader 扫描)
 ├── :capabilities:{security,storage,permission,media,scheduler,notify,network}
 ├── :default-assets (SysAsset 公共资源库)
 └── :plugins:plugin-* (编译期自动发现模块，仅允许依赖 :plugin-api)
```

### 硬性依赖门禁（`build-logic` 编译期强校验）
- `:plugins:*` 的生产配置（`implementation` / `api` / `compileOnly`）**仅允许**依赖 `:plugin-api`；引入任何第三方运行时库或其他模块立即触发构建失败（`testImplementation` 允许纯测试库如 `sqlite-jdbc`）。
- `:kernel` 通过 `PluginCapabilityProvider` 纯接口获取加密存储、权限、媒体、音频和文档桥，不直接引用 `:capabilities:*` 实现类。
- **组合根一致性要求 `[Approved-Target: PKG-EXT-P1]`**：`SkyApplication` 与 `MainActivity`（含进出安全模式 `forceRecreate` 路径）必须共用同一个插件条目构造函数（统一拼接 `PluginIndex.entries + DebugPluginEntries + ExternalPluginSource.scan(...)`），防止切换安全模式时外部 `.skypkg` 插件从列表中丢失。

---

## 2. 冷启动链路与防阻塞护盾 `[As-Built]`

针对 `HUAWEI Mate 40 Pro`（HarmonyOS 4.2）实机排查出的冷启动隐患（详见 [`DEVICE_COMPAT_MATRIX.md`](../ops/DEVICE_COMPAT_MATRIX.md)），启动链路遵循以下不变量：

1. **显式编译期序列化器门禁**：`:app` 与 `:kernel` 均强制挂载 `kotlin.serialization` 插件，并由 `CheckKotlinxSerializersTask` 在编译期和 R8 后字节码中验证全部 `@Serializable` DTO 均生成了 `$$serializer`，严禁依赖反射回退。
2. **Keystore 单次幂等快路径**：`EnvelopeKeyManager.initializeAndVerify(forceRecheck = false)` 在同一进程内已处于 `Healthy` 状态时 `O(1)` 直接返回，避免在主线程重复触发鸿蒙 `keystore2/HUKS` Binder IPC；仅在 `master_canary.bin` 异常或进入恢复模式时才执行递归文件清点。
3. **异步临时文件清扫**：`performStartupTmpCleanup()`（含加密存储 `.tmp` 与 `AudioPlayerHub` 音频临时文件）统一在进程冷启动时投递到 `Dispatchers.IO` 单次异步执行，零阻塞首帧。
4. **分级启动护盾（`SkyStartupCrashShield`）**：记录冷启动阶段标记；若连续启动异常，自动拉起脱敏诊断面板与安全模式（Safe Mode），安全模式下仅读取 `PluginIndex` 静态元数据，不实例化任何插件类，且保留冷备导出能力。

---

## 3. 七态插件生命周期状态机 `[As-Built]`

插件由 `PluginManager` 与 `PluginStateMachine` 统一托管，共包含 **7 个标准状态**（参见 [`ADR-002`](../adr/ADR-002-plugin-uninstalled-state-and-control-ledger.md)）：

| 状态 (`PluginState`) | 含义与触发条件 | 持久化位置 |
|---|---|---|
| `REGISTERED` | 启动扫描通过且已开启，已完成 `register(registry)`（耗时须 `≤ 5 ms`，零 IO），尚未激活 | 内存运行态 |
| `ACTIVE` | 用户进入该插件路由、或收到已连线的管道数据包/后台调度回调，已注入 `PluginContext` 与独立 `SupervisorJob` | 内存运行态 |
| `DISABLED` | 用户手动停用，或 `defaultEnabled = false` 的扩展插件首次安装默认态；不出现在首页/副票入口 | `plugin_control_state.json` (`disabledIds`) |
| `UNINSTALLED` | 用户在「插件管理」中卸载该插件（内置模块亦可逻辑卸载并可选抹除私有加密目录，随时可一键重装恢复） | `plugin_control_state.json` (`uninstalledIds`) |
| `QUARANTINED` | 插件协程/页面连续未捕获异常达到阈值，被崩溃归因器（按包名前缀 `dev.planetarium.sky.plugin.<id>`）自动隔离 | `plugin_control_state.json` (`quarantinedIds`) |
| `DATA_LOCKED` | 插件代码声明的 `dataVersion` **低于**本地加密库已落盘的数据版本（防降级损坏数据），拒绝激活但完整保留密文 | 数据库元表比对 |
| `SAFE_MODE_SKIPPED` | 宿主处于安全模式排障态，跳过全部业务插件加载 | 安全模式会话态 |

### 核心生存铁律
- **`deactivate()` 不保证执行**：Android/HarmonyOS 随时可能直接 `kill` 后台进程。所有业务状态变更（如词卡评分、变量加减、会话进度）必须在事件发生当下通过 `database.inTransaction` 或 `kv` 原子落盘。
- **控制账本恢复模式可读**：`filesDir/kernel/plugin_control_state.json` 采用 `AtomicFileIo` 原子读写，即使在 Keystore 失效进入恢复模式时也可正常读写，保证用户随时能停用故障模块。

---

## 4. 内存压力分级回收策略（`onTrimMemory`） `[As-Built]`

> **血泪教训（2026-12-06 根因修复，见 [`ADR-004`](../adr/ADR-004-saf-document-bridge-and-trim-memory-policy.md)）**：当插件拉起系统文件选择器（SAF `DocumentsUI`）或系统权限弹窗遮挡宿主 `MainActivity` 时，系统立即下发 `ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN (level = 20)`。早期代码将 `level >= 20` 误判为内存高压并强行 `deactivate` 当前可见插件，导致 `pluginScope` 被取消、`pickAndImport()` 静默抛 `CancellationException` 中断，同时误清空活跃 WebView！

现行强制分级契约（`PluginManager` + `MainActivity` + `MemoryReclaimPolicy`）：

| `onTrimMemory(level)` 档位 | 内核对非可见空闲插件的动作 | 内核对**当前前台可见插件**的动作 | WebView 池回收动作 |
|---|---|---|---|
| `5 / 10` (`RUNNING_MODERATE / LOW`) | 转发 `onMemoryPressure(level)` 并停用后台空闲插件 | 仅转发 `onMemoryPressure`，**保持 `ACTIVE`** | 仅清理缓存与空闲槽位 |
| **`20` (`TRIM_MEMORY_UI_HIDDEN`)** | 转发 `onMemoryPressure(20)` 并停用非当前可见插件 | **严禁停用！必须保持 `ACTIVE` 与 `pluginScope` 存活**（保障跨 Activity 的 SAF 导入/导出完成） | 仅释放空闲实例，**严禁销毁正挂载的活跃 WebView**（`liveGeneration` 保护） |
| **`15` (`RUNNING_CRITICAL`) 或 `>= 40` (`BACKGROUND / MODERATE / COMPLETE`)** | 全部强制停用（`forceAll = true`） | 全部强制停用（真实系统内存危急或深入后台队列） | 递增 `liveGeneration` 并全量释放池化实例 |
| 空闲超时（离开插件页 `> 5 min`） | `scheduleIdleDeactivation` 自动停用回收 | 不适用（仅针对已离开前台的插件） | 随插件停用归还池 |

---

## 5. 跨模块通信双轨现状：Event-Pipe v2 与 `VariableService` 演进 `[Mixed]`

### 5.1 `[As-Built]` 当前工作树已就位的统一响应式管道（Event-Pipe v2）
`plugin-api/Pipeline.kt`、`BlobContracts.kt` 与 `kernel/KernelPipelineBroker.kt` 已在 `2026-12-06` 工作树升级为 **Event-Pipe v2**：
- **双通道语义（`PipeChannelKind`）**：
  - `EVENT`：离散事件包投递（如「学会一个词」「完成一次专注」），支持 `fieldMapping` 与 `staticBindings` 静态参数注入。
  - `STATE_SIGNAL`：粘性最新状态信号流（`StateFlow` 语义，经 `context.pipes.observeStateSignal(portId)` 订阅）。
- **零堆拷贝二进制流（`PipeValue.BlobRef` + `PluginBlobBroker`）**：
  - 内联 `PipePacket.payload` 严格限制在 `≤ 256 KiB`；
  - 音频/大二进制严禁 Base64 编码塞入文本字段，改由源插件调用 `context.blobs.mintStorageBlob(relativePath, mimeType, ttlMs)` 签发绑定当前激活周期（epoch）与 TTL（默认 60s，上限 10min）的一次性能力令牌 `BlobRef`，接收方通过 `openBlobStream(token)` 直接流式解密读取，磁盘零明文临时文件；源插件停用/卸载时 `O(1)` 立即吊销。
- **可选协议默认接收槽（`protocolId` + `isDefaultSystemSink`）**：
  - 如 `PluginPipeProtocols.AUDIO_PLAY_V1 ("sky.audio.play.v1")`：当上游输出口未由用户手动连线时，自动回退投递给声明了相同 `protocolId` 且 `isDefaultSystemSink = true` 的内置无头 `plugin-audio`；一旦用户手动连线则以用户连线为准。
- **防环与故障隔离**：内置最大跳数保护（`SKIPPED_CYCLE_GUARD`）与下游异常吞吐隔离（`FAILED_TARGET_ERROR` 写入回执，绝不向上游抛异常崩溃）。

### 5.2 `[As-Built -> Approved-Target]` `VariableService` 解耦迁移说明（`DEC-01` / `REF-P1`）
- **`[As-Built]` 过渡态**：当前工作树中 `:plugin-api` 仍保留了早期 `VAR-M0..M5` 引入的 `VariableService.kt`（通过 `context.services` 查询），且 `plugins/plugin-variables` 与 `plugins/_isolated/plugin-variables` 在工作树中并存，`plugin-vocab/ext/` 仍带有可选的变量写入桥接。
- **`[Approved-Target]` 已拍板目标（见 [`ADR-003`](../adr/ADR-003-inter-plugin-decoupling-and-event-pipe-v2.md)）**：
  1. **严禁任何新插件或新代码调用 `VariableService`！** `:plugin-api` 只保留纯粹领域无关的微内核契约。
  2. 执行 `REF-P1` 收尾时，从 `:plugin-api` 与 `:kernel` 彻底移除 `VariableService` / `VariableServiceAdapter`，清理 `plugins/` 与 `_isolated/` 的重复副本；所有跨插件激励/计数统一经 `PluginContext.pipes`（`EVENT` / `STATE_SIGNAL`）由用户显式连线驱动。
