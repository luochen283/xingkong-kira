# kira 插件开发套件 — 重构分析

**分析对象**：`AGENTS.md` · `docs/PLUGIN_DEV_GUIDE.md` · `plugins/plugin-sample` · `PluginTestHarness.kt` · `KernelPluginConventionPlugin.kt` · `PluginHostScreen.kt` 托管路径
**基线**：`sky-app` 0.8.0（`versionCode 13`）
**症状**：小模型按这套文件开发出的插件，真打包进去卡。
**状态**：分析稿。未修改云盘任何内容。

---

## 0. 结论先行

查下来是**两个互相独立的问题**，被同一个症状掩盖了：

| | 问题 | 归属 | 谁能修 |
|---|---|---|---|
| **A** | 插件屏幕**在框架侧就无法跳过重组** | 框架 bug | 只有你能修，插件作者无能为力 |
| **B** | 开发套件没有任何性能契约，小模型拿不到正确写法 | 文档/模板缺口 | 补模板 + 补门禁 |

**A 是主因。** 它在 `PluginManager.buildScreenContext()` + `PluginHostScreen.kt:484-488`，一共不到 10 行。
**不先修 A，B 怎么补都没用**——因为插件再怎么写对，宿主每帧都把它整个重算一遍。

---

# 第一部分：抽象颗粒度

## 1.1 开发套件的抽象分层现状

```
┌─ L1 契约层 ────────────────────────────────────────────┐
│  :plugin-api  16 文件 / 98.7 KB / ~90 个公开类型        │
│  Plugin · PluginContext · PluginRegistry · 各能力接口    │
│  评价：设计好，但对插件作者而言「全部平铺」，无分级        │
└────────────────────────────────────────────────────────┘
┌─ L2 构建约定层 ────────────────────────────────────────┐
│  mk.plugin（KernelPluginConventionPlugin 14.4 KB）      │
│  + KernelPluginExtension（kernelPlugin {} DSL 6.7 KB）  │
│  + 12 个检查 Task                                       │
│  评价：强。编译期 + 字节码双重拦截，是整套最可靠的部分     │
└────────────────────────────────────────────────────────┘
┌─ L3 样板层 ────────────────────────────────────────────┐
│  plugin-sample  4.9 KB  ← 唯一的「最小模板」             │
│  plugin-connections 14.9 KB ← 唯一带真实 UI 的参考       │
│  评价：弱。见 1.3                                        │
└────────────────────────────────────────────────────────┘
┌─ L4 测试夹具层 ────────────────────────────────────────┐
│  PluginTestHarness 36 KB（FakeRegistry/Context/DB/...）  │
│  评价：全内存 Map 实现，零延迟、零 IO                     │
└────────────────────────────────────────────────────────┘
┌─ L5 文档层 ────────────────────────────────────────────┐
│  AGENTS.md 8.2 KB（入口 + 8 条红线 + 提交清单）           │
│  PLUGIN_DEV_GUIDE.md 11.5 KB（8 节）                     │
│  PLAN.md 55.3 KB（要求读第 0/2/13-14 节）                │
│  FRAMEWORK_WRAPUP 11.3 KB + CATALOG 11.2 KB              │
│  评价：见 1.2                                            │
└────────────────────────────────────────────────────────┘
```

## 1.2 抽象问题一：必读清单对小模型是 97 KB 的前置负担

`AGENTS.md` 第 1 节要求「在编写或修改任何一行代码前，**必须按以下顺序阅读**」：

| 文件 | 字节 | ≈汉字 |
|---|---:|---:|
| `docs/PLAN.md` | 55,348 | 18,449 |
| `docs/FRAMEWORK_WRAPUP_AND_OPENNESS.md` | 11,340 | 3,780 |
| `docs/PLUGIN_DEV_GUIDE.md` | 11,506 | 3,835 |
| `default-assets/CATALOG.md` | 11,197 | 3,732 |
| `AGENTS.md` 自身 | 8,249 | 2,749 |
| **合计** | **97,640** | **32,546** |

而 `PLAN.md` 共 14 节，其中真正约束插件作者的只有第 2 节（未完工登记表）、第 7 节（资源）、第 8 节（后台）、第 13 节（已确认决策）——**不到三分之一**。其余是内核自身的安全模型、可靠性设计、构建检查清单、里程碑记录，插件作者读了也用不上，但会稀释注意力。

对大模型这是「上下文占用」。对小模型这是**致命的**：有效指令被噪声淹没，它会抓住最后读到的几条，前面的红线直接丢失。

**问题的本质不是文档写得差，是「内核设计文档」和「插件作者契约」被混成了一份必读清单。**

## 1.3 抽象问题二：样板层没有「有状态屏幕」这一档

`plugin-sample` 的 Compose 屏幕是**纯静态**的：

```kotlin
@Composable
private fun SampleTemplateScreen(screenCtx: PluginScreenContext) {
    Column(...) {
        Card(...) {
            Row(...) {
                PluginDefaultAvatar(displayName = manifest.displayName, ...)
                Column { Text(manifest.displayName); Text("用于插件结构参考...") }
                AssetImage(ref = ctx.assets.sys(SysAsset.Illustration.Empty), ...)
            }
        }
    }
}
```

零状态、零数据读取、零协程。

`PLUGIN_DEV_GUIDE.md` 第 3 节给的唯一示例是：

```kotlin
registry.registerScreen("main") { screen ->
    // Compose 内容；通过 screen.pluginContext 获取本插件能力。
}
```

**一行注释。**

于是一个小模型被要求「做一个观星手记，能记录和列出条目」时，它手上：
- 没有任何「怎么把 `context.database` 的数据搬进 Compose」的样例
- 没有任何「`LaunchedEffect` 该挂什么 key」的说明
- 没有任何「列表要不要分页 / 要不要 `key()`」的提示

它只能靠通用 Compose 常识瞎写。而通用常识里最常见的写法恰好是错的（见第二部分 2.3）。

**样板层缺的档位：**

| 档位 | 现状 | 需要 |
|---|---|---|
| 无状态展示 | ✅ `plugin-sample` | — |
| **读取型（列表/详情）** | ❌ 无 | **必须补** |
| **写入型（表单/增删改）** | ❌ 无 | **必须补** |
| 服务型（无 GUI） | ✅ `plugin-variables` | 但没被列进指南的参考 |
| 配置型（带 GUI 的基础设施） | ✅ `plugin-connections` | 只在第 7 节提了一句「参考测试」 |

## 1.4 抽象问题三：`PluginContext` 19 个成员平铺，没有分级

```kotlin
interface PluginContext {
    val pluginId; val manifest; val pluginScope
    val navigator; val eventBus; val services; val pipes; val logger
    val storage; val kv; val database; val permissions
    val clipboard; val fileShare; val device
    val assets; val mediaStore
    val scheduler; val notifications
    // + 4 个别名 scope/events/log/media
    // + 3 个 @Deferred: http / audio / rawAssets
}
```

对小模型而言，19 个同级成员 + 4 个别名 = **23 个入口，没有任何「先用哪个」的提示**。
`kv` 和 `storage` 和 `database` 三选一的判据，只在 `PLUGIN_DEV_GUIDE.md` 第 6 节的一行里：
「`context.kv` 用于少量私有键值；`context.storage.writeAtomic` 用于受限私有文件；`context.database.inTransaction` 用于插件私有 SQL 事务。」

这句话是对的，但它在第 6 节，而小模型写代码时在看第 3 节。

**别名反而是负担**：`scope`/`events`/`log`/`media` 四个别名让同一个能力有两个名字，小模型会在同一个文件里混用，审查时徒增噪声。

## 1.5 抽象层的改造方向

```
现在                              改造后
───────────────────────────       ──────────────────────────────────
AGENTS.md ──┐                     AGENTS.md（≤3 KB，只有红线和入口索引）
PLAN.md     │                        │
FRAMEWORK   ├─ 97 KB 全部必读        ├─ PLUGIN_CONTRACT.md（新建，≤8 KB）
GUIDE       │                        │    插件作者唯一必读
CATALOG   ──┘                        │    从 PLAN.md 抽出相关节，不复制粘贴，用引用
                                     │
                                     ├─ PLUGIN_RECIPES.md（新建）
                                     │    4 个档位的可编译样板，每个 ≤120 行
                                     │
                                     └─ PLAN.md 等 → 标注「内核维护者读，插件作者不必读」
```

**关键原则**：`PLAN.md` 第 0 节第 1 条说「本文件是需求的唯一来源」——这条不能破。
所以 `PLUGIN_CONTRACT.md` **不复制** `PLAN.md` 的内容，只做**索引 + 插件视角的摘要**，并显式标注「冲突以 PLAN.md 为准」。

---

# 第二部分：具体颗粒度

## 2.1 ⚠ 主因：插件屏幕在框架侧永远无法跳过重组

### 证据

`kernel/.../PluginManager.kt:758`

```kotlin
fun buildScreenContext(route: PluginRoute): PluginScreenContext? {
    val ctx = records[route.pluginId]?...?.activeContext ?: return null
    return object : PluginScreenContext {      // ← 每次调用 new 一个匿名对象
        override val pluginId: String = route.pluginId
        override val routePath: String = route.path
        override val params: Map<String, String> = route.params
        override val pluginContext: PluginContext = ctx
        override fun navigateTo(route: PluginRoute): RouteResult = router.navigate(route)
        override fun navigateBack(): Boolean = router.navigateBack()
    }
}
```

`app/.../ui/PluginHostScreen.kt:483-488`

```kotlin
activeRoute != null -> {
    val targetSnap = snapshots.firstOrNull { it.meta.id == activeRoute.pluginId }   // 线性扫描
    val screenComposable = kernelManager.getScreenComposable(...)                   // 无 remember
    val screenCtx = kernelManager.buildScreenContext(activeRoute)                   // 无 remember，新实例
    if (targetSnap?.state == PluginState.ACTIVE && ...) {
        screenComposable(screenCtx)                                                 // 传入新实例
    }
}
```

核实过：
- `PluginHostScreen.kt` 全文 `remember` 出现 9 次，**这三行一次都没有**
- `PluginScreenContext` 无 `@Stable` / `@Immutable`（全仓这两个注解数量 = 0）
- 它是 `interface`，Compose 稳定性推断默认判为 unstable

### 后果链

```
MainActivity.setContent { 483 行，20 处状态读取 }
        │  任意一处变化
        ▼
PluginHostScreen 重组
        │
        ▼
buildScreenContext() → 新 PluginScreenContext 实例（每次 identity 都变）
        │
        ▼
screenComposable(screenCtx) 参数是不稳定类型 + 实例变了
        │
        ▼
★ 插件屏幕整体无法 skip，函数体每帧重新执行 ★
        │
        ▼
插件若没有把数据加载包在 remember/LaunchedEffect 里
        │
        ▼
每帧重跑 SQLCipher 查询 / Tink 解密 / 资源解码  →  卡死
```

最后一环是小模型大概率会踩的，但**前四环全是框架的**。

### 修法（约 15 行）

```kotlin
// PluginHostScreen.kt
activeRoute != null -> {
    val targetSnap = remember(snapshots, activeRoute) {
        snapshots.firstOrNull { it.meta.id == activeRoute.pluginId }
    }
    val screenComposable = remember(activeRoute, targetSnap?.state) {
        kernelManager.getScreenComposable(activeRoute.pluginId, activeRoute.path)
    }
    val screenCtx = remember(activeRoute, targetSnap?.state) {
        kernelManager.buildScreenContext(activeRoute)
    }
    ...
}
```

配套：

```kotlin
// plugin-api/Plugin.kt
@Stable                       // 实例在同一路由会话内不变，方法是稳定引用
interface PluginScreenContext { ... }

// plugin-api/PluginContext.kt
@Stable
interface PluginContext { ... }
```

> **注意** `@Stable` 是一个**承诺**：实例身份不变期间，`equals` 结果不变，公开属性变化会通过 Compose 快照系统通知。
> `PluginScreenContext` 的 4 个属性都是构造即固定的 `val`，满足。
> `PluginContext` 的属性全是 `val` 且指向长生命周期对象，也满足。
> 但 `@Stable` 一旦标错会产生**不刷新**的 bug（比 卡顿 更难查），所以这个改动必须配一个「插件内数据变化能正确刷新」的测试。

### 验收

- Compose 编译器报告里 `ConnectionsScreen` 等插件屏幕标为 `skippable`
- Layout Inspector：插件屏幕打开状态下拖动毛玻璃手柄，插件屏幕重组次数 = 0
- 这一条**必须先于**第二部分其余所有改动

---

## 2.2 框架对插件只有 `register()` 一个耗时预算

实测 `PluginManager.kt`：

| 阶段 | 预算 | 证据 |
|---|---|---|
| `register()` | ✅ 5 ms，超了记 `slowRegisterWarning` 并进快照 | `:108` `registerBudgetMs = 5.0`、`:859` |
| `activate()` | ❌ 无 | grep `activateBudget` = 0 |
| 屏幕渲染 | ❌ 无 | grep `renderBudget\|frameBudget` = 0 |
| `handleShellAction()` | ❌ 无 | — |
| `migrateData()` | ❌ 无 | — |

也就是说：一个插件在 `activate()` 里同步读 50 MB、或者在屏幕里每帧查数据库，**框架全程不吭声**。
诊断页能看到 `registerDurationMs`，但那恰好是唯一不可能慢的阶段（指南明确要求 `register()` 轻量无 IO）。

**建议补三个预算**，形态照抄现有的 `slowRegisterWarning`，不引入新机制：

| 新增 | 阈值（暂定·可配置） | 超限行为 |
|---|---|---|
| `activateBudgetMs` | 120 ms | 记 `slowActivateWarning`，进快照，诊断页可见 |
| `shellActionBudgetMs` | 50 ms | 同上 |
| `migrateBudgetMs` | 2000 ms | 同上 |

屏幕渲染没法在内核侧精确计时（Compose 的事），改用下一条的静态检查。

---

## 2.3 小模型最可能写出的四种慢代码，当前一条都拦不住

`CheckPluginForbiddenApisTask` 拦的全是**安全**问题（网络、File、Thread、反射、WebView）。
**性能问题零拦截。** 以下四种，编译、字节码扫描、Lint、单测全部放行：

### 陷阱 1 — 在 `@Composable` 里起数据加载但不给 key

```kotlin
registry.registerScreen("main") { screen ->
    var items by remember { mutableStateOf(emptyList<Note>()) }
    LaunchedEffect(screen) {                     // ← screen 每帧都是新实例！
        items = screen.pluginContext.database.query("SELECT * FROM notes")
    }
    LazyColumn { items(items) { NoteRow(it) } }
}
```

`LaunchedEffect(screen)` 的 key 是那个**每帧重建的 `PluginScreenContext`** → effect 每帧取消重启 → **每帧一次 SQLCipher 查询 + Tink 解密**。

这正是 2.1 和 B 类问题的交汇点：小模型写 `LaunchedEffect(screen)` 本身不算离谱（看起来很合理），但遇上框架的实例重建就变成灾难。

**plugin-connections 之所以没事**，是因为它写的是 `LaunchedEffect(service)`，而 `service` 来自 `remember(screen.pluginContext)`（`pluginContext` 是稳定的同一实例）。**这是作者的运气/功力，不是套件保证的。**

### 陷阱 2 — 对 `observeEntries()` 做 `collectAsState`

```kotlin
interface PluginKeyValueStore {
    fun observeEntries(): Flow<Map<String, String>>   // ← 整张 Map
}
```

任何一个 key 变化 → 发射**整张 Map** → 订阅方全量重组。
API 签名本身诱导了错误用法，而且没有 `observeKey(key)` 这样的细粒度替代。

### 陷阱 3 — 逐条 `inTransaction`

```kotlin
items.forEach { ctx.database.inTransaction { exec("INSERT ...", it.args) } }   // N 次事务
```

每次 `inTransaction` 是一次完整的 begin/setSuccessful/end + `withContext(ioDispatcher)` 切换。
`AGENTS.md` 第 7 条红线写的是「任何用户数据变更必须在发生当下立即写入」——小模型会把这条理解成「每条都要单独落盘」，于是写出 N 次事务。

**红线的措辞和性能最佳实践在这里是冲突的**，而文档没有澄清「一次用户操作 = 一次事务」。

### 陷阱 4 — `LazyColumn` 不给 `key`

套件里没有任何列表样例，小模型默认不写 `key`。条目增删时整列重建。

### 建议：把这四条变成可拦截的

新增 `CheckPluginPerformancePatternsTask`（复用现有 AST 扫描的基础设施，不新建机制）：

| 规则 | 级别 | 检测方式 |
|---|---|---|
| `LaunchedEffect` 的 key 含 `PluginScreenContext` 类型变量 | **error** | AST |
| `@Composable` 函数体内直接出现 `.database.` / `.storage.` / `.kv.` 调用（非 `remember`/`LaunchedEffect`/`rememberCoroutineScope` 包裹） | **error** | AST |
| `forEach`/`for` 循环体内出现 `inTransaction` | warn | AST |
| `LazyColumn`/`LazyRow` 的 `items(...)` 未提供 `key =` | warn | AST |
| `collectAsState()` 直接作用于 `observeEntries()` | warn | AST |

> 这些是**模式匹配**，会有误报。所以前两条设 error、后三条设 warn，并提供 `@Suppress("KiraPerf")` 逃生口 + 必填 `reason`，照搬 `assetLimits { reason }` 的既有设计。

---

## 2.4 测试夹具给了虚假的安全感

`PluginTestHarness.kt`（36 KB）里的 Fake 全是**内存 Map、零延迟**：

```kotlin
class FakePluginKeyValueStore {
    override suspend fun getString(key: String): String? = map[key] as? String   // 立即返回
}
class FakePluginStorage : PluginStorage {
    override suspend fun writeAtomic(...) { storeFor(inCache)[key] = bytes.copyOf() }
}
class FakePluginDatabase(...) {
    override suspend fun query(...) = mutex.withLock { queryHandler(sql, bindArgs) }
}
```

真实情况：
- `kv` = DataStore + Tink AEAD 解密
- `storage` = Tink StreamingAead + fsync + 原子重命名
- `database` = SQLCipher（每次打开要 KDF 派生 passphrase）

**结果**：小模型写的插件单测 100% 通过，装到真机上卡。而 `AGENTS.md` 提交清单第 4 条要求的恰好就是「用 `FakePluginRegistry` 与 `FakePluginContext` 编写单测」——**通过了这个门禁，等于什么性能保证都没有**。

指南第 7 节确实写了「Fake 不代表真实 SQLCipher、Android 权限或设备 UI」，这句话是诚实的，但它只是一句免责声明，没有给出替代方案。

**建议**（二选一，推荐 a）：

**(a) 给 Fake 注入可配置延迟**
```kotlin
FakePluginContext(
    ioLatency = IoLatencyProfile.REALISTIC   // kv 2ms / storage 8ms / db 5ms+首次30ms
)
```
默认 `INSTANT` 保持现有测试不变，`REALISTIC` 下配合 `runTest` 的虚拟时钟，能把「每帧一次查询」这类问题暴露成测试超时。

**(b) 要求每个插件补一个 `androidTest`**
更真实但成本高，且仓库现在 `androidTest` 文件数 = **0**，等于从零起步。

---

## 2.5 构建约定层：唯一不需要动的部分

`mk.plugin`（`KernelPluginConventionPlugin` 14.4 KB）做得扎实：

- 自动注入 `:plugin-api` + 测试依赖，插件 `build.gradle.kts` 只有 9 行
- `kernelPlugin {}` DSL 声明式配置 id / displayName / dataVersion / sensitive / defaultEnabled / background / permissions / assetLimits
- 挂载 `checkPluginForbiddenApis`（AST + `.class` 常量池双扫）、`checkPluginManifestPermissions`、`processPluginAssets`
- `settings.gradle.kts` 目录自动发现 + `sortedBy` 保证顺序确定
- 插件模块零 `project(":...")` 依赖

**这一层不要改。** 它是整套开发体验里唯一真正降低了小模型出错率的东西——因为约束被编码进了构建，而不是写在文档里让模型自觉遵守。

**2.3 的性能检查应该挂在这一层**，而不是写进文档。这是本文最重要的一条方法论：
> **凡是能变成构建检查的，就不要写进 `AGENTS.md`。**
> 现有 8 条红线里，1/3/4/5 已经有构建拦截，所以有效；2/6/7/8 只靠自觉，小模型大概率违反。

---

## 3. 改动清单与优先级

| # | 改动 | 归属 | 工作量 | 依赖 |
|---|---|---|---|---|
| **1** | **修 `PluginHostScreen` 三处 `remember` + 给 2 个接口打 `@Stable`** | 框架 | 0.5 天 | — |
| 2 | 补 `PLUGIN_RECIPES.md`：读取型 / 写入型 两个可编译样板 | 文档 | 1 天 | 1 |
| 3 | 新增 `CheckPluginPerformancePatternsTask` 5 条规则 | 构建 | 1.5 天 | 1 |
| 4 | Fake 注入 `IoLatencyProfile` | 夹具 | 0.5 天 | — |
| 5 | 补 `activateBudgetMs` / `shellActionBudgetMs` / `migrateBudgetMs` | 框架 | 0.5 天 | — |
| 6 | 拆 `PLUGIN_CONTRACT.md`，`AGENTS.md` 瘦到 ≤3 KB | 文档 | 1 天 | 2 |
| 7 | `PluginKeyValueStore` 补 `observeKey(key): Flow<String?>` | 契约 | 0.5 天 | 需提案（动 `:plugin-api`） |
| 8 | 删除 `PluginContext` 的 4 个别名（`scope`/`events`/`log`/`media`） | 契约 | 0.5 天 | 破坏性，需提案 |

**先做 1。** 它是 0.5 天的改动，但不做的话 2–8 全部打折——插件写得再规范，宿主每帧还是把它重算一遍。

### 与既有计划的衔接

- 改动 1 和《里程碑编排》的 **M3（Compose 重构）** 是同一个问题的两端：M3 管宿主侧 483 行 lambda 的重组风暴，改动 1 管插件屏幕的 skip 能力。**建议合并进 M3**。
- 改动 3 和 **M7（禁令单一事实源）** 都动 `build-logic` 的检查任务，建议一起做。
- 改动 4 和 **M1（F0 加固）** 都在补测试基础设施，但 M1 是安全向、本条是性能向，**不要混在同一个 PR**。
- **本文所有改动与 F0/F1 冻结区零交集。** 逐条核对过：不触碰 `AtomicFileIo`、`inTransaction` 实现、迁移回滚、`teardownActiveLocked`、`PluginResourceLedger`、`onTrimMemory` 链路，也不触碰任何加密代码。改动 7 新增的是只读观察接口，不改写入路径。

---

## 4. 我没有验证的

1. **没有实际跑过那个小模型写的插件**，也没拿到它的代码。上面的「小模型最可能写出的四种慢代码」是从 API 形态 + 文档缺口推导的**假设**，不是对你那个插件的诊断。
   **如果你能把那个插件的代码贴出来，我可以直接定位，不用猜。**
2. **`@Stable` 的正确性未经运行时验证。** 我核对了 `PluginScreenContext` / `PluginContext` 的全部属性都是 `val`，理论上满足契约，但标错会产生「界面不刷新」的 bug——比卡顿更隐蔽。必须配测试。
3. **三个耗时预算的阈值（120/50/2000 ms）是我拍的**，不是测出来的。应该先采集真实分布再定。
4. **没有验证 Compose 编译器对 `AssetRef`（sealed interface，所有实现是 data class）的稳定性判定。** 如果判为 unstable，`AssetImage` 也无法 skip，那会是第二个框架级问题。需要开编译器报告确认——这件事在《里程碑编排》M0 里已经排了。
5. **`KernelPluginConventionPlugin` 14.4 KB 我只看了它挂载了哪些 Task 和 DSL 形态，没逐行读实现。** 改动 3 要往里加 Task，动手前需要补读。

---

*本文件仅为分析。云盘内容未做任何修改。*
*配套：`kira_抽象结构现状与重构方案.html` · `kira_重构里程碑编排.html` · `kira_重构与性能优化计划_v1.md`*
