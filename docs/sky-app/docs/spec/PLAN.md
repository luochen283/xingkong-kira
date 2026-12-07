---
doc_id: KIRA-SPEC-PLAN
title: kira 产品需求与微内核工程总纲（唯一需求基线 SSOT）
status: Mixed
owner_scope: spec
normative: true
last_verified: 2026-12-07
baseline_ref: sky-app@5d9097d+20261207-worktree
---

# PLAN.md

> **治理与阅读说明 `[As-Built + Approved-Target]`**：
> 1. 本文件是 `kira`（原名 `Planetarium Sky` / `星空`）**唯一需求基线（SSOT）**，已完整恢复 2026-12-05 `.skypkg` 修订与 `D-04 [进行中]` 状态（修复了 2026-12-06 18:54 旧包覆盖引发的回退丢失）。
> 2. **编号对齐**：本文第 11 节框架基础里程碑 `M0–M6` 在跨文档引用中统一记作 `FW-M0`..`FW-M6`（详见 `../governance/DOC_GOVERNANCE_SPEC.md` §5）；第 2 节 `D-01..D-06` 保持原名以严格兼容 `:app` 中的 `DeferredRegistryTest` 自动化双向扫描。
> 3. **后续演进补充**：2026-11-28 至 2026-12-07 期间确认的增量架构修订（如 `PluginContext.documents` SAF 桥、Event-Pipe v2、`plugin-loader`、零信任卡片沙箱）见文末 **§14 增量架构修订登记簿** 及对应 `../adr/ADR-001..008`。


## 0. 执行规则（每次会话开始前必须读）

1. 本文件是需求的唯一来源。代码和本文件冲突时以本文件为准。认为本文件有误时，向用户提出，不要自己修改。
2. 状态标记的含义：
   - `[未开始]` `[进行中]` `[已完成]`：普通状态。
   - `[延后·不可压缩]`：本阶段不实现，但范围和验收标准必须原样保留。执行模型不得删除、合并或缩减这类条目，不得用"简化版"代替，没有验收证据也不得标记完成。只有用户可以修改这类条目。
   - `[暂定·可扩展]`：本阶段已经实现，但当前的数值或清单只是临时值。实现时必须做成可配置、可扩展的形式，不得写死。执行模型不得收紧这类条目的限制，也不得删除其中的扩展机制。定稿由用户决定。
   - `[预留]`：只保留接口和存放位置，不做实现。是否取消由用户决定。
3. 每个里程碑结束时，更新第 2 节的登记表和第 11 节的状态。
4. 不得开发任何业务插件。第一批插件由用户另行指定。`plugin-sample` 只用来验证框架，不包含真实业务。
5. 构建检查失败时修改代码，不得放宽检查规则。如果确实需要调整规则，向用户提出。
6. 依赖库一律使用实现时的最新稳定版，版本号统一写进 `gradle/libs.versions.toml`。本文件不锁定版本号。
7. 第 13 节记录的是用户已经确认的决策，不得改动。

## 1. 目标与边界

**目标**：个人使用的 Android APP，可能在小圈子内分享。内核只提供机制（插件管理、安全、存储、资源、调度），功能全部以编译期插件的形式实现。

**非目标**：应用商店上架、iOS、鸿蒙 NEXT、商业合规；外部插件以 `.skypkg`（原生 dex，重启加载）形式由用户自行放置/导入加载，签名与信任模型见 `docs/plugin/EXTERNAL_SKYPKG_SPEC.md`（原 `PLUGIN_IMPORT_PLAN.md`）（2026-12-05 用户批准修订，原「第三方插件、运行时动态加载代码」非目标由此取代）；`D-03` 状态不变。

**目标环境**：
- 版本范围：`minSdk 28`（Android 9），`targetSdk` 用最新稳定版。
- 设备范围：主流 Android 手机，包括鸿蒙 4.x（Android 兼容层）、荣耀、小米、OPPO/一加、vivo、三星，以及原生 Android。有没有 GMS 都必须能完整运行。
- 主力测试机：用户的鸿蒙 4.1 手机。完整的适配要求见第 9 节。

**威胁模型**：

| 需要防范 | 不防范 |
|---|---|
| AI 生成的插件代码绕过框架规则 | 已 root 设备上的本机攻击者 |
| 手机丢失，或在锁屏状态下被他人拿到 | 手机解锁后被他人直接操作（应用锁能部分缓解） |
| 同一台手机上的其他 APP 读取数据 | |
| 将来仓库公开时泄露密钥 | |

## 2. 未完工登记表

| ID | 内容 | 状态 |
|---|---|---|
| D-01 | 网络能力 | `[延后·不可压缩]` |
| D-02 | 公开到 GitHub 与 APP 内更新 | `[延后·不可压缩]`（其中"现阶段必须做"的部分不延后） |
| D-03 | Web 插件容器（插件以 HTML/JS 包的形式单独下发） | `[预留]` |
| D-04 | 音频播放 | `[进行中]` |
| D-05 | 资源规格（类型清单与大小上限） | `[暂定·可扩展]` |
| D-06 | 前台服务（计时、录音这类长时间运行的任务） | `[预留]` |

### D-01 网络能力 `[延后·不可压缩]`

- **范围**：
  - `PluginContext.http` 的实现。
  - OkHttp 拦截器，按插件的 `allowedHosts` 白名单放行请求。
  - Network Security Config 禁止明文流量。
  - 网络用量按插件统计。
  - 失败重试与离线处理策略。
  - 在 AndroidManifest 中加入 INTERNET 权限。
  - 更新 `PLUGIN_DEV_GUIDE.md` 中的网络章节。
- **现阶段必须做的准备**：
  - 契约层保留 `allowedHosts` 字段和 `PluginHttp` 接口，并标注 `@Deferred("D-01")`。调用 `http` 时抛出 `DeferredFeatureException("D-01")`。
  - 构建检查：合并后的 AndroidManifest 不得包含 `android.permission.INTERNET`。如果某个依赖库自带这个权限，在 app 的 manifest 里用 `tools:node="remove"` 去掉。
  - 插件禁止导入 `java.net.*`、`okhttp3.*`、`javax.net.*`。
  - 插件的 `kernelPlugin {}` 里如果写了 `allowedHosts`，构建失败，并提示 "D-01 未完成"。
- **完成标准**：
  - 插件只能访问它声明过的域名，访问其他域名会被拒绝，有测试覆盖。
  - 明文 HTTP 请求被拒绝。
  - 诊断页能看到每个插件的网络用量。
  - 移除 INTERNET 禁令时，同步移除对应的构建检查。
  - 用户确认验收。

### D-02 公开到 GitHub 与 APP 内更新 `[延后·不可压缩]`

- **范围**：
  - GitHub Actions 签名构建，签名材料放在 Actions Secrets。
  - 发布到 Releases。
  - APP 内检查更新，依赖 D-01。
  - 安装更新前强制做一次冷备（见 6.5）。
  - README、LICENSE、第三方资源许可清单。
  - 公开前用 gitleaks 扫描全部提交历史。
- **现阶段必须做（不延后）**：提交历史一旦混进密钥很难清理，以下几项从 M0 开始就要做：
  - 建立本地 git 仓库，配好 `.gitignore`，忽略 `local.properties`、`*.jks`、`*.keystore`、`*.mkbak`。
  - 签名 keystore 存放在仓库之外，并离线备份两份。丢失 keystore 后，新版 APK 将无法覆盖安装旧版。
  - 安装 gitleaks 的 pre-commit hook。
  - 每个资源文件都在 `assets.yaml` 里登记来源和许可（见 7.5）。
  - `docs/INSTALL.md`：说明侧载安装的步骤，以及各厂商的安装拦截问题（见 9.4）。小圈子分享时就会用到。
- **完成标准**：用户确认后才能公开仓库。

### D-03 Web 插件容器 `[预留]`

契约层的版本号字段为它预留。第 7 节的 WebView 沙箱将来可以直接复用。

### D-04 音频播放 `[进行中]`

- **阶段 1 `[As-Built]`**：`AudioContracts.kt`（`AudioClip.{Blob,Stored,Encoded,Cue}`、`AudioPlayer`）与 `:capabilities:media` 中基于 Media3 ExoPlayer 1.11.1 的 `AndroidAudioPlayer` + `AudioPlayerHub` 及内置无头 `:plugins:plugin-audio` 已在工作树就位；保留 `@Deferred("D-04")` 以维持 `DeferredRegistryTest` 一致。
- **阶段 2 `[Approved-Target]`**：完成真机扬声器闭环验收与 `BundledAsset.Audio` 管线核验后，由用户确认将本表状态升为 `[已完成]` 并移除 `@Deferred("D-04")`（详见 `../plugin/AUDIO_AND_VOICE_SPEC.md`）。

### D-05 资源规格 `[暂定·可扩展]`

- **范围**：第 7.1 节的资源类型清单，以及第 7.5 节的大小上限。两者都还没有定稿，最终值要等真实插件写出来之后再定。
- **现阶段必须做**：
  - **上限放在配置文件里**：所有上限写在 `build-logic/asset-spec.toml`。构建任务和运行时代码都从这里读取，不得写成代码常量。
  - **插件可以单独放宽**：插件可以在 `kernelPlugin { assetLimits { ... } }` 中放宽某一项上限，必须填写 `reason`。构建报告里会列出所有放宽项。
  - **报错信息要能指导下一步**：超限时报错必须写明当前值、上限，以及放宽的方法。
  - **类型注册表**：
    - 在 `build-logic` 中，每种资源类型注册为一个 `AssetTypeHandler`，负责校验、转换和生成索引。
    - 在运行时，每种资源类型注册为一个 `AssetRenderer`。
    - 新增类型时，只新增一个 handler、一个 renderer 和一个 `AssetRef` 子类型，不修改已有类型的代码。
  - **`raw/` 兜底目录**：可以放任何格式，只校验大小和许可。运行时用 `assets.openRaw(key)` 获得只读流。暂不支持的格式（字体、数据文件、模型等）可以先放在这里。
  - **索引向前兼容**：`index.json` 带 `schemaVersion` 字段。读取时忽略不认识的字段，遇到不认识的类型就按 raw 处理，不报错。
- **禁止**：执行模型不得收紧任何上限，不得删除 `raw/` 目录，不得移除放宽机制。
- **完成标准**：用户根据实际插件确定上限的最终值和类型清单，并确认验收。

### D-06 前台服务 `[预留]`

- `TaskScheduler` 中保留 `ForegroundTask` 接口，标注 `@Deferred("D-06")`。
- 实现时由内核持有唯一的前台 Service，插件只提交任务描述。
- 需要处理 Android 14 起强制要求的前台服务类型声明，以及常驻通知。
- 插件仍然不能自己启动 Service。

### 登记表与代码的一致性检查

- `plugin-api` 中定义注解 `@Deferred(id: String)`，所有占位代码都用它标注。
- 单元测试 `DeferredRegistryTest` 解析本文件第 2 节，检查两件事：
  - 每个状态为"延后"、"暂定"或"预留"的 ID，代码里至少有一处 `@Deferred` 标注。
  - 代码里出现的每个 ID，在登记表里都存在。
- Gradle 任务 `./gradlew deferredReport` 列出所有未完工的位置，以及所有资源上限放宽项。

## 3. 工程结构

```
app/                     壳：Application、单 Activity、导航宿主、首页、设置、安全模式界面
kernel/                  生命周期、注册表、路由、事件、崩溃处理、隔离、备份、资源账本
  compat/                设备适配层：厂商差异、版本差异、能力检测（第 9 节）
plugin-api/              契约层，插件唯一允许依赖的模块
capabilities/
  security/              Keystore、Tink、应用锁、FLAG_SECURE
  storage/               加密 KV、加密 Room、原子写、媒体库
  permission/            系统权限网关
  media/                 图片加载、Sprite、Lottie、HTML/JS 渲染
  scheduler/             WorkManager、精确闹钟、配额统计；D-06 占位
  notify/                按插件划分的通知渠道
  network/               D-01，当前只有占位
default-assets/          框架默认资源（第 7 节）
plugins/plugin-sample/   示例插件，同时作为模板
build-logic/             convention plugin、代码生成、全部构建检查、asset-spec.toml
docs/  PLAN.md  PLUGIN_DEV_GUIDE.md  DEVICE_NOTES.md  CATALOG.md  INSTALL.md
AGENTS.md
```

**依赖规则**（违反时构建失败）：
- `plugins/*` 只能依赖 `:plugin-api`。
- `capabilities/*` 不能依赖 `plugins/*`。
- `app` 自动依赖 `plugins/` 下的所有模块。

**插件 ID**：
- 格式为 `[a-z][a-z0-9_]{2,31}`。
- 插件包名固定为 `<base>.plugin.<id>`，崩溃归因依赖这条规则。
- **ID 一经使用永不修改。** 它是插件数据目录、密钥和资源的命名空间，改了 ID 就等于丢掉旧数据。

## 4. 契约层（plugin-api）

### 4.1 插件声明：写在 Gradle 里，由构建期生成代码

```kotlin
// plugins/plugin-xxx/build.gradle.kts
plugins { id("mk.plugin") }

kernelPlugin {
    id = "sample"
    displayName = "示例"
    dataVersion = 1                      // 数据结构每次变更时 +1
    permissions(Permission.CAMERA)       // 必须与插件 AndroidManifest 中的 uses-permission 一致
    sensitive = false                    // true 时启用防截屏，并默认单独加锁
    background = BackgroundPolicy.None   // None / Deferrable / Exact
    // assetLimits { image(maxBytes = 2.MB, reason = "...") }   // D-05，按需放宽
    // allowedHosts("...")               // D-01 未完成，写了会构建失败
}
```

`build-logic` 根据这个声明生成两样东西：

- 插件模块内的 `GeneratedManifest` 对象。
- app 模块内的 `PluginIndex`，一张静态表，包含所有插件的元数据，以及插件类的延迟构造引用。

安全模式只读 `PluginIndex` 中的元数据，不会构造任何插件实例。

### 4.2 接口

```kotlin
interface Plugin {
    /** APP 启动时调用。只登记路由、服务、首页入口，不做 IO，耗时超过 5 ms 记一次警告。 */
    fun register(registry: PluginRegistry)

    /** 首次进入插件页面，或收到声明过的事件时调用。 */
    suspend fun activate(ctx: PluginContext) {}

    /** 不保证会被调用（进程可能直接被杀）。这里不能放任何必须完成的工作。 */
    suspend fun deactivate() {}
}

interface PluginContext {
    val pluginId: String
    val scope: CoroutineScope          // SupervisorJob；插件停用时取消；未捕获异常计入该插件
    val storage: PluginStorage         // 加密 KV、加密 Room、原子文件写
    val media: MediaStore              // 运行时媒体，例如导入的图片、拍摄的照片
    val assets: AssetService           // 默认资源和本插件自带资源
    val permissions: PermissionGate    // 系统权限申请
    val scheduler: TaskScheduler       // 后台任务的唯一入口
    val notifications: Notifier
    val events: EventBus
    val services: ServiceLocator
    val device: DeviceCapabilities     // 只读的能力检测结果（第 9 节），不暴露厂商信息
    val log: PluginLogger              // 输出前自动脱敏
    @Deferred("D-01") val http: PluginHttp
}
```

### 4.3 插件状态

| 状态 | 含义 |
|---|---|
| `REGISTERED` | 已登记，尚未激活 |
| `ACTIVE` | 已激活 |
| `INACTIVE` | 已停用 |
| `DISABLED` | 被用户手动关闭 |
| `QUARANTINED` | 被自动隔离，原因有两种：连续崩溃、数据迁移失败 |
| `DATA_LOCKED` | 检测到降级：本地数据版本高于代码声明的版本，拒绝打开数据 |

插件处于后三种状态时不会被激活。首页显示原因，并提供处理入口。

## 5. 安全（由框架负责）

### 5.1 责任划分

| 由框架负责 | 由插件负责 |
|---|---|
| 静态加密、密钥管理、备份加密 | 业务逻辑本身正确 |
| 系统权限网关，以及每个插件的授权记录 | 只申请真正需要的权限 |
| 组件导出策略、文件分享（FileProvider） | 只通过 `PluginContext` 获取各项能力 |
| 日志与崩溃记录脱敏 | 不把敏感数据写进日志的消息模板 |
| WebView 沙箱 | HTML/JS 资源不引用外部地址 |
| 应用锁、防截屏、剪贴板敏感标记 | 正确声明 `sensitive` |
| 抹平设备差异（第 9 节） | 不自行判断机型 |
| 在构建期执行全部规则检查 | |

### 5.2 密钥与加密

```
Keystore 主密钥（AES-256-GCM，不可导出，不要求用户认证）
  └─ 加密保存每个插件的数据密钥（随机生成，用 Tink 管理 keyset）
        ├─ 派生 SQLCipher 数据库口令
        ├─ 加密 KV：DataStore + Tink Aead
        └─ 加密文件：Tink StreamingAead，媒体文件和渲染缓存都用它
```

- 主密钥**不能**设置 `setUserAuthenticationRequired`。设置了这个选项后，只要用户修改锁屏方式或者新增指纹，密钥就会永久失效，数据随之无法解密。
- 生成主密钥时优先使用 StrongBox，生成失败就回退到 TEE。实际使用的是哪一种，记录在诊断页。不得要求设备必须支持 StrongBox。
- 插件目录下写入的所有内容一律加密，包括缓存。只有打包在 APK 里的资源不加密，因为它们本来就是公开内容。
- 启动时先用一条测试数据验证主密钥能否正常解密。失败时进入**恢复模式**：不生成新密钥，不删除任何数据，提示用户从冷备恢复，并记录设备信息。部分厂商的系统升级后会出现 Keystore 密钥丢失，靠这个模式兜底。

### 5.3 系统权限网关

- 插件申请权限必须调用 `ctx.permissions.request(...)`。网关检查三件事：这个权限是否已在 `kernelPlugin` 中声明、该插件的授权记录、系统授权状态。三项都通过后才弹出系统授权框。
- 授权结果有四种状态：已授权、部分授权（Android 14 起的"仅允许访问所选照片"）、已拒绝、永久拒绝（需要用户去系统设置里打开）。插件必须处理全部四种。
- 每个插件的授权记录分开保存，设置页可以按插件撤销授权。
- 用户在系统设置里撤销权限时，系统会直接杀掉进程，框架在下次启动时重新检查。
- 在 `PermissionGate` 确认授权后，插件可以直接调用对应的平台 API，例如 CameraX 或传感器。第 10 节"禁止导入"列表中的能力除外，那些能力必须走 `PluginContext`。

### 5.4 组件、Intent 与文件分享

- 只有启动用的 Activity 由本工程设为 `exported=true`。
- 依赖库自带的导出组件（例如 WorkManager 的 `DiagnosticsReceiver`、profileinstaller 的 `ProfileInstallReceiver`）必须受 signature 级或系统级权限保护（例如 `android.permission.DUMP`），并逐条写进 `build-logic/exported-allowlist.txt`。修改这份白名单需要用户批准。
- 构建检查扫描合并后的 manifest：导出组件只要不是启动 Activity，也不在白名单里，构建就失败。
- v1 不接收外部 Intent，也不支持 deep link。
- 向外分享文件只能通过 FileProvider。每个插件有自己独立的路径，授权方式为临时只读 URI。

### 5.5 界面层

**应用锁**：

- 应用锁只是界面门禁，不负责数据加密。数据加密由 5.2 负责。
- 全局应用锁默认关闭，可以在设置里开启。
- 声明了 `sensitive = true` 的插件默认单独加锁，用户可以逐个关闭。
- 验证方式为 `BIOMETRIC_WEAK | DEVICE_CREDENTIAL`。这个组合在 API 28 到最新版本上都可用。很多厂商的人脸识别只达到 Class 2 等级，用 STRONG 会导致验证失败。
- 解锁后，只要 APP 在前台就保持解锁状态。APP 进入后台超过 2 分钟后重新上锁，时长可以在设置里调整。
- 设备没有设置安全锁屏时，应用锁无法启用。这时敏感插件的入口显示提示，建议用户设置锁屏，但不阻止访问。
- 开启了全局应用锁时，在安全模式和恢复模式中导出冷备之前，也必须先通过验证。
- 应用锁使用 BiometricPrompt，不依赖 GMS，也不绑定任何加密密钥。

**防截屏**：声明了 `sensitive = true` 的插件，在页面显示期间设置 `FLAG_SECURE`。系统会禁止截屏，多任务界面中的缩略图也会被隐藏。

**剪贴板**：插件复制到剪贴板时，可以要求标记为敏感内容（API 33 及以上为 `EXTRA_IS_SENSITIVE`），框架会在 60 秒后清空剪贴板。

### 5.6 日志与崩溃记录

- 日志只保存在本地，单个文件按大小轮转，总大小设上限。release 包不输出 debug 级别的日志。
- 输出前统一脱敏：令牌、手机号、身份证号、邮箱、长串十六进制或 Base64 字符串。
- 应用内提供日志查看页。导出日志时需要用户手动确认。

### 5.7 关闭 Android 自带备份

设置 `allowBackup=false`，并用 `dataExtractionRules` 排除全部内容。原因有两个：

- 自带备份恢复到新设备后，数据由原设备的 Keystore 加密，新设备无法解密。
- 没有 GMS 的设备上，云端备份本来就用不了。

备份由框架自己的冷备负责（6.5）。

## 6. 可靠性

### 6.1 基本假设：进程随时可能被杀

- 进程被杀时，系统不会回调 `onDestroy` 或 `deactivate`。`Application.onTerminate` 在真机上永远不会被调用。
- 插件必须**一改动就持久化**，例如对草稿做防抖自动保存，不能依赖"退出时再保存"。
- 界面状态用 `rememberSaveable` 和 `SavedStateHandle` 保存，被系统回收后能恢复到原来的位置。
- 后台任务必须满足两点：重复执行不会出错（幂等）；执行到一半被杀后，能从检查点继续。

### 6.2 原子写

| 写入对象 | 做法 |
|---|---|
| 单个文件 | `AtomicFile`：先写临时文件，`fsync`，然后 rename 替换原文件。`PluginStorage.writeAtomic` 封装这个过程，插件不能直接操作 `File` |
| KV | DataStore 本身就是原子写，不需要额外处理 |
| 数据库 | Room 默认使用 WAL 模式。一次逻辑操作涉及多处改动时，必须放进同一个事务 |
| 文件和数据库行的组合（比如一张图片加一条记录） | 写入顺序：先写文件（按 SHA-256 命名，写入后不再修改），再在事务中写数据库行。删除顺序：先删数据库行，文件由孤儿清理回收 |
| 启动时恢复 | 清理残留的 `*.tmp` 文件。孤儿清理在空闲时运行，运行备份期间暂停 |

按这个顺序操作，任何时候被杀，结果都只可能是"旧状态"、"新状态"或"新状态外加几个孤儿文件"，不会出现数据库记录指向一个不存在的文件。

### 6.3 崩溃处理与隔离

- **插件协程内的异常**：由该插件 scope 的 `CoroutineExceptionHandler` 捕获，不会导致整个 APP 崩溃，但会计入该插件的崩溃次数。
- **未捕获异常**（包括 Compose 渲染时抛出的异常，Compose 没有错误边界）：全局 `UncaughtExceptionHandler` 先同步写一条崩溃记录（追加写，然后 `fsync`），再交给系统默认处理器。
- **归因**：从异常堆栈中找出第一个包名为 `<base>.plugin.<id>.` 的栈帧，就能确定是哪个插件导致的。
- **自动隔离**：同一插件在 10 分钟内崩溃 2 次，或者连续 3 次启动都崩溃，就把它设为 `QUARANTINED`。首页提示隔离原因，用户可以手动解除。
- **内核安全模式**：首帧绘制完成并稳定运行 10 秒后，写入"启动成功"标记。连续 3 次启动都没有写入这个标记，就进入安全模式。安全模式不构造任何插件，只提供以下功能：设置、启用和停用插件、冷备导出与恢复、日志查看、崩溃记录查看。
- **退出原因**：启动时读取 `ActivityManager.getHistoricalProcessExitReasons`（API 30 及以上），区分用户主动清理、内存不足被杀、崩溃和 ANR。用户主动清理不计入崩溃次数。部分厂商系统上这个接口返回的数据不完整，所以框架自己的崩溃记录是主要依据，这个接口只作辅助。API 28 和 29 上没有这个接口，只依赖崩溃记录。

### 6.4 数据版本与迁移

- 框架为每个插件记录已经落盘的 `dataVersion`。
- **升级**：代码声明的版本高于已记录的版本时，框架先做一次迁移前快照，再激活插件执行 Room 迁移。迁移成功后更新记录的版本号。迁移失败时恢复快照，并把插件设为 `QUARANTINED`，原因写"迁移失败"。
- **降级**：代码声明的版本低于已记录的版本时，把插件设为 `DATA_LOCKED`，不打开它的数据，防止旧代码损坏新格式的数据。
- Room 必须开启 schema 导出，每一个迁移都要有对应的测试。

### 6.5 备份

| | 热备（本地快照） | 冷备（导出文件） |
|---|---|---|
| 存放位置 | `filesDir/backups/`，在 APP 私有目录内 | 用户通过 SAF 选择的位置，在 APP 之外 |
| 触发时机 | 自动执行：APP 进入后台且距上次快照超过 24 小时；每次数据迁移前 | 手动导出；或者授权一个目录后，按周期自动导出 |
| 能防范的问题 | 迁移失败、插件逻辑错误损坏数据 | 卸载、恢复出厂、换手机、APK 降级 |
| 防范不了的问题 | 卸载、换手机（私有目录会随之删除） | 两次备份之间产生的新数据 |
| 保留策略 | 自动快照保留最近 3 份，每次迁移前快照保留 1 份，总大小设上限 | 由用户管理，超过 N 天没有冷备时提醒 |
| 加密方式 | 文件保持原有加密，数据密钥仍由本机 Keystore 保护，只能在本机恢复 | 用口令派生的密钥加密，可以在任何设备上恢复 |

**快照的一致性**：
- 数据库用 SQLite 的在线备份机制复制，复制期间插件可以继续写入。M3 采用 `ATTACH DATABASE <tmp> AS _sky_online_bak KEY <hexPass>` 配合 `SELECT sqlcipher_export('_sky_online_bak')` 在线导出到 `.tmp` 后原子重命名，确保导出副本在磁盘上全程保持 SQLCipher 加密（同时内置真机自检对比 `sqlcipher_export` 与 `VACUUM INTO` 的密文头校验）。
- 媒体文件写入后不再修改。复制顺序是先数据库后媒体文件。
- 备份期间暂停孤儿清理，这样快照里的数据库记录引用的文件一定都在。

**冷备格式（`.mkbak`）**：
- 文件头：格式版本、APP 版本、KDF 参数和盐值、每个插件的 ID 与 `dataVersion`、每个条目的 SHA-256。
- 内容：所有插件的数据，以及用备份密钥重新加密后的各插件数据密钥。
- 备份密钥由口令派生：使用 Argon2id（需要引入经过审查的库）；不想引入库时，用 PBKDF2-HMAC-SHA256，迭代至少 60 万次。
- 为了让周期自动导出不必每次输入口令，派生出的备份密钥会再用 Keystore 加密保存在本机。在新设备上恢复时仍然需要输入口令。
- **忘记口令后冷备无法恢复。** 用户已经接受这一点。设置口令时仍然必须明确告诉用户。

**恢复流程**：
1. 校验文件头和每个条目的哈希。
2. 解压到暂存目录。
3. 停用所有插件。
4. 把当前数据整体改名为 `pre-restore`，再把暂存目录改名为正式目录。
5. 重启进程。
6. 下次启动成功后，删除 `pre-restore`。

### 6.6 场景对照表

| 场景 | 结果 | 框架的处理 |
|---|---|---|
| 用户在多任务界面划掉 APP | 进程被杀，没有任何回调 | 数据已经实时持久化，不计入崩溃次数。部分厂商会把 WorkManager 的任务一并清掉，WorkManager 会在下次启动时自动重新排期 |
| 系统因内存不足杀掉后台进程 | 同上 | 同上，并且界面状态可以恢复 |
| 强行停止 | 系统取消这个 APP 的全部闹钟和后台任务，直到用户再次打开 | 这是系统行为，无法绕过。下次启动时重新排期，在引导页说明这一点 |
| 重启手机 | 精确闹钟被系统清除 | 内核注册开机广播（不导出），开机后重新登记精确闹钟。WorkManager 自己会处理重新排期 |
| 插件运行时崩溃 | APP 闪退 | 记录崩溃并归因到插件，达到阈值后自动隔离 |
| 内核连续启动失败 | 无法正常使用 | 进入安全模式，可以导出冷备 |
| 写入过程中被杀或断电 | | 原子写保证文件要么是旧内容，要么是新内容 |
| 数据迁移失败 | | 恢复迁移前快照，隔离该插件 |
| Keystore 读取失败 | 数据无法解密 | 进入恢复模式，不删除数据，不生成新密钥 |
| 新版 APK 有 bug，需要退回旧版 | release 签名的 APK 不能降级覆盖安装，只能先卸载，而卸载会删除全部数据 | **安装新版之前必须做一次冷备。** 退回流程：卸载，安装旧版，导入升级前的冷备。如果安装的是 debuggable 包，可以用 `adb install -r -d` 降级并保留数据 |
| 换手机、恢复出厂、卸载重装 | 私有目录和 Keystore 都会被清空 | 只能用冷备加口令恢复 |
| 手机丢失 | | 静态加密加应用锁。冷备文件本身也受口令保护 |

### 6.7 不再参与构建的插件留下的数据

某个插件从构建中移除后，它的数据目录仍然保留。设置页列出这些"孤儿插件数据"，用户可以选择导出或删除。框架不会自动删除。

## 7. 资源系统

本节的类型清单和大小上限属于 D-05 `[暂定·可扩展]`，规则见第 2 节。

### 7.1 资源类型

| 类型 | 接受的格式 | 渲染方式 | 说明 |
|---|---|---|---|
| 矢量图 | SVG | 构建期转换为 VectorDrawable（首选，支持着色和深色主题）；转换失败的保留原 SVG，运行时用 coil-svg 渲染 | 滤镜、复杂渐变、文字等特性可能转换失败 |
| 静态位图 | PNG、JPEG、WebP | Coil，按显示尺寸解码 | 每张只提供一份高分辨率原图，不需要按屏幕密度准备多份 |
| 动态图 | GIF、动态 WebP | Coil 的 AnimatedImageDecoder（API 28 及以上） | 离开屏幕时停止播放 |
| 精灵图 | 一张 PNG 或 WebP 加一份 `.sprite.json` 帧描述 | 框架提供的 `SpriteImage`，用 Canvas 按帧绘制 | |
| 矢量动画 | Lottie JSON | lottie-compose | **首选的动效格式。** 原生渲染，不依赖 WebView |
| HTML 待渲染图 | HTML 加同目录下的 CSS 和图片 | 快照模式：离屏渲染一次，生成位图后缓存；实时模式：页面上直接嵌入 WebView | 优先用快照模式 |
| JS 动效 | HTML 加 JS | 嵌入沙箱 WebView 播放 | 能用 Compose 动画或 Lottie 实现的，就不要用 JS |
| 音频 | OGG、MP3、M4A | D-04 `[预留]` | 现阶段只保留类型和存放目录 |
| 其他 | 任意格式 | `assets.openRaw(key)` 返回只读流，由插件自行处理 | `raw/` 兜底目录，见 D-05 |

### 7.2 资源的四种来源与存放位置

| 来源 | 存放位置 | 是否加密 | 生命周期 |
|---|---|---|---|
| 框架默认资源 | `:default-assets` 模块，资源名前缀 `sys_`，原始文件放在 `assets/sys/` | 否（打包在 APK 内） | 随 APK 更新 |
| 插件自带资源 | 源文件放在插件模块的 `src/main/plugin-assets/`，构建后进入 `assets/plugins/<id>/`；转换出的 VectorDrawable 使用前缀 `p_<id>_` | 否（打包在 APK 内） | 随 APK 更新 |
| 运行时媒体 | `filesDir/plugins/<id>/media/<sha256>.<ext>`，元数据存在插件数据库里 | 是 | 由插件管理，包含在备份内 |
| 渲染缓存（HTML 快照、缩略图） | `cacheDir/plugins/<id>/render/` | 是 | 随时可能被清除，不进备份 |

插件只能读取默认资源和它自己的资源，不能读取其他插件的资源。

### 7.3 默认资源与插件自带资源的边界

**框架提供的默认资源**（资源 key 属于契约的一部分，保持稳定）：
- **通用图标**：从 Material Symbols 中挑选的子集，转换为 VectorDrawable 后放入 `default-assets`，初版约 80 到 120 个。涵盖导航、增删改、搜索、分享、设置、排序与筛选、状态提示、常见文件类型等类别。完整清单写在 `docs/CATALOG.md`。不使用 `material-icons-extended` 依赖，因为 Google 已经停止更新它，而且体积很大。
- **状态插画**：空状态、加载失败、没有权限、没有数据、安全模式、离线（为 D-01 预留）。
- **占位图**：图片加载中、图片加载失败、默认头像、插件默认图标。插件没有提供自己的图标时，框架按插件名称的首字自动生成一个文字图标。
- **反馈动效**：加载、成功、失败，使用 Lottie。
- **通知小图标**：单色图标。
- **主题 token**：颜色、字体、形状（MaterialTheme）。这些不是图片，但同样属于默认内容，插件不得硬编码颜色。

**插件自带资源**：
- 插件自己的图标。可以不提供，不提供时使用框架生成的文字图标。
- 所有带业务含义的图片，例如领域插画、贴图、精灵图、背景图。
- HTML 模板、JS 动效、Lottie 动画、音效、`raw/` 中的其他文件。

**判定规则**：
1. 资源带有业务含义的，由插件自带。
2. 资源语义通用，并且框架界面本身或至少两个插件都需要的，可以**提议**升级为默认资源。由用户批准，批准后把资源移入 `default-assets`，原插件改为引用默认资源。执行模型不得自行升级。
3. 插件不能覆盖或修改默认资源。
4. 默认资源 key 以 Kotlin 类型（`SysAsset.Icon.Delete` 这类）的形式提供，写错名字会直接编译失败。
5. 已经发布的默认资源 key 不删除，只标记为 `@Deprecated`。
6. 一个插件即使完全不提供任何资源，界面也必须完整可用。`plugin-sample` 不带任何自带资源，用来验证这一条。

### 7.4 接口

```kotlin
interface AssetService {
    fun sys(key: SysAsset): AssetRef            // 默认资源
    fun bundled(key: BundledAsset): AssetRef    // 本插件自带资源，key 由构建期生成的 PluginAssets 提供
    fun openRaw(key: BundledAsset.Raw): InputStream   // raw/ 目录，D-05
}

interface MediaStore {                          // 运行时媒体
    suspend fun import(uri: Uri): MediaRef      // 来自 Photo Picker 或 SAF 文件选择器
    suspend fun put(source: Source, mime: String): MediaRef
    suspend fun delete(ref: MediaRef)
    fun observe(): Flow<List<MediaRef>>
}

// 每种类型对应一个 AssetRenderer；新增类型时只新增子类型和 renderer（D-05）
sealed interface AssetRef  // Vector / Bitmap / Animated / Sprite / Lottie / Html / Script / Audio(D-04) / Raw

@Composable fun AssetImage(ref: AssetRef, contentDescription: String?, modifier: Modifier = Modifier, tint: Color? = null)
@Composable fun SpriteImage(ref: AssetRef, animation: String, modifier: Modifier = Modifier)
@Composable fun LottieAsset(ref: AssetRef, modifier: Modifier = Modifier, iterations: Int = 1)
@Composable fun HtmlContent(ref: AssetRef, mode: HtmlMode = HtmlMode.Snapshot, params: Map<String, String> = emptyMap(), modifier: Modifier = Modifier)
@Composable fun ScriptAnimation(ref: AssetRef, modifier: Modifier = Modifier)
```

插件禁止直接使用 Coil、`WebView`、`BitmapFactory`。全部图片都由内核里同一个 ImageLoader 加载，内存才能统一管理。

### 7.5 构建期资源管线（D-05 `[暂定·可扩展]`）

插件资源的目录结构：

```
plugins/plugin-xxx/src/main/plugin-assets/
  vector/   *.svg
  image/    *.png *.jpg *.webp
  anim/     *.gif *.webp *.json(Lottie)
  sprite/   name.png + name.sprite.json
  html/     name/index.html 及其引用的文件
  script/   name/index.html + *.js
  audio/    D-04 预留
  raw/      任意格式（D-05 兜底）
  assets.yaml   每个文件的来源和许可
```

`build-logic` 依次执行以下任务，任何一步失败，构建都会失败。`default-assets` 模块走同一套流程。每种类型的处理逻辑都由对应的 `AssetTypeHandler` 实现。

1. **校验**：
   - 文件格式必须在所在目录允许的范围内，并且用文件头的魔数核对真实格式，不能只看扩展名。`raw/` 不校验格式。
   - 文件名只能包含 `[a-z0-9_]`。
   - 大小上限从 `build-logic/asset-spec.toml` 读取。下面是当前的暂定值，不是定稿：

     | 项目 | 暂定上限 |
     |---|---|
     | 静态位图 | 1 MB，最长边 4096 px |
     | 动态图 | 2 MB |
     | Lottie | 1 MB |
     | raw 单个文件 | 5 MB |
     | 单个插件的资源总量 | 10 MB |

   - 插件可以通过 `kernelPlugin { assetLimits { ... } }` 放宽单项上限，必须写明 `reason`。
2. **SVG 转换**：使用 AGP `sdk-common` 库里的 `Svg2Vector` 把 SVG 转成 VectorDrawable。转换失败的文件保留原 SVG，并输出警告。
3. **HTML 和 JS 静态扫描**：
   - 禁止引用外部地址：`http://`、`https://`、`//` 开头的地址。
   - 禁止使用 `fetch`、`XMLHttpRequest`、`WebSocket`、`import()`。
   - 所有被引用的本地文件都必须存在。
4. **生成访问器**：用 KotlinPoet 生成类型安全的 `PluginAssets` 对象，例如 `PluginAssets.Image.cover`、`PluginAssets.Raw.dictionary`。
5. **生成索引**：输出 `assets/plugins/<id>/index.json`，带 `schemaVersion` 字段，记录每个资源的类型、尺寸和帧信息。打包进 APK 的资源已经受 APK 签名保护，运行时不再校验哈希。
6. **许可检查**：`assets.yaml` 必须覆盖目录里的每一个文件。这是 D-02 的前置条件。
7. **报告**：输出每个插件的资源占用，以及所有放宽项，汇总进 `deferredReport`。

运行时导入的媒体（`MediaStore.import`）也有上限，同样写在 `asset-spec.toml` 中。导入的大图按显示尺寸解码，原图照常保存。

### 7.6 渲染与内存

- 内核持有全局唯一的 ImageLoader。内存缓存设置上限。v1 关闭磁盘缓存，原因是磁盘缓存会以明文保存图片，而且目前没有网络图片需要缓存。
- ImageLoader 注册三个自定义 Fetcher：`sys://`、`bundled://`、`media://`。`media://` 读取时用流式方式解密。
- **WebView 实例池**：最多同时存在 2 个实例（1 个实时显示，1 个用于生成快照）。离开插件页面或收到内存压力回调时销毁。插件不能持有 WebView 的引用。
- **HTML 快照**：
  - 经 `HUAWEI (OCE-AN10)` 真机实测确认：不在 `Application` 中全局调用 `WebView.enableSlowWholeDocumentDraw()`（该全局开关会关闭进程内所有 WebView 的 Chromium 视口分块裁剪并拖慢主壳层 GPU 帧率）；M4 生成快照时采用视口级硬件/软件位图捕获。
  - 快照缓存的 key 为 `sha256(模板内容 + 参数 + 尺寸 + 主题 + 屏幕密度)`。
- **WebView 沙箱配置**：
  - 通过 `WebViewAssetLoader` 加载内容，插件只能访问自己的 `/plugins/<id>/` 路径。
  - 设置 `allowFileAccess=false`、`allowContentAccess=false`。
  - 只有 JS 动效类型的资源开启 JavaScript。v1 不暴露任何 JS Bridge。
  - `shouldOverrideUrlLoading` 拦截所有页面跳转。
  - `shouldInterceptRequest` 拒绝所有不在本插件资源命名空间内的请求。
  - 注入 CSP：`default-src 'self'; connect-src 'none'`。
  - 深色主题通过 CSS 变量传入页面，同时关闭 WebView 的算法深色（`WebSettingsCompat.setAlgorithmicDarkeningAllowed(false)`）。
- **能力检测与降级**：所有 androidx.webkit 的高级特性，使用前都要先用 `WebViewFeature.isFeatureSupported` 检测。不支持时按以下方式降级：快照模式不可用时显示占位图，实时模式不可用时显示"当前设备不支持"的提示。不同厂商的 WebView 实现和版本差异见 9.4。

## 8. 后台与内存

- **资源账本**：插件的协程、事件订阅、后台任务、文件句柄都通过 `PluginContext` 创建，内核按插件 ID 记录。插件停用时，内核逐项释放它名下的所有资源。
- **自动停用**：离开插件 5 分钟后，或者收到 `onTrimMemory` 回调时，内核停用该插件，并把内存压力的级别转发给它。
- **后台任务**：插件不能自己启动 Service 或常驻线程，所有后台任务都通过 `TaskScheduler` 提交，并且必须先在 `kernelPlugin` 中声明。内核按插件统计执行次数和执行时长。任务分三类：
  - **可延迟任务**（`BackgroundPolicy.Deferrable`）：由 WorkManager 执行。周期任务的最短间隔是 15 分钟，在国产系统上还可能被推迟。
  - **精确定时**（`BackgroundPolicy.Exact`）：适合提醒这类需要准时执行的任务，由 `AlarmManager.setExactAndAllowWhileIdle` 实现。只有当至少一个插件声明了 Exact 时，构建才会把相关权限加进 manifest：API 33 及以上用 `USE_EXACT_ALARM`；API 31 和 32 用 `SCHEDULE_EXACT_ALARM`，并设置 `maxSdkVersion=32`。开机后由内核重新登记全部闹钟。
  - **前台服务**：D-06 `[预留]`。
- **通知**：每个插件使用独立的通知渠道（渠道 ID 带插件前缀），用户可以在系统设置中按插件关闭通知。需要处理 API 33 引入的 `POST_NOTIFICATIONS` 权限。插件不能从后台直接拉起界面（Android 10 起受限），需要提醒用户时一律改用通知。
- **后台保活引导**：见 9.4。只有当至少一个插件声明了后台任务时，才向用户展示引导页。
- **诊断页**：按插件显示状态、已获授权的权限、存储占用、崩溃次数、后台任务统计。另外显示设备适配信息（见 9.5）。
- **不做多进程。** 插件都是可信的，多进程只会增加通信和调试成本。

## 9. 设备适配

### 9.1 原则

- **不依赖 GMS**，也不依赖任何厂商 SDK。
- **按能力检测，不按机型判断。** 能用 API 级别或 `isFeatureSupported` 判断的，就不读 `Build.MANUFACTURER`。厂商信息只用来决定显示哪一种设置引导。
- **厂商差异集中处理。** 所有差异处理代码都放在 `kernel/compat/` 中，插件看不到厂商差异。插件只能通过 `ctx.device` 读取能力检测的结果，例如"是否支持精确闹钟"、"WebView 快照是否可用"、"当前是部分照片授权还是完整授权"。
- **发现新的厂商问题**，先记入 `DEVICE_NOTES.md`，再在 `compat/` 中处理。不得在插件里做特殊处理。

### 9.2 Android 版本差异

| 变化 | 版本 | 框架的处理 |
|---|---|---|
| 分区存储 | API 29 | 只使用私有目录、SAF 和 Photo Picker。不申请 `WRITE_EXTERNAL_STORAGE` |
| 限制从后台启动 Activity | API 29 | 插件需要提醒用户时改用通知 |
| 进程退出原因 API | API 30 | API 28 和 29 只依赖框架自己的崩溃记录 |
| 精确闹钟权限 | API 31 / 33 / 34 | 见第 8 节。API 34 起 `SCHEDULE_EXACT_ALARM` 默认拒绝，所以 API 33 及以上改用 `USE_EXACT_ALARM` |
| 通知权限 | API 33 | 由 `PermissionGate` 统一申请 |
| Photo Picker、按媒体类型划分的读取权限 | API 33 | 使用 `PickVisualMedia`。系统没有 Photo Picker 且没有 GMS 时，它会自动回退到 `ACTION_OPEN_DOCUMENT`，在无 GMS 设备上实测确认 |
| 部分照片授权 | API 34 | `PermissionGate` 返回"部分授权"状态，见 5.3 |
| 前台服务必须声明类型 | API 34 | D-06 |
| 非线性字体缩放，最高 200% | API 34 | 文本一律使用 sp，不给文本容器写死高度。在 200% 字体下验收 |
| 强制全面屏（edge-to-edge） | targetSdk 35 | 壳统一处理 WindowInsets，插件页面使用框架提供的 Scaffold |
| 16 KB 内存页 | Android 15 起的部分设备 | 所有 .so 文件必须按 16 KB 对齐，由构建检查保证（SQLCipher 等带 native 库的依赖用支持 16 KB 的版本） |
| 预测性返回手势 | Android 15 / 16 | 开启 `enableOnBackInvokedCallback`，插件用 `BackHandler`，不得拦截系统返回事件 |
| 大屏忽略方向锁定 | targetSdk 36 | 不锁定屏幕方向，界面按 window size class 适配手机、折叠屏和平板 |

### 9.3 屏幕与显示

- 处理刘海、挖孔屏、手势导航和三键导航的 insets。
- 支持深色模式。在主题中设置 `forceDarkAllowed=false`，防止厂商的强制深色把界面颜色反转错误。小米、OPPO 等厂商有这类功能。
- 处理系统字体替换和"显示大小"调整：不按像素写死布局，在最大显示大小加 200% 字体的条件下检查界面是否截断。

### 9.4 厂商差异

| 问题 | 涉及的厂商 | 处理方式 |
|---|---|---|
| 后台清理与自启动管理 | 华为、荣耀、小米、OPPO/一加、vivo；三星的"休眠应用" | 引导页按厂商给出设置路径。跳转用的 Intent 写在数据表 `compat/vendor_settings.json` 中，每条都要配一个回退方案；全部失败时跳到系统的应用详情页。用 try-catch 包住每次跳转，跳转失败不能导致崩溃 |
| 电池优化 | 所有厂商 | 有插件声明后台任务时，才申请 `REQUEST_IGNORE_BATTERY_OPTIMIZATIONS` |
| 侧载应用的通知默认关闭或被折叠 | 部分国产系统 | 首次需要通知时，引导用户去系统设置打开 |
| 强制深色 | 小米、部分 OPPO | 见 9.3 |
| 安装拦截 | 华为纯净模式、小米安全扫描、OPPO/vivo 安装验证 | 写进 `docs/INSTALL.md`，说明各厂商的放行步骤 |
| WebView 的实现和版本不同 | 华为使用自研的 WebView；其他厂商使用的 Chromium 版本可能较旧 | 启动时记录 WebView 的包名和版本号。高级特性一律先检测再使用，见 7.6 |
| 生物识别强度等级 | 多数厂商的人脸识别只达到 Class 2 | 应用锁使用 `BIOMETRIC_WEAK \| DEVICE_CREDENTIAL`，见 5.5 |
| StrongBox 不一定可用，系统升级后可能丢失 Keystore 密钥 | 不固定 | StrongBox 生成失败时回退到 TEE；密钥丢失时进入恢复模式，见 5.2 |
| 进程退出原因数据不完整 | 部分国产系统 | 见 6.3 |

### 9.5 适配矩阵与测试

**`DEVICE_NOTES.md` 的格式**：每台设备记一行，字段如下：

| 厂商 | 系统版本 | API 级别 | 是否有 GMS | WebView 包名和版本 | 密钥位置（StrongBox 或 TEE） | 后台任务实测 | 发现的问题 |
|---|---|---|---|---|---|---|---|

**诊断页的"适配报告"**：
- 一键生成上表中的字段，以及各项权限状态和能力检测结果。
- 内容经过脱敏，不包含任何业务数据。
- 小圈子里的成员可以导出这份报告发给用户，方便扩充适配矩阵。

**后台自测**：诊断页提供一个测试按钮，登记一个 15 分钟后执行的 WorkManager 任务和一个精确闹钟，记录它们的实际执行时间，写进适配报告。

**测试矩阵**：
- **真机（必测）**：用户的鸿蒙 4.1 手机。
- **模拟器（必测）**：API 28、30、33、34、35，以及最新稳定版。另外要测一台折叠屏或平板模拟器，以及一台不带 Google Play 的模拟器镜像。
- **其他厂商（可选）**：小圈子成员的设备，结果记入适配矩阵。
- **每个里程碑的最低验收要求**：在 API 28 模拟器、最新版模拟器和鸿蒙真机上都通过。

**ABI**：release 包包含 `arm64-v8a` 和 `armeabi-v7a`，debug 包额外包含 `x86_64`，供模拟器使用。

## 10. 构建检查清单

文档里的每条规则都有对应的机器检查。

| 规则 | 执行方式 |
|---|---|
| 插件只能依赖 `:plugin-api` | `build-logic` 的依赖检查 |
| 插件禁止导入：`java.net`、`okhttp3`、`javax.net`、`java.io.File*`、`android.content.SharedPreferences`、`android.webkit`、`coil*`、`android.graphics.BitmapFactory`、`android.app.Service`、`android.app.AlarmManager`、`java.lang.Thread`、`java.util.Timer` | detekt 的 `ForbiddenImport` 和 `ForbiddenMethodCall` 规则 |
| 插件禁止读取 `Build.MANUFACTURER`、`Build.BRAND` | detekt 规则 |
| 插件资源名使用 `p_<id>_` 前缀 | Lint 的 `resourcePrefix` 检查，级别提升为 error |
| 合并后的 manifest 中没有 INTERNET 权限（D-01 完成前） | 自定义任务扫描合并后的 manifest |
| 导出组件只有启动 Activity 和白名单中的条目 | 自定义任务扫描合并后的 manifest，对照 `exported-allowlist.txt` |
| 只有在插件声明了 Exact 时，manifest 中才出现精确闹钟权限 | 自定义任务 |
| 主题中 `forceDarkAllowed=false` | 自定义任务 |
| 所有 .so 文件按 16 KB 对齐 | 自定义任务检查打包后的 APK（`zipalign -c -P 16` 加 ELF 段对齐检查） |
| 插件 manifest 中的 `uses-permission` 与 `kernelPlugin.permissions` 一致 | 自定义任务 |
| 插件 ID 的格式正确、全局唯一，包名与 ID 一致 | 自定义任务 |
| 资源管线的各项校验（7.5），上限从 `asset-spec.toml` 读取 | 自定义任务 |
| 未完工登记表与代码一致 | `DeferredRegistryTest` |
| Room schema 已导出，每个迁移都有测试 | Room 配置加单元测试 |
| 提交中不包含密钥 | gitleaks pre-commit hook |

## 11. 里程碑

先做安全和可靠性，再做资源系统。原因是加密方式和目录结构一旦确定、数据开始写入，之后再改就要做数据迁移。

每个里程碑的验收都必须满足 9.5 的最低测试矩阵要求。

### M0 工程初始化 `[已完成]`

- **内容**：
  - git 仓库和 `.gitignore`。
  - 签名 keystore 放在仓库外，并离线备份。
  - gitleaks hook。
  - version catalog，`build-logic` 骨架。
  - 配好 9.5 中的模拟器矩阵。
  - `DEVICE_NOTES.md` 的表格模板，填入鸿蒙真机的第一行数据。
  - `INSTALL.md` 初稿。
- **验收**：空壳 APP 能在测试矩阵中的所有设备上安装运行；提交一个假密钥时被 pre-commit hook 拦下。

### M1 内核骨架 `[已完成]`

- **内容**：`plugin-api`、生命周期与状态机、构建期生成的 `PluginIndex`、路由、事件总线、服务注册、`plugin-sample`、依赖检查、禁止导入检查、`@Deferred` 机制和 `DeferredRegistryTest`。另外包括全面屏处理、预测性返回、深色主题、window size class 适配这些壳层的适配工作。
- **验收**：
  - 用 `./gradlew newPlugin -Pid=xxx` 新建一个插件，不修改任何内核代码就能出现在首页。
  - 故意违反任何一条依赖规则，构建都会失败。
  - 在折叠屏模拟器上，以及最大显示大小加 200% 字体的条件下，界面都没有截断。

### M2 安全与存储 `[已完成]`

- **内容**：Keystore 信封加密（StrongBox 加回退）、Tink、按插件独立的 SQLCipher 数据库、加密 DataStore、`writeAtomic`、权限网关（四种授权状态）、日志脱敏、导出组件检查和白名单、应用锁、`FLAG_SECURE`、剪贴板敏感标记、恢复模式、关闭自带备份、16 KB 对齐检查。
- **验收**：
  - 用 `adb` 拉取私有目录，里面的文件无法读出明文。
  - 插件 A 无法读取插件 B 的数据。
  - 人为制造 Keystore 解密失败后，APP 进入恢复模式，并且没有删除任何数据。
  - 应用锁在 API 28 模拟器和鸿蒙真机上都能正常解锁。

### M3 可靠性 `[已完成]`

- **内容**：崩溃记录与归因、自动隔离、安全模式、读取退出原因、`dataVersion` 管理、迁移前快照、降级锁定、热备、冷备的导出与导入、孤儿数据清理、启动时清理临时文件。
- **验收**：
  - 编写一个脚本：插件循环写入数据，同时反复执行 `adb shell am kill` 和 `adb shell am force-stop`。执行 100 次后，所有文件都能正常解密，数据库的 `PRAGMA integrity_check` 返回 ok。
  - 注入一个会崩溃的插件，它在达到阈值后被自动隔离。
  - 注入一个会让内核启动崩溃的错误，APP 进入安全模式，并且能在安全模式下导出冷备。
  - 冷备导出后卸载 APP，重新安装并导入，数据完整。
  - 在鸿蒙真机上导出冷备，然后在模拟器上导入，数据完整。这一项验证冷备可以跨设备恢复。
  - 把 `dataVersion` 调低后，插件进入 `DATA_LOCKED` 状态。

### M4 资源系统 `[已完成]`

- **内容**：`default-assets` 与 `CATALOG.md`、构建期资源管线（包括 handler 注册表、`asset-spec.toml`、放宽机制、`raw/` 目录）、`AssetService`、`MediaStore`（Photo Picker 加回退）、全局 ImageLoader、`SpriteImage`、Lottie、WebView 沙箱、能力检测与降级、HTML 快照、JS 动效容器、音频预留（D-04）。
- **验收**：
  - `plugin-sample` 不带任何自带资源，界面完整。
  - 一个测试插件能正常显示每一种资源类型，也能读取 `raw/` 中的文件。
  - 资源超过上限时构建失败，报错信息写明放宽方法；按报错信息放宽后构建通过。
  - HTML 资源中引用外部 URL 时，构建失败。
  - WebView 中的页面无法访问其他插件的资源。
  - 在鸿蒙真机上实测 HTML 快照，结果记入 `DEVICE_NOTES.md`。
  - 在不带 Google Play 的模拟器上，图片导入能正常回退到文件选择器。

### M5 后台、通知、诊断与适配 `[已完成]`

- **内容**：
  - 可延迟任务、精确闹钟、开机后重新登记闹钟、配额统计。
  - 按插件划分的通知渠道。
  - 资源账本、内存压力转发。
  - `vendor_settings.json` 和后台保活引导页。
  - 诊断页，包括适配报告和后台自测。
  - D-06 占位。
- **验收**：
  - 插件停用后，LeakCanary 检测不到泄漏，它名下的任务和订阅都已被释放。
  - 在鸿蒙真机上运行后台自测，结果记入 `DEVICE_NOTES.md`。
  - 在模拟器上把引导页的厂商 Intent 全部改成不存在的组件，确认每一条都能回退到应用详情页，不会崩溃。

### M6 AI 开发模板 `[已完成]`

- **内容**：`AGENTS.md`、`PLUGIN_DEV_GUIDE.md`、插件模板、`newPlugin` 任务、用于测试的假 `PluginContext`、提交前检查清单。
- **验收**：让一个新的模型会话只读这两份文档，写出一个测试插件。这个插件要用到存储、系统权限、默认资源和一张自带图片，并且不修改内核代码就能通过全部检查。

## 12. AI 开发规范大纲（M6 产出）

**`AGENTS.md`**，放在仓库根目录：
- 开始工作前的阅读顺序：`PLAN.md` 第 0 节、第 2 节、第 13 节，然后是 `PLUGIN_DEV_GUIDE.md`。
- 硬性规则：
  - 只修改 `plugins/<自己的插件>/`。
  - 所有能力通过 `PluginContext` 获取。
  - 不得放宽任何检查。
  - 不得删除或修改未完工条目。
  - 不得判断机型，设备差异只能通过 `ctx.device` 读取。
- 提交前必须运行：`./gradlew check deferredReport`。

**`PLUGIN_DEV_GUIDE.md`**：
- 新建插件的步骤和 `kernelPlugin {}` 的每个字段。
- 生命周期规则，重点说明 `deactivate` 不保证被调用。
- `PluginContext` 每项能力的用法，各配一个可以直接运行的示例。
- 资源章节：默认资源和自带资源的判定规则、目录结构、当前暂定的上限和放宽方法、`raw/` 的用途、`assets.yaml` 的写法。
- 数据章节：一改动就持久化、事务、`dataVersion` 和迁移测试。
- 权限章节：四种授权状态分别该如何处理。
- 后台章节：三类后台任务分别适合什么场景，以及各自在国产系统上的限制。
- 适配章节：插件需要遵守的界面规则（insets、sp、深色模式、返回手势、不锁定屏幕方向）。
- 禁止事项，以及每一条对应的构建报错信息。
- 当前未完工的能力：网络（D-01）尚不可用，需要联网的功能先不要写；前台服务（D-06）尚不可用。

## 13. 已确认的决策

| 事项 | 决策 |
|---|---|
| 插件形态 | 只做编译期插件 |
| 网络 | 延后，登记为 D-01 `[延后·不可压缩]` |
| 公开到 GitHub | 延后，登记为 D-02 `[延后·不可压缩]`，但密钥防泄漏的措施现在就做 |
| 矢量动画 | 采用 Lottie 作为首选格式 |
| 资源大小上限 | 7.5 中的数值可以用，但只是暂定值，登记为 D-05 `[暂定·可扩展]` |
| minSdk | 28 |
| 冷备口令 | 忘记口令后无法恢复，用户已接受 |
| 应用锁 | 全局锁默认关闭；敏感插件默认单独加锁；验证方式为 `BIOMETRIC_WEAK \| DEVICE_CREDENTIAL`；APP 在后台超过 2 分钟后重新上锁 |
| 设备范围 | 主流 Android 手机，不只限于用户的鸿蒙 4.1 手机，规则见第 9 节 |
| 业务插件 | 由用户另行指定，框架完成之前不开发 |
| 基础包名 | `dev.planetarium.sky`（插件固定为 `dev.planetarium.sky.plugin.<id>`） |
| 壳层与前端融合架构 | `app` 壳层主页通过本地 `WebViewAssetLoader` + 仅限自有源的窄 `WebMessageListener` 100% 无损承载定稿星空票券前端；所有插件页、安全模式与恢复模式采用原生 Compose；插件 WebView 严格保持 7.6 零 JS Bridge 沙箱 |
| 签名与安全前置策略 | 正式 Keystore 通过 `scripts/init-offline-keystore.sh` 在用户本机仓库外离线生成并做双备份；禁 `INTERNET`、关闭自动备份（`allowBackup=false`）、禁强制深色（`forceDarkAllowed=false`）、导出组件白名单与壳层 `assets.yaml` 检查自 M0 起提前生效 |
| 应用命名与收尾开放性升级（v0.7.1） | 应用正式命名为 `kira`；`:kernel` 纯化为无具体能力实现耦合的微内核，由 `:app`（`SkyKernelBootstrap`）承担宿主装配根；参照 DeepSeek Harness 支持「默认插件默认开启（`defaultEnabled = true`）、普通插件默认关闭（`defaultEnabled = false`）、全部插件可卸载与重装（`PluginState.UNINSTALLED`）」以及「默认零耦合、仅由用户显式建立连线才传导数据流的模块管道流机制（`PluginPipeEndpoint` / `KernelPipelineBroker`）」；详见 `docs/arch/KERNEL_AND_RUNTIME.md` 与 `docs/adr/ADR-001`..`ADR-003` |

## 14. 增量架构修订登记簿（2026-11-28 ~ 2026-12-07） `[Mixed: As-Built + Approved-Target]`

为避免正文早期条款与后续已批准演进产生阅读歧义，特此登记 `FW-M6` 之后的全部受控修订：

| 修订日期 | 关联 ADR / 规范 | 状态 | 修订内容与对前文条款的精确覆盖关系 |
|---|---|---|---|
| 2026-11-28 | [`ADR-001`](../adr/ADR-001-app-rename-and-bootstrap-relocation.md) | `[As-Built]` | 应用展示名定为 `kira`，保留 `applicationId = "dev.planetarium.sky"`；`SkyKernelBootstrap` 从 `:kernel` 迁回 `:app`，确保 `:kernel` 零具体能力依赖。 |
| 2026-11-28 | [`ADR-002`](../adr/ADR-002-plugin-uninstalled-state-and-control-ledger.md) | `[As-Built]` | 第 4.3 节插件状态机新增第 7 态 `UNINSTALLED`；`PluginControlStore` 原子持久化 `disabledIds` / `quarantinedIds` / `uninstalledIds` 及三档画质（`power_saver` / `standard` / `ultra`）。 |
| 2026-12-01 | [`ADR-007`](../adr/ADR-007-single-jvm-in-process-kotlin-build-budget.md) | `[As-Built]` | `gradle.properties` 锁定单 JVM `kotlin.compiler.execution.strategy=in-process` 与 `-XX:ReservedCodeCacheSize=192m`，解决 2–4 GiB 环境双守护进程 OOM 与 Lint `MissingClassDetector` 崩溃。 |
| 2026-12-05 ~ 12-07 | [`ADR-006`](../adr/ADR-006-external-skypkg-loader-and-ed25519-tofu.md) | `[Mixed]` | 新增 `:plugin-loader` 模块支持 `.skypkg` 离线导入与 TOFU 指纹锚定 `[As-Built]`；双资产根、全路径组合根统一与 Ed25519 密码学强制验签列为 `[Approved-Target]`（见 `../plugin/EXTERNAL_SKYPKG_SPEC.md`）。 |
| 2026-12-06 | [`ADR-004`](../adr/ADR-004-saf-document-bridge-and-trim-memory-policy.md) | `[As-Built]` | 第 4.2 / 7.4 节扩展 `PluginContext.documents: DocumentPicker`（SAF 流式导入至加密存储 + 另存为 + 只读分享，`import_document_max_bytes = 256 MiB`）；`onTrimMemory` 修正为仅在 `level == 15 || level >= 40` 强回收可见插件，禁止在 `level == 20 (UI_HIDDEN)` 杀断 SAF 流程。 |
| 2026-12-06 | [`ADR-003`](../adr/ADR-003-inter-plugin-decoupling-and-event-pipe-v2.md) | `[Mixed]` | `Pipeline.kt`（Event-Pipe v2 `STATE_SIGNAL` + `PipeValue.BlobRef`）与 `BlobContracts.kt`（`PluginBlobBroker`）已在工作树就位 `[As-Built]`；彻底移除 `:plugin-api` 中业务特化的 `VariableService` 并隔离 `plugin-variables` 属 `REF-P1` `[Approved-Target]`。 |
| 2026-12-06 | [`ADR-008`](../adr/ADR-008-audio-capability-vs-deprecated-voice-plugin.md) | `[Mixed]` | `D-04` 推进至 `[进行中]`：宿主 Media3 `AudioPlayer` + 内置无头 `:plugins:plugin-audio`（`sky.audio.play.v1` 协议默认接收槽）取代早期 Base64 管道的 `plugin-voice`。 |
| 2026-12-07 | [`ADR-005`](../adr/ADR-005-card-rendering-zero-trust-srcdoc-sandbox.md) | `[Approved-Target]` | 词卡主票面已采用零 JS `HtmlMode.Live` 模板 `[As-Built]`；`.apkg` 学习/复习原样卡片拟采用 `_host.html` + `<iframe sandbox="allow-scripts" srcdoc>` 零信任双跳沙箱，待 §7 三项参数最终签字后实施。 |
