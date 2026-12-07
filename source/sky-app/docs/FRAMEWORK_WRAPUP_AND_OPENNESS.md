# kira 框架收尾优化、两层抽象升级与更改后计划（v0.7.1）

> 本文档完整记录第一阶段（框架收尾 + 抽象开放性升级 + 改名为 `kira`）的全部代码裁切、整理合并、两层架构改造细节及其设计理由，供在进入第二阶段（开发首个内置默认插件：`变量与物品框架`）前逐项验证框架稳定性、前端表现、安全性与代码逻辑。

---

## 一、应用重命名（`kira`）

| 位置 | 变更内容 | 说明 |
|---|---|---|
| `app/src/main/res/values/strings.xml` | `app_name` 由 `星空票券` 改为 `kira` | 桌面启动器图标与系统应用详情显示名称更新为 `kira` |
| `app/src/main/kotlin/dev/planetarium/sky/MainActivity.kt` | 应用锁提示标题更新为 `解锁 kira` / `kira 应用锁已保护` | 全局生物识别与锁屏验证标题统一为新名称 |
| `kernel/src/main/kotlin/dev/planetarium/sky/kernel/SkyStartupCrashShield.kt` | 崩溃诊断报告头更新为 `=== kira (dev.planetarium.sky) ... ===` | 诊断导出文本与日志导出文件名（`kira.log`）同步对齐 |
| `app/build.gradle.kts` | `versionCode = 11`，`versionName = "0.7.1-kira"` | 保持 `applicationId = "dev.planetarium.sky"` 不变，确保本地密钥与覆盖安装兼容 |

> **前端零改动保证**：`planetarium/` 与 `app/src/main/shell-assets/planetarium/` 下的全部 HTML/CSS/JS/SVG 文件 **0 行改动**，先前完成的清晰度确认按钮与降低后的流星频率保持 100% 原样。

---

## 二、优化步骤与整理步骤：冗余裁切、残留清理与标准排序

### 1. 删除功能迭代遗留的死代码与孤立文件

| 清理项 | 原始来源 | 裁切/处理动作 | 理由 |
|---|---|---|---|
| `plugins/plugin-sample/.../SamplePluginDescriptor.kt` | M0 早期手写描述类（已被编译期生成的 `GeneratedManifest.META` 替代） | 直接删除文件 | 全仓零引用，保留会误导后续插件模板阅读 |
| `PlanetariumWebShell.kt` 中的 `/sys-assets/` 光栅化器与 `SkyKernelBootstrap.resolveDefaultAssetDrawableResId` | M4 临时番茄钟演示移除后残留的 WebView PNG 转换缓存 | 删除 `SYS_DRAWABLE_PATH_PREFIX`、`sysAssetPngCache`、`renderSystemDefaultDrawablePng` 及 `resolveDefaultAssetDrawableResId` | 全仓前端与插件零调用；且该函数曾导致 `:kernel` 被迫直接依赖 `:default-assets` |
| `PlanetariumWebShell.kt` 与 `MainActivity.kt` 中的 6 个旧 WebView 消息分支 | M0/M1 阶段在 HTML 页调试硬件探针与开关插件的旧桥接（现已全部迁入原生「隐私与高级设置」页） | 裁切 `REQUEST_DEVICE_PROBE`、`DEVICE_PROBE_REPORT`、`COPY_MARKDOWN_ROW`、`TOGGLE_PLUGIN_ENABLED`、`UNQUARANTINE_PLUGIN`、`ENTER_SAFE_MODE` 及其回调参数 | 缩减 WebView JS Bridge 暴露攻击面，仅保留壳层实际在用的 7 个受控窄动作 |
| `SkySecurityRuntime.registerMigrationStep` / `migrationSteps` | M3 旧外部迁移注册表（M6 起已升级为插件内聚的 `Plugin.migrateData`） | 移除冗余字典与注册函数，统一走 `Plugin.migrateData` + 热快照自动回滚 | 消除双轨迁移入口造成的语义歧义 |

### 2. 合并完全相同的重复逻辑

| 合并目标 | 原先分散位置 | 合并后单一权威实现 | 收益 |
|---|---|---|---|
| 纯 JVM 内存测试桩去重 | `kernel/.../PluginCapabilityProvider.kt` 内手写了 ~180 行匿名内存实现，与 `plugin-api/.../PluginTestHarness.kt` 的 `Fake*` 完全重复 | `InMemoryTestCapabilityProvider` 直接委托复用 `:plugin-api` 的 `FakePluginStorage` / `FakeKeyValueStore` / `FakeTaskScheduler` 等测试桩 | 裁切约 140 行重复代码，消除两套内存桩行为漂移风险，同时继续通过 WeakReference 零泄漏校验 |
| 清晰度档位归一化函数 | 在 `PluginControlStore.kt`、`MainActivity.kt`、`PlanetariumWebShell.kt`（2 处）重复写了 4 遍 `when (mode)` | 收敛为 `PluginControlStore.normalizeRenderQualityMode(mode)` 单一入口 | 规则单点维护 |
| 原生设置页剪贴板复制、FileProvider 只读导出分享、插件状态中文标签、字节格式化 | 分散重复于 `SecurityCenterAndRecoveryScreens.kt`、`DiagnosticsAndBackgroundGuideScreens.kt`、`ReliabilityAndBackupComponents.kt` | 提取共享工具文件 `app/.../ui/UiShareAndFormatHelpers.kt` | 消除 3 个 UI 文件中的重复样板代码，统一新增 `UNINSTALLED -> "已卸载"` 显示 |

### 3. 人类友好标准代码排序规范

本次涉及的核心文件统一整理为自上而下的四段式结构，便于人工走读与审查：
1. **常量、持久化 DTO 与公开数据契约**（文件顶部一眼看清输入输出结构）；
2. **核心类 / 顶层入口组件与状态字段**；
3. **对外生命周期转换与公开业务操作**（按「启动 -> 激活 -> 停用 -> 启停/卸载/重装 -> 异常隔离」顺序排列）；
4. **私有内部辅助函数**（置于文件底部，不干扰主干阅读）。

---

## 三、抽象思考：两层架构审视与参考 DeepSeek Harness 的开放性升级

### 视角 1：模块解耦层（消除 `:kernel` 对具体能力实现的反向耦合）

- **原先隐含的问题**：`:kernel/build.gradle.kts` 原本直接依赖了 `:capabilities:storage`、`:capabilities:permission`、`:capabilities:media`、`:capabilities:scheduler`、`:capabilities:notify`、`:capabilities:network`、`:default-assets` 共 **7 个具体实现模块**，原因仅仅是宿主装配器 `SkyKernelBootstrap.kt` 放在了 `:kernel` 目录内，且 `SkyStartupCrashShield` 反向调用了 `SkyKernelBootstrap`。这导致任何媒体/数据库/调度库的改动都会击穿微内核编译边界。
- **架构重构方案与理由**：
  1. 将宿主装配根 `SkyKernelBootstrap.kt` 迁入 `:app`（保留包名 `dev.planetarium.sky.kernel` 零破坏兼容），将 `executePluginMigrationWithRollback` 归位至其领域所属的 `:capabilities:storage`；
  2. `SkyStartupCrashShield` 改为通过轻量钩子（`onHealthyBootCommittedHook`、`crashLogSinkHook`）接收宿主注入，彻底消除向上的循环引用；
  3. **结果**：`:kernel` 生产代码依赖从 **9 个兄弟模块精简至仅 3 个**（`:plugin-api`、`:kernel:compat`、`:capabilities:security` 基础原子文件/脱敏工具），成为纯粹的生命周期、路由、事件、服务与管道调度微内核。

### 视角 2：整体抽象层（参照 DeepSeek Harness / Cordis 的两大开放性机制）

参照 **DeepSeek Harness (`dsh` / Cordis)**「一切皆插件、默认能力即默认挂载但可随时卸载替换、模块间通过显式声明端口与配置管线组合而非硬编码耦合」的设计哲学，补齐了原 `PLAN.md` 的两处高层抽象短板：

#### 开放性升级 A：默认插件默认开启、普通插件默认关闭、**所有插件均可卸载与重装**
1. **编译期声明（`kernelPlugin { defaultEnabled }`）**：
   - 普通插件默认 `defaultEnabled = false`：首次随包进入时自动处于 `DISABLED`（且冷启动 `bootstrap()` 直接跳过实例化，**0ms 开销**），仅在用户手动开启后启用，且用户的开启决定跨重启持久保留。
   - 内置默认插件（如第二阶段的「变量与物品框架」）显式声明 `defaultEnabled.set(true)`：首次启动默认开启（`REGISTERED`）。
2. **运行期卸载与重装状态机（`PluginState.UNINSTALLED`）**：
   - 新增第七态 `UNINSTALLED` 以及 `PluginManager.uninstallPlugin(pluginId, wipeData)` / `reinstallPlugin(pluginId)`：
   - **即使内置默认插件，用户也可随时卸载**：卸载后立即停用协程/任务/通知、注销服务与端口、从主界面壳层快照（`encodeKernelSnapshotJson`）彻底隐藏，且可选勾选「同时清除该模块保存在本地的加密数据」（调用 `KernelStorageCoordinator.wipePluginData` 擦除插件私有加密库、KV 与文件）。
   - **一键重新安装**：在「隐私与高级设置 -> 高级设置 -> 插件管理」底部的「已卸载模块」列表中点击「重新安装」，即可在 `< 5ms` 内恢复注册并重新投入使用。

#### 开放性升级 B：默认零耦合、**仅按用户显式指定建立连接的「模块连接管道流机制」**
1. **为什么原有的 `EventBus` / `ServiceLocator` 不够？**
   - `EventBus` 是全局广播（发布者一发，所有订阅同主题的模块都会被隐式触发，用户无法决定哪两个模块产生联动）；
   - `ServiceLocator` 需要调用方在代码里硬编码目标服务接口，使独立插件在语义上提前预设了对方的存在。
2. **新增一等公民管道流契约（`:plugin-api/.../Pipeline.kt` + `:kernel/.../KernelPipelineBroker.kt`）**：
   - **端口自描述声明**：每个模块在 `register(registry)` 中仅声明自己的本地输出端口 `OutputPortSpec`（例如专注模块声明 `session_done` 输出 `{minutes: INT}`）或本地输入端口 `InputPortSpec`（例如内置变量模块声明 `mutate_item` 接收 `{item_key: TEXT, delta: INT, reason: TEXT}`），**互不知晓对方存在**。
   - **默认零耦合**：运行期模块调用 `context.pipes.emit("session_done", payload)`。若用户未建立连线，内核 O(1) 直接返回空回执，不唤醒、不影响任何其他模块。
   - **用户显式连线（`PipelineWire`）**：仅当用户在设置页（或后续变量连线配置界面）显式建立 `源模块:输出端口 -> 目标模块:输入端口` 连线（支持字段映射 `fieldMapping` 与常量参数绑定 `staticBindings`，持久化于 `filesDir/kernel/pipeline_wires.json`）后，数据流才会按向导通，自动惰性唤醒目标模块并执行。
   - **故障隔离与防环保护**：
     - 下游模块抛异常仅归因于下游自身，绝不导致上游发送模块崩溃；
     - 下游模块被停用或**卸载**时，管道自动跳过并返回 `SKIPPED_TARGET_UNAVAILABLE`，上游模块无需任何改动照常独立运行；
     - 内置协程链路跳数上限（`MAX_PIPELINE_HOPS = 4`），自动阻断 `A -> B -> A` 环形连线死循环。

---

## 四、第一阶段收尾后的验证清单（供进入第二阶段前核验）

1. **稳定性与自动化门禁**：
   - 全量单元测试（含新增 `KernelOpennessPipelineAndUninstallTest` 覆盖默认启停记忆、内置插件卸载/清数据/重装、零耦合管道与防环测试）、`DeferredRegistryTest`、禁止 API 字节码扫描、Manifest 安全白名单、序列化器检查、16 KB 原生库对齐与 `lintVitalRelease` 全部通过。
2. **前端与壳层核验**：
   - 应用名已更新为 `kira`；星空票面前端零改动；被卸载的插件自动从壳层快照隐藏。
3. **安全与隔离核验**：
   - 无 `INTERNET` 权限、`allowBackup=false`、WebView 离线 CSP 与窄消息白名单收紧（裁掉 6 个历史冗余分支）、插件卸载勾选清除数据时完整擦除对应 SQLCipher/Tink 文件。
4. **第二阶段衔接就绪度**：
   - 内核已原生具备 `defaultEnabled.set(true)`（可卸载默认插件）与 `PluginPipeEndpoint` / `KernelPipelineBroker`（跨模块显式管道流），第二阶段开发「内置变量与物品框架」可直接作为纯 `:plugins:plugin-variables` 插件落地，**无需再改动内核**。
