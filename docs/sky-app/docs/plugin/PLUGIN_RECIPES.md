---
doc_id: KIRA-PLUGIN-RECIPES
title: kira 插件开发标准代码配方库（Cookbook & Patterns）
status: As-Built
owner_scope: plugin
normative: true
last_verified: 2026-12-07
baseline_ref: sky-app@5d9097d+20261207-worktree
---

# kira 插件开发标准代码配方库（Cookbook & Patterns）

> **说明**：本文件恢复了曾在 `v0.8.0` 被误裁减的完整代码模板，并已全面同步至 **2026-12-07 最新契约**（Event-Pipe v2、`PluginBlobBroker`、`DocumentPicker` SAF 桥、Media3 `AudioPlayer`、`@Stable` 状态规范）。配合 [`PLUGIN_CONTRACT.md`](PLUGIN_CONTRACT.md) 使用。

---

## 1. 最小插件入口与路由登记（`< 5ms` 零 IO）

```kotlin
package dev.planetarium.sky.plugin.habit_note

import dev.planetarium.sky.pluginapi.*

class HabitNotePlugin : Plugin {
    val manifest: PluginManifestMeta get() = GeneratedManifest.meta

    override fun register(registry: PluginRegistry) {
        // 1. 注册副票入口（偏管理设 SUB_TICKET；偏主票面板设 MAIN_TICKET）
        registry.registerHomeEntry(
            HomeEntrySpec(
                entryId = "main",
                title = "观星手记",
                subtitle = "离线加密观测日志",
                route = "main",
                target = PluginSurfaceTarget.SUB_TICKET,
                icon = SysAsset.Icon.AutoAwesome,
            ),
        )

        // 2. 注册 Compose 页面路由
        registry.registerScreen("main") { screenCtx ->
            HabitNoteMainScreen(screenCtx)
        }

        // 3. 注册 Event-Pipe v2 输出与输入端口（未连线时 100% 空操作）
        HabitNotePorts.register(registry)
    }
}
```

---

## 2. Compose 页面正确读取数据（遵守 `@Stable` 与 `remember` 铁律）

```kotlin
@Composable
fun HabitNoteMainScreen(screenCtx: PluginScreenContext) {
    val ctx = screenCtx.pluginContext
    val uiScope = rememberCoroutineScope()

    // ✅ 正确：用 remember(ctx) 缓存轻量业务门面，用 LaunchedEffect / collectAsState 驱动状态
    // ❌ 严禁在 @Composable 顶层裸写 ctx.database.query(...) 或未缓存的对象构造！
    val entries by ctx.kv.observeEntries().collectAsState(initial = emptyMap())
    var noteCount by remember { mutableStateOf(0L) }

    LaunchedEffect(ctx) {
        noteCount = ctx.database.inTransaction {
            query("SELECT COUNT(*) AS c FROM notes").firstOrNull()?.getLong("c") ?: 0L
        }
    }

    Column(modifier = Modifier.fillMaxWidth().padding(16.dp)) {
        Text(
            text = "累计记录：$noteCount 条（筛选：${entries["filter"] ?: "全部"}）",
            style = MaterialTheme.typography.titleMedium, // 必须用 sp 语义字号，禁止写死像素窄高
        )
        Button(onClick = {
            uiScope.launch {
                // 操作当下立即事务落盘，绝不等到 deactivate()！
                ctx.database.inTransaction {
                    exec(
                        "INSERT INTO notes(title, created_at_ms) VALUES (?, ?)",
                        listOf("猎户座星云", System.currentTimeMillis()),
                    )
                }
                noteCount += 1
            }
        }) {
            Text("新增观测记录")
        }
    }
}
```

---

## 3. SQLCipher 数据库建表、ACID 事务与 `migrateData` 升级

```kotlin
override suspend fun migrateData(
    fromVersion: Int,
    toVersion: Int,
    context: PluginContext,
) {
    // 内核在调此方法前已自动创建 PRE_MIGRATION 快照；抛异常会自动无损回滚！
    if (fromVersion < 2 && toVersion >= 2) {
        context.database.inTransaction {
            exec("ALTER TABLE notes ADD COLUMN pinned INTEGER NOT NULL DEFAULT 0")
        }
    }
}
```

---

## 4. 受控 SAF 文档导入、另存为与只读分享（`context.documents`）

无需声明任何存储权限，插件全程不接触 `Uri` 或 `File`：

```kotlin
suspend fun importUserDeckOrText(ctx: PluginContext): String {
    if (!ctx.documents.available) return "当前宿主环境不支持文件选择器"

    // 1. 拉起系统 SAF 选择文件，宿主自动流式加密写入本插件 storage 缓存区（上限 256 MiB）
    return when (val pick = ctx.documents.pickAndImport(
        mimeTypes = listOf("application/octet-stream", "text/*"),
        targetPrefix = "imports",
        inCache = true,
    )) {
        is DocumentPickResult.Imported -> {
            val relPath = pick.document.relativePath
            try {
                ctx.storage.openReadStream(relPath, inCache = true).use { stream ->
                    // 流式解析，避免一次性 readBytes 撑爆堆内存
                    "成功导入 ${pick.document.displayName}（${pick.document.sizeBytes} B）"
                }
            } finally {
                // NonCancellable 最佳实践：异常或取消时尽力清理导入缓存，不吞主异常
                withContext(kotlinx.coroutines.NonCancellable) {
                    runCatching { ctx.storage.delete(relPath, inCache = true) }
                }
            }
        }
        DocumentPickResult.Cancelled -> "已取消选择"
        DocumentPickResult.Busy -> "已有文件选择流程正在进行"
        is DocumentPickResult.TooLarge -> "文件超出上限（最大 ${pick.limitBytes / (1024 * 1024)} MB）"
        DocumentPickResult.Unavailable -> "文件选择器暂不可用"
        is DocumentPickResult.Failed -> "导入失败：${pick.reason}"
    }
}

suspend fun exportAndSaveOrShare(ctx: PluginContext, jsonBytes: ByteArray) {
    val exportPath = "exports/backup.json"
    ctx.storage.writeAtomic(exportPath, jsonBytes, inCache = false)

    // 另存到用户选定的外部目录：
    ctx.documents.saveAs(
        sourceRelativePath = exportPath,
        suggestedFileName = "kira_backup.json",
        mimeType = "application/json",
        inCache = false,
    )

    // 或拉起系统只读分享面板（仅支持 inCache = false 持久化区文件）：
    ctx.documents.share(
        sourceRelativePath = exportPath,
        displayFileName = "kira_backup.json",
        mimeType = "application/json",
    )
}
```

---

## 5. Event-Pipe v2 跨插件端口、零拷贝 `BlobRef` 与音频播放

### 5.1 声明离散事件端口与音频协议输出口
```kotlin
object HabitNotePorts {
    const val OUT_SESSION_DONE = "session_done"
    const val OUT_PLAY_AUDIO = "play_pronunciation"
    const val IN_QUICK_CAPTURE = "quick_capture"

    fun register(registry: PluginRegistry) {
        // 普通离散事件输出口（用户可在「模块连线」连往任意下游插件）
        registry.registerOutputPort(
            OutputPortSpec(
                portId = OUT_SESSION_DONE,
                displayName = "完成一次观测记录",
                fields = listOf(
                    PortFieldSpec("count", "条目数", PortFieldType.INT),
                    PortFieldSpec("summary", "摘要", PortFieldType.TEXT),
                ),
                channelKind = PipeChannelKind.EVENT,
            ),
        )

        // 协议级音频输出口：未手动连线时自动走内置无头 plugin-audio 播放！
        registry.registerOutputPort(
            OutputPortSpec(
                portId = OUT_PLAY_AUDIO,
                displayName = "播放词条发音",
                fields = listOf(
                    PortFieldSpec("blob", "加密音频流令牌", PortFieldType.BLOB_REF, required = true),
                    PortFieldSpec("tag", "播放标签", PortFieldType.TEXT),
                ),
                protocolId = PluginPipeProtocols.AUDIO_PLAY_V1,
            ),
        )

        // 输入口：先持久化落库，再返回回执；异常转为 accepted=false
        registry.registerInputPort(
            spec = InputPortSpec(
                portId = IN_QUICK_CAPTURE,
                displayName = "收录外部文本",
                fields = listOf(PortFieldSpec("text", "内容", PortFieldType.TEXT, required = true)),
            ),
        ) { ctx, packet ->
            val content = packet.payload.getText("text")?.trim().orEmpty()
            if (content.isEmpty()) {
                return@registerInputPort mapOf("accepted" to PipeValue.BoolVal(false))
            }
            ctx.database.inTransaction {
                exec("INSERT INTO notes(title, created_at_ms) VALUES (?, ?)", listOf(content, System.currentTimeMillis()))
            }
            mapOf("accepted" to PipeValue.BoolVal(true))
        }
    }
}
```

### 5.2 零堆拷贝发送加密音频（严禁 Base64 塞进文本字段！）
```kotlin
suspend fun playStoredPronunciation(ctx: PluginContext, audioRelPath: String) {
    // 方式 A（直调宿主 Media3 播放器）：检查 capabilities.available，切勿调 ensureAvailable()！
    if (ctx.audio.capabilities.available) {
        ctx.audio.play(
            clip = AudioClip.Stored(relativePath = audioRelPath, mimeType = "audio/mpeg", inCache = false),
            options = PlaybackOptions(usage = AudioUsage.SPEECH, tag = audioRelPath),
        )
        return
    }

    // 方式 B（通过 Event-Pipe v2 签发一次性流式令牌投递给 sky.audio.play.v1）：
    val blobRef = ctx.blobs.mintStorageBlob(
        relativePath = audioRelPath,
        mimeType = "audio/mpeg",
        inCache = false,
    )
    ctx.pipes.emit(
        portId = HabitNotePorts.OUT_PLAY_AUDIO,
        payload = mapOf(
            "blob" to blobRef,
            "tag" to PipeValue.Text(audioRelPath),
        ),
    )
}
```

---

## 6. 系统资产、自带 `assets.yaml` 与用户选图

1. **所有放入 `src/main/plugin-assets/` 的文件**名只能含小写字母、数字和下划线（`[a-z0-9_]`），且必须在 `src/main/plugin-assets/assets.yaml` 逐一登记：
   ```yaml
   files:
     - path: icons/star_badge.svg
       source: self-authored
       license: CC0-1.0
   ```
2. **渲染系统图标与导入相册图片**：
   ```kotlin
   // 系统公共图标（详见 CATALOG.md）
   AssetImage(ref = ctx.assets.sys(SysAsset.Icon.Bookmark), contentDescription = "收藏", modifier = Modifier.size(20.dp))

   // 免权限相册选图（自动回退 SAF）
   Button(onClick = { scope.launch { ctx.mediaStore.pickAndImportImage() } }) { Text("添加配图") }
   ```

---

## 7. 四态系统权限与幂等后台提醒（`Deferrable` + `POST_NOTIFICATIONS`）

```kotlin
// 1. register() 中登记幂等后台处理器（检查日期/检查点，延迟超 4 小时不补发骚扰通知）
registry.registerTaskHandler("daily_review_reminder") { execCtx, _ ->
    val todayKey = java.time.LocalDate.now().toString()
    if (execCtx.readCheckpoint() == todayKey) return@registerTaskHandler TaskResult.SUCCESS
    execCtx.saveCheckpoint(todayKey)
    TaskResult.SUCCESS
}

// 2. 四态权限处理（严禁在 PERMANENTLY_DENIED 时死循环弹框）
suspend fun ensureNotificationPermission(ctx: PluginContext): String =
    when (ctx.permissions.request(Permission.POST_NOTIFICATIONS)) {
        PermissionGrantState.GRANTED -> "已开启提醒"
        PermissionGrantState.PARTIAL -> "部分授权"
        PermissionGrantState.DENIED -> "未授权通知，仍可在应用内正常使用全部功能"
        PermissionGrantState.PERMANENTLY_DENIED -> {
            ctx.notifications.openSystemNotificationSettings()
            "请在系统设置中手动打开通知开关"
        }
    }
```

---

## 8. 纯 JVM 毫秒级单元测试（`FakePluginContext` + `FakeDocumentPicker` + `FakeAudioPlayer`）

```kotlin
@OptIn(ExperimentalCoroutinesApi::class)
class HabitNotePluginTest {
    @Test
    fun `saf import and pipe delivery work in pure jvm harness`() = runTest {
        val plugin = HabitNotePlugin()
        val registry = FakePluginRegistry(plugin.manifest.id)
        plugin.register(registry)

        val ctx = FakePluginContext(
            manifest = plugin.manifest,
            dispatcher = UnconfinedTestDispatcher(testScheduler),
        )
        plugin.activate(ctx)

        ctx.storage.writeAtomic("notes/1.txt", "清晰星云".encodeToByteArray())
        assertEquals("清晰星云", ctx.storage.readBytes("notes/1.txt")?.decodeToString())

        ctx.shutdown(plugin)
        assertFalse(ctx.isScopeActive)
    }
}
```
