---
doc_id: KIRA-PLUGIN-CONTRACT
title: kira 插件开发必读契约与红线手册（Tier-1 Minimal Contract）
status: Mixed
owner_scope: plugin
normative: true
last_verified: 2026-12-07
baseline_ref: sky-app@5d9097d+20261207-worktree
---

# kira 插件开发必读契约与红线手册

> **专为插件开发会话设计**：开发或修复 `plugins/plugin-<id>/` 时，只需阅读**本文件 + [`PLUGIN_RECIPES.md`](PLUGIN_RECIPES.md)**（需要找系统图标时再翻 [`CATALOG.md`](CATALOG.md)），无需阅读 `:kernel` 或壳层源码。

---

## 1. 模块边界与目录规约 `[As-Built]`

1. **物理路径与命名**：
   - 目录：`plugins/plugin-<id>/`（`<id>` 正则：`^[a-z][a-z0-9_]{2,31}$`，**一经发布永不修改**，它是加密目录与密钥派生命名空间）。
   - 包名：必须固定为 `dev.planetarium.sky.plugin.<id>`（崩溃自动归因与字节码门禁强依赖此包名前缀）。
   - Android 资源前缀（若存在 XML 资源）：必须使用 `p_<id>_`（Lint error 级强校验）。
2. **唯一生产依赖**：
   - `build.gradle.kts` 只需声明 `plugins { id("mk.plugin") }`（需要 Compose UI 时加 `id("mk.compose")`）。
   - 生产代码**只能**依赖 `:plugin-api`（由约定插件自动注入），**严禁**依赖其他插件、`:kernel`、`:capabilities:*` 或任何第三方运行时库（`testImplementation` 可按需使用测试库如 `sqlite-jdbc`）。
3. **快速脚手架**：可用 `./gradlew newPlugin -Pid=<id>` 一键生成合规骨架。

---

## 2. `kernelPlugin {}` 构建声明（`build.gradle.kts`） `[As-Built]`

```kotlin
plugins {
    id("mk.plugin")
    id("mk.compose")
}

kernelPlugin {
    id.set("my_plugin")
    displayName.set("我的模块")
    dataVersion.set(1)                        // 表结构/存储格式每次变更递增，并在 migrateData 实现迁移
    defaultEnabled.set(false)                 // 内置默认插件设 true；可选扩展模块设 false
    sensitive.set(false)                      // true = 自动启用 FLAG_SECURE 防截屏 + 独立生物识别锁
    background.set(BackgroundPolicy.None)     // None | Deferrable | Exact
    permissions(Permission.POST_NOTIFICATIONS)// 必须与本模块 AndroidManifest.xml 1:1 严格一致！
    // assetLimits { image(maxBytes = 2 * 1024 * 1024, reason = "高精度星图") } // D-05 按需放宽，必填 reason
    // allowedHosts(...)                      // 严禁填写！D-01 网络未开放，写了直接构建失败
}
```

---

## 3. 插件生命周期与持久化铁律 `[As-Built]`

```kotlin
class MyPlugin : Plugin {
    override fun register(registry: PluginRegistry) {
        // 1. APP 冷启动即调用！耗时必须 <= 5 ms，严禁做任何 DB/KV/文件 IO 或重计算！
        // 2. 仅在此登记首页/副票入口（registerHomeEntry）、页面路由（registerScreen）与管道端口（registerOutputPort / registerInputPort）。
    }

    override suspend fun activate(context: PluginContext) {
        // 首次进入本插件页面、收到已连线的管道消息或触发后台任务时调用。
        // 在此初始化轻量业务服务引用。
    }

    override suspend fun migrateData(context: PluginContext, fromVersion: Int, toVersion: Int) {
        // dataVersion 升级时在事务前自动调用（内核已先做迁移前快照）。
    }

    override suspend fun deactivate() {
        // ⚠️ 铁律：进程随时可能被系统直接强杀，deactivate() 不保证被调用！
        // 严禁把“保存用户数据/写入进度”放在这里！每次用户操作必须当场落盘！
    }

    override fun onMemoryPressure(level: Int) {
        // 收到内存压力（含 level=20 UI_HIDDEN）时释放可重建的内存缓存，不要关闭正在运行的导入协程。
    }
}
```

---

## 4. `PluginContext` 全量能力契约速查表 `[As-Built]`

插件**唯一**能接触的能力网关是 `@Stable interface PluginContext`：

| 属性（含简写别名） | 类型 | 能力边界与核心用法 | 状态 |
|---|---|---|---|
| `pluginId` / `manifest` | `String` / `PluginManifestMeta` | 当前插件 ID 与静态清单元数据 | `[As-Built]` |
| `pluginScope`（别名 `scope`） | `CoroutineScope` | 绑定当前激活会话的 `SupervisorJob`；插件停用/隔离时自动取消（注：拉起 SAF 选择器 `UI_HIDDEN` 时保持存活） | `[As-Built]` |
| `database` | `PluginDatabase` | SQLCipher 4 独立加密关系库；务必使用 `inTransaction { ... }` 保证原子性 | `[As-Built]` |
| `kv` | `PluginKeyValueStore` | Tink 加密键值存储，适合开关与轻量偏好设置 | `[As-Built]` |
| `storage` | `PluginStorage` | Tink Streaming AEAD 独立加密文件区（`inCache = false` 持久区 / `true` 缓存区），支持原子字节读写与流式读写 | `[As-Built]` |
| `documents` | `DocumentPicker` | 受控 SAF 文档桥：`pickAndImport`（流式导入至本插件 `storage`，默认上限 256 MiB）、`saveAs`（解密导出）、`share`（系统只读分享），永不暴露 `Uri` | `[As-Built]` |
| `mediaStore`（别名 `media`） | `MediaStore` | 相册选图导入（PNG/JPEG/WebP/GIF 魔数校验 + 加密落盘），返回 `media://` 引用供 `PluginImage` 渲染 | `[As-Built]` |
| `assets` | `AssetService` | 访问 `:default-assets` 公共资产（`SysAsset.*`）与本插件 `plugin-assets/` 打包资产 | `[As-Built]` |
| `pipes` | `PluginPipeEndpoint` | **跨插件唯一推荐通道（Event-Pipe v2）**：`emit(portId, payload)`、`observeStateSignal(portId)`、`hasActiveWires(portId)`；未连线时零开销空操作 | `[As-Built]` |
| `blobs` | `PluginBlobBroker` | 为大体积二进制/音频签发跨管道流式解密令牌 `mintStorageBlob(...) -> PipeValue.BlobRef`（零堆拷贝，停用自动吊销） | `[As-Built]` |
| `audio` | `AudioPlayer` | **宿主 Media3 音频播放（D-04 阶段 1）**：支持 `AudioClip.{Blob, Stored, Encoded, Cue}` 与 `observePlayback()`；**不要调 `ensureAvailable()`**（保留 `@Deferred("D-04")` 仍抛异常），先看 `audio.capabilities.available` 或走 `sky.audio.play.v1` 协议端口 | `[As-Built · D-04 进行中]` |
| `permissions` | `PermissionGate` | 系统权限四态查询与请求（`Granted` / `DeniedCanRetry` / `PermanentlyDenied` / `Unavailable`） | `[As-Built]` |
| `scheduler` | `TaskScheduler` | 后台任务唯一入口（WorkManager 可延迟任务 & 精确闹钟，受 `BackgroundPolicy` 约束） | `[As-Built]` |
| `notifications` | `Notifier` | 按插件隔离的通知渠道发送通知（需声明 `POST_NOTIFICATIONS` 并处理未授权降级） | `[As-Built]` |
| `navigator` | `PluginNavigator` | 插件内路由跳转与返回（`navigate(route)` / `popBackStack()`） | `[As-Built]` |
| `clipboard` / `fileShare` | `PluginClipboard` / `PluginFileShare` | 自动带敏感标记的剪贴板写入；持久化区文件一次性只读分享 URI | `[As-Built]` |
| `device` | `PluginDeviceCapabilities` | 只读设备能力探测（屏幕分级、WebView/动效档位建议），严禁自行读 `Build.BRAND` | `[As-Built]` |
| `logger`（别名 `log`） | `PluginLogger` | 旧文本日志 `d / i / w / e` 保持兼容并做自动正则脱敏；结构化事件通过 `PluginLogger.record(DiagnosticEvent)` 扩展入口（需导入 `dev.planetarium.sky.pluginapi.record`；闭合码表，不接自由文本），由宿主重置 `sourceModule/pluginId`。调用该事件入口的外部 `.skypkg` 必须使用 manifest schema 2 并声明 `requiredFeatures: ["structured-diagnostics-v1"]`；schema 1 旧包继续加载。 | `[As-Built]` |
| `http` / `rawAssets` | `PluginHttp` / `RawAssetReader` | `http` 属 `[Deferred: D-01]` **不可用**（调用即抛异常）；`raw/` 走 `assets` 受控流读取 | `[Deferred]` |
| `services` / `eventBus` | `ServiceLocator` / `EventBus` | 底层服务定位；**注意**：严禁新插件通过 `services` 耦合业务 `VariableService`（见 `ADR-003` `[Approved-Target]`），一律改用 `pipes`！ | `[Mixed]` |

---

## 5. Compose UI、稳定性与真机防崩八大军规 `[As-Built]`

1. **`@Stable` 引用稳定 != 数据不变**：`PluginContext` 已标 `@Stable` 避免无效重组，但它只保证引用不变；界面读取 `database / kv / storage` **必须**通过 `LaunchedEffect` + `remember` 状态或 `collectAsState()` 订阅，**严禁**在 `@Composable` 函数体顶层直接调查询或构建业务对象（`CheckPluginPerformancePatternsTask` 会扫描拦截）。
2. **Android ICU 正则右花括号必转义**：凡在插件里写 `Regex(...)`，所有非量词右花括号 `}` **必须写成 `\}`**（例如 `Regex("""\{\{c\d+::(.*?)\}\}""")`）。JVM 单测（OpenJDK）放行裸 `}`，但 Android 真机 ICU 引擎直接抛 `PatternSyntaxException` 导致类初始化崩溃！
3. **布局与无障碍适配**：字号一律用 `sp`，严禁写死像素高度截断文本（须通过 200% 系统字体放大验收）；遵循宿主深色星野主题 Token，不要硬编码刺眼纯白背景；不要拦截破坏系统预测性返回手势。
4. **本体与跨模块拓展分层（推荐模式）**：参照 `plugin-vocab` 最佳实践，将纯本机业务逻辑放在 `core/ data/ ui/`（零 `PipeValue` 引用），将所有跨插件端口映射集中在 `ext/` 包，未连线时 100% 零副作用。
5. **插件 HTML 模板限制**：`plugin-assets/html/` 仅限零 `<script>`、零外链的受限视觉模板（`HtmlMode.Live`），且每个资源文件必须在 `src/main/plugin-assets/assets.yaml` 登记 `path`、`source` 与 `license`（缺一项即构建失败）。（注：支持受控脚本的零信任 `srcdoc` 卡片沙箱属 `[Approved-Target]`，未正式合入前勿用）。

---

## 6. 编译期字节码黑名单速查（触碰即 `checkDebugPluginForbiddenApis` 失败） `[As-Built]`

| 被禁类别 | 禁用包 / 类 / 调用 | 正确替代方案 |
|---|---|---|
| 文件与存储 | `java.io.File*`、`java.nio.file.*`、`SharedPreferences`、`SQLiteDatabase`、`Room` 直连 | `ctx.storage`、`ctx.kv`、`ctx.database`、`ctx.documents` |
| 网络通信 | `java.net.*`、`javax.net.*`、`okhttp3.*`、`android.webkit.*` | 纯离线设计（`D-01` 未开放） |
| Android 组件与上下文 | `android.content.Context`、`Activity`、`Service`、`BroadcastReceiver`、`ContentResolver` | `PluginContext` 各受控网关 |
| 并发与定时 | `java.lang.Thread`、`java.util.Timer`、`AlarmManager` | `ctx.pluginScope` 协程 + `ctx.scheduler` |
| 图片与原生库 | `BitmapFactory`、`coil*`、`System.loadLibrary`、`Runtime.exec` | `ctx.mediaStore` + `PluginImage` / `SysAsset`；纯 Kotlin 实现 |
| 机型硬编码 | `Build.MANUFACTURER`、`Build.BRAND`、`Build.MODEL` | `ctx.device` 能力抽象 |
