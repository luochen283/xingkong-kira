# 宿主接入提案 — 补丁集（D-04 音频播放 阶段 1 + 文件选择契约）

> 两部分，用户已批准，等待套用到仓库：
> **A. D-04「音频播放」阶段 1**：只做音频文件 / 片段的播放（Media3 ExoPlayer），不含文字转语音。
> **B. 文件契约 `PluginContext.documents`**：选择（SAF `ACTION_OPEN_DOCUMENT` → 复制进**该插件自己的加密存储**，插件只拿到相对路径）、另存为（`ACTION_CREATE_DOCUMENT` ← 插件存储里的文件）、分享（系统分享面板，经内核 FileProvider 暂存）。插件始终拿不到 `Uri` / `ContentResolver` / `Context`。词卡插件的 `.apkg` / 文本 / 备份导入与导出交付依赖它。
> 改动涉及 `plugin-api`、`capabilities/media`、`kernel`、`app`、`gradle/libs.versions.toml`、`build-logic/asset-spec.toml`、`docs/PLAN.md`，超出"只改 `plugins/plugin-<id>/`"的红线 1，属于其"新增全局契约须先提案"的例外条款。
> 补丁基于交接包提交 `a15a8a6` 的源码生成；全部新文件已在沙盒内编译 / 类型检查，补丁已在一棵按交接包文件搭出来的假仓库树上验证可干净套用（`apply.sh --check` → 套用 → 11 个文件与 `modified/` 逐字节一致 → 重复套用自动跳过）。**没有在 Android 上运行过。**

## 1. 为什么需要（框架审查结论）

| 查过的地方 | 结果 |
|---|---|
| `plugin-api`：`PluginContext.audio` / `AudioPlayer` | D-04 占位，只有 `ensureAvailable(): Nothing`（抛 `DeferredFeatureException`） |
| `kernel` / `capabilities/*` / `app`（`PluginManager`、`KernelMediaRuntime`、`SkyKernelBootstrap`、存储、通知、调度） | 没有任何 `MediaPlayer` / `ExoPlayer` / `SoundPool` / `AudioTrack` / `TextToSpeech` 引用 |
| `gradle/libs.versions.toml` | 没有 media3 / 任何音频库 |
| `EncryptedPluginMediaStore` | 只接受 PNG / JPEG / WebP / GIF（魔数 + 文件名正则），音频存不进媒体库（可以存进 `PluginStorage`） |
| 资源管线 `AssetPipelineEngine.AudioReservationHandler` | `plugin-assets/audio/` 只做"登记保留"（`AUDIO_RESERVED_D04`），生成的 `BundledAsset.Audio` 带 `@Deferred("D-04")`，没有任何渲染 / 播放器 |
| WebView 沙箱 `PluginWebViewPool` | `mediaPlaybackRequiresUserGesture = true`、CSP `default-src 'self'`、零 JS 桥、`mimeTypeFor` 不含音频类型，不是播放通道 |
| 壳层 HTML / JS / CSS、`default-assets/CATALOG.md` | 没有音频元素与音频资源（只有一个 `icon_audio_track` 图标） |
| `docs/PLAN.md` 第 2、7 节 | D-04 `[预留]`："资源类型 Audio、存放目录、AudioPlayer 接口都要保留。实现时使用 Media3 ExoPlayer" |
| 文件选择：`plugin-api` 全部契约、`MainActivity`、`EncryptedPluginMediaStore.ForegroundMediaPickerBus` | 只有**图片**选择器（Photo Picker / SAF 回退，`MediaStore.pickAndImportImage`，只收 PNG / JPEG / WebP / GIF），没有通用文件选择；插件也拿不到 `Uri` | 

结论：框架目前**没有**让插件出声的能力，也**没有**让插件读取用户文件的能力；要播放 Anki 牌组自带的发音并导入 `.apkg`，必须由宿主补上这两项。

## 2. 目录

| 路径 | 内容 |
|---|---|
| `apply.sh` | 一键套用 / 预检脚本：按文件名在仓库中定位目标，`patch --dry-run` 预检，再套补丁、复制新文件、追加依赖；可重复执行 |
| `patches/01…11-*.patch` | 11 个 unified diff（见第 3 节） |
| `modified/<仓库相对路径>` | 套用后的完整文件副本，便于直接对照审阅 |
| `plugin-api/.../AudioContracts.kt`、`DocumentContracts.kt`、`PluginContext.kt`（改后）、`DeferredContracts.kt`（改后）、`testing/FakeAudioPlayer.kt`、`testing/FakeDocumentPicker.kt` | 契约、改后的接口与测试替身 |
| `capabilities-media/.../audio/AndroidAudioPlayer.kt` | 新增：`AudioPlayerHub` + `AndroidAudioPlayer`（Media3） |
| `capabilities-media/.../documents/KernelDocumentPicker.kt` | 新增：`ForegroundDocumentPickerBus` + `KernelDocumentPicker`（SAF → 有界流复制进插件存储） |
| `tools/generate_patches.py`、`tools/originals/` | 补丁生成器与所依据的原始文件（每个锚点断言在原文中恰好出现一次） |

## 3. 改动清单

| # | 仓库文件 | 改法 | 行数 |
|---|---|---|---|
| 01 | `kernel/.../PluginCapabilityProvider.kt` | 接口加带默认实现的 `audioPlayerFor(meta): AudioPlayer`（占位）与 `documentPickerFor(meta): DocumentPicker = DocumentPicker.None`；`InMemoryTestCapabilityProvider` 不用改 | +9 |
| 02 | `kernel/.../PluginManager.kt` | `override val audio = object : AudioPlayer {}` → `capabilityProvider.audioPlayerFor(meta)`；新增 `override val documents = capabilityProvider.documentPickerFor(meta)` | +3 −1 |
| 03 | `capabilities/media/.../ComposeKernelAssetRenderer.kt`（`KernelMediaRuntime`） | 把 `media://` 解密流解析器提成字段供图片与音频共用；新增 `audioHub`（上限 = `readImportSingleMaxBytes`，与 `MediaStore.import` 同源）与 `audioPlayerFor(pluginId, storage)`；新增 `documentPickerBus` 与 `documentPickerFor(pluginId, storage, fileShare)`（上限 = `readImportDocumentMaxBytes`；分享复用该插件的 `PluginFileShare.createReadOnlyShareUri`） | +55 −11 |
| 04 | `app/.../SkyKernelBootstrap.kt`（`SkySecurityRuntime`） | `override fun audioPlayerFor` / `override fun documentPickerFor`（传 `storageFor(meta)` 与 `fileShareFor(meta)`）接到 `mediaRuntime`；启动清扫顺带清理音频临时文件 | +9 |
| 05 | `gradle/libs.versions.toml` | `media3 = "1.11.1"`；`androidx-media3-exoplayer` | +6 |
| 06 | `docs/PLAN.md` | D-04 行 `[预留]` → `[进行中]`；D-04 小节改为范围 / 阶段 / 完成标准 | +15 −4 |
| 07 | `plugin-api/.../DeferredContracts.kt` | 删除其中的 `AudioPlayer` 占位（移到 `AudioContracts.kt`） | +2 −6 |
| 08 | `plugin-api/.../PluginContext.kt` | 新增 `val documents: DocumentPicker get() = DocumentPicker.None`（带默认 getter：`FakePluginContext` 与所有匿名实现零改动） | +3 |
| 09 | `app/.../MainActivity.kt` | 新增 `documentPickerLauncher` 与 `documentSaveLauncher`（`StartActivityForResult`，结果只回传给 `documentPickerBus`）；在既有的 `DisposableEffect(securityRuntime)` 里绑定 / 解绑 `launcherInvoker`（`ACTION_OPEN_DOCUMENT`）、`saveInvoker`（`ACTION_CREATE_DOCUMENT` + `EXTRA_TITLE`）、`shareInvoker`（`startActivity(chooser)`） | +43 |
| 10 | `capabilities/media/.../KernelAssetService.kt` | `RuntimeAssetSpecReader` 抽出按键读取；新增 `readImportDocumentMaxBytes`（键缺失时回退到 `import_single_max_bytes`，旧资源包不崩） | +23 −9 |
| 11 | `build-logic/asset-spec.toml` | `[runtime_media_limits]` 加 `import_document_max_bytes = 268435456`（256 MB，`[暂定·可扩展]`） | +1 |
| 新增 | `plugin-api/.../AudioContracts.kt` | `AudioUsage` / `AudioClip`（Encoded / Pcm16 / Stored / Media）/ `PlaybackOptions` / `PlaybackResult` / `AudioCapabilities` / `AudioPlaybackState` / `AudioPlayer`（全部成员带"不可用"默认实现，仍带 `@Deferred("D-04")`） | 新文件 |
| 新增 | `plugin-api/.../DocumentContracts.kt` | `PickedDocument` / `DocumentPickResult` / `DocumentSaveResult` / `DocumentShareResult` / `DocumentPicker`（`available`、`pickAndImport(mimeTypes, maxBytes, targetDir)`、`saveAs(relativePath, inCache, suggestedName, mime)`、`share(relativePath, displayName, mime)`，默认全部"不可用"，`DocumentPicker.None`） | 新文件 |
| 新增 | `plugin-api/.../testing/FakeAudioPlayer.kt`、`FakeDocumentPicker.kt` | 插件单测替身（后者按脚本回放用户动作，文件写进 `PluginStorage` 缓存区，与宿主实现同语义） | 新文件 |
| 新增 | `capabilities/media/.../audio/AndroidAudioPlayer.kt` | `AudioPlayerHub`（进程级：临时目录、上限、启动清理）+ `AndroidAudioPlayer`（插件作用域：Media3 播放、按用途的音频焦点、`stopAll`、状态流） | 新文件 |
| 新增 | `capabilities/media/.../documents/KernelDocumentPicker.kt` | `ForegroundDocumentPickerBus`（与图片选择器同一模式：选择 / 保存各一个 `CompletableDeferred<Uri?>`，前台 Activity 绑定 `launcherInvoker` / `saveInvoker` / `shareInvoker`）+ `KernelDocumentPicker`：选择 = `OpenableColumns` 取显示名 / 大小 → 上限 = min(插件请求, 宿主上限) → `PluginStorage.writeStreamAtomic(..., inCache = true)` 有界复制，超限立即中止并删除半成品，文件名收敛到 `[A-Za-z0-9_.-]`；另存为 = `storage.openReadStream` 解密流 → `contentResolver.openOutputStream(uri, "wt")`；分享 = `createReadOnlyShareUri` → `ACTION_SEND` + `ClipData` + 一次性读权限 → chooser | 新文件 |
| 追加 | `capabilities/media/build.gradle.kts` | `implementation(libs.androidx.media3.exoplayer)` | 脚本处理 |

阶段 1 **不**删除任何 `@Deferred("D-04")`：`DeferredRegistryTest` 的两个断言仍成立（`[进行中]` 不含"已完成"，注解集合不变）。文件选择不是延后项，不新增 D-0x 条目；建议维护者在 `docs/PLAN.md` 7.4 节补一句"`PluginContext.documents`：SAF 文件选择 → 复制进插件存储"。不需要改任何 manifest（`ACTION_OPEN_DOCUMENT` 不需要权限或包可见性声明）。

## 4. 套用步骤

```bash
cd <sky-app 仓库根目录>            # 建议干净的 git 工作区
<本目录>/apply.sh "$PWD" --check    # 只定位 + patch --dry-run，不改文件
<本目录>/apply.sh "$PWD"            # 实际套用
git status && git diff              # 审阅

./gradlew :plugin-api:compileDebugKotlin :capabilities:media:compileDebugKotlin :kernel:compileDebugKotlin :app:compileDebugKotlin
./gradlew :app:testDebugUnitTest --tests '*DeferredRegistryTest*'
./gradlew check deferredReport
```

脚本按文件名 + 路径片段定位（`PluginManager.kt` 限定 `kernel/src/main`，`ComposeKernelAssetRenderer.kt` / `KernelAssetService.kt` 限定 `capabilities/media/src/main`，`MainActivity.kt` 限定 `app/src/main`，`asset-spec.toml` 限定 `build-logic/`，`SkyKernelBootstrap.kt` 只限定 `src/main`，因为交接包没有标明它所在模块），`:capabilities:media` 模块根从包目录向上找到第一个含 `build.gradle.kts` 的目录。任何一步找不到或锚点对不上都会停下，不会留下半套用状态（`patch --dry-run` 在前）。`asset-spec.toml` 新增的键会随 `:default-assets` 的既有打包步骤进入 `assets/sys/asset-spec.toml`。

## 5. 为什么占位对象不用改

- `AudioPlayer` 的全部新成员都有默认实现（返回 `AudioCapabilities.UNAVAILABLE` / `PlaybackResult.unavailable()` / 空流）：`PluginTestHarness.kt` 里 `FakePluginContext.audio = object : AudioPlayer {}` 与仓库中任何其他 `object : AudioPlayer {}` 不改也能编译；`InMemoryTestCapabilityProvider` 继承接口默认的 `audioPlayerFor`，kernel 单测拿到的是"不可用"而不是异常。
- `PluginContext.documents` 带默认 getter（`DocumentPicker.None`），`DocumentPicker` 的成员也全部带默认实现：没有任何实现类需要改动；插件测试里要用真的替身时，用一个委托给 `FakePluginContext` 的包装类覆盖 `documents`（词卡插件的沙盒验证 `SqlitePluginContext` 即如此）。

## 6. 运行时行为说明

**音频（A）**

- `play()` 每次调用创建并释放一个 `ExoPlayer`；`setAudioAttributes(attrs, handleAudioFocus = true)` 托管焦点：`SPEECH`（辅助 / 语音）与 `CUE`（提示音）短暂压低其他声音，`MEDIA` 独占。
- 片段先落到 `cacheDir/kernel-audio/` 临时文件再播放（避免 Media3 `@UnstableApi` 的内存数据源），播完即删；启动时由 `SkyKernelBootstrap` 的清扫任务顺带清理残留。
- 同一插件可并发 `play`（片段之上叠一个提示音）；`stopAll()` 只触发本插件在飞行中的播放的停止回调；`observePlayback()` 只报告本插件。
- 片段上限 = `asset-spec.toml` 的 `import_single_max_bytes`（当前 20 MB），与媒体导入同源，读取失败时退回 20 MB。
- `AudioClip.Stored` 读本插件 `PluginStorage`（解密由存储能力完成）；`AudioClip.Media` 只允许本插件自己的 `media://`。

**文件契约（B）**

- 前台没有绑定 Activity（`launcherInvoker == null`）→ `available = false`，`pickAndImport` 返回 `Unavailable`；用户取消 → `Cancelled`。
- 同一时刻只允许一个待决请求（互斥锁），与图片选择器互不影响。
- 上限 = min(插件传入的 `maxBytes`（0 表示不限定）, `import_document_max_bytes`)；`OpenableColumns.SIZE` 先行拒绝，复制过程中再次计数，超限立即中止并删除半成品 → `TooLarge`。
- 文件落在插件**缓存区**（`inCache = true`，`cacheDir/plugins/<id>/<targetDir>/<时间戳>-<收敛后的文件名>`，Tink 流式加密），系统可能在空间不足时清理；用完由插件 `storage.delete` 删除。
- MIME 优先取 `ContentResolver.getType`，为空或 `application/octet-stream` 时按扩展名推断（`.apkg` / `.colpkg` → `application/zip`）。
- 另存为：对话框预填插件给的文件名与 MIME；用户取消 → `Cancelled`；写入失败（权限 / 介质）→ `Failed`；成功返回用户实际的文件名与字节数。只读插件自己存储里的文件，写入前先确认文件存在。
- 分享：只支持文件区（`inCache = false`）的文件，经既有 `createReadOnlyShareUri` 在内核 FileProvider 目录暂存一份明文并授予一次性读权限；弹出 chooser 即返回 `Launched`，之后用户选哪个应用插件无从得知。

## 7. 阶段 2（真机验收后）

1. `docs/PLAN.md` D-04 行改 `[已完成]`。
2. 删除 `@Deferred("D-04")`：`AudioContracts.kt`（接口与 `ensureAvailable`，后者可整个删除）、`PluginContext.audio`、`BundledAsset.Audio`、`AssetRef.BundledAudio`。
3. `DeferredRegistryTest` 去掉 `AudioPlayer::class` 的注解断言；`./gradlew deferredReport` 复核。
4. 若要支持 `bundled://` 音频资源（`BundledAsset.Audio`），再补 `AudioClip.Bundled` 与资源管线 `audio/` 的真正处理器（D-05 类型注册表），不在本提案内。
5. 文件选择的后续可选项：`DocumentPicker.pickMany`、保存到用户目录（`ACTION_CREATE_DOCUMENT`，对应导出文件）、分享面板契约（`VOCAB_PLUGIN_PLAN.md` 第 7.1 节第 2 项）。

## 8. 沙盒验证记录

- `research/jvm-verification/run.sh` 第 1 步把 `AudioContracts.kt` / `DocumentContracts.kt` / 改后的 `DeferredContracts.kt` 与 `PluginContext.kt` / 两个 Fake 与 plugin-api 全部源码一起编译成 JVM jar；第 4 步用 `android.jar`（API 36）+ Media3 1.11.1 对 `AndroidAudioPlayer.kt` 与 `KernelDocumentPicker.kt` 做类型检查。
- 改后的 `PluginCapabilityProvider.kt`（纯 JVM，只依赖 plugin-api 与其测试替身）也用 kotlinc 编译通过；`PluginManager.kt` / `KernelMediaRuntime` / `SkyKernelBootstrap.kt` / `MainActivity.kt` / `KernelAssetService.kt` 依赖整个宿主工程，只能在仓库内 `./gradlew` 编译。
- 假仓库树套用：`apply.sh --check` 通过 → 套用 → 11 个文件与 `modified/` 逐字节一致 → 6 个新文件就位、依赖追加正确 → 再次执行全部跳过。
- `FakeDocumentPicker` 在词卡插件的 `.apkg` 导入端到端测试（真实 SQLite）中驱动整条链路：选择 → 复制进缓存区 → 读取 → 导入 → 删除缓存文件。
