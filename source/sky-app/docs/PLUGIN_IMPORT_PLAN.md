# PLUGIN_IMPORT_PLAN.md — 外部插件导入（动态加载）设计 v0.2（决策已锁定）

> 日期：2026-12-05（v0.2）· 状态：**方案已批准，Q2–Q6 已确认；实施按 §9 里程碑执行，M1 开工需用户指令** · 对应口头决策见文末「附录 A」。
> `D-EXT-*` 全部升级为「已锁定决策」；`D-EXT-5/6` 经用户 2026-12-05 确认；M4 签名策略锁定为 **TOFU**（Q6）。`PLAN.md` §1 非目标已按 Q2 批准修订（同日）。
> 红线不变量（承袭 `PLAN.md` / `KIRA_MASTER_REFACTOR_PLAN.md`）：全仓零 `INTERNET` 权限（D-01）、签名材料零提交（D-02）、宿主能力单点注入（kernel-only）、副票 HTML 不执行任意 scripts（现有 CSP 不变）、日志脱敏（PLAN 5.6）。

---

## 0. 授权与文档冲突说明（必须先读）

1. `docs/PLAN.md` §1 **非目标**原列「第三方插件、运行时动态加载代码」。用户于 2026-12-05 明确提出要做外部插件导入，并已批准修订（见下一条）；本方案即对该非目标的**显式覆盖**。
2. ~~`PLAN.md` §1 非目标修订~~ **已落地（2026-12-05，用户批准）**：§1 非目标改为「…外部插件以 `.skypkg`（原生 dex，重启加载）形式由用户自行放置/导入加载，签名与信任模型见 `docs/PLUGIN_IMPORT_PLAN.md`…；`D-03` 状态不变」。`PLAN.md` 其余条目未动。
3. `D-03`（Web 插件容器，HTML/JS 独立下发）是 PLAN.md 唯一预留的外部下发形态，标记 `[预留]`，**用户未单独裁定 Q1（2026-12-05）；按方案默认继续保持 `[预留]` 不变**；若日后裁撤需用户另行批准。本方案选择原生动态加载（D-EXT-1），二者互不冲突。

---

## 1. 目标

| # | 目标 | 说明 |
|---|------|------|
| G1 | **空壳 APK** | 只打包：内核 + 前端（Web 星图/毛玻璃壳 + Compose 宿主）+ 设置 / 安全中心 / 应用锁 + **插件导入系统**；**零业务插件**。 |
| G2 | **文件夹导入** | 打开对应的文件夹，把插件放进去，重启（或下次启动）后应用扫描并加载。不要求运行时热加载。 |
| G3 | **同一套生命周期** | 外部插件与内置插件走同一条 `PluginManager` 七态机：REGISTERED→ACTIVE→INACTIVE→（DISABLED/UNINSTALLED/QUARANTINED/DATA_LOCKED）。 |
| G4 | **能力不旁路** | 外部插件只能经 `PluginContext`（数据库/KV/文件/媒体/调度/权限网关…）访问宿主；零 `android.*` 直接依赖入口。 |
| G5 | **崩溃归因与隔离** | 外部包崩溃计入现有「≥2 次 / 60s 自动 QUARANTINED」规则；Safe Mode 下只读清单、不加载类。 |
| G6 | **自用场景安全** | `dev_trust`：开发/自用期文件夹内插件直接信任；release 分发前必须完成 M4（签名/TOFU）。 |

**明确不是目标（v1）**：热替换（必须重启）、插件间依赖与拓扑调度、插件打包 native lib、插件自带 `res/`、插件覆盖/注册新 Android 权限（宿主 `uses-permission` 运行期不可增）、事件管道移出内核。

---

## 2. 决策记录（待用户逐条批准）

- **D-EXT-1 加载机制（用户 2026-12-05）**：`DexClassLoader` + 启动扫描；**重启生效即可**，不做运行时热插拔。D-03 Web 容器不并入本次范围，保持 `[预留]`。
- **D-EXT-2 空壳边界（用户 2026-12-05）**：「极简逻辑，非内核和前端/插件导入都可以拆出去」——
  - **保留（空壳）**：`:kernel`、`:kernel:compat`、`capabilities:{security,storage,permission,media,scheduler,notify,network}`（内核硬依赖，不可拆）、`plugin-api`、`default-assets`、`app` 主壳（Web 壳 + Compose 副票/主票宿主 + 设置/安全中心/应用锁 + 壳资源 `verifyAndStage*ShellAssets`）。
  - **拆出为 `.skypkg`**：`plugins/plugin-vocab`、`plugins/plugin-audio`、`plugins/plugin-connections`、`plugins/plugin-sample`。
  - `build-logic` 保留并新增 `mk.externalPlugin` 产物逻辑。
- **D-EXT-3 信任模型（用户 2026-12-05）**：**开发模式全信任**（放进文件夹即加载，无签名校验），仅限 debug/自用；release 分发前必须完成 M4 的签名校验（见 §8）。
- **D-EXT-4 本次范围（用户 2026-12-05）**：**只交付设计文档**；实现按 §9 里程碑另行批准。
- **D-EXT-5 事件系统形态（已锁定，用户 2026-12-05 确认 Q3）**：事件管道（Event-Pipe v2 / KernelScopedBlobBroker / Topic Router）**v1 不移出内核**；`plugin-connections`（管道连线 UI/声明）包装为可导入 `.skypkg`，作为首批拆包候选。
- **D-EXT-6 导入器常驻入口（已锁定，用户 2026-12-05 确认 Q4，固定）**：空壳副票**固定保留一个「插件导入」章节**（非业务功能，仅开发者工具）。「事件系统完整移出内核」的终态形态单列为后续决策，不入本次范围。

---

## 3. 现状与接入缝（代码事实，2026-12-05）

| 环节 | 代码位置 | 说明 |
|------|----------|------|
| 编译期插件索引 | `app` 的 `GeneratePluginIndexTask` → `dev.planetarium.sky.generated.PluginIndex`（`build-logic/.../GeneratePluginIndexTask.kt`） | 由各插件模块 `generatePluginDescriptor` 产物（`descriptor.properties`）汇总，静态生成 `entries: List<PluginIndexEntry>` + `metadataOnly`。 |
| 组装入口（两处） | `SkyApplication.onCreate`（`SkyApplication.kt:25`）、`MainActivity`（`MainActivity.kt:172`） | 均为 `entries = PluginIndex.entries + DebugPluginEntries.entries(packageName)` 传入 `SkyKernelBootstrap.initializeWithContext(...)`。 |
| 内核消费 | `KernelServiceLocator` / `PluginManager`（`kernel/src/main/kotlin/dev/planetarium/sky/kernel/PluginManager.kt`） | `entries` 驱动默认状态初始化（`PluginControlStore.loadAndInitializeDefaults`）、`ManagedPluginRecord`、注册/崩溃归因/隔离。 |
| 安全模式预检 | `PluginManager` Safe Mode：仅读 `PluginIndex.metadataOnly` | 外部插件必须同样支持「只读清单、不加载类」路径。 |
| 生命周期状态机 | `PluginState` 七态（`plugin-api/PluginManifest.kt`） | 外部包原样复用。 |
| 能力边界 | `PluginContext`（`plugin-api/PluginContext.kt`） | 数据库（SQLCipher）、KV、文件、媒体、通知、调度、权限网关……外部包同样只准走这里。 |
| 副票/主票宿主 | `SubTicketPanel` / `MainTicketPanel`、Web 壳 `syncPluginsIntoShellSlots()`（`host-bridge.js`，按 `KERNEL_SNAPSHOT` 重渲染导航槽） | 动态增删插件后副票目录、主票入口**无需改 Web 代码**。 |
| 构建约定 | `mk.plugin`（`KernelPluginConventionPlugin`，`dependency` 红线：user 依赖仅 Compose/Kotlin stdlib；`testImplementation` 除外） | 拆包后该约定继续沿用，产物从 AAR 变为 `.skypkg`。 |

**接入缝只有一个点**：合并两条组装路径上的 `entries` 列表——
`entries = PluginIndex.entries + DebugPluginEntries.entries(packageName) + ExternalPluginSource.scan(applicationContext)`。
内核零行为改动（`PluginManager` 只见 `List<PluginIndexEntry>`）；`factory` lambda 改为延迟加载外部类（见 §5.3）。

---

## 4. `.skypkg` 包格式 v1（ZIP 容器）

### 4.1 目录结构

```
<id>-<versionName>.skypkg   （≤ 32 MB，可由 D-05 风格上限配置覆盖）
├── manifest.json            # 必需，UTF-8，≤ 16 KB
├── classes.dex              # 必需（classes2.dex … 多 dex 允许）
├── assets/                  # 可选，插件私有资源（≤ 合计 16 MB）
└── icon.svg | icon.png      # 可选（缺省用 #icon-starburst）
```

**禁止项（出现即拒载）**：任何 `res/`、`AndroidManifest.xml`、native `.so`、重复的宿主类（`dev.planetarium.sky.pluginapi.*` 外不得 shaded 进 `kotlin-stdlib`/Compose/AppCompat 等——以包名白名单校验 dex 类表）、符号链接、路径穿越（`../`）条目、伪造的 parent 类委托绕过（parent 委托见 §5.3）。

### 4.2 `manifest.json` 字段（严格白名单，未知字段忽略并计日志）

| 字段 | 类型 | 必需 | 说明 |
|------|------|------|------|
| `schemaVersion` | int | ✓ | 固定 `1` |
| `id` | string | ✓ | `[a-z0-9][a-z0-9_-]{1,31}`，全局唯一（与内置撞号即拒载） |
| `displayName` | string | ✓ | ≤ 32 字符，副票/列表展示 |
| `versionName` | string | ✓ | 语义化版本，如 `0.9.0` |
| `versionCode` | int | ✓ | 单调递增；覆盖导入要求 `versionCode` 不降 |
| `apiVersion` | int | ✓ | 宿主 `plugin-api` 主版本（宿主暴露 `PluginApi.ABI` 常量）；不一致**拒载**并提示「需要用相匹配的宿主重编译」 |
| `dataVersion` | int | ✓ | 对齐 `VocabSchema.DATA_VERSION` 语义；空库迁移复用现有 migrateData 链 |
| `entryClass` | string | ✓ | 实现 `dev.planetarium.sky.pluginapi.Plugin` 的全限定类名 |
| `packageName` | string | ✓ | 仅用于定位日志前缀（复用 `Plugin.<id>` tag），不做类隔离 |
| `sensitive` | bool | ✓ | `true` → 进入生物识别闸（与内置一致） |
| `background` | enum | ✓ | `None` / `Deferrable` / `Exact` / `ShortForeground`（对齐 `BackgroundPolicy`） |
| `permissions` | string[] | | 子集 ⊆ 宿主 `uses-permission` ∩ `Permission` 枚举（`POST_NOTIFICATIONS`、`CAMERA`…）；超出范围**拒载** |
| `minSdk` | int | ✓ | ≤ 宿主 `minSdk`（28） |
| `minDataVersion` | int | | 空库安装要求的最低运行时代，仅信息性 |
| `dependsOn` | string[] | | **v1 只做存在性提示**，不做拓扑；列出的 id 缺失时该包标记 DISABLED + 日志 |
| `sha256sums` | map | | `classes*.dex` / `assets/**` 的 SHA-256；`dev_trust` 模式下缺失仅告警，M4 后强制 |
| `signerSha256` | string | | M4 起：签名证书 SHA-256（见 §8.3），`dev_trust` 忽略 |

字段即 `PluginManifestMeta` 的直接映射（`id/displayName/packageName/dataVersion/sensitive/background/permissions/defaultEnabled`），唯一新增语义 `apiVersion` 与 `versionCode`。

### 4.3 构建产物（拆包侧）

新增约定插件 `mk.externalPlugin`（继承 `mk.plugin` 全部红线检查）：
- `assemble<Id>Skypkg`：`dexBuilder` → 收集插件自身 `classes*.dex` + `assets/` → 写 `manifest.json`（由 `kernelPlugin {}` 扩展 + `versions` 注入）→ zip 打包；
- `verifySkypkg`：包完整性、禁止项扫描、dex 类表白名单（`dev.planetarium.sky.plugin.<id>.*` 之外无宿主类）、`apiVersion` 与当前 `plugin-api` 一致；
- 产物：`build/outputs/skypkg/<id>-<versionName>.skypkg`。

---

## 5. 宿主侧架构（M1–M2）

### 5.1 新模块 `:plugins:plugin-loader`（或 app 内 `extplugin/` 包，建议独立模块以便单测）

| 组件 | 职责 |
|------|------|
| `SkypkgManifestParser` | MiniJson 严格白名单解析；大小/字段/类型/范围校验；**零反射**。 |
| `SkypkgVerifier` | ZIP 结构校验（条目数 ≤ 4096、累计解压 ≤ 128MB、压缩比 ≤ 100×，沿用词卡 zip-bomb 防护口径）；禁止项扫描；`apiVersion`/`minSdk`/`permissions` 交集校验。 |
| `ExternalDexLoader` | 每插件一个 `DexClassLoader(dexPath, optimizedDir, null, hostClassLoader)`；类表白名单预检（`dex.getAllExternallyVisibleTypes` 或 `ClassPath` 扫描）；失败→记录并隔离。 |
| `ExternalPluginSource.scan(ctx): ScanResult` | 扫描 `filesDir/plugins/*.skypkg`（见 §6.1）；返回 `entries: List<PluginIndexEntry>` + `diagnostics: List<ExternalPluginDiagnostic>`；**< 10ms 预算**（只读清单，不 dex）。 |
| `ExternalPluginDiagnosticsStore` | 最近一次扫描的诊断（拒载原因/指纹/大小），供导入器 UI 展示。 |

### 5.2 与内置的合并（仅改 SkyApplication / MainActivity 各一行的实参）

```kotlin
val external = ExternalPluginSource.scan(applicationContext)   // 不触碰 dex
SkyKernelBootstrap.initializeWithContext(
    context = applicationContext,
    entries = PluginIndex.entries + DebugPluginEntries.entries(packageName) + external.entries,
    forceSafeMode = safeModeActive,
)
```

`entries` 顺序 = 内置 → debug → 外部（同 id 冲突：内置优先拒载外部并记诊断）。

### 5.3 `factory` 的延迟加载语义

```kotlin
PluginIndexEntry(
    meta = externalMeta,                 // 安全模式可见：纯值对象，不加载类
    factory = {
        val cls = loader.loadClass(entryClass)          // 首次进入才加载
        cls.getDeclaredConstructor().newInstance() as Plugin
    },
)
```

- Safe Mode / `metadataOnly`：**永不走 factory**，行为与内置一致；
- 首次导航到该插件路由或首次 `activate()` 时才 `loadClass`；失败 → 归类为插件崩溃（现有崩溃归因路径，≥2 次/60s → QUARANTINED）；
- Compose/Kotlin stdlib/plugin-api/android.*：全部由 `hostClassLoader`（parent 委托）提供；.skypkg 内不得含这些类（§4.1 校验）；
- 多外部插件：各自独立 loader，互不可见对方类（plugin-api 例外，共享 parent）。

### 5.4 数据与卸载

- 数据目录与内置完全一致：`filesDir/plugins/<id>/{db,blobs,cache,...}`；覆盖导入同 id 包后数据延续（`dataVersion` 迁移复用现有 `migrateData` 链）。
- 「删除插件」= 停用 → 可选删除包文件（默认**保留数据**，勾选才同时删数据目录）→ 下次启动不再加载。
- 卸载后副票/主票入口、设置项、后台任务、权限声明全部随快照消失（Web 壳 `syncPluginsIntoShellSlots()` 自动重渲染）。

### 5.5 已知限制（写入 UI 与文档）

导入/删除/覆盖 → **重启后生效**；覆盖导入要求 `versionCode` 不降、`apiVersion` 相同；插件图标目前走 `icon.svg|png` 静态图，不进精灵图集；无后台常驻新增语义（`Exact` 对外部包 v1 视同 `Deferrable` 处理并日志告警，避免 AI 生成包滥用精确闹钟——与 D-01 同一审慎口径）。

---

## 6. 导入流程（UI，M2）

### 6.1 目录布局

```
filesDir/plugins/                     # 应用私有，其他应用不可写（Android 11+ 范围存储）
├── vocab-0.9.0.skypkg
├── connections-1.0.0.skypkg
└── .cache/                           # 解压临时区（原子 rename 后清理）
```

`Android/data/<pkg>/files/plugins/`（应用自身外部目录）作为 **adb push / 文件管理器放入的 staging 区**，启动时自动合并复制到 `filesDir/plugins/`（合并规则：同名同 `versionCode` 跳过；更高 `versionCode` 覆盖）。该目录非其他应用可写，但用户自己可放文件。

### 6.2 入口

「设置 → 隐私与高级设置 → **插件**」页（与现有插件开关合并为一页的三个分组）：
1. **已安装插件**（内置 + 外部统一列表；外部标记「外部 · <versionName> · apiVersion n」）：启停开关、权限清单、删除（二次确认）、崩溃次数。
2. **导入插件**：
   - 按钮 A「选择 .skypkg 文件」→ SAF `openDocument(["application/zip"] | */*)` → 解析清单 → 预览卡：名称 / id / 版本 / 权限 / 大小 /（dev 模式下）「信任并导入」；失败原因直接展示（apiVersion 不匹配、id 冲突、权限越界…）。
   - 按钮 B「扫描导入文件夹」→ 列出 staging 目录内包并给出【全部导入 / 单个导入】；展示扫描诊断。
   - 导入成功提示「需要重启应用生效」+ 按钮「立即重启」。
3. **空态**：无任何插件时副票显示「还没有插件 · 设置 → 隐私与高级设置 → 插件导入」（D-EXT-6）。

### 6.3 Safe Mode

Safe Mode 下：外部包清单可见（禁用态），不加载 dex、不注册路由；banner 提示「外部插件已在安全模式下跳过」。

---

## 7. 空壳构成与拆包映射（M3）

| 模块 | 处置 | 说明 |
|------|------|------|
| `:kernel` `:kernel:compat` `plugin-api` | 保留 | 内核与契约 |
| `capabilities:*`（7 个） | **保留** | 内核硬依赖（D-EXT-2）；不因「不是前端」而拆出——`SqlCipherPluginDatabase`、权限网关、媒体管家均为内核机制 |
| `default-assets` `:app` 主壳 | 保留 | Web 壳/Compose 宿主/设置/安全中心；壳构建守卫照旧 |
| `plugins/plugin-vocab` | → `vocab-<v>.skypkg` | 数据 `filesDir/plugins/vocab/db/vocab.db` 不动；首个拆包验证目标 |
| `plugins/plugin-audio` | → `audio-<v>.skypkg` | headless；空壳需验证 AudioEngineHub 在其缺席时的静默降级（现有 `pronounce_out` 空管道即是先例） |
| `plugins/plugin-connections` | → `connections-<v>.skypkg`（D-EXT-5） | 事件管道声明/连线 UI 作为可导入包；Event-Pipe v2 留在内核 |
| `plugins/plugin-sample` | → `sample-<v>.skypkg`（仅开发） | 不进 release |
| `build-logic` | 保留 + 新增 `mk.externalPlugin` | 见 §4.3 |

空壳 `:app` 移除所有 `implementation(project(":plugins:..."))`；`verifyReleaseDistribution` 守卫保持不变（内置标记本就要求缺失）；**新增**守卫：壳内不得出现加载外部 dex 之外的第三方 dex；`skypkg` 产物不进 APK。

`app` 冷启动路径不再有任何业务注册 → 插件目录为空时副票目录无章节（D-EXT-6 的固定「插件导入」章节除外）。

---

## 8. 安全模型

### 8.1 `dev_trust`（D-EXT-3 语义，仅 debug / 自用）

- 放入 `filesDir/plugins/` 或 SAF 导入的任意包**重启后即获得应用全部能力**（含读取其他插件数据、SQLCipher 全库、通知、媒体）。此为有意为之的自用形态，等价于「安装你信任的 APK」。
- 其他应用无法写入（私有目录）；SAF 导入 = 用户显式选择 = 同意。
- UI 全程标注「开发模式 · 未校验签名」。

### 8.2 保留的不变量（与内置插件同一审计面）

出网禁绝（D-01）· 密钥零提交（D-02）· 副票 HTML 不含任意脚本（CSP）· `sensitive=true` 仍需生物识别 · 日志脱敏（PLAN 5.6）· 权限网关（`PermissionGateway`）仍是运行期权限唯一出口 · SQLCipher 每插件独立库。

### 8.3 M4（release 分发前置条件）— 锁定：TOFU（Q6，用户 2026-12-05）

- **TOFU（已锁定）**：首次导入展示包签名证书 SHA-256 指纹 → 用户确认 → 指纹固定存入 `pluginControlStore`；后续同 id 包指纹不一致**拒载**并报警；
- `manifest.json` 增 `signerSha256`（由 `mk.externalPlugin` 打包时注入）；自用阶段可缺省（`dev_trust` 忽略，见 §4.2），M4 后强制；
- 内置白名单不采用（用户选择 TOFU）；`verify-release-apk.py` 增补对空壳的断言（无插件 dex、无 `.skypkg` 资源）；未达 M4 禁止把空壳 release 对外分发。

---

## 9. 里程碑

> **实现状态（2026-12-05，未提交→随后提交）**：M1+M2 已落地。as-built 与 v0.2 的两处有意偏差：
> 1. 外部包存储于 `filesDir/ext-plugins/*.skypkg`（而非 §5.1/§6.1 的 `filesDir/plugins/`），与插件数据目录 `filesDir/plugins/<id>/` 完全隔离；staging 区仍为 §6.1 的 `Android/data/<pkg>/files/plugins/`（读 `getExternalFilesDir(null)/plugins`）。
> 2. M2 增补 SAF「预览卡」步骤（peekPackage：只校验、不安装、不加载类 → 展示 名称/id/版本/权限/大小/SHA-256/覆盖与降级提示 → 用户点「信任并导入」才复制安装，随后重启生效）。另支持 SAF 文件夹作为 drop-folder：记住文件夹并持久化读权限，启动时自动合并导入（比 §6.2 仅「扫描按钮」更直接）。§5.1 的 `ExternalDexLoader` 未单独建类——延迟 loadClass 由 `ExternalPluginSource` 的 factory + `SkypkgVerifier`/`DexClassScanner` 承担。
> 验收产物：`/home/user/vocabdev-0.8.0.skypkg`（由 :plugins:plugin-vocab 的 debug classes.dex + 手写 manifest 打包，id `vocabdev`，静态校验通过：definedClassCount=1430）——导入→重启→副票「今日词卡」由用户在设备上验证。
> 模块测试 `:plugin-loader:testDebugUnitTest` 40 项全绿（JVM）。

| 阶段 | 内容 | 退出标准 |
|------|------|----------|
| **M1 加载器骨架** | `plugin-loader` 模块：清单解析/校验/外部扫描/诊断；合并进两条组装路径；Safe Mode 预检；JVM 单测（假包 fixture） | `:plugins:plugin-loader:test` 全绿；空壳装上后副票空态文案正确 |
| **M2 导入器 UI** | SAF 单文件导入 + staging 文件夹扫描 + 预览卡 + 启停/删除（保留数据开关）+ 重启提示 | 手工用假 vocab.skypkg 验证：导入→重启→副票出现「今日词卡」 |
| **M3 拆包** | `mk.externalPlugin` + vocab/audio/connections/sample 四个包；`:app` 依赖剥离；守卫更新；文档（README/HANDOFF）同步 | 空壳 Release/Debug 双包守卫全绿；**词卡从外部包完整可用**（导入→导入牌组→学习/复习→导出备份） |
| **M4 release 前置** | TOFU 签名（§8.3，已锁定）+ 守卫扩展 | `verifyReleaseDistribution` + 新增空壳断言全绿 |

---

## 10. 验收清单（M3 退出标准，实施期逐项打勾）

- [ ] 空壳 Debug/Release APK 构建并通过全部现有守卫
- [ ] 空壳安装后：副票无业务章节（仅 D-EXT-6 固定导入章节）、主票无 MAIN_TICKET 入口、设置/安全中心/应用锁正常
- [ ] `adb push vocab-<v>.skypkg` 到 staging 目录 → 启动 → 自动合并到 `filesDir/plugins/` → 副票出现「今日词卡」
- [ ] SAF 导入非法包（坏 dex / apiVersion 低 / 权限越界 / id 冲突 / 非法路径）→ 均被拒载且 UI 给出原因
- [ ] vocab 外部包：导入 .apkg → 学习 → 复习 → 星标/排序 → 导出备份 zip 全链路正常；数据库沿用（卸载重装数据不丢，除非勾选删除）
- [ ] 外部包进程内崩溃 ≥2 次/60s → 自动 QUARANTINED + 通知 + Safe Mode 入口可见
- [ ] 停用/启用即时落 `PluginControlStore`，副票/主票入口随重启一致
- [ ] Safe Mode：外部包不加载、副票仅显示禁用态条目、crash shield 正常
- [ ] `:app:assembleDebug`、全部 guard 任务、`:plugins:plugin-loader:test`、`:plugins:plugin-vocab:testDebugUnitTest` 全绿
- [ ] `verify-release-apk.py`（含 M4 扩展）对空壳 Release 通过

---

## 11. 风险与对策

| 风险 | 对策 |
|------|------|
| Compose/stdlib 版本漂移导致外部包炸在类加载期 | `apiVersion` + dex 类表白名单（拒载含 compose/stdlib 的包）；BOM 版本写入 `PluginManifestMeta` 校验 |
| 外部包 shaded 冲突（kotlin-stdlib 双份） | 白名单校验 `kotlin.*` / `androidx.*` / `dev.planetarium.sky.pluginapi.*` 不得出现在包内 |
| 恶意包（自用阶段误导入） | dev_trust 明示 + staging 只允许用户自己放入；M4 前不分发 release 空壳 |
| SAF uri 失效 | `takePersistableUriPermission`；失败回退文案 |
| 同 id 降级覆盖 | `versionCode` 不降校验；降级拒载 |
| 崩溃循环拖垮启动 | 与内置一致的 QUARANTINED 阈值 + Safe Mode 兜底 |
| 外部包占满存储 | 单包 ≤ 32MB、累计 ≤ 128MB（可配置），超出拒载 |
| 副票 Web 壳与外部插件不同步 | 不需要改 Web：`syncPluginsIntoShellSlots()` 按 snapshot 重渲染；M3 验收覆盖 |

---

## 12. 与既有决策的关系

- **D-01/02**：不变（空壳无网络；签名材料仍不进仓库）。
- **D-03**：保持 `[预留]`（Q1 用户未单独答复，按方案默认处理；裁撤需用户另行批准）。
- **D-04/D-05/D-06**：不变；`.skypkg` 上限沿用 D-05 的可配置资源规格思路。
- **D1–D6（KIRA_MASTER_REFACTOR_PLAN）**：不变；外部加载不引入新的框架例外。
- **HANDOFF 双份壳漂移**：不在本范围，不触碰。

---

## 13. 开放问题 — 全部已确认（2026-12-05）

- **Q1**：用户未单独答复。**按方案默认：D-03 保持 `[预留]` 不变**；本方案不改变 D-03 的 PLAN.md 登记状态；日后若裁撤需用户另行批准。
- **Q2**：**已批准并落地**。`docs/PLAN.md` §1 非目标按拟议文本修订（同日，含 provenance 标注）；PLAN.md 其余条目未动。
- **Q3**：**已确认**。v1 只做 `plugin-connections` 包装为可导入 `.skypkg`；Event-Pipe v2 / KernelScopedBlobBroker / Topic Router **留在内核**；「事件系统完整移出内核」单列为后续决策，不入本次范围。
- **Q4**：**已确认，固定**。空壳副票固定保留「插件导入」章节（D-EXT-6），不改为纯设置页入口。
- **Q5**：**已确认**。首个拆包目标 `vocab`（音频随后）；`plugin-sample` 继续仅作开发态 fixture（不进 release）。
- **Q6**：**已确认：TOFU**（首次信任、指纹固定、同 id 异指纹拒载）。内置白名单不采用。详见 §8.3。

---

## 附录 A：用户 2026-12-05 口头决策原文（摘录）

> 「可以把插件都拆出来，只打包空的前端加插件导入系统。
> 理论上来说事件系统也是插件，所以可以导入（笑）
> 因为之前就有一个没实现的东西，就是没办法从外部导入插件，也就是类似于热加载这样的东西。所以这边需要去做一下
> 具体的表现就是打开对应的文件夹，然后在文件夹里放置插件后加载插件。」
> 「不...重启后加载也可以，不一定要完全热加载进入」
> 「极简逻辑吧，非内核和前端/插件导入都可以拆出去」
> 信任模型选择：开发模式全信任（debug/自用 APK）
> 本轮范围选择：本次只出设计文档 + 拆分计划
>
> 2026-12-05（v0.2 追认，摘录）：
> 「本方案吧，Q2可以这样写」
> 「Q3可以，Q4固定，Q5是你说的」
> 「6的话，做tofu吧」
