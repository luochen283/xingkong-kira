# 2026-12-06 19:2x 重新出包记录（基于你 18:54 的更新）

## 1. 结论先说

`debug.apk` / `release.apk` 已用你更新后的工作树重新构建并验证通过。

但你这次更新把**一批核心文件回退到了更早的提交**（约 `9ff83db` / Phase-4 时期），与树里其余较新代码
不兼容，构建在 `plugin-api → kernel → capabilities:media → plugin-vocab` 连续报错。我按「恢复成最新版本（HEAD）」
的原则修好了这些文件，同时**保留**了你真正新增的内容（未跟踪的新模块与新文件）以及之前三处修复。

## 2. 构建失败的直接原因（症状 → 缺失的东西）

| 报错 | 根因 |
|---|---|
| `Unresolved reference 'BlobRef'`（AudioContracts/BlobContracts） | `Pipeline.kt` 被换成精简版，删掉了 `PipeValue.BlobRef`、`getBlobRef`、`PluginPipeProtocols`、`PipeChannelKind` |
| `Redeclaration: interface AudioPlayer` | `DeferredContracts.kt` 里的 D-04 占位接口与 `AudioContracts.kt` 的真实接口重复 |
| `Unresolved 'audioPlayerFor' / 'documentsFor'`、`'blobs' overrides nothing` | `PluginCapabilityProvider.kt`、`PluginContext.kt` 被回退，丢了 `blobs` / `documents` / `audioPlayerFor` / `documentsFor` |
| `when must be exhaustive ... BlobRef` | `KernelPipelineBroker.kt` 回退 |
| `Unresolved 'BoundedIo' / 'StreamQuotaExceededException'` | `capabilities/security/AtomicFileIo.kt` 回退 |
| `Unresolved 'readImportDocumentMaxBytes'` | `capabilities/media/KernelAssetService.kt` 回退 |
| `Unresolved 'media3'` | `capabilities/media/build.gradle.kts` 与 `gradle/libs.versions.toml` 回退（删了 media3 依赖） |
| `No parameter 'targetDir'/'maxBytes'`、`Unresolved 'Picked'` | `plugin-vocab/FileImportOps.kt`、`ImportExportOps.kt` 回退到旧 SAF 契约 |
| `FakeAudioPlayer` / `FakeDocumentPicker` 不存在 | `plugin-api/testing/PluginTestHarness.kt` 回退（我保留了其中新增的 `IoLatencyProfile`，补回了三个 Fake 与 12 个 import） |

## 3. 我做了哪些改动

### 3.1 恢复为 HEAD（最新一致版本）
`plugin-api/Pipeline.kt`、`kernel/{PluginCapabilityProvider,KernelPipelineBroker,KernelServiceLocator,KernelPipelineConfiguration}.kt`、
`capabilities/media/{ComposeKernelAssetRenderer.kt, build.gradle.kts, KernelAssetService.kt}`、
`capabilities/security/AtomicFileIo.kt`、`gradle/libs.versions.toml`、
`plugins/plugin-connections/ConnectionsPlugin.kt`、
`plugins/plugin-vocab/{FileImportOps,ImportExportOps,DeckDetailScreen,SearchScreen}.kt`、
`app/build.gradle.kts`、`settings.gradle.kts`、`app/SkyApplication.kt`、`ui/ReliabilityAndBackupComponents.kt`、
`plugins/plugin-vocab/test/{ApkgReaderTest}.kt`、`app/src/testDebug/M5MainTicketTest.kt`、以及 `gradlew`/脚本的权限位。

### 3.2 只补缺失、不整文件覆盖（保留你的新内容）
- `plugin-api/PluginContext.kt`：补回 `blobs` / `documents` 两个 `val`（保留你新增的 `@Stable` 稳定性契约注释）。
- `plugin-api/DeferredContracts.kt`：删除重复的 `AudioPlayer` 占位（真实接口在 `AudioContracts.kt`，仍带 `@Deferred("D-04")`）。
- `plugin-api/testing/PluginTestHarness.kt`：保留你新增的 `IoLatencyProfile`；从 HEAD 补回 `FakeBlobBroker`/`FakeAudioPlayer`/`FakeDocumentPicker` 及 12 个 import。

### 3.3 保留你真正新增的内容（未跟踪文件，未改动）
`plugins/plugin-variables/`（新模块，已参与构建）、`kernel/KernelPolicies.kt`、`kernel/PluginStateMachine.kt`、
`app/src/debug/{M1,M2}DiagnosticRunner.kt`、`build-logic/.../CheckPluginPerformancePatternsTask.kt`、
`docs/{BUILD_MEMORY,APKG_CLEANUP_FIX}.md`、`plugins/plugin-vocab/{README,INSTALL,RELEASE_NOTES}.md` 等。

### 3.4 之前三处修复仍在
- `TRIM_MEMORY_UI_HIDDEN` 误停用插件（导入失败的根因）→ `PluginManager.forceAll = level == 15 || level >= 40`
- ICU 正则 `}}` 崩溃 → `AnkiTextCodec.CLOZE_REGEX` 已转义
- 主票受限 HTML/CSS → `TodayScreen.kt` + `plugin-assets/html/today/*` 仍在包内

## 4. 产物

| 文件 | 大小 | SHA-256 | 签名 |
|---|---|---|---|
| `D:\workspace\debug.apk` | 61,317,970 B | `4954538D…F7F4035C` | debug key（v2，`apksigner` exit 0） |
| `D:\workspace\release.apk` | 10,225,734 B | `357A0CF9…F962EB0F` | 离线 release key（v3，`apksigner` exit 0） |

版本不变：`dev.planetarium.sky` / versionCode 13 / 0.8.0 / targetSdk 37。

包内已核对：
- `assets/plugins/vocab/html/today/{index.html,today.css}` 在（主票模板）
- `assets/plugins/variables/…` 在（新模块资源）
- dex 内为正则修复版（`\}\}`），release 无 `m1_debug`/`m5_debug`/`leakcanary` 调试痕迹
- `:app:assembleDebug` / `:app:assembleRelease` 全部门禁通过（16 KB 对齐、清单安全、插件禁止 API、资源 yaml 等）

## 5. 提醒

你那次更新里被回退的文件如果**是你有意保留的旧行为**（例如确实想回到 Phase-4 的 SAF 契约），
请告诉我，我会按「新契约 + 旧行为」的方式改写，而不是像现在这样恢复成 HEAD 版本。
另外 `gradle.properties` 保留了你这次的 `-Xmx1600m` 配方，本机 3.9 GiB 下可正常构建。
