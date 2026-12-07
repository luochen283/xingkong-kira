---
doc_id: KIRA-PLUGIN-AUDIO
title: 宿主音频播放能力（D-04）与无头音频接收槽架构规范
status: Mixed
owner_scope: plugin
normative: true
last_verified: 2026-12-07
baseline_ref: sky-app@5d9097d+20261207-worktree
---

# 宿主音频播放能力（D-04）与无头音频接收槽架构规范

> **合并与演进说明**：本文档整合了 `HOST_PROPOSAL_README.md`、`AudioContracts.kt`、`KIRA_MASTER_REFACTOR_PLAN.md`（`DEC-02` / `DEC-05`）并正式将早期 `VOICE_PLUGIN_PLAN_v0.4.md` 标记为 `[Superseded]`（详见 [`ADR-008`](../adr/ADR-008-audio-capability-vs-deprecated-voice-plugin.md)）。

---

## 1. 为什么废弃早期 `VOICE_PLUGIN_PLAN_v0.4`？ `[Superseded]`

早期 `VOICE_PLUGIN_PLAN_v0.4.md` 试图在不启用宿主 `AudioPlayer` 的前提下，让词卡插件把 MP3 字节做 Base64 编码塞入 `4096` 字符上限的文本管道发送给独立 `plugin-voice` 插件。该方案存在两个致命缺陷：
1. **内存与上限击穿**：一段 30 KB 的单词发音经 Base64 膨胀后直接击穿早期管道 `4096` 字符限制；若放宽文本上限则造成多次堆内存大拷贝与 GC 抖动。
2. **用户体验断裂**：用户安装词卡插件后若未手动去连线页把 `vocab` 连到 `voice`，点击喇叭完全无声。

因此，架构已统一演进为 **宿主受控 Media3 引擎（`PluginContext.audio`） + Event-Pipe v2 零拷贝 `BlobRef` + 内置默认无头接收槽 `:plugins:plugin-audio`**。

---

## 2. 宿主音频契约（`AudioContracts.kt` — `D-04` 阶段 1） `[As-Built]`

当前工作树已合入基于 `androidx.media3:media3-exoplayer:1.11.1` 的 `AudioPlayerHub` 与 `AndroidAudioPlayer`：

### 2.1 四种类型化音源（`AudioClip`）
1. **`AudioClip.Blob(ref: PipeValue.BlobRef)`**：跨插件零堆拷贝加密流式音源，底层经 `PluginBlobBroker.openBlobStream(token)` 流式解密喂给 Media3 `DataSource`，**磁盘零明文落地**。
2. **`AudioClip.Stored(relativePath, mimeType, inCache)`**：直接流式解密播放调用方插件自己 `PluginStorage` 内的音频文件。
3. **`AudioClip.Encoded(bytes, mimeType)`**：播放不超过 `maxClipBytes`（默认 20 MiB）的小型内存音频缓冲。
4. **`AudioClip.Cue(cue: SystemSoundCue)`**：内置极低延迟天文 UI 提示音（`SUCCESS / FAILURE / TICK / CHIME / ALERT`）。

### 2.2 音频焦点与生命周期隔离
- 按 `AudioUsage`（`SPEECH` / `CUE` / `MEDIA`）自动申请与归还 Android 音频焦点。
- 插件进入 `deactivate()` / `stop` 时自动停止该插件名下正在播放的流，避免后台鬼影出声。
- **`@Deferred("D-04")` 门禁注意事项**：为保持真机外放验收前 `DeferredRegistryTest` 双向断言绿灯，`AudioPlayer` 接口及其 `ensureAvailable(): Nothing` 仍保留 `@Deferred("D-04")` 注解。**业务代码请检查 `context.audio.capabilities.available` 并直接调用 `play(...)`，切勿调用 `ensureAvailable()`！**

---

## 3. 内置无头 `:plugins:plugin-audio` 与协议默认接收槽 `[As-Built]`

为兼顾「开箱即有声」与「高级用户可重定向连线」：
- 工作树内置了轻量无头插件 `:plugins:plugin-audio`（无副票干扰入口），注册了 `protocolId = PluginPipeProtocols.AUDIO_PLAY_V1 ("sky.audio.play.v1")` 且 `isDefaultSystemSink = true` 的输入端口。
- 当 `plugin-vocab` 等业务模块向声明了 `protocolId = AUDIO_PLAY_V1` 的输出口发射携带 `PipeValue.BlobRef` 的请求时：
  - **未手动连线时**：`KernelPipelineBroker` 自动路由至内置 `plugin-audio` 调宿主 Media3 播放，开箱即响；
  - **用户显式连线时**：以用户在 `plugin-connections` 建立的自定义连线为准，100% 遵循用户主权。

---

## 4. `D-04` 阶段 2 收尾标准 `[Approved-Target]`

待真机扬声器/蓝牙耳机完成 `.apkg` 词条发音、连续快速切词抢占与退后台自动停播实测确认后：
1. 将 [`PLAN.md`](../spec/PLAN.md) §2 中 `D-04` 状态由 `[进行中]` 更新为 `[已完成]`；
2. 移除 `AudioContracts.kt`、`PluginContext.audio`、`BundledAsset.Audio` 上的 `@Deferred("D-04")` 注解及 `ensureAvailable()` 占位方法；
3. 更新 `DeferredRegistryTest` 并复核 `./gradlew deferredReport` 全绿；
4. （可选，按需）若插件需打包静态 `plugin-assets/audio/`，再按 `D-05` 注册表补齐 `Bundled` 分支。
