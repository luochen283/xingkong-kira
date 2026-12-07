# kira 插件开发指南（当前源码交接版）

本指南针对本仓库当前的**编译期插件**：插件随应用一起编译、由宿主管理，不是可下载或运行时加载的第三方插件。先读根目录 `AGENTS.md`、`docs/PLAN.md` 的第 0、2、13–14 节，再读本文与 `docs/HANDOFF.md`。历史文档描述的是当时的设计或阶段结果；若与实现、最新交接记录冲突，先核查源码和用户决策，不要据此自行修改安全红线。

## 1. 架构和职责

- `:plugin-api` 是插件可用的契约；`PluginContext` 是能力入口，不能取得原始 Activity、Android Context、WebView 或任意文件路径。
- `:kernel` 管理插件生命周期、路由、作用域、服务和显式连线；`:capabilities:*` 实现存储、权限、调度等能力；`:app` 是装配根和票面承载。普通业务插件只改自己的 `plugins/plugin-<id>/`，只依赖 `:plugin-api`；新增全局契约或第三方库必须先提案并获用户批准。
- `variables` 是默认启用、无 UI 的变量服务：按调用者隔离命名空间，默认没有业务数据、预置货币和旧版业务端口。`connections` 是默认启用的联票配置工具，用户显式建立连接；两者均可停用或卸载。
- `sample` 是框架开发示例，**只编入 Debug，不编入 Release**；Debug 的 M1/M5 诊断入口不是正式业务。源码保留示例和测试，不代表 Release 含它们。
- 主票容纳交互控制，联票容纳完整功能/管理页；普通插件不改壳层、不增加悬浮按钮。当前 Release 没有真正的主票业务插件，空态是预期情况。不要声称 Android 真机 UI 已验收。

## 2. 准备和创建

仓库需要 JDK、Android SDK、Gradle Wrapper，以及能取得 `gradle/libs.versions.toml` 所列依赖的构建环境。版本和具体 SDK 以仓库配置为准；解压源码后自行配置本机 `ANDROID_HOME`/`ANDROID_SDK_ROOT` 或 `local.properties`。`local.properties`、构建缓存和密钥不随源码包分发。网络是**构建时**可能需要的，与应用本身 D-01 不联网是两回事。

```bash
chmod +x gradlew                     # 如解压工具没有保留执行权限
./gradlew newPlugin -Pid=habit_note -PdisplayName="观星手记"
```

ID 匹配 `^[a-z][a-z0-9_]{2,31}$`；同名目录已存在时任务拒绝覆盖。任务生成 `plugins/plugin-habit_note/` 的 Gradle 配置、AndroidManifest、空资源清单、Kotlin 类和测试。下次 Gradle 配置时 `settings.gradle.kts` 自动发现该目录，宿主按描述符生成 PluginIndex。**当前示例脚手架将入口默认指向主票**；完整功能页须显式指定 `SUB_TICKET`。普通插件默认关闭，用户启用后才可使用。不要为了创建插件手工编辑 app、kernel 或其他插件。

`plugins/plugin-habit_note/build.gradle.kts` 的基本形态：

```kotlin
plugins { id("mk.plugin") }

kernelPlugin {
    id.set("habit_note")
    displayName.set("观星手记")
    dataVersion.set(1)
    sensitive.set(false)
    defaultEnabled.set(false) // 仅经用户指定的内置默认模块设为 true
    background.set(BackgroundPolicy.None)
    // permissions(Permission.POST_NOTIFICATIONS) // 同时在插件 manifest 声明
}
```

DSL 与插件 manifest 的权限声明必须一致；插件不能自行声明 activity、service、receiver、provider。资源上限配置见 `build-logic/asset-spec.toml`，申请单插件例外须先获得用户许可并填写理由。不要增加未经批准的第三方生产依赖。

## 3. 生命周期与页面

`register(registry)` 同步、轻量、无 I/O，只声明自己的路由、入口、端口、任务等。`activate(context)` 按需取得会话能力；`deactivate()` 用于释放资源，但系统杀进程时**不保证调用**，用户数据必须在操作发生时持久化。停用、隔离、卸载或数据锁定后需正确处理不可用，不能保留旧会话引用当作永久有效。

以下片段放在生成的 `register` 内（类与 import 以生成骨架为准）：

```kotlin
registry.registerHomeEntry(
    HomeEntrySpec(
        title = "观星手记",
        subtitle = "记录自己的观察",
        routePath = "main",
        target = PluginSurfaceTarget.SUB_TICKET,
    )
)
registry.registerScreen("main") { screen ->
    // Compose 内容；通过 screen.pluginContext 获取本插件能力。
    // 内部路由可用 screen.navigateTo(PluginRoute(screen.pluginId, "detail"))，
    // 返回使用 screen.navigateBack()；目标路径须先 registerScreen。
}
```

入口、`registerScreen` 路径需对应；界面采用清晰中文与适合窄屏、大字体的布局，不假设颜色和点击区域。敏感页面走现有宿主解锁流程，不绕过路由或自己控制 WebView。不要修改 `styles.css`、`subticket-template/*` 的票面视觉。主票/联票桥仅是承载方案，真实 WebView、Compose、手势和键盘表现需要设备验收。

## 4. 变量服务：数据和行为边界

消费者在活跃会话的协程中使用 `context.services.findVariableService()`；宿主负责绑定真实调用者和按需唤醒提供者。不向后端冒充插件 ID，不把 null、`Unavailable`、`Busy`、`Rejected` 等当成功；限流时应退避而不是忙等。旧引用可能因任一会话终止而失效，需要重新获取。

```kotlin
// 示例片段：假设当前插件 id 为 habit_note。
val variables = context.services.findVariableService()
if (variables != null) {
    val result = variables.dispatch(
        VariableAction.Register("habit_note.observation_count", VariableValue.Whole(0))
    )
    when (result) {
        is VariableResult.Success -> { /* 使用 result.record 与 result.changed */ }
        is VariableResult.Rejected -> { /* 按 result.reason 处理冲突、类型或权限错误 */ }
        VariableResult.Busy -> { /* 显示繁忙，稍后有界重试 */ }
        VariableResult.Unavailable, VariableResult.Reentrant -> { /* 停止操作并提示 */ }
    }
}
```

变量键使用自己的插件命名空间；每个变量先注册，类型与所有权受校验。具体契约见 `plugin-api/.../VariableService.kt`，实际键规则见 `plugins/plugin-variables/.../VariableStateEngine.kt`。`readSnapshot` / `dispatchBatch` 支持 1–64 个不同键的一致快照及原子批次；可带全局 revision 进行乐观校验。`observeSnapshot` 是可能合并中间值的**最新状态**，不是可靠事件日志。`runEffect` 在锁外计算再做版本校验，外部副作用与数据库提交不构成单一事务；有界链逐阶段提交，失败不会回滚已提交前缀。不可承诺 exactly-once、整链原子、自动依赖图或自动重试；跨插件变量授权尚未开放。完整语义以接口注释及 `docs/HANDOFF.md` 为准。

升级注意：从旧业务版 variables 到 dataVersion 2 时，旧业务表/KV/媒体保留，但**不会自动导入**新变量存储；旧端口不再声明，旧连线保留而可能不可用。真实设备升级、旧数据迁移和真实 SQLCipher 尚未完整验收，不能通过卸载来解决签名或升级问题。

## 5. 连接管道：不把别人的插件写死

插件只定义自己的 `OutputPortSpec` / `InputPortSpec`，由用户通过连接配置工具显式创建连线。无连线时插件仍应独立工作。下面是放在 `register` 中的示意片段：

```kotlin
registry.registerOutputPort(
    OutputPortSpec(
        portId = "completed",
        displayName = "完成记录",
        fields = listOf(PortFieldSpec("count", "数量", PortFieldType.INT, required = true)),
    )
)
```

实际发生业务事件时，在活跃会话协程里调用 `context.pipes.emit("completed", mapOf("count" to PipeValue.IntVal(1)))`；读取 `PipeDeliveryReceipt` 而不是假设对方一定存在或成功。接收端使用 `registerInputPort` 和 `PluginPortHandler`，核对必填字段、类型和值，必要时先持久化再返回。`Pipeline.kt` 是端口与回执的权威定义。连接工具支持映射、常量、启停和删除；缺失端点的连线保留。连接配置能力只授予指定内置工具，并非所有插件可任意改用户连线。事件总线、服务与管道各有不同语义；不要把全局广播当作用户显式连线，也不要假设自动回滚、可靠投递或全链 exactly-once。

## 6. 存储、权限、资源与后台

- `context.kv` 用于少量私有键值；`context.storage.writeAtomic` 用于受限私有文件；`context.database.inTransaction { ... }` 用于插件私有 SQL 事务。不要直接用 `File`、SharedPreferences 或系统数据库。变化发生时保存，故障后不要把超时当作已回滚。
- 提升 `dataVersion` 前设计、测试迁移和故障恢复；实现 `migrateData(fromVersion, toVersion, context)`，不得假定用户旧数据可丢弃。变量服务的旧版迁移限制见上节。
- 权限通过 `context.permissions.status/request` 获取，必须分别处理 `GRANTED`、`PARTIAL`、`DENIED`、`PERMANENTLY_DENIED`；声明与插件 manifest 对齐。用 `context.device` 查询能力，禁止机型/品牌分支。
- 优先使用 `default-assets/CATALOG.md` 中 `SysAsset`。插件自带文件放 `src/main/plugin-assets/`，逐项在 `assets.yaml` 登记来源和许可；使用 `context.assets` 和 `context.mediaStore`，具体方法参看 `AssetsAndMedia.kt`。不要绕过资源预算。
- 任务使用 `context.scheduler` 并在 registry 注册处理器；按 DSL 选择 `None`、`Deferrable`、`Exact`，实际系统调度有延迟/降级，不能承诺精确触发。`ShortForeground`、网络、音频等延后或预留功能以 `docs/PLAN.md` 的 D-01..D-06 为准，不擅自实现或放宽检查。

## 7. 测试与交付前检查

生成骨架已有 `FakePluginRegistry` 和 `FakePluginContext` 单测；参考 `plugins/plugin-connections/src/test/` 和 `plugins/plugin-variables/src/test/`。应覆盖注册/路由、数据与出错分支、四态权限（如适用）、停用、重复操作、连接缺失和迁移。Fake 不代表真实 SQLCipher、Android 权限或设备 UI。

```bash
./gradlew :plugins:plugin-habit_note:testDebugUnitTest
./gradlew :plugins:plugin-habit_note:checkPluginManifestPermissions \
  :plugins:plugin-habit_note:checkDebugPluginForbiddenApis
./gradlew check deferredReport
node app/src/test/js/main-ticket-bridge.test.js
node app/src/test/js/sub-ticket-bridge.test.js
python3 -m unittest discover -s scripts/tests -v
```

上面是后续开发建议，不代表本次源码包已经执行了全部检查。低内存分阶段命令可参考 `AGENTS.md`，但其示例子集不能自动等同完整 `check`；记录实际执行结果。发布签名及 APK 门禁见 `docs/RELEASE.md`，不可向 AI 或仓库提供签名密钥。发布包检查不替代真机验收、原签名兼容或数据迁移验证。

## 8. 进一步阅读

- 当前状态、实际验证和后续交接：`docs/HANDOFF.md`。
- 用户需求和延后项：`docs/PLAN.md`；开发红线：`AGENTS.md`。
- API 原文：`plugin-api/src/main/kotlin/dev/planetarium/sky/pluginapi/`。
- 连接、变量的真实实现和测试：`plugins/plugin-connections/`、`plugins/plugin-variables/`；宿主管理及作用域：`kernel/`。
- 历史方案 `docs/FRAMEWORK_WRAPUP_AND_OPENNESS.md`、`docs/VARIABLE_FRAMEWORK_PLAN.md` 只作背景，其中旧变量业务端口、承诺和阶段状态可能已过期。
