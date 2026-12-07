# 语音播放插件（`plugin-voice`）开发计划 v0.4

> **适用仓库**：`kira`（Planetarium Sky）源码交接包，提交 `a15a8a6`。
> **v0.4 变更（2026-11-29）**：剩余清单 D1 + D2（同一处代码，一起做）。（1）**播放速度**：设置页新增「播放速度（倍）」0.5–2.0（宿主契约 `PlaybackOptions.speed` 早已有，之前没暴露）；`play_clip` 端口新增可选字段 `speed`（0 = 用设置）；提示音不受影响。（2）**按来源固定音量 / 速度**：来源管理页每个来源可把音量、速度「固定」为某个值或「跟随设置」；优先级为 **来源固定值 > 单条请求指定 > 全局设置**（用户的设置压过调用方），开播时现读来源行，改了立刻对队列里的生效。`voice_sources` 加两列 → `dataVersion` 1 → 2，迁移只 `ADD COLUMN`（幂等，建表时也会自愈补列），有真实 SQLite 的 v1 库迁移测试与替身库的语句录制测试。
> **v0.3 变更（2026-11-28）**：（1）**本体 / 拓展区分离**（用户要求：凡是依赖其他插件的内容一律放拓展区）——端口声明、端口处理器、事件回传全部移入 `ext/`；本体只用 `PluginContext`，通过纯接口 `VoiceEvents` 向外报告（默认空操作）；`VoicePlugin.kt` 是唯一装配点；`boundary_scan.py` 机械检查。（2）宿主提案扩为两部分（D-04 音频 + 文件选择契约 `PluginContext.documents`），用户已批准，11 个补丁待套用；词卡插件据此完成 `.apkg` 导入，发音文件从此有了来源。
> **v0.2 变更（2026-11-28）**：按用户决定收窄职责——**只播放其他插件送来的音频文件**（Anki 牌组自带的发音等），不做文字转语音、不做离线神经网络引擎（若将来要做 TTS，用户倾向另起一个插件调 EdgeTTS，那属于网络能力 D-01，与本插件无关）。第 1 节是"框架有没有播放能力"的审查结论：没有，因此按用户的分支规则继续推进本插件，并配一份只含片段播放的宿主提案。
> 状态标记沿用 `docs/PLAN.md` 第 0 节。

---

## 0. 先读：交付物与验证边界

| 交付物 | 位置 | 状态 |
|---|---|---|
| 本计划（框架审查 + 设计 + 宿主提案 + 验收） | `VOICE_PLUGIN_PLAN.md` | v0.4，待用户审阅 |
| **语音播放插件** `plugin-voice`：3 入口 / 5 路由、优先级队列与按内容去重、来源策略、历史、5 个 Compose 页面（本体）；4 个输入端口（播放音频、提示音、停止、控制）、4 个输出端口（拓展区 `ext/`） | `plugin-voice/` | `[已完成·待宿主接入与真机]` |
| **宿主提案（补丁集）**：A. D-04 只含片段播放：`plugin-api` 新增 `AudioContracts.kt`（带默认实现，占位对象零改动）、`FakeAudioPlayer`、`:capabilities:media` 的 Media3 参考实现、内核 / 装配根接线、PLAN.md 登记表改法；B. 文件选择契约 `PluginContext.documents`（`DocumentContracts.kt`、`FakeDocumentPicker`、`KernelDocumentPicker`、`MainActivity` 接线、`asset-spec.toml` 上限键）；11 个基于交接包源码生成的 unified diff + `apply.sh` | `host-proposal/` | `[已批准·待套用]`（涉及 `plugin-api` / `kernel` / `capabilities` / `app` / `build-logic` / `docs`） |
| 词卡插件联动：发音文件存储约定（`AudioRefs`）、`attachAudio`、发音出口 `PronunciationPlayer` → 拓展区端口 `play_request`、学习 / 复习页「播放发音」、列式自测听音辨词、自动播放设置；**发音文件来源：`.apkg` 导入（v0.4 已完成）** | `plugin-vocab/`（v0.4） | `[已完成·待真机]` |
| 验证脚本：工具链安装、一键编译 plugin-api（含提案）→ `-Werror` 编译两个插件 → 全部 JUnit → 宿主参考实现类型检查 → 禁用 API 扫描 → 本体 / 拓展区边界扫描 | `research/jvm-verification/`（`install_toolchain.sh`、`run.sh`、`forbidden_api_scan.py`、`boundary_scan.py`） | `[已完成]` |

**验证边界（如实说明）**

- 已做：两个插件全部 main 源文件在 kotlinc 2.4.21 + Compose 编译器插件下以 `-Werror` 编译通过（对照 plugin-api 完整源码 + 本提案契约 + Compose Multiplatform 1.9 桌面版 jar）；JUnit 全部通过（含真实 SQLite 上的历史 / 来源 / 发音文件测试）；宿主参考实现对 `android.jar`（API 36）+ Media3 1.11.1 类型检查通过；禁用 API 扫描 0 违规；补丁集在假仓库树上套用验证通过。具体数字见第 9 节。
- 未做：Android Gradle 构建与 Lint、真机 / 模拟器（没有任何一个字节真的从扬声器播出来过）、音频焦点与其他 App 的共存、SQLCipher。
- 宿主未接入 D-04 之前，`plugin-voice` 可以编译、激活、排队、记录，但所有请求以 `failed` 回执并在控制台说明"宿主尚未开放音频播放能力"。

---

## 1. 框架审查：有没有播放语音的功能

| 查过的地方 | 证据 | 结论 |
|---|---|---|
| `plugin-api`：`PluginContext.audio`、`AudioPlayer` | `DeferredContracts.kt`：`@Deferred("D-04") interface AudioPlayer { fun ensureAvailable(): Nothing = throw DeferredFeatureException("D-04") }`；`PluginManager.kt` 第 1081 行注入 `object : AudioPlayer {}` | 只有占位，调用即抛异常 |
| 内核与能力模块源码（`PluginManager`、`KernelServiceLocator`、`KernelPipelineBroker`、`KernelMediaRuntime`、`EncryptedPluginMediaStore`、`KernelStorageCoordinator`、`SkyKernelBootstrap`） | 全文没有 `MediaPlayer` / `ExoPlayer` / `SoundPool` / `AudioTrack` / `TextToSpeech` / `AudioManager` | 没有播放器 |
| `gradle/libs.versions.toml` | 无 media3 / 任何音频库 | 构建层也没有 |
| 媒体库 `EncryptedPluginMediaStore` | `RuntimeMediaSniffer` 只认 PNG / JPEG / WebP / GIF；文件名正则 `^[a-f0-9]{64}\.(png|jpg|webp|gif)$` | 音频进不了媒体库（但可以进 `PluginStorage`） |
| 资源管线 `AssetPipelineEngine.AudioReservationHandler` | `plugin-assets/audio/` 的文件登记为 `AUDIO_RESERVED_D04`，生成的 `BundledAsset.Audio` 带 `@Deferred("D-04")` | 能打包、不能播 |
| WebView 沙箱 `PluginWebViewPool` | `mediaPlaybackRequiresUserGesture = true`、CSP `default-src 'self'`、零 JS 桥、`mimeTypeFor` 无音频类型 | 不是播放通道（也不该被当作通道） |
| 壳层 HTML / JS / CSS、`default-assets/CATALOG.md` | 没有 `<audio>` / 音频资源，只有 `SysAsset.Icon.AudioTrack` 图标 | 无 |
| `docs/PLAN.md` 第 2 节 D-04、第 7 节资源表 | `[预留]`："资源类型 `Audio`、存放目录、`AudioPlayer` 接口都要保留。实现时使用 Media3 ExoPlayer"；音频行"现阶段只保留类型和存放目录" | 用户既定决策：由宿主用 Media3 实现 |

**结论：框架没有任何让插件出声的能力。** 技术上插件可以绕过去（`android.media.AudioTrack` 不需要 Context、也不在禁用名单里；Compose 的 `LocalContext` 能摸到 Context），但这正是红线 3「所有系统能力一律通过 `PluginContext`」和红线 6「不得擅自启用 D-04」要防的路径，不采用。因此按用户的分支规则：**继续推进本插件**，并把 D-04 的宿主接入做成补丁集供批准。

---

## 2. 定位与边界

### 2.1 一句话定位

`语音播放`：一个默认关闭、可随时卸载的通用插件（`defaultEnabled.set(false)`），把**任意插件**通过连线送来的"播放这段音频 / 播放提示音 / 停止"请求统一排队、按用户设置的音量播放，并把开始 / 结束事件回传。它不认识任何来源插件，不保存任何音频文件（来源插件自己保管，播放时把字节送过来）。

### 2.2 两部分

```
┌────────────── 主体（零连线也完整可用）──────────────┐
│ 控制台：宿主音频状态、试听（测试音 / 提示音）、队列、 │
│         最近记录；设置：开关 / 音量 / 队列 / 记录；    │
│ 来源管理、播放记录；主票小面板：状态 + 停止 + 静音     │
│ 存储：context.database（历史、来源策略）、context.kv   │
└──────────────────────────────────────────────────────┘
┌────────────── 拓展（用户连线后生效）──────────────────┐
│ 输入：play_clip / play_cue / stop / control            │
│ 输出：playback_started / playback_finished /           │
│       queue_idle / playback_unavailable               │
└──────────────────────────────────────────────────────┘
      ↓ 全部出声都经由
┌────────────── 宿主 D-04：PluginContext.audio ─────────┐
│ capabilities / play / stopAll / observePlayback        │
│（插件作用域，协程取消 = 停止；Media3 ExoPlayer）        │
└──────────────────────────────────────────────────────┘
```

**边界（v0.3，用户要求）**：拓展部分就是源码里的 `ext/` 包（`VoicePorts.kt`、`VoiceExtension.kt`）。本体（`core/ data/ ui/`）不出现 `pipes` / 端口 / `PipeValue`，不认识任何来源插件（来源只是回执里的一个字符串），通过纯接口 `VoiceEvents`（`playbackStarted` / `playbackFinished` / `queueIdle` / `playbackUnavailable`，默认空操作）向外报告；拓展区把输入端口接到本体的 `VoiceService.submit / stop / setMuted`，把 `VoiceEvents` 实现为输出端口。`VoicePlugin.kt` 是唯一装配点（`VoiceService(context, events = VoiceExtension.events(context))`）。有测试断言"不装拓展区时即使端口有连线也不会发出任何包"；`research/jvm-verification/boundary_scan.py` 机械检查本体源文件不含跨插件符号。

### 2.3 非目标

- 不做文字转语音、不集成任何 TTS 引擎（用户决定）。
- 不做语音识别、不录音（`RECORD_AUDIO` 不申请）。
- 不做后台 / 锁屏连续播放（无前台服务 D-06）、不做通知栏媒体控制。
- 不打包任何音频资源（提示音由代码合成）。
- 不替来源插件保存音频：片段只在内存里经过本插件。

---

## 3. 端口契约（拓展区 `ext/`）

全部在 `ext/VoicePorts.kt`（声明）与 `ext/VoiceExtension.kt`（处理器、`PipeVoiceEvents`）；由 `VoicePlugin.register` 通过 `VoiceExtension.register(registry, serviceFor)` 装配。

### 3.1 输入端口

| `portId` | 字段 | 行为 | 回执 |
|---|---|---|---|
| `play_clip` | `audio_base64`（必填，≤ 4 M 字符 ≈ 3 MB）、`mime`（默认 `audio/mpeg`；接受 `audio/*` 与 `application/ogg`）、`label`（显示名，如单词）、`priority`（normal / high / interrupt，默认 normal）、`tag`、`volume`（0.1–1.0，0 = 用设置）、`speed`（0.5–2.0 倍，0 = 用设置；v0.4） | Base64 解码 → 大小（宿主 `maxClipBytes`，默认 20 MB）与格式校验 → 内容哈希 → 来源策略 → 入队 → **立即返回** | `accepted`、`request_id`、`position`；或 `accepted=false` + `skipped`（策略跳过 / 重复）+ `reason` |
| `play_cue` | `cue`（success / failure / tick / chime / alert）、`tag` | 独立通道立即播放，新提示音顶掉旧的，可与音频叠加 | 同上 |
| `stop` | `scope`（all / current）、`tag` | 清空待播并停止当前；可只停某个 tag | `accepted`、`stopped` |
| `control` | `action`（mute / unmute / clear） | 静音 / 取消 / 清空 | `accepted`、`muted` |

字段取通用名：词卡插件的 `play_request` 输出用同样的 `audio_base64 / mime / label / tag / priority`，连线时零映射；其他任何插件照做即可。

### 3.2 输出端口

| `portId` | 字段 | 时机 |
|---|---|---|
| `playback_started` | `request_id`、`source`、`tag`、`kind`（clip / cue）、`label` | 一条开始播放 |
| `playback_finished` | `request_id`、`source`、`tag`、`kind`、`status`（done / stopped / failed / skipped）、`duration_ms`、`reason` | 一条结束（含在提交时就被策略跳过的） |
| `queue_idle` | `played` | 队列从有到空 |
| `playback_unavailable` | `reason` | 因宿主音频不可用失败（5 分钟内最多一次） |

### 3.3 优先级、去重、来源策略

- `normal` 排队尾；`high` 插队首（当前播完就播）；`interrupt` 停掉当前、立即播；设置可选"被打断的稍后重播"。
- 同来源、同内容（SHA-256）在去重窗口（默认 800 ms）内重复提交 → `skipped`，防止按钮连点与页面重组重复触发；提示音不去重。
- 每个来源可设"允许 / 静音"与"允许的最高优先级"（来源管理页），例如禁止某个插件打断别人。
- v0.4：每个来源还可把**音量 / 播放速度固定**为某个值（或「跟随设置」）。有效值 = 来源固定值 > 单条请求的 `volume` / `speed` > 全局设置；来源行在开播时现读，改动对已排队的也生效。尚未发来过请求的来源也可以预先设置（建行、计数为 0）。
- 队列上限默认 50，满了拒绝（不悄悄丢旧的）。

---

## 4. 播放流程（主体）

```
submit → 校验（CLIP：非空、≤ 上限、audio/* 格式；CUE：已知名称）→ 来源计数 + 策略 → 总开关 / 静音
      → CUE：独立通道立即 play(CueSynth.clip, usage=CUE, volume=提示音音量)
      → CLIP：VoiceQueue.enqueue（优先级、按哈希去重、上限）→ 唤醒队列协程
队列协程（pluginScope）：next → events.playbackStarted → audio.play(Encoded(bytes, mime), usage=SPEECH, volume, speed)
      （volume / speed：来源管理里固定的值 > 请求指定 > 设置；提示音固定 1 倍速、用提示音音量）
      → 记录历史 → events.playbackFinished → 空时 events.queueIdle
（events 是本体的 VoiceEvents 出口；拓展区把它实现为 playback_started / playback_finished / queue_idle 端口）
```

- 协程取消 = 停止：`interrupt` / `stop` 取消正在播的 `async`，宿主随之停止；插件停用 → `pluginScope` 取消 → 全部停止。
- 队列与片段字节都不落库（进程被杀后无意义）；设置、历史、来源策略在发生当下写入（AGENTS.md 红线 7）。
- 历史 `voice_history` 保留最近 N 条（默认 500）；来源统计 `voice_sources`（v2 起多 `volume` / `speed` 两个可空列 = 按来源固定值；`dataVersion = 2`，v1 → v2 只 `ADD COLUMN`，`VoiceSchema.ensureSourceColumns` 先查 `PRAGMA table_info` 再补列，建表时也会调用，老库不靠迁移钩子也能自愈）。
- 内存：一条 3 MB 片段在队列里就是 3 MB；队列上限 50 条是保护，来源插件应只送单词 / 短句级片段（Anki 发音通常 10–100 KB）。

---

## 5. 页面

| 入口 | 路由 | `target` | 内容 |
|---|---|---|---|
| 语音播放 | `status` | `MAIN_TICKET` | 一行状态（空闲 / 正在播放… / 排队 n / 已静音 / 宿主音频不可用）+ 停止 / 静音 / 控制台 |
| 语音控制台 | `console` | `SUB_TICKET` | 宿主音频状态卡（不可用时说明原因）、试听（播放测试音 / 5 个提示音 / 全部停止 / 静音）、队列（逐条停止）、最近记录 |
| 语音设置 | `settings` | `SUB_TICKET` | 开关、音频 / 提示音音量、**播放速度（倍）**、队列上限、去重窗口、被打断重播、记录条数；「来源管理」入口 |
| （内部） | `sources` / `history` | — | 来源管理（允许 / 静音、最高优先级、**固定音量 / 播放速度或跟随设置**）、全部记录 |

全部页面：平实中文、窄屏大字体（步进器而不是滑块）、不假设颜色、不拦截系统返回。

---

## 6. 宿主提案（已批准，待套用）

详细改动清单、`apply.sh` 用法与验证记录见 `host-proposal/README.md`。A 部分（D-04）要点：

1. **`plugin-api`**：新增 `AudioContracts.kt`（`AudioUsage` / `AudioClip` / `PlaybackOptions` / `PlaybackResult` / `AudioCapabilities` / `AudioPlaybackState` 与扩充后的 `AudioPlayer`：`capabilities` / `play` / `stopAll` / `observePlayback`），`DeferredContracts.kt` 中的 `AudioPlayer` 移出；`testing/FakeAudioPlayer.kt` 供插件单测。**所有新成员带"不可用"默认实现**：内核与测试替身里的 `object : AudioPlayer {}` 不用改一行就能编译。
2. **`:capabilities:media`**：`AudioPlayerHub`（进程级临时目录 / 上限 / 启动清理）+ `AndroidAudioPlayer`（插件作用域：Media3 ExoPlayer 稳定 API、按用途的音频焦点、`stopAll`、状态流）；`KernelMediaRuntime` 持有 `audioHub`，片段上限复用已有的 `RuntimeAssetSpecReader.readImportSingleMaxBytes`（与媒体导入同源），`media://` 解密流解析器与图片加载共用；`libs.versions.toml` 加 `media3 = "1.11.1"`。
3. **`kernel` / `app`**：`PluginCapabilityProvider` 加带默认实现的 `audioPlayerFor(meta)`（`InMemoryTestCapabilityProvider` 不用改），`PluginManager.kt` 第 1081 行改为 `capabilityProvider.audioPlayerFor(meta)`；`SkySecurityRuntime`（`SkyKernelBootstrap.kt`）接 `mediaRuntime.audioPlayerFor(meta.id, storageFor(meta))`，启动清扫顺带清理音频临时文件。
4. **`docs/PLAN.md`**：D-04 行 `[预留]` → `[进行中]`，补范围 / 阶段 / 完成标准（阶段 1 不删任何 `@Deferred("D-04")`，`DeferredRegistryTest` 保持通过）。
5. **阶段 2（真机验收后）**：D-04 改 `[已完成]`，删除 `AudioPlayer` / `PluginContext.audio` / `BundledAsset.Audio` / `AssetRef.BundledAudio` 上的 `@Deferred("D-04")`，更新 `DeferredRegistryTest` 的断言。

不再需要任何 manifest 改动（没有 TTS 就没有包可见性声明）。契约设计原则：纯接口；插件作用域；挂起到播完、取消即停；字节内存内传递受上限约束；不暴露 Context / File / Uri。

B 部分（文件选择契约，词卡插件 `.apkg` 导入的前置）：`plugin-api` 新增 `DocumentContracts.kt`（`PickedDocument` / `DocumentPickResult` / `DocumentPicker`，全部带"不可用"默认实现）与 `PluginContext.documents`（默认 getter 返回 `DocumentPicker.None`，任何实现类零改动）、`testing/FakeDocumentPicker.kt`；`:capabilities:media` 新增 `documents/KernelDocumentPicker.kt`（`ForegroundDocumentPickerBus` 与图片选择器同一模式 + 有界流复制进插件存储缓存区）；`KernelMediaRuntime.documentPickerFor`、`PluginCapabilityProvider.documentPickerFor`、`PluginManager` 注入、`SkySecurityRuntime` 接线、`MainActivity` 新增 `documentPickerLauncher` 与 `launcherInvoker` 绑定（`ACTION_OPEN_DOCUMENT`）、`RuntimeAssetSpecReader.readImportDocumentMaxBytes`、`asset-spec.toml` 新键 `import_document_max_bytes = 256 MB`（`[暂定·可扩展]`）。与本插件无直接关系，但发音文件只有经它导入才会存在。

---

## 7. 与词卡插件的联动（`plugin-vocab` v0.4）

- 发音文件存在词卡插件自己的 `context.storage`：`audio/<sha256>.<ext>`，相同内容只存一份；`vocab_notes.audio_ref` 存 `storage:audio/<sha256>.<ext>`（`AudioRefs`）。文本导入保留下来的 Anki `[sound:xxx.mp3]` 文件名只是占位，**没有声音**，页面不会显示播放按钮。
- `VocabService.attachAudio(noteId, bytes, ext)` 供 `.apkg` 导入与后续文件导入复用；`requestAudio(note, tag, priority)` 读文件字节交给本体的 `PronunciationPlayer` 出口，拓展区（`ext/VocabExtension.kt` 的 `PipePronunciationPlayer`）把它 Base64 后发 `play_request`（`audio_base64 / mime / label / tag / priority`，与 `play_clip` 同名，零映射）；无连线时出口"不可用"，页面不显示按钮。
- 复习页：带发音的词条显示「播放发音」；开启"自动播放"后，正面是单词的卡翻到即播，反向卡显示答案后才播。学习页词卡阶段同理（遮盖单词时不自动播，由用户点按）；列式自测每行「播放发音」，隐藏单词列即是**听音辨词**。
- 词卡插件不依赖语音插件：无连线时按钮不显示、`requestAudio` 零开销返回 false。
- **声音从哪来**：词卡插件 v0.4 已实现 `.apkg` 导入，v0.5 起新版（zstd 压缩，当前 Anki / AnkiDroid 的默认导出）与旧版包都能直接导入（`VOCAB_PLUGIN_PLAN.md` 第 7.4 节），每条笔记的第一个 `[sound:]` 文件会存成词条的发音。这条链路要真的响起来，只差把 `host-proposal/` 套用到仓库（A：D-04 让本插件出声；B：文件选择让 `.apkg` 导入按钮可用）并真机验收。

---

## 8. 测试

| 层 | 测试类 | 覆盖 |
|---|---|---|
| 纯逻辑 | `VoiceQueueTest`、`CueSynthTest`、`VoiceSettingsTest` | 优先级 / 按内容去重 / 上限 / 重播；WAV 头与时长；设置往返与非法值回退 |
| 业务层 | `VoiceServiceTest`（FakePluginContext + FakeAudioPlayer） | 播放与端口回传、去重、打断、静音 / 关闭、宿主不可用、提示音并行、大小 / 格式 / 音量 / 速度校验（请求越界忽略、设置越界拒绝、提示音不受速度影响）、停止与停用 |
| 适配层 | `VoicePluginTest` | 入口 / 路由 / 端口注册、激活建表一事务、4 个端口回执（入队即返回，含 `speed` 字段）、拓展区事件经输出端口送出、官方占位 `AudioPlayer` 下的优雅失败、迁移（v1 → v2 只 `ALTER TABLE … ADD COLUMN`，语句录制断言无 DROP / DELETE） |
| 边界 | `VoiceServiceTest.body without the extension emits nothing…`、`boundary_scan.py` | 不装拓展区时端口有连线也不发包；本体源文件不含 `pipes` / 端口 / `PipeValue` / `services` 符号、不 import `ext.` |
| 真实 SQL | `plugin-voice/src/test/.../verification/VoiceServiceSqliteTest.kt`、`plugin-vocab/src/test/.../verification/VocabAudioSqliteTest.kt`（v0.7 起随插件走，testImplementation sqlite-jdbc） | 历史 / 来源统计持久化、来源静音与优先级钳制、历史上限、按来源固定音量 / 速度（固定 > 请求 > 设置、部分固定、预先设置、越界拒绝）、v1 库迁移补列与建表幂等；词卡 `attachAudio` 去重与 `audio_ref` 写回、`play_request` 字节一致 |
| 宿主参考实现 | 仅类型检查（android.jar + Media3） | 不可在 JVM 运行 |

---

## 9. 沙盒验证记录（v0.4）

`research/jvm-verification/run.sh`（kotlinc 2.4.21 + JDK 17，Compose Multiplatform 1.9 桌面版 jar 做 Compose 类型检查）：

| 项 | 结果 |
|---|---|
| plugin-api（含本提案 `AudioContracts.kt` / `DocumentContracts.kt` / 改后的 `PluginContext.kt` 与 `DeferredContracts.kt` / `FakeAudioPlayer.kt` / `FakeDocumentPicker.kt`）编译 | 通过 |
| `plugin-voice` 18 个 main 源文件（本体 16 + 拓展区 2）`-Werror` | 通过 |
| `plugin-vocab` 54 个 main 源文件（本体 52 + 拓展区 2）`-Werror` | 通过 |
| JUnit（38 个测试类：词卡 21 + 语音 5 + 真实 SQLite 12（词卡 11 + 语音 1），含 `.apkg` 新旧格式全链路、zstd 参考向量、SQLite 解析器交叉比对、文件导入、自定义学习、标签与搜索、导出交付与 zip 备份、播放速度与按来源固定值、v1 → v2 迁移、学习日历与分词书回忆率、每日提醒四态与排程、复习手势映射与拼写比对、SQLite 写入器 `integrity_check` 与 `.apkg` 导出回读） | 161 项全部通过（词卡 134 + 语音 27） |
| 宿主参考实现 `AndroidAudioPlayer.kt` + `KernelDocumentPicker.kt`（含另存为 / 分享）对 `android.jar`（API 36）+ Media3 1.11.1 类型检查 | 通过（28 个 class） |
| 禁用 API 扫描（复刻 `CheckPluginForbiddenApisTask`，源码正则 + 字节码常量池） | 词卡 623 个 class、语音 138 个 class，0 违规 |
| 本体 / 拓展区边界扫描（`boundary_scan.py`：本体不得出现 `pipes` / 端口 / `PipeValue` / `services` 等符号，不得 import `ext.`） | 词卡 52 个本体文件、语音 16 个本体文件，0 违规 |
| 补丁集在假仓库树上 `apply.sh --check` → 套用 → 11 个文件与 `modified/` 逐字节一致 → 6 个新文件就位 → 重复执行全部跳过 | 通过 |
| 改后的 `PluginCapabilityProvider.kt` 单独编译（纯 JVM） | 通过 |

未做：Android Gradle 构建、Lint、`DeferredRegistryTest` 在仓库内的实际运行、真机。

---

## 10. 验收（待真机）

1. 宿主接入后：控制台「重新检查」显示"音频播放可用"；「播放测试音」出声；队列顺序、`interrupt` 打断、提示音叠加符合第 3.3 节。
2. 词卡：导入带发音的牌组（V2）并连线 `play_request → play_clip` 后，复习页出现「播放发音」；翻卡自动播放；列式自测隐藏单词列后逐行播放。
3. 宿主不可用的构建：控制台给出明确说明；请求以 `failed` 回执；`playback_unavailable` 5 分钟最多一次；其他插件不受影响。
4. 停用 / 卸载语音插件：正在播放的声音立即停止；词卡插件的连线保留但回执 `SKIPPED_TARGET_UNAVAILABLE`。
5. 鸿蒙 4.1、小米、原生 Android 各播一遍 mp3 / ogg / wav；音乐播放中播放 → 音乐压低 / 恢复；来电不崩溃。
6. 200% 字体下控制台与设置页不截断；系统返回不被拦截。

---

## 11. 待用户决策

| # | 事项 | 本计划默认 | 备选 |
|---|---|---|---|
| 1 | ~~批准 D-04 阶段 1~~ | **已批准**（2026-11-28）；待套用 `host-proposal/apply.sh` 并在仓库内编译 | — |
| 2 | ~~发音文件的来源：批准文件选择契约~~ | **已批准**；契约与 `.apkg` 导入均已交付 | — |
| 3 | 插件 id / 名称 | `voice` / 「语音播放」 | `audio`、「音频播放」 |
| 4 | 提示音默认优先级 | 独立通道、立即、不排队 | 排队 |
| 5 | 去重窗口 | 800 ms | 0（关闭） |
| 6 | 是否让语音插件在真机验收前就 `defaultEnabled = true` | 否 | 是 |
| 7 | 来源管理里"固定"的音量 / 速度与请求自带的值谁优先（v0.4） | 固定值优先（用户的设置压过调用方；「跟随设置」时才用请求值） | 请求值优先 |

---

## 附录 A：已否决的方向（备查）

v0.1 曾按"语音是必须得播放的"做过系统 TTS 与离线神经网络引擎的选型调研与实现（sherpa-onnx、piper、Kokoro、MeloTTS、Supertonic、TextToSpeechKt 等）。用户随后明确：本插件只负责播放自带音频文件；若需要 TTS，另起插件调 EdgeTTS（网络，属 D-01）。相关代码已全部移除；调研表保留在 v0.1 文档的 Drive 历史版本中，不再维护。
