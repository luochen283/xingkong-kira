---
doc_id: KIRA-ADR-008
title: ADR-008 采用宿主 Media3 AudioPlayer 与无头 plugin-audio，废弃 Base64 语音插件方案
status: Mixed
owner_scope: adr
normative: true
last_verified: 2026-12-07
baseline_ref: sky-app@5d9097d+20261207-worktree
---

# ADR-008：采用宿主 Media3 `AudioPlayer` 与无头 `plugin-audio`，废弃旧 `plugin-voice` 方案

- **日期**：2026-12-06
- **状态**：`Mixed`（阶段 1 代码已 `[As-Built]`；真机扬声器闭环后解除 `@Deferred("D-04")` 属 `[Approved-Target]`）

## 背景
早期 `VOICE_PLUGIN_PLAN_v0.4.md` 设计的 `plugin-voice` 将音频字节经 Base64 编码装入文本管道传输，既突破管道负载限制导致堆内存暴涨，又要求用户必须手动连线才能让词卡出声。

## 决策
1. **正式废弃 `VOICE_PLUGIN_PLAN_v0.4` `[Superseded]`**：不再开发或维护通过文本管道传 Base64 音频的 `plugin-voice`。
2. **落地 `D-04` 阶段 1 宿主音频引擎 `[As-Built]`**：在 `:capabilities:media` 引入 `androidx.media3:media3-exoplayer:1.11.1` 实现 `AndroidAudioPlayer`，直接消费 `PluginStorage` 加密流或跨插件 `PipeValue.BlobRef` 流式解密音源，磁盘零明文落地。
3. **内置无头 `:plugins:plugin-audio` `[As-Built]`**：作为 `PluginPipeProtocols.AUDIO_PLAY_V1 ("sky.audio.play.v1")` 的默认系统接收槽（`isDefaultSystemSink = true`），未手动连线时开箱即响，用户手动连线时自动让位于用户连线。
