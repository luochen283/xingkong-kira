# 词卡学习插件（`plugin-vocab`）开发计划 v0.11

> **v0.11 变更（2026-11-29）**：剩余清单最后一项 B5 **`.apkg` 导出**（第 7.3 节）。导出页「Anki 牌组（.apkg，含发音与进度）」把一本词书写成**旧版 2 格式**的包（`meta` 版本 2 + `collection.anki21` 模式 11 + 占位 `collection.anki2` + `media` 索引 + 编号发音文件），当前 Anki / AnkiDroid 都能导入，不需要 zstd 压缩器。为此新增纯 Kotlin 的 **SQLite 文件写入器**（`compat/SqliteWriter.kt`：多级表 B 树、溢出页、全部序列类型；生成的文件通过真正 SQLite 的 `PRAGMA integrity_check`，且可继续写入）与包构造器（`compat/ApkgWriter.kt`：笔记类型「kira词卡」七字段三模板、col JSON）。进度映射 FSRS → Anki V2 字段（复习卡 due/ivl/factor + `data={"s","d"}` 记忆状态；学习 / 重学 queue 1；暂停 / 搁置），复习记录按种类映射。图片不随包导出（宿主媒体库无读取接口，结果里计数说明）。端到端测试：导出 → 真 SQLite 校验 → 自家导入器读回，词条 / 发音 / 进度一致。至此用户批准的剩余清单全部完成。
> **v0.10 变更（2026-11-29）**：剩余清单 B12 + B7。（1）**复习页手势与音量键**（设置页「复习操作」，默认关）：点一下卡面显示答案；← 重来 · 良好 → · ↑ 简单 · ↓ 困难（抽查只有左右）；音量键任一键翻面、上 = 良好 / 认识、下 = 重来 / 不认识，开启后复习页内不再调音量。映射是纯逻辑 `session/ReviewGestures.kt`（有测试），页面只采集位移与按键并走与按钮相同的用例。（2）**拼写 / 听写模式**（复习准备页开关，记住上次；用户决定把它从第 1.3 节非目标里拿出来）：所有卡片按「看释义写单词」出题（例句挖空作提示），核对后再评分，评分仍记在原卡片上；「听写」= 有发音且能播放时只听不看释义。比对 `session/SpellingCheck.kt`：去首尾空白、不区分大小写、字符级最长公共子序列标出漏掉 / 多打（有测试）。两项都是本体内的页面 + 设置，不碰数据表。
> **v0.9 变更（2026-11-29）**：剩余清单 A1 **每日提醒**落地（第 9 节，用户批准）。插件清单改为 `BackgroundPolicy.Deferrable` + `Permission.POST_NOTIFICATIONS`（`build.gradle.kts` 与 `AndroidManifest.xml` 1:1）；设置页「每日提醒」：开关、提醒时间（点）、通知权限四态文案与对应动作（再次申请 / 打开系统设置）、下次提醒时刻、「发一条测试提醒」。实现只用 `scheduler.scheduleOneOff`（WorkManager，不用 Exact / 周期任务）排到下一次本地 hour:00；到点宿主先 activate 再调任务处理器：今日仍有待复习卡才发通知（点开直达复习页），同一日界日只发一次，被系统推迟超过 4 小时不补发，无论如何都排下一次；关闭即取消。`core/ReminderOps.kt`，替身 + 真实 SQLite 两层测试。**注意**：声明后台策略后宿主会向用户展示后台保活引导页（`PLAN.md` 第 8 节），这是框架行为。
> **v0.8 变更（2026-11-29）**：剩余清单 B4 **统计增强**（第 3.1 节 `stats`、附录 A）：（1）**学习日历热力图**——近 12 周每个日界日的学习 + 复习记录条数，列为周、行为周一到周日、今天带框、深浅按当期最大值分 4 档，在 SQL 里按日界聚合（`(review_ms + 时区偏移 − 日界小时) / 一天`，与 `DayIndex.of` 同义）；（2）**按词书保留率**——每本词书近 30 天复习回忆率（与总览同口径：只算复习 / 再学习评分）并与目标保留率（词书覆盖 > 全局）并列；（3）**未来 30 天到期曲线**——每天一根柱 + 合计 / 日均 / 峰值。纯逻辑 `StudyCalendar`（周几、网格、分档）有单元测试，真实 SQLite 上断言日历与分词书回忆率。另：JSON 备份补上 `imageRef` / `audioRef`（见 v0.7 第 7 条）。
> **v0.7 变更（2026-11-29）**：按用户删减后的剩余清单推进（工作区 `REMAINING_PLAN.md`）。（1）**卡面显示词条图片**（B1）：复习 / 学习卡面按"跟着释义走"的规则显示图片。（2）**词条手动添加发音文件**（B11）：编辑页从文件选择器取 mp3 / ogg / m4a / wav，存入内容寻址的 `audio/`，可移除；去引用后自动清理无人引用的文件。（3）**标签管理**（B2）：词书详情标签芯片筛选、去标签、重命名 / 删除标签、按标签随机抽查（第 3.4 节）。（4）**跨词书搜索与重复词清理**（B3，新路由 `search`）。（5）**真实 SQL 测试移入插件 `src/test`**（A3，`testImplementation` sqlite-jdbc）。（6）**文件导出契约**（A2）：宿主提案第 B 部分扩成"选择 / 另存为 / 分享"，导出页的留档可「保存到…」「分享」。（7）**完整备份 zip**（B6）：`backup.json` + 被引用的发音文件，可从文件恢复；顺带修正 JSON 备份一直没有带图片 / 发音引用的问题（`notes[]` 新增可选 `imageRef` / `audioRef`，`formatVersion` 仍为 1，旧备份照常恢复且不再清掉本地已有的引用）。B13（导出页差异声明）核对后发现早已存在。
>
> **v0.6 变更（2026-11-29）**：V4 的「自定义学习」落地（第 5.6 节）：**提前复习**（未来 N 天内到期的卡，真实评分，不受每日上限约束）、**遗忘回顾**（最近 N 天评过「重来」的卡，真实评分）、**随机抽查**（范围内随机 N 张，可只抽收藏；只练不记——不改卡片、不写日志、不算连续天数与每日目标、不发事件，答错的卡排到队尾直到答对）。三种都复用复习会话（检查点可恢复），准备页下方新增面板并记住上次参数。另：工作区整理与验证脚本零参数化（`run.sh` 默认按 `inputs/`、`build/` 布局）。
>
> **v0.5 变更（2026-11-29）**：数据兼容收尾。（1）**新版 `.apkg` 直接导入**：当前 Anki / AnkiDroid 默认导出的是 zstd 压缩的 `collection.anki21b`（旧版格式要手动勾选），v0.4 会拒绝它。现在插件内含从零实现的 Zstandard 解码器（RFC 8878，只解压；唯一的纯 Kotlin 库 kzstd 为 GPL-3.0 且插件禁止第三方依赖，故自研），`SqliteReader` 补上 `WITHOUT ROWID` 表（新版模式 18 的 `fields` / `templates`），新增极简 protobuf 读取器解析媒体索引与笔记类型种类，媒体文件逐个解压。解码器以 libzstd 生成的 18 组参考向量逐字节验证。（2）**从文件导入**：导入页新增「从文件读取」（.txt / .tsv / .csv，自动识别 UTF-8 / GB18030 / UTF-16）与「从文件恢复」（JSON 备份），复用既有解析器，走宿主文件选择契约。（3）更正 v0.4 文档里"Anki 23.10+ 默认勾选旧版"的说法：默认**不**勾选。详见第 7.4 节与第 11 节 v0.5 验收记录。
>
> **v0.4 变更（2026-11-28）**：两件事。（1）**本体 / 拓展区分离**（用户要求：凡是依赖其他插件的内容一律放拓展区，不进插件本体）——端口声明、端口处理器、事件 → 管道 / 变量服务、发音 → `play_request` 全部移入 `ext/`；本体只用 `PluginContext`，通过两个纯接口 `VocabEvents` / `PronunciationPlayer` 向外报告与请求，默认实现为空操作 / 不可用；`VocabPlugin.kt` 是唯一装配点；新增机械检查 `boundary_scan.py`（第 8 节、第 10.1 节）。（2）**V2 `.apkg` 导入落地**（第 7.4 节）：宿主文件选择契约 `PluginContext.documents` 随 `host-proposal/` 交付（已批准，待套用）；插件内实现纯 Kotlin 只读 SQLite 解析器、两遍 zip 流式读取、按笔记类型的字段对应（可改）、按 guid 去重、复习记录用 FSRS 重放 / 无记录时合成、`[sound:]` 发音与图片随文件导入、后台任务与进度。全部在沙盒 JVM + 真实 SQLite 上验证（第 11 节 v0.4 验收记录）。
>
> **v0.3 变更（2026-11-28）**：按用户「语音是必须得播放的」的要求，新增第 13 节：词条自带的**发音文件**（Anki 牌组导入等）存入本插件存储，并通过新输出端口 `play_request` 交给通用的**语音播放插件**（`plugin-voice`，见 `VOICE_PLUGIN_PLAN.md`）播放——复习 / 学习页「播放发音」、自动播放、列式自测「听音辨词」（v0.2 因 D-04 降级的语音二次自测由此恢复）。不做文字转语音。词卡插件仍不依赖任何其他插件：无连线或词条无发音时按钮不显示、请求零开销返回。`-Werror` 编译通过，测试全部通过。
>
> **v0.2 变更（2026-11-28）**：V1 主体从"纯逻辑层 + 骨架草案"推进到**全部代码完成**——数据层（SQL 仓储、设置、模型）、业务用例层（学习 / 复习 / 导入导出 / 统计）、11 个 Compose 页面、端口处理器与集成测试。
> 全部 35 个 main 源文件在沙盒内用 kotlinc 2.4.21 + Compose 编译器插件 2.4.21 以 `-Werror` 编译通过（对照 plugin-api 完整源码与 Compose Multiplatform 1.9 桌面版 jar 做类型检查）；68 项 JUnit 测试通过，其中 11 项在真实 SQLite 上跑通 V1 全部业务流程。仍未做：Android Gradle 构建、真机验收。详见第 0 节与第 11 节。
>
> 适用仓库：`kira`（Planetarium Sky）源码交接包，提交 `a15a8a6`。
> 本文是对用户「词卡 / FSRS 复习」构思的补全稿：以 UX 流程为主线，补齐数据模型、调度引擎、数据兼容、连线拓展、技术落地与验收。
> 状态标记沿用 `docs/PLAN.md` 第 0 节：`[未开始]` `[进行中]` `[已完成]` `[暂定·可扩展]` `[预留]` `[待用户决策]`。
> 文中所有框架事实均核对过交接包源码（`plugin-api`、`kernel`、`build-logic`、`app/ui`），引用处标注文件名。

---

## 0. 先读：这份计划和交付物里有什么

| 交付物 | 位置 | 状态 |
|---|---|---|
| 本计划 | `VOCAB_PLUGIN_PLAN.md` | v0.11，待用户审阅 |
| FSRS-6 调度器 Kotlin 移植（纯 Kotlin，零依赖）+ py-fsrs 一致性向量（18 个场景、100 步） | `.../fsrs/`、`src/test/.../fsrs/`、`src/test/resources/fsrs_conformance_fsrs6.json` | `[已完成]` v0.1 起，本轮复跑通过 |
| 纯逻辑层：学习会话状态机、**复习会话状态机（新）**、学习 / 复习排序、日界、Anki 文本编解码、复习日志 CSV、**JSON 全量备份编解码（新）**、极简 JSON | `.../session/`、`.../compat/`、`.../util/` | `[已完成]` |
| **数据层（新）**：模型、卡片快照 JSON、设置读写（KV）、全部 SQL 与行映射、仓储 | `.../data/VocabModels.kt`、`VocabSettings.kt`、`VocabSql.kt`、`VocabRepository.kt`、`VocabSchema.kt` | `[已完成]` 在真实 SQLite 上验证 |
| **业务用例层（新）**：词书 / 词条 CRUD、学习会话（词卡 + 列式自测 + 补学 + 首次评分毕业 + 恢复）、复习会话（四按钮预览、撤销、搁置、暂停、难词、阶梯重现、恢复）、文本导入（分批事务、去重策略、guid 更新）、导出（Anki 文本 ×2、revlog CSV、JSON 备份）、备份恢复、统计、重排、连续天数、每日目标、事件出口（`VocabEvents`）、发音出口（`PronunciationPlayer`）、**`.apkg` 导入（v0.4）** | `.../core/VocabService.kt`、`LearnOps.kt`、`ReviewOps.kt`、`ImportExportOps.kt`、`ApkgImportOps.kt`、`StatsOps.kt`、`VocabEvents.kt` | `[已完成]` 在真实 SQLite 上验证 |
| **`.apkg` 读取（v0.4 / v0.5）**：纯 Kotlin 只读 SQLite 文件解析器（B 树 / 溢出页 / 全部序列类型 / rowid 别名 / `WITHOUT ROWID` / UTF-8、UTF-16）、两遍 zip 读取（collection + 媒体索引 → 按需媒体）、新版包的 zstd 解压与 protobuf 索引 | `.../compat/SqliteReader.kt`、`ApkgReader.kt`、`ZstdDecoder.kt`、`.../util/ProtoReader.kt`；夹具生成 `tools/make_fixture_apkg.py` | `[已完成]` SQLite 与 sqlite-jdbc 逐行交叉比对、zstd 与 libzstd 参考向量逐字节比对均通过 |
| **从文件导入（v0.5）**：文本 / CSV / TSV 文件 → 既有解析器；JSON 备份文件 → 既有恢复；编码识别（BOM / UTF-8 / GB18030 / UTF-16） | `.../core/FileImportOps.kt`、导入页两个按钮 | `[已完成]` 依赖宿主文件选择契约 |
| **自定义学习（v0.6）**：提前复习 / 遗忘回顾 / 随机抽查，复用复习会话；复习准备页面板 | `.../session/ReviewSession.kt`（`ReviewMode`）、`ReviewQueue.kt`（`aheadDays`、`buildAll`）、`core/ReviewOps.kt`（`CustomStudy`）、`ui/ReviewScreen.kt` | `[已完成·待真机]` 真实 SQLite 验证 |
| **拓展区（v0.4）**：端口声明、端口处理器、事件 → 管道 / 变量服务、发音 → `play_request` | `.../ext/VocabPorts.kt`、`VocabExtension.kt` | `[已完成]` 边界扫描 0 违规 |
| **宿主文件选择契约**（`PluginContext.documents`、`DocumentPicker`、`FakeDocumentPicker`、`KernelDocumentPicker`、`MainActivity` 接线、`asset-spec.toml` 上限键） | `../host-proposal/`（与 D-04 同一补丁集，第 B 部分） | `[已批准·待套用]` |
| **Compose 页面（新）**：今日（主票）、学习、复习、词书、词书详情、词条编辑、导入、导出、统计、卡片信息、设置 | `.../ui/`（12 个页面，14 个文件） | `[已完成·待真机]` 用 Compose 编译器插件 + CMP 1.9 桌面版 jar 以 `-Werror` 编译通过；未在 Android 上渲染过 |
| **插件入口（正式）**：6 入口、12 路由、激活建表、迁移钩子；本体与拓展区的唯一装配点 | `VocabPlugin.kt` | `[已完成]` |
| **标签 / 跨词书搜索 / 重复词（v0.7）**：标签芯片筛选、去标签、重命名 / 删除、按标签抽查；`search` 页；卡面图片；编辑页发音文件 | `data/VocabSql.kt`、`core/VocabService.kt`、`ui/DeckDetailScreen.kt`、`SearchScreen.kt`、`NoteMedia.kt`、`NoteEditScreen.kt` | `[已完成·待真机]` 真实 SQLite 验证 |
| **统计增强（v0.8）**：学习日历热力图（近 12 周、按日界）、按词书近 30 天回忆率 + 目标保留率、未来 30 天到期柱状图 | `core/StatsOps.kt`（`StudyCalendar`、`RetentionStat`）、`data/VocabSql.kt`（`LOGS_PER_DAY`、`DECK_RETENTION`）、`ui/StatsScreens.kt` | `[已完成·待真机]` 真实 SQLite 验证 |
| **每日提醒（v0.9）**：可延迟后台任务 + 通知权限四态 + 设置页；同一天只发一次、推迟过久不补发、关闭即取消 | `core/ReminderOps.kt`（`DailyReminder`、`ReminderStatus`）、`VocabPlugin.kt`（任务处理器 / 激活时重排）、`ui/SettingsScreen.kt` | `[已完成·待真机]` 替身 + 真实 SQLite 验证 |
| **复习手势 / 音量键 + 拼写 / 听写模式（v0.10）**：纯映射与拼写比对 + 复习页 / 准备页 / 设置页 | `session/ReviewGestures.kt`、`SpellingCheck.kt`、`ui/ReviewScreen.kt`、`SettingsScreen.kt` | `[已完成·待真机]` 纯逻辑有测试；手势与音量键拦截需真机确认 |
| **`.apkg` 导出（v0.11）**：纯 Kotlin SQLite 文件写入器 + 旧版 2 格式包构造 + FSRS → Anki 进度映射 + 发音文件 | `compat/SqliteWriter.kt`、`ApkgWriter.kt`、`core/ApkgExportOps.kt`、导出页按钮 | `[已完成·待真机]` 真 SQLite `integrity_check` 通过、自家导入器读回一致；尚未在真实 Anki 里导入过 |
| 插件骨架：Gradle DSL（`Deferrable` + `POST_NOTIFICATIONS`）、Manifest（同一权限）、`assets.yaml`、`NOTICE.md` | `plugin-vocab/` | 就绪 |
| 单元测试（仓库内 `./gradlew :plugins:plugin-vocab:testDebugUnitTest` 可直接运行） | `src/test/`：32 个测试类 134 项 = 纯逻辑 21 类 101 项（含 `ZstdDecoderTest` 18 组参考向量、`SqliteReaderTest`、`SqliteWriterTest`、`ApkgReaderTest` 新旧格式、`ProtoReaderTest`、`TextDecodingTest`、`CustomStudyEngineTest`、`StudyCalendarTest`、`ReviewGesturesTest`、`SpellingCheckTest`、每日提醒四态、边界与降级断言）+ 真实 SQLite 11 类 33 项（`verification/`，含写入器 `integrity_check` 与 `.apkg` 导出回读）；夹具 1.6 MB | `[已完成]` 全部通过 |
| **真实 SQL 端到端测试**：sqlite-jdbc 实现的 `PluginDatabase` + 业务流程 / 发音 / `.apkg` 新旧格式全链路 / 解析器交叉比对 / 文件导入 / 自定义学习 / 标签与搜索 | `plugin-vocab/src/test/.../verification/`（v0.7 起随插件走，`testImplementation` sqlite-jdbc） | `[已完成]` 全部通过 |
| **沙盒验证脚本**：一键编译 + 全部测试 + 宿主实现类型检查 + 禁用 API 扫描 + 边界扫描（工具链缺失时自动安装） | `research/jvm-verification/`（`run.sh`、`quick_zstd.sh`、`install_toolchain.sh`、`generated/`、两个 `*_scan.py`） | `[已完成]` |
| 向量生成脚本 | `research/gen_fsrs_vectors.py`、`research/vectors_to_kotlin.py` | `[已完成]` |

**验证边界（如实说明）**：

- 已做：把交接包 `plugin-api/` 的全部 15 个源文件（含 Compose 部分，仅把 `android.net.Uri` 换成同名替身）和官方 `PluginTestHarness.kt` 编译成 JVM jar，（v0.4 起再加上 `host-proposal/` 的契约文件）再用它编译本插件全部 54 个 main 源文件（`-Werror`，零警告）与 32 个测试类；Compose 页面对照 Compose Multiplatform 1.9 桌面版 material3 / foundation / ui / runtime 做类型检查并用 Kotlin 2.4.21 自带的 Compose 编译器插件生成字节码。复刻 `CheckPluginForbiddenApisTask` 的源码正则与字节码常量池扫描：54 个源文件、623 个 class，0 违规；本体 / 拓展区边界扫描（`boundary_scan.py`）52 个本体文件 0 违规。JUnit 合计 161 项（词卡 134 + 语音 27，其中 38 项在真实 SQLite 上）全部通过。
- 未做：Android Gradle 构建（`./gradlew check deferredReport`、Lint、`checkPluginManifestPermissions`）、真机 / 模拟器渲染与手势、真实 SQLCipher、200% 字体适配、剪贴板 1 MB 实测。Android 版 Material3（BOM 2026.11）与 CMP 1.9 的 API 若有细微差异，只会在仓库内编译时暴露，预计为个别参数名级别的修正。
- 请按 `AGENTS.md` 第 3 节在仓库内复跑门禁后再视为通过。

---

## 1. 定位、边界与两层结构

### 1.1 一句话定位

`词卡学习`：一个默认关闭、可随时卸载的普通业务插件（`defaultEnabled.set(false)`），独立完成「建词书 → 按量学新词 → 列式二次自测 → 按 FSRS 记忆曲线复习」的全部闭环；连接到其他模块时，通过用户显式建立的管道连线对外报告学习事件、接收外部投递的生词。

### 1.2 两部分结构

```
┌──────────────────────── 主体部分（独立运行，零连线也完整可用）────────────────────────┐
│ 词书管理 · 词条/卡片 CRUD · 学习会话（词卡阶段 + 列式自测）· 复习会话（FSRS-6）        │
│ 统计 · 设置 · 文本导入导出（粘贴 / 复制）· 每日提醒（可选权限）                        │
│ 存储：context.database（SQLCipher）+ context.kv ；资源：SysAsset + 用户导入图片       │
└───────────────────────────────────────────────────────────────────────────────────────┘
┌──────────────────────── 拓展区 ext/（仅在用户于「连接配置」中建立连线后生效）──────────┐
│ 输出端口：card_learned / session_finished / daily_goal_reached / streak_updated /       │
│           leech_detected / play_request（发音 → 任意「播放音频」输入端口）              │
│ 输入端口：add_card / add_cards_text / adjust_daily_quota（默认词书「收件箱」）          │
│ 变量服务（自身命名空间计数器）                                                         │
└───────────────────────────────────────────────────────────────────────────────────────┘
      本体 ──VocabEvents / PronunciationPlayer（纯接口，默认空操作 / 不可用）──▶ 拓展区
```

对应 `AGENTS.md` 红线 1 的"管道流优先解耦原则"，并按用户 v0.4 的边界要求收紧：**凡是依赖其他插件的内容（端口、连线、变量服务、"只有连上才有意义"的默认值）一律在 `ext/`，不进本体**。本体（`core/ data/ session/ compat/ util/ ui/`）只使用 `PluginContext`，不出现 `pipes` / `PipeValue` / 端口类型 / `services`，不 import `ext.`；它通过 `VocabEvents`（学会、会话结束、每日目标、连续天数、难词、累计数）与 `PronunciationPlayer`（发音播放出口）向外报告与请求。拓展区（`ext/VocabPorts.kt`、`ext/VocabExtension.kt`）实现这两个接口，只声明自己的 `OutputPortSpec` / `InputPortSpec`（`Pipeline.kt`），并以 `PipeDeliveryReceipt` 为准处理结果。`VocabPlugin.kt` 是唯一装配点（`VocabService(context, events = VocabExtension.events(context), pronunciation = VocabExtension.pronunciation(context))`）。规则由 `research/jvm-verification/boundary_scan.py` 机械检查，并有测试断言"不装拓展区时即使端口有连线也不会发出任何包"。

### 1.3 非目标（v0.x 不做）

- 不做云同步、不做 AnkiWeb 同步（D-01 网络延后）。
- 不做文字转语音；发音只播放词条自带的音频文件，且由本插件之外的模块播放（第 13 节）。
- 不做图片遮挡题、填空题（cloze）、多选题等题型；题型只有"正背面词卡 + 列式自测"，外加 v0.10 按用户决定加入的**拼写 / 听写模式**（复习页看释义写单词，第 5.2 节）。
- 不做设备端 FSRS 参数训练（第 6.5 节给出替代路径）。
- 不改壳层票面、不加悬浮按钮（`AGENTS.md` 红线 8）。

### 1.4 框架硬约束盘点（直接决定了本插件的形态）

| 约束 | 来源 | 对本插件的影响 |
|---|---|---|
| 插件只能依赖 `:plugin-api`，禁止第三方 Maven 库（`testImplementation` 不在构建检查的配置名单内，但 AGENTS 仍要求先提案） | `KernelPluginConventionPlugin.kt` 第 267–292 行、`AGENTS.md` 红线 2 | FSRS 引擎、TSV/JSON 编解码全部自写纯 Kotlin；不能用 kotlinx-serialization-json（`plugin-api` 只 `api` 了 coroutines 与 okio） |
| 禁止 `java.io.File*`、`java.nio.file`、`Thread`、`Timer`、`WebView`、`coil`、`SharedPreferences` 等 | `CheckPluginForbiddenApisTask.kt` | 所有持久化走 `context.database` / `context.kv` / `context.storage`；`java.util.zip`、`java.security.MessageDigest`、`kotlin.random` 未被禁止，可用于 apkg 解压、guid 生成、模糊区间 |
| 无网络 D-01、无音频 D-04、无前台服务 D-06 | `docs/PLAN.md` 第 2 节 | "语音二次自测"降级为"读音文本列"；音频字段只预留 `audio_ref` |
| 插件拿不到 `Context` / `Activity` / 文件路径 | `PluginContext.kt` | 不能发起文件选择器（只有 `mediaStore.pickAndImportImage()` 选图）、不能弹出系统分享面板（`fileShare.createReadOnlyShareUri` 只返回 content URI，宿主没有给插件的分享入口，见 `KernelStorageCoordinator.kt` 第 124–142 行）、不能调用系统 TTS |
| `deactivate()` 不保证调用 | `AGENTS.md` 红线 7 | 每一次评分、每一步会话进度都在当下事务内落库，会话可被杀进程后恢复 |
| 主票面板很小、带下拉切换；内部页面继承所在栈最近一个声明过的面 | `MainTicketPanel.kt` 第 59–71 行 | 主票只放"今日概览 + 开始"，学习/复习会话必须从声明为 `SUB_TICKET` 的入口路由进入（第 3.2 节） |
| 权限与 Manifest 必须 1:1 | `CheckPluginManifestPermissionsTask` | 若做每日提醒，需同时声明 `POST_NOTIFICATIONS`、`BackgroundPolicy.Deferrable`，且会触发宿主后台保活引导页（`PLAN.md` 第 8 节） |
| 资源：优先 `SysAsset`，自带资源需 `assets.yaml` 登记 | `docs/CATALOG.md` | v0.x 不携带任何自带资源，图标用 `PluginDefaultAvatar` 首字图标 |

---

## 2. 术语与数据模型

### 2.1 术语

| 术语 | 含义 | 对应 Anki |
|---|---|---|
| 词书 Deck | 词条的集合，带每日额度 / 期望保留率 / 排序等覆盖设置 | Deck + Deck options |
| 词条 Note | 一个单词的全部信息：单词、读音、释义、例句、备注、标签、图片、（音频预留） | Note |
| 卡片 Card | 词条按"方向"生成的可复习单元：正向（词→义）、反向（义→词）、读音（读音→词） | Card / Card template |
| 学习会话 | 引入新卡的一次过程：词卡阶段 + 列式二次自测，产出每张卡的首次 FSRS 评分 | 大致对应"学习步"，但机制不同（第 7.6 节） |
| 复习会话 | 对到期卡片按 FSRS 评分的一次过程 | Review |
| 复习日志 ReviewLog | 每次评分一行，追加写、可撤销 | revlog |
| 日界 | 一天的起点，默认 04:00 本地时间 | "Next day starts at" |

### 2.2 卡片状态机

```
            学习会话完成（首次评分）                 评分 Again
  NEW ───────────────────────────► REVIEW ◄──────────────────────┐
   │                                 ▲   └───────────────► RELEARNING ─┘ Good/Easy 回到 REVIEW
   │ 会话未完成 / 阶梯未走完          │（阶梯走完）
   └──────────► LEARNING ─────────────┘
  任意状态可叠加标志：suspended（暂停，不进队列）、buried_until_day（搁置到次日）、leech（难词）
```

FSRS 层只认 `LEARNING / REVIEW / RELEARNING`（与 py-fsrs 一致，新卡 = LEARNING + step 0 + 无 S/D）；`queue` 列另存业务队列（`new/learning/review/relearning/suspended/buried`），两者分离，避免把"暂停"塞进算法状态。

### 2.3 表结构（`context.database`，SQLCipher，`dataVersion = 1`）

完整 DDL 见附录 B。要点：

- `vocab_decks`：覆盖项全部可空，`NULL` 表示沿用全局设置（`context.kv`）。
- `vocab_notes.guid`：稳定标识，导出到 Anki 的 `#guid column`，再导回时按 guid 更新而不是重复。
- `vocab_cards`：`(note_id, direction)` 唯一；FSRS 字段 `state/step/stability/difficulty/due_ms/last_review_ms`；业务字段 `queue/reps/lapses/leech/learned_day/buried_until_day`。
- `vocab_review_log.prev_card_json`：评分前的卡片快照，用于"撤销上一步"（第 5.2 节）。
- `vocab_sessions.state_json`：会话检查点，每个操作后整体重写（第 4.5 节）。
- 索引：`cards(queue, due_ms)`、`review_log(card_id, review_ms)`、`review_log(review_ms)`、`notes(deck_id, manual_order)`、`notes(word)`。

### 2.4 KV 键（`context.kv`）

| 键 | 类型 | 默认 | 说明 |
|---|---|---|---|
| `settings.new_per_day` | Long | 20 | 全局每日新词额度 |
| `settings.review_limit` | Long | 200 | 全局每日复习上限（0 = 不限） |
| `settings.desired_retention` | String(Double) | 0.90 | 允许 0.70–0.97 |
| `settings.learning_steps` | String | `60,600` | 秒；仅在"Anki 学习步模式"下使用 |
| `settings.relearning_steps` | String | `600` | 秒 |
| `settings.max_interval_days` | Long | 36500 | |
| `settings.fuzz` | Boolean | true | |
| `settings.fsrs_params` | String | 默认 21 参数 | Anki 粘贴格式 |
| `settings.day_cutoff_hour` | Long | 4 | 日界 |
| `settings.batch_size` | Long | 7 | 学习批大小（5–20） |
| `settings.default_mask` | String | `NONE` | 词卡阶段默认遮盖模式 |
| `settings.list_columns` | String | `MEANING` | 列式自测默认可见列 |
| `settings.learn_order` / `settings.review_order` | String | `DECK_ORDER` / `DUE_FIRST` | |
| `settings.leech_threshold` | Long | 8 | 与 Anki 默认一致 |
| `settings.reminder_enabled` / `settings.reminder_hour` | Boolean / Long | false / 20 | 每日提醒 |
| `session.active_id` | Long | — | 当前未结束会话（启动时恢复） |
| `stats.streak_days` / `stats.streak_last_day` | Long | 0 | 连续学习天数 |

---

## 3. 信息架构与路由

### 3.1 入口（侧边副券）

`register()` 中声明的 `HomeEntrySpec`（`Routing.kt`）：同一插件多个入口在副券目录内作为一级项「词卡学习」下的二级列表展开。

| 入口标题 | `routePath` | `target` | 说明 |
|---|---|---|---|
| 今日词卡 | `today` | `MAIN_TICKET` | 主票小面板：待学 N / 待复习 M / 连续天数 / 两个按钮 |
| 开始学习 | `learn` | `SUB_TICKET` | 学习会话（含词书选择、额度、排序） |
| 开始复习 | `review` | `SUB_TICKET` | 复习会话 |
| 词书与导入 | `decks` | `SUB_TICKET` | 词书列表、词条管理、导入导出 |
| 统计 | `stats` | `SUB_TICKET` | 今日 / 学习日历热力图（v0.8）/ 7 天与 30 天到期 / 保留率（总览 + 按词书，v0.8）/ 各词书进度 / 难词 / 卡片信息 |
| 设置 | `settings` | `SUB_TICKET` | 全局与每词书设置、FSRS 参数、提醒 |

主票按钮必须 `navigateTo(PluginRoute(pluginId, "learn"))` 这类**已声明为 `SUB_TICKET` 的入口路由**，否则按 `MainTicketPanel.subTicketEntryRoute` 的继承规则，会话页会被塞进主票小面板里（`MainTicketPanel.kt` 第 59–71 行）。

### 3.2 内部路由（`registerScreen`）

| `routePath` | 页面 | 进入方式 |
|---|---|---|
| `today` | 今日概览 | 入口 |
| `learn` | 学习准备页 → 会话页（同一路由，内部状态切换，便于恢复） | 入口 / 主票 |
| `review` | 复习准备页 → 会话页 | 入口 / 主票 |
| `decks` | 词书列表 | 入口 |
| `deck` (`params.id`) | 词书详情：词条列表、搜索、排序、批量操作 | `decks` |
| `note` (`params.id` 或 `new`) | 词条编辑 | `deck`、会话中的"编辑" |
| `import` (`params.deck`) | 文本粘贴导入：粘贴 → 解析预览 → 列映射 → 确认 | `deck`、`decks` |
| `export` (`params.deck`) | 导出：选择格式 → 生成 → 复制到剪贴板 | `deck`、`settings` |
| `stats` | 统计 | 入口 |
| `card_info` (`params.id`) | 单卡信息：S/D/R、到期、历史 | `review`、`deck` |
| `settings` | 设置 | 入口 |
| `search` (`params.q`) | 跨词书搜索 + 重复词清理（v0.7，第 3.4 节） | `decks` |

所有页面：中文平实文案、窄屏大字体适配、`BackHandler` 不拦截系统返回、不假设颜色（`PLUGIN_DEV_GUIDE.md` 第 3 节）。

### 3.4 标签、跨词书搜索与重复词 `[已完成·待真机]`（v0.7）

- **标签**：词书详情页搜索框下方是标签芯片（本词书出现次数前 20 的标签 + 数量），点选即筛选列表（可与关键词叠加）；多选工具栏新增「去标签」；「管理标签」对话框可重命名 / 删除本词书的某个标签（`renameTag` / `removeTag` 按词书范围或全部词书）。标签精确匹配（`(' ' || tags || ' ') LIKE '% tag %'`，标签列是规范化的单空格分隔串），不含空格与逗号。
- **按标签抽查**：自定义学习的随机抽查可限定一个标签（面板列出范围内的标签），参数持久化。
- **跨词书搜索**（`search`）：单词 / 释义 / 读音 / 标签模糊匹配，最多 200 条，结果带词书名，点开进编辑页。
- **重复词**：同页「查找重复词」按 `lower(trim(word))` 分组列出跨词书重复的单词（每组按创建时间升序，最多 100 组），每组可「保留最早的一条，删除其余」（连同卡片与复习记录，需确认）。

### 3.3 日界与额度

- "今日" = `floor((now - cutoffOffset) / 1 天)` 得到 `day_index`，所有"今日学了多少"统计都用 `day_index` 而不是日历日期。
- 新词额度：`min(全局, 词书覆盖)`，会话内可临时追加 `+5 / +10`（只对本次生效）。
- 复习上限：到期卡超过上限时，按排序模式截断，剩余明天继续；上限为 0 表示不限。

---

## 4. 学习流程（新词引入）

对应构思第 1、2、3、4 条。核心思想：**学习只负责"把陌生词变成可复习的卡"，不与复习混排**。

### 4.1 会话建立

```
选择词书（默认：上次学的词书） → 今日剩余额度 N（可 +5/+10）
→ 排序方式（第 4.7 节，默认沿用词书设置） → 批大小 K（默认 7）
→ 生成会话队列：取 N 张 queue='new' 的卡，按排序切成 ⌈N/K⌉ 批
→ 写入 vocab_sessions（kind='learn'，state_json 含队列、批索引、每卡尝试次数）
```

若存在未结束的学习会话（`session.active_id`），准备页先提示"继续上次（剩 x 张）/ 放弃"。

### 4.2 词卡阶段（自动核对 + 自触发遮盖自测）

- 默认 **全部字段展示**（"自动检查词卡条目"的第一层含义：用户逐张核对单词、读音、释义、例句）。
- 顶部遮盖切换芯片，任意时刻可切换，并记为本会话默认：

| 遮盖模式 | 隐藏的字段 | 自测方向 |
|---|---|---|
| 不遮盖（默认） | 无 | 浏览核对 |
| 仅遮盖单词 | 单词 | 义 → 词 |
| 仅遮盖释义 | 释义（含例句中的译文） | 词 → 义 |
| 仅遮盖读音 | 读音 | 词形 → 读音 |
| 全部遮盖 | 单词、读音、释义、例句 | 逐项点按揭示 |

- 被遮盖字段显示为可点击的占位块，点按逐个揭示；揭示不计分，这一阶段不评分。
- 每张卡的操作：`上一张` `下一张`（左右滑动等价）、`收藏★`、`太简单`（标记后该卡在本会话末直接按 Easy 毕业，不进列式自测）、`有问题`（打开词条编辑）、`暂停此卡`（移出会话并 `queue='suspended'`）。
- "自动检查词卡条目"的第二层含义——**条目完整性检查**：进入会话时对本批卡做静态检查，出现以下情况在卡片右上角给出黄色标记并可一键跳到编辑：释义为空、读音为空（词书启用了读音方向时）、同词书内单词重复、字段含有未解析的 HTML / `[sound:...]` 残留。

### 4.3 列式二次自测（防短时记忆）

一批 K 张卡在词卡阶段看完后，进入同一批的列表视图：

- 行 = 本批卡片，顺序默认 **打乱**（可切回原序）。
- 列 = 单词 / 读音 / 释义，可见列由用户选择，默认只显示"释义"（义 → 词方向）；"读音"列在 D-04 之前仅为文本，D-04 落地后增加播放按钮与"听音辨词"列（第 1.4 节）。
- 每行点按揭示隐藏列，然后选 `认识` / `不认识`；可对整批"全部认识"。
- 判定：`认识` 且本会话从未失败 → 通过；`不认识` → 进入"再学一轮"：该卡追加到当前批之后的一个补学批，重新走词卡阶段 + 列式自测，尝试次数 +1。
- 补学最多 3 轮；超过后强制毕业并打上 `今日难词` 标记（统计页可见）。

### 4.4 结果 → FSRS 首次评分

学习会话的产出是**每张卡的首次评分**，由此得到初始稳定性 / 难度（`FsrsScheduler.review` 在新卡上调用）：

| 会话内表现 | 首次评分 | 默认参数下初始稳定性 |
|---|---|---|
| 标记"太简单" | Easy（4） | 8.30 天 |
| 一次通过 | Good（3） | 2.31 天 |
| 失败 1 次后通过 | Hard（2） | 1.29 天 |
| 失败 ≥ 2 次 / 强制毕业 | Again（1） | 0.21 天（当天稍后或次日再见） |

默认走 **"直接毕业"模式**（`learning_steps = []`，评分后立即进入 REVIEW，间隔按 FSRS 计算）。设置里可切换为 **"Anki 学习步模式"**（`learning_steps = 1m,10m`）：此时首次评分后卡片停留在 LEARNING 阶梯，阶梯到期的卡会出现在复习会话最前面（第 5.1 节）。两种模式对 FSRS 引擎都是原生支持，只是配置不同。

`[待用户决策]` 默认取"直接毕业"还是"学习步"。推荐"直接毕业"，因为列式二次自测已经承担了 Anki 学习步"短时间内再看一次"的作用，再叠加 1m/10m 阶梯会让同一个词在半小时内出现 4 次以上。

### 4.5 持久化与恢复

- 每个操作（揭示不算，切卡、标记、列式判定、补学入队）后，`vocab_sessions.state_json` 在一个事务内整体重写；每张卡毕业时同一事务写 `vocab_cards` + `vocab_review_log(kind='learn_session')`。
- 进程被杀后重开：`activate()` 读取 `session.active_id`，准备页提供"继续"。恢复后回到最后一次持久化的那一步，最多丢失"当前这一张卡"的浏览位置。
- 会话结束页：学会 n、难词 m、用时、`今日剩余额度`；按钮 `继续学 +5`、`去复习`、`返回`。

### 4.6 学习排序（自定义词卡排序）

| 模式 | 规则 | 备注 |
|---|---|---|
| 词书顺序（默认） | `manual_order, id` | 导入顺序即词书顺序 |
| 手动排序 | 词书详情页长按拖动写 `manual_order` | 与"词书顺序"共用字段 |
| 随机 | 会话建立时洗牌，种子存入 `state_json` 以便恢复 | |
| 字母 / 假名 / 拼音顺序 | `word COLLATE NOCASE` | 对非拉丁文字按 Unicode 码点 |
| 最近添加优先 / 最早添加优先 | `created_at_ms DESC / ASC` | |
| 收藏优先 | `starred DESC` 再按词书顺序 | |
| 按标签分组 | 同标签相邻 | 便于主题式学习 |

复习排序独立配置（第 5.1 节）。

---

## 5. 复习流程（FSRS-6，对标 Anki）

### 5.1 队列构成与排序

```
队列 = [到期的 LEARNING/RELEARNING 阶梯卡（按 due_ms 升序，始终最前）]
     + [到期的 REVIEW 卡：due_day ≤ today 且 queue='review'，按复习排序模式，截断到今日上限]
排除：suspended、buried_until_day ≥ today、本会话已评分且未进入重学阶梯的卡
```

| 复习排序 | 规则 | 对应 Anki 选项 |
|---|---|---|
| 到期先后（默认） | `due_ms ASC` | Due date, then random |
| 随机 | 洗牌 | Random |
| 最易遗忘优先 | 按当前可提取性 R 升序（`FsrsScheduler.retrievability`） | Ascending retrievability |
| 难度优先 | `difficulty DESC` | Descending difficulty |
| 词书顺序 | `manual_order` | Order added |

### 5.2 卡面与操作

- 正面按卡片方向显示：正向卡显示单词（可选显示读音），反向卡显示释义，读音卡显示读音。
- 词条图片（v0.7）：跟着释义走——反向卡正面就显示，其余方向在显示答案后显示（避免图片泄露答案）；学习页词卡阶段同理，遮盖释义时图片也不显示。
- `显示答案` 后出现四个按钮，按钮上标注预计间隔（`FsrsScheduler.previewIntervals`，不含模糊），格式对齐 Anki：`<10分` `2天` `3周` `1.2年`。
- 其他操作：`撤销`（恢复 `prev_card_json` 并删除该条日志，同一事务）、`暂停`、`搁置到明天`、`标记★`、`编辑词条`、`卡片信息`。
- 手势与音量键（v0.10，设置页「复习操作」，默认关）：点一下卡面显示答案；← 重来 · 良好 → · ↑ 简单 · ↓ 困难（取位移更大的轴，阈值 72 dp；抽查只有左右 = 不认识 / 认识）；音量键任一键翻面、上 = 良好 / 认识、下 = 重来 / 不认识，按下与抬起都被吃掉（复习页内不再调音量；拦截依赖宿主 Activity 不先消费音量键，`[待真机]`）。映射在 `session/ReviewGestures.kt`，与按钮走同一用例。
- 拼写 / 听写模式（v0.10，复习准备页开关，记住上次；对普通复习与自定义学习都生效）：所有卡片按「看释义写单词」出题——正面显示释义、图片与挖空的例句（`SpellingCheck.blankOut`），输入框 + 「核对」/「不会，看答案」；核对即显示答案，背面给完整答案与比对结果（下划线 = 漏掉、删除线 = 多打，"拼写有误（建议「重来」）"），评分仍由用户按下、记在原卡片上。「听写」= 词条有发音且能播放时正面只给「听发音，写出单词」+ 播放按钮，自动播放也改到正面。比对规则：去首尾空白、压缩空白、不区分大小写、重音符号按原字符比较；字符级最长公共子序列对齐，超过 200 字符的部分不参与。同一词条的正向 / 反向两张卡在拼写模式下题面相同，属已知取舍。

### 5.3 评分后的变化

| 评分 | 引擎行为（见第 6 节） | 队列行为 |
|---|---|---|
| Again | 稳定性按遗忘公式下降且不高于 `S / e^(w17·w18)`，难度上升；进入 RELEARNING 阶梯（默认 10 分钟） | 本会话内 10 分钟后重现；`lapses += 1`；达到难词阈值（默认 8）→ `leech=1`，加标签 `leech`，默认同时暂停（可设置为仅标记） |
| Hard | 稳定性小幅上升（×w15 惩罚），难度上升 | 排到间隔后 |
| Good | 稳定性按回忆公式上升 | 同上 |
| Easy | 稳定性上升更多（×w16 奖励），难度下降 | 同上 |

每次评分在**一个事务**内：更新 `vocab_cards`、插入 `vocab_review_log`（含 `prev_card_json`、`duration_ms`、`optimizer_state`）、更新会话检查点。

### 5.4 过期、提前与日界

- 过期卡：按实际经过天数计算 R，再排程；不"补做"中间漏掉的复习。
- 提前复习（到期前主动复习）：v0.x 不提供入口（Anki 需要筛选牌组）；`[预留]` 后续"自定义学习"入口，提前复习仍按同一公式计算（经过天数 < 1 时走短期公式）。
- 日界切换时正在进行的会话不打断，统计按评分发生时刻归日。

### 5.5 结束页

复习 n 张、Again 比例、平均用时、明日预计到期数；按钮 `再复习提前到期`（预留）、`去学习`、`返回`。

---

### 5.6 自定义学习 `[已完成·待真机]`（v0.6）

复习准备页下方的面板，三种方式都复用第 5 节的复习会话（`vocab_sessions` 检查点、撤销、搁置、暂停、恢复），会话状态多了 `mode` / `modeParam` 两个字段（旧检查点缺省为普通复习）：

| 方式 | 候选集 | 排程影响 | 细节 |
|---|---|---|---|
| **提前复习**（`ReviewMode.AHEAD`，天数 1–60，默认 1） | 到期阶梯卡 + 未来 N 天内到期的复习卡（`ReviewQueueBuilder.build(aheadDays)`） | **真实评分**：更新卡片、写日志、算连续天数与每日目标、发 `session_finished` | 不受每日复习上限约束；排序沿用词书 / 全局设置；提前复习时可提取性更高，FSRS 自然给出更小的稳定度增量，这正是"提前"的代价 |
| **遗忘回顾**（`FORGOTTEN`，天数 1–60，默认 7） | 最近 N 天评过「重来」且未暂停的卡（`vocab_review_log.rating = 1`），不看到期时间（`buildAll`） | 真实评分，同上 | 典型用法：考前把最近记错的过一遍 |
| **随机抽查**（`PRACTICE`，张数 5–500，默认 20，可只抽收藏） | 范围内全部未暂停的卡（含新卡）随机抽 N 张 | **只练不记**：不改 `vocab_cards`、不写 `vocab_review_log`、不算连续天数 / 每日目标、不发任何事件 | 两个按钮「不认识 / 认识」；答错的卡排到队尾直到答对（会话里同一张可作答多次）；撤销只回退会话；不显示预计间隔与「搁置 / 暂停」；结束页写明"不改变排程" |

- 面板显示三个数字（N 天内到期、最近 N 天遗忘、可抽查总数），参数改动即重算；上次参数存 kv（`custom.ahead_days` / `custom.forgotten_days` / `custom.practice_count` / `custom.practice_starred`）。
- 范围跟随准备页的「全部词书 / 某词书」选择。
- 不做：筛选牌组式的"持久子集"（Anki 的 filtered deck）、按标签抽查（V4 候选）。

## 6. 调度引擎（FSRS-6）规格

### 6.1 选型结论

| 候选 | 语言 / 许可 | 活跃度（GitHub `pushed_at`，2026-11 查） | 结论 |
|---|---|---|---|
| open-spaced-repetition/py-fsrs | Python / MIT | 2026-11-13，540★ | **移植参考源 + 一致性向量生成器**（本交付物已用 v6.3.3） |
| open-spaced-repetition/ts-fsrs | TypeScript / MIT | 2026-11-27，895★ | 第二参考源；与 py-fsrs 互相验证 |
| open-spaced-repetition/fsrs-rs | Rust / BSD-3 | 2026-11-23，467★ | Anki 实际使用的后端，含优化器；无法进插件（原生库 + 构建红线） |
| open-spaced-repetition/FSRS-Kotlin | Kotlin / README 称 MIT 但仓库**无 LICENSE 文件** | 2025-08-07，28★ | **不采用**：遗忘曲线写成 `exp(-t/S)`（非 FSRS-6 幂律）、初始稳定性被 `coerceAtMost(0.1)` 截断、线性阻尼公式括号错误、用 `String.format("%.2f")` 截断精度、引用其 App 私有类型 |
| ywegel/FsrsKt、TheRockYT/FsrsKt | Kotlin Multiplatform / **GPL-3.0** | 2026-11 / 2026-07 | 许可不兼容，不得复制 |
| michalperlak/fsrs.kt | Kotlin / 无许可 | 2024-03 | 过旧（FSRS-4 时代） |
| open-spaced-repetition/fsrs-optimizer | Python / BSD-3 | 2026-08-06 | 离线参数优化的官方工具，本插件按其 CSV 规范导出日志 |

结论：**自行移植为纯 Kotlin，放在插件内部 `fsrs/` 包**（符合"只依赖 `:plugin-api`"），以 py-fsrs 为准、用其生成的向量做回归。上游 MIT 声明保存在 `plugin-vocab/NOTICE.md`。

### 6.2 已完成的移植与验证

- `FsrsScheduler.review(card, rating, reviewEpochMs)`：输入不可变 `FsrsCard`，输出新卡 + 日志 + 间隔毫秒；`retrievability()`；`previewIntervals()`；可注入随机源的 `fuzzIntervalDays()`。
- `FsrsParameters.of()` 带 py-fsrs 的 21 项上下界校验，错误消息直接可展示；`parse()` 接受 Anki 粘贴格式，19 参数（FSRS-5）自动补 `w19 = 0, w20 = 0.5`（与 FSRS-5 固定衰减 0.5、无同日饱和项等价），17 参数拒绝并提示重新优化。
- 一致性测试：18 个场景 100 步（含 py-fsrs 官方向量 `[0, 2, 11, 46, 163, 498, 0, 0, 2, 4, 7, 12, 21]`、记忆状态 `S≈53.6269 / D≈6.3575`、学习阶梯 Again/Hard/Good 规则、重学、同日复习、过期 60 天、无阶梯、单阶梯 Hard 规则、保留率 0.8、最大间隔 30 天、连续 10 次 Easy 难度触底 1.0）、模糊区间上下界 19 组、预览单调性、参数解析。全部通过（`OK (7 tests)`）。

在仓库内复跑：把 `plugin-vocab/` 放到 `plugins/` 后 `./gradlew :plugins:plugin-vocab:testDebugUnitTest`；或在任意有 kotlinc 的机器上执行附录 E 的命令。

### 6.3 公式摘要（以代码为准）

| 项 | 公式 |
|---|---|
| 可提取性 | `R(t,S) = (1 + F·t/S)^(−w20)`，`F = 0.9^(−1/w20) − 1`，因此 `R(S,S) = 0.9` |
| 下次间隔 | `I = (S/F)·(r^(−1/w20) − 1)` 四舍五入到整天，限制 `[1, maxInterval]`（r = 期望保留率，r = 0.9 时 I = S） |
| 初始稳定性 / 难度 | `S0 = w[G−1]`；`D0(G) = w4 − e^(w5·(G−1)) + 1`，截断到 [1,10] |
| 难度更新 | `ΔD = −w6·(G−3)`；`D' = D + ΔD·(10−D)/9`；`D'' = w7·D0(Easy，不截断) + (1−w7)·D'`，再截断 |
| 回忆后稳定性 | `S' = S·(1 + e^w8·(11−D)·S^(−w9)·(e^(w10·(1−R)) − 1)·[Hard: w15]·[Easy: w16])` |
| 遗忘后稳定性 | `S'_f = min( w11·D^(−w12)·((S+1)^w13 − 1)·e^(w14·(1−R)) , S / e^(w17·w18) )` |
| 同日（<1 天）复习 | `S' = S·max(1 对非 Again, e^(w17·(G−3+w18))·S^(−w19))` |
| 模糊 | 间隔 ≥ 2.5 天时在 `[round(d−δ), round(d+δ)]` 内均匀取整天，`δ = 1 + 0.15·(2.5~7 段) + 0.1·(7~20 段) + 0.05·(20+ 段)`，仅对 REVIEW 状态应用 |

### 6.4 可配置项

| 项 | 默认 | 范围 / 说明 | 作用域 |
|---|---|---|---|
| 期望保留率 | 0.90 | 0.70–0.97（Anki 建议区间） | 全局 / 每词书 |
| 参数 w0..w20 | FSRS-6 默认 | 粘贴覆盖；越界即拒绝 | 全局 / 每词书 |
| 学习步 / 重学步 | `[]` / `[10m]` | 秒列表；"Anki 学习步模式"为 `[1m,10m]` / `[10m]` | 全局 |
| 最大间隔 | 36500 天 | ≥ 1 | 全局 |
| 模糊 | 开 | | 全局 |
| 每日新词 / 复习上限 | 20 / 200 | | 全局 / 每词书 |
| 难词阈值与动作 | 8 / 暂停 | 仅标记 or 暂停 | 全局 |
| 日界 | 04:00 | 0–23 | 全局 |

### 6.5 参数优化路径（不做设备端训练）

1. 统计页 → `导出复习日志（优化器格式）`：按 fsrs-optimizer README 的 schema 生成 CSV（`card_id, review_time, review_rating, review_state, review_duration`，时间为 UTC 毫秒）。
2. 用户在电脑上运行 `python -m fsrs_optimizer revlog.csv`（或把日志导入 Anki 后用 Anki 内置优化），得到 21 个参数。
3. 设置页粘贴 → `FsrsParameters.parse` 校验 → 保存；可选 `按日志重排所有卡片`（对每张卡用新参数重放其日志，等价 py-fsrs `reschedule_card`，在后台分批事务执行，可中断续跑）。
4. `[预留]` 设备端优化器：需要 Adam + 对数损失 + 参数裁剪的纯 Kotlin 实现，建议在日志量超过 1000 条且用户确有需求时再立项。

### 6.6 与 Anki 行为对照

| 行为 | Anki（FSRS 开启） | 本插件 |
|---|---|---|
| 四按钮 + 预计间隔 | 有 | 有（不含模糊的预览） |
| 学习步 / 重学步 | 有 | 有，默认学习步为空（第 4.4 节） |
| 模糊 | 有 | 有，同 py-fsrs 公式 |
| 难词 leech | 8 次 lapse，标签 + 暂停 | 同 |
| 搁置 / 暂停 / 撤销 | 有 | 有 |
| 提前复习、筛选牌组 | 有 | `[预留]` |
| 同日多次复习 | 同一天多次评分用短期公式 | 同（经过天数 < 1 即视为同日，与 py-fsrs 一致） |
| 参数优化 | 内置 | 导出日志离线优化后粘贴 |

---

## 7. 数据兼容（导入 / 导出）

### 7.1 现状能力边界与所需提案

| 能力 | 当前 `plugin-api` | v0.x 做法 | 需提案的最小新增契约（`AGENTS.md` 红线 1 例外条款，须用户批准） |
|---|---|---|---|
| 导入文本 | 无文档选择器；无剪贴板读取 API | 联票内 `OutlinedTextField` 由用户粘贴（系统粘贴菜单可用） | — |
| 导入文件（.apkg / .txt / .csv / .tsv / 备份 .json） | 无文档选择器；插件拿不到 `Uri` | **v0.4 起：`context.documents.pickAndImport(mimeTypes, maxBytes, targetDir)`**（`DocumentContracts.kt`，`host-proposal/` 第 B 部分，已批准待套用；宿主未套用时按钮不可用并说明原因）。v0.5 文本文件 16 MB、备份 64 MB 上限，编码自动识别 | `DocumentPicker`：SAF 选文件 → 宿主按上限复制进插件存储缓存区 → 返回 `PickedDocument(relativePath)`（镜像 `ForegroundMediaPickerBus`）；上限键 `runtime_media_limits.import_document_max_bytes`（256 MB，`[暂定·可扩展]`） |
| 导出文本 | `clipboard.copyText` 可用 | 复制到剪贴板（敏感标记关闭） | — |
| 导出文件 | `fileShare.createReadOnlyShareUri` 只返回 URI，无分享面板入口 | **v0.7：`context.documents.saveAs(...)`（SAF 另存为）与 `share(...)`（分享面板）**，导出页留档后一键交给用户 | 已随宿主提案第 B 部分交付（`DocumentContracts.kt` 的 `saveAs` / `share`，`KernelDocumentPicker` 复用既有 `createReadOnlyShareUri` + FileProvider），待套用 |
| 导入图片 | `mediaStore.pickAndImportImage()` | 词条编辑页可选一张图 | — |

### 7.2 V1：文本粘贴导入（`compat/AnkiTextCodec.kt`）

解析规则：

1. 去 BOM；逐行读取；以 `#key:value` 开头的行按 Anki 2.1.54+ 头部处理：`separator`（Tab/Comma/Semicolon/Space/Pipe/Colon 或字面字符）、`html`、`tags`、`columns`、`notetype`、`deck`、`notetype column`、`deck column`、`tags column`、`guid column`。
2. 无头部时自动探测分隔符：按前 20 行中 `\t`、`,`、`;`、`|` 的列数一致性打分；只有一列时按"单词 空格 释义"或"单词：释义"启发式拆分。
3. 引号字段（`"a, b"`、`""` 转义）按 CSV 规则处理。
4. `html:true` 时：`<br>` → 换行，`<img src="x">` → 记入 `image_ref` 待办列表（无文件无法导入，提示用户），`[sound:x]` → `audio_ref` 文本占位，其余标签剥离，HTML 实体解码。
5. 特殊列（guid / deck / tags / notetype）剔除后，**常规列**默认映射：第 1 列 → 单词，第 2 列 → 释义，第 3 列 → 读音，第 4 列 → 例句，第 5 列 → 备注；预览页可逐列改映射或忽略。
6. 去重：有 guid 则按 guid 更新；否则按（目标词书，单词）匹配，用户三选一：跳过 / 覆盖释义 / 作为新词条追加。
7. 导入事务：每 200 行一个事务（避免大事务阻塞），每批后更新进度；中途失败保留已提交批次并报告行号。

### 7.3 V1：导出

| 格式 | 用途 | 内容 |
|---|---|---|
| Anki 文本（Basic） | 导入到 Anki / AnkiDroid 继续复习 | 头部 `#separator:tab`、`#html:true`、`#notetype:Basic`、`#deck:<词书名>`、`#guid column:1`、`#tags column:4`、`#columns:...`；列：guid、Front(单词[+读音])、Back(释义 `<br>` 例句)、tags |
| Anki 文本（五字段） | 用户在 Anki 预先建好名为 `kira词卡` 的笔记类型（单词/读音/释义/例句/备注）时 | `#notetype:kira词卡`，7 列：guid、五字段、tags。Anki 会跳过笔记类型不存在的行，导出页要写明 |
| 复习日志 CSV | fsrs-optimizer / 自行分析 | 第 6.5 节 schema |
| JSON 全量备份 | 自家换机 / 回滚 / AI 处理 | `{formatVersion, exportedAt, settings, decks[], notes[], cards[], reviewLog[]}`，由 `util/MiniJson.kt` 生成；导入同一格式（按 guid 合并）。v0.7 起 `notes[]` 带可选 `imageRef` / `audioRef`：恢复时发音引用只在文件确实在本地 `audio/` 时才接受（zip 恢复先写回文件；纯 JSON 跨设备则丢弃引用），备份里没有的引用不覆盖本地已有的 |
| **完整备份 zip**（v0.7） | 换机时连发音一起带走 | `backup.json`（与 JSON 备份完全相同）+ 被引用的 `audio/<sha256>.<ext>`（STORED，不再压缩）；发音文件先读进内存再写 zip，单次上限 48 MB，超出部分跳过并计数；恢复时先写回 `audio/`（已存在跳过、非法名跳过）再按 guid 合并词条 |
| **Anki 牌组 `.apkg`**（v0.11） | 一本词书连发音与进度导回 Anki / AnkiDroid | 旧版 2 格式：`meta`（版本 2）+ `collection.anki21`（模式 11，`schedVer 2`）+ 占位 `collection.anki2` + `media` 索引 + 编号发音文件（STORED）。笔记类型「kira词卡」：单词 / 读音 / 释义 / 例句 / 备注 / 发音 / 图片，模板 正向 / 反向 / 读音 = 本插件卡片方向（只导出本地存在的卡）。进度：新卡 type 0 / due 位置；复习卡 type 2 / due 相对集合创建日天数 / ivl 上次复习到到期天数 / factor 由难度反推 / `data={"s","d"}`；学习 type 1、重学 type 3（queue 1，due epoch 秒，left 1001）；暂停 −1、搁置 −3；复习记录 type 0 学 / 1 复习 / 2 重学 / 4 手工，不足一天的间隔记负秒。笔记 id = 创建时间（冲突 +1），卡片 id = 笔记 id × 10 + ord，集合创建日 = 最早数据前一天（按用户日界）。图片不随包导出（宿主媒体库无读取接口，结果里计数）。SQLite 文件由 `compat/SqliteWriter.kt` 从零生成（不写索引，Anki 导入只做读取） |

导出结果先 `storage.writeAtomic("exports/<name>")` 留档，文本再 `clipboard.copyText(label, text, sensitive = false)`（超过 1 MB 不复制）；v0.7 起结果卡片上有「保存到…」（SAF 另存为）和「分享」（系统分享面板），走宿主文件契约，宿主未套用时按钮不出现并说明原因。

### 7.4 V2：`.apkg` 导入 `[已完成·待真机]`（v0.4；按钮依赖宿主套用 `host-proposal/` 的文件选择契约）

| apkg 代际 | 识别 | 处理 |
|---|---|---|
| Legacy 1（`collection.anki2`，schema 11） | zip 内只有 `.anki2` | 支持 |
| Legacy 2（`collection.anki21` + 占位 `.anki2` + `meta{version=2}`） | 导出时勾选 "Support older Anki versions"（当前 Anki 默认**不**勾选） | 支持，优先于 `.anki2` |
| Latest（`collection.anki21b` = zstd 压缩的 schema 18 库 + protobuf 媒体索引 + 逐个 zstd 压缩的媒体 + `meta{version=3}`） | zip 内有 `.anki21b`（**当前 Anki / AnkiDroid 的默认导出**） | **v0.5 起支持**：插件内 `ZstdDecoder` 解压（解压后上限 64 MB），`SqliteReader` 读 `notetypes` / `fields` / `templates` / `decks` 表（后两者为 `WITHOUT ROWID`），`ProtoReader` 解析 `MediaEntries` 与 `NotetypeConfig.kind`（填空题），媒体按需逐个解压；优先于 `.anki21` |

**流程**（`core/ApkgImportOps.kt`；任务跑在 `pluginScope`，状态 `VocabService.apkgState` 给页面观察，离开页面不中断）：

1. **选择**：`context.documents.pickAndImport(mimeTypes = [], maxBytes = 0, targetDir = "imports")`（不按 MIME 过滤：各家文件管理器对 `.apkg` 报告的类型不一；大小上限用宿主的 `import_document_max_bytes`）。宿主未开放 → 页面说明；取消 → 无提示。
2. **读取摘要**（`ApkgReader.readPackage`，第一遍 zip）：取 `collection.anki21b`（边读边 zstd 解压）/ `.anki21` / `.anki2`（解压后常驻内存，上限 64 MB，`[暂定·可扩展]`）、`media` 索引（旧版 JSON 或新版 zstd + protobuf）与 `meta` 版本，媒体条目跳过。`SqliteReader` 解析 `col`（`crt`、`ver`、`models` / `decks` JSON；schema 15+ 的 `notetypes` / `fields` / `templates` / `decks` 表）、`notes`、`cards`、`revlog`。摘要：格式、词条 / 卡片 / 有进度卡 / 复习记录 / 媒体数量，按笔记类型的字段名与示例、按 Anki 牌组的词条数。
3. **确认**（页面）：词书模式（按 Anki 牌组分别建词书，`父::子` → `父 / 子`；或全部导入到一本）、每个笔记类型的包含开关与五个字段对应（`ApkgFieldMapping.guess` 按字段名关键词猜测：单词 / Front / 単語 / Expression…、读音 / Reading / 読み / Pinyin…、释义 / Back / 意味 / Meaning…、例句 / Example / 例文…、备注 / Extra / 備考…；猜不到按位置兜底）、是否导入学习进度、是否导入发音与图片、同词书同单词的处理。
4. **导入词条**：每 200 条一个事务；`upsertNoteWithId`（Anki guid → 本地 guid，按 guid 更新不重复；无 guid 命中时按同词书同单词走用户选的策略）；字段去 HTML（`AnkiTextCodec.stripHtml`：`<br>` → 换行、实体解码、填空 `{{c1::x}}` → `x`）；**没有对应的非空字段附加到备注（"字段名：内容"），不丢信息**；标签原样；`source = import:apkg`。
5. **导入学习进度**（可关）：只处理 `ord 0`（→ 正向卡）与 `ord 1`（→ 反向卡，词书有该方向时）；本地已有进度的卡不覆盖。有评分记录（`ease` 1–4 且 `type` ≠ 4/5）时用本插件的 FSRS 按时间顺序**重放**（无模糊），逐条写入 `vocab_review_log`（`kind` 按重放前状态，`prev_card_json` 为重放前快照），`reps` / `lapses` 取重放值与 Anki 值的较大者；无记录的复习卡（`type 2`）按 Anki 字段**合成**：稳定度 = `data.s`（Anki 自带 FSRS）否则 = 间隔天数，难度 = `data.d` 否则由熟练度线性映射（2.5 → 5，1.3 → 10），到期 = `crt + due 天`（筛选牌组用 `odue`）；在学 / 重学且无记录的卡无法可靠还原阶梯，按新卡处理并计数；Anki 暂停（`queue -1`）→ 本地暂停。
6. **导入媒体**（可关；`ApkgReader.streamMedia`，第二遍 zip，只读被引用的条目）：每条笔记的第一个 `[sound:]` → `audio/<sha256>.<ext>` + `audio_ref`（`AudioRefs`，≤ 3 MB，去重，只写还没有发音的词条）；第一个 `<img src>` → `mediaStore.putBytes` → `image_ref`（≤ 5 MB，PNG / JPEG / WebP / GIF）；包里缺失的引用与因格式 / 大小跳过的分别计数。
7. **收尾**：删除缓存文件；报告"新增 / 更新 / 跳过 / 失败、新建词书、恢复进度（复习记录数）、按新卡处理数、发音 / 图片数、缺失 / 跳过的媒体数"；可重复导入（幂等）。

**`SqliteReader`**（`compat/SqliteReader.kt`，约 470 行）：100 字节头（页大小 512–65536、保留字节、文本编码 UTF-8 / UTF-16LE / UTF-16BE）、`sqlite_master` 建表语句解析（引号列名、表级约束、`INTEGER PRIMARY KEY` 别名、`PRIMARY KEY (...)` 顺序、`WITHOUT ROWID`）、表 B 树叶 / 内部页遍历、索引 B 树叶 / 内部页遍历（`WITHOUT ROWID` 表：主键列在记录最前，读出后按声明列名还原）、溢出页链（fileformat2 §1.6 的 X / M / K 公式，表页与索引页的 X 不同）、记录格式全部序列类型（含 48 位整数、负数、浮点、`0` / `1` 常量、BLOB）。不支持 WAL / 二级索引 / 加密（Anki 用不到）。验证：Python sqlite3 生成的夹具（页大小 1024，含溢出页、多级 B 树、`WITHOUT ROWID` 复合主键与列重排、UTF-16LE 库）+ sqlite-jdbc 随机数据库逐行交叉比对（页大小 512 / 1024 / 4096 / 65536，4 万行多级树）。

**`ZstdDecoder`**（`compat/ZstdDecoder.kt`，约 900 行含注释，RFC 8878 从零实现，只解压）：帧头（内容长度 / 单段 / 校验和 / 字典 ID——带字典即拒绝）、可跳过帧与多帧拼接、原始 / RLE / 压缩块、字面量四种类型（原始 / RLE / Huffman 单路与四路 / 复用树）、Huffman 权重的直接与 FSE 压缩描述、序列区三种符号表模式（预定义 / RLE / FSE / 重复）、FSE 分布描述与表构建、重复偏移三槽规则、XXH64 内容校验。输出整体留在内存（SQLite 解析本就需要全量），因此匹配回溯不受窗口限制；`maxOutputBytes` 为解压炸弹保护。流式输入（128 KB 块缓冲），可直接接 zip 条目流。验证：18 组 libzstd 1.5.7 参考向量（空帧 / 单字节 / 1023 与 1024 字节 / 无内容长度 / 70 KB 随机 / 300 KB 全零 / 低熵 / 2.2 MB 远距离重复 1 与 19 级 / 结构化记录 / 混合内容 1、19、22 级 / 流式分块 / 可跳过帧 + 多帧 / 校验和开关）逐字节一致，原文由 Python 与 Kotlin 两边相同的确定性生成器产生并以 sha256 核对；另有截断 / 魔数 / 校验和 / 尾随垃圾 / 上限的拒绝测试。选型说明：唯一的纯 Kotlin 实现 meshtastic/kzstd 为 GPL-3.0；JVM 纯 Java 实现（aircompressor）依赖 `sun.misc.Unsafe` 与反射；zstd-jni 需加载本地库——都触碰插件红线（无第三方依赖、禁用 API），故自研解码器（第 12 节第 18 项）。

**内存与规模**：collection 常驻内存（≤ 64 MB）；复习记录只保留被导入卡片的（20 万条量级约十几 MB）；媒体逐条流式。未设词条数上限；1000 条以上的夹具在沙盒 SQLite 上秒级完成。

### 7.5 Anki 结构速查

- `revlog`：`id`(毫秒) `cid` `usn` `ease`(1–4) `ivl`(负数=秒) `lastIvl` `factor`(FSRS 下为难度×100 区间 100–1100) `time`(毫秒) `type`(0 学习 1 复习 2 重学 3 筛选 4 手动 5 重排)。
- `notes.flds` 用 `0x1F` 分隔字段；`notes.guid` 为 base91 字符串；`cards.ord` 为模板序号。
- Anki 文本导入头部键：`separator / html / tags / columns / notetype / deck / notetype column / deck column / tags column / guid column`。

### 7.6 与 Anki 的差异声明（写进导出页与文档）

- 学习会话（词卡 + 列式自测）不是 Anki 的学习步；导出到 Anki 后，Anki 只会拿到词条，不含我们的学习历史。
- 我们导出的 revlog CSV 面向优化器，不是 Anki 的 revlog 表；Anki 文本导入本身不支持导入历史。
- 反向卡 / 读音卡是我们的"方向"，导出到 Basic 时只导正向；五字段笔记类型下由用户在 Anki 自建模板。

---

## 8. 拓展部分：连接到其他插件时的效果

全部位于 `ext/`（`VocabPorts.kt` 声明、`VocabExtension.kt` 处理器与事件实现），由 `VocabPlugin.register` 通过 `VocabExtension.register(registry, serviceFor)` 装配；本体只调用 `VocabEvents` / `PronunciationPlayer` 接口。`context.pipes.emit(...)` 发送前先查 `hasActiveWires`；无连线时 O(1) 返回（`KernelPipelineBroker.kt`），主体行为零影响。

### 8.1 输出端口

| `portId` | 触发时机 | 字段（`PortFieldSpec`） | 典型连线 |
|---|---|---|---|
| `card_learned` | 学习会话中一张卡毕业 | `word TEXT`, `deck TEXT`, `first_rating INT`, `attempts INT` | → 手记/日志类模块记录 |
| `session_finished` | 任一会话结束 | `kind TEXT(learn/review)`, `cards INT`, `again_count INT`, `duration_sec INT`, `deck TEXT` | → 代币/物品类模块 `apply_delta`（用户在连线里绑定常量 `item_key`、`delta`）；→ 专注统计 |
| `daily_goal_reached` | 当日新词额度与复习全部完成（每日最多一次） | `day INT`, `learned INT`, `reviewed INT` | → 成就/徽章类模块 |
| `streak_updated` | 连续天数变化 | `streak_days INT`, `increased BOOL` | → 提醒/仪表盘模块 |
| `leech_detected` | 卡片达到难词阈值 | `word TEXT`, `lapses INT` | → 手记模块生成"攻克清单" |
| `play_request` | 播放按钮 / 自动播放（第 13 节） | `audio_base64 TEXT(必填)`, `mime TEXT`, `label TEXT`, `tag TEXT`, `priority TEXT(interrupt/normal)` | → 任意具备「播放音频」输入端口的模块（`plugin-voice.play_clip`，字段同名零映射） |

本体接口 → 端口的对应：`cardLearned` → `card_learned`；`sessionFinished` → `session_finished`；`dailyGoalReached` → `daily_goal_reached`；`streakUpdated` → `streak_updated` + 变量 `vocab.streak_days`；`leechDetected` → `leech_detected`；`learnedTotalIncreased` → 变量 `vocab.learned_total`；`PronunciationPlayer.play` → `play_request`（`isAvailable` = 该端口有连线）。

### 8.2 输入端口

| `portId` | 字段 | 行为与回执 |
|---|---|---|
| `add_card` | `word TEXT(必填)`, `meaning TEXT`, `reading TEXT`, `example TEXT`, `deck TEXT(默认"收件箱")`, `tags TEXT`, `source TEXT` | 幂等：同词书同单词已存在则不重复，回执 `{accepted BOOL, note_id INT, duplicated BOOL}`；来源写入 `notes.source = pipe:<sourcePluginId>` |
| `add_cards_text` | `text TEXT(必填，TSV/CSV 文本)`, `deck TEXT` | 复用 7.2 解析器（无交互、默认映射），回执 `{accepted BOOL, imported INT, skipped INT, error TEXT}`；单包上限 4096 字符（`PipeValue.Text` 的既有惯例） |
| `adjust_daily_quota` | `delta INT(默认 5)`, `scope TEXT(today/permanent)` | 调整今日或全局新词额度，回执 `{new_quota INT}` |

输入端口处理器（`PluginPortHandler.onPacket`）先持久化再返回，异常只会被归因到本插件（`KernelPipelineBroker.dispatchFromPort` 的隔离语义）。

### 8.3 回执处理原则

- 发送方只记录回执到本地日志表（`vocab_pipe_log`，可选），不弹窗、不重试、不阻塞会话。
- `SKIPPED_TARGET_UNAVAILABLE` / `SKIPPED_STORE_UNAVAILABLE` 视为正常。
- 不把 `EventBus` 当作连线替代；不依赖 `variables` 的跨插件授权（尚未开放）。

### 8.4 变量服务（可选）

通过 `context.services.findVariableService()` 在自身命名空间登记 `vocab.learned_total`、`vocab.streak_days` 等计数（`VariableAction.Register/Add`），便于宿主诊断与未来跨插件授权开放后被读取；任何 `Busy/Unavailable/Rejected` 都只记日志，不影响主体。

### 8.5 等待宿主能力落地后的拓展

| 宿主能力 | 状态 | 本插件对应 |
|---|---|---|
| D-04 音频（`host-proposal/` A） | 已批准待套用 | 发音不经本插件播放：`play_request` → 语音播放插件（v0.3 已完成） |
| 文件选择契约（`host-proposal/` B） | 已批准待套用 | `.apkg` 导入（v0.4 已完成）；后续可加 .txt / .csv 文件导入（解析器已有） |
| 分享面板契约（第 7.1 节） | 未提案 | 文件导出 |
| 跨插件变量授权 | 宿主未开放 | 直接向代币类插件加分而不必连线 |

---

## 9. 通知与后台 `[已完成·待真机]`（v0.9，用户批准 A1）

- 清单：`BackgroundPolicy.Deferrable` + `Permission.POST_NOTIFICATIONS`（`build.gradle.kts` 与 `AndroidManifest.xml` 1:1，`checkPluginManifestPermissions` 核对）。声明后宿主会向用户展示后台保活引导页（`PLAN.md` 第 8 节），这是框架行为。
- 排程（`core/ReminderOps.kt`）：`scheduler.scheduleOneOff(taskId = "daily_reminder", taskType = "daily_reminder", initialDelayMs = 到下一次本地 hour:00, params = {target_ms, hour}, replaceExisting = true, cancelOnDeactivate = false)`；开关 / 改时间 / 激活时都重排（按 taskId 覆盖，不会多份）；关闭即 `cancel`。不用 `Exact`（不申请精确闹钟）、不用周期任务（最短 15 分钟且时刻不可控）。
- 任务（`VocabPlugin.registerTaskHandler`，宿主到点先 `activate` 再调用）：今日仍有待复习卡 → `notifications.notify(PluginNotificationSpec(id = 1001, subChannel = "daily_reminder"「每日复习提醒」, title「今日词卡」, body「有 N 张卡片待复习[，还可以学 M 个新词]」, targetRoutePath = "review"))`；没有待复习就不打扰（新词不单独提醒）。幂等：同一日界日只发一次（`kv reminder.last_day`）；被系统推迟超过 4 小时的那次不补发；无论发没发都排下一次。总是返回 `SUCCESS`（权限 / 渠道问题重试无益，页面有说明）。
- 四态权限（设置页）：`GRANTED` 正常；`PARTIAL` 文案"部分授权"；`DENIED` 显示说明 + 「申请通知权限」；`PERMANENTLY_DENIED` 或系统关闭本应用通知 → 「打开系统通知设置」（`openSystemNotificationSettings()`）。开启开关时即申请一次；任务照排，授权后下一次就能收到。
- 页面文案注明"部分手机会推迟几十分钟；推迟超过 4 小时就跳过当天"；「发一条测试提醒」用与真实提醒相同的正文（没有待复习时发一条说明，点开落到「今日」）。
- 替身层测试（`VocabPluginTest`）：清单与处理器、开启即申请权限并排程、重复激活只有一份、到点无待复习不发但重排、测试提醒、永久拒绝 / 再次申请 / 系统关闭通知三种降级、非法小时、关闭取消；真实 SQLite（`ReminderSqliteTest`）：到期计数来自真实卡片表、同一天不重复、推迟 5 小时不补发但重排、关闭清掉下次时刻。

---

## 10. 技术落地

### 10.1 模块目录

```
plugins/plugin-vocab/
├── build.gradle.kts                      kernelPlugin { id "vocab"; displayName "词卡学习"; dataVersion 1; defaultEnabled false }
├── NOTICE.md                             py-fsrs / ts-fsrs MIT 声明
├── src/main/AndroidManifest.xml          V1 为空 manifest；V3 加 POST_NOTIFICATIONS
├── src/main/plugin-assets/assets.yaml    files: []
└── src/main/kotlin/dev/planetarium/sky/plugin/vocab/
    ├── VocabPlugin.kt                    register()/activate()/deactivate()/migrateData()；本体与拓展区的唯一装配点
    ├── ext/VocabPorts.kt                 【拓展区】端口声明（OutputPortSpec / InputPortSpec）、「收件箱」默认词书名
    ├── ext/VocabExtension.kt             【拓展区】端口处理器、PipeVocabEvents（事件 → 端口 / 变量服务）、PipePronunciationPlayer（→ play_request）
    ├── core/VocabEvents.kt               本体的出口接口：VocabEvents、PronunciationPlayer（默认空操作 / 不可用）
    ├── core/ApkgImportOps.kt             .apkg 导入：选择 → 摘要 → 确认 → 后台导入（词条 / 进度重放与合成 / 媒体）→ 报告
    ├── core/ApkgExportOps.kt             .apkg 导出（v0.11）：取数 → FSRS → Anki 字段映射 → 发音文件 → zip
    ├── core/ReminderOps.kt               每日提醒（v0.9）：排程 / 任务 / 权限四态 / 测试提醒
    ├── compat/SqliteWriter.kt            只写 SQLite 文件生成器（v0.11：多级表 B 树、溢出页、全部序列类型）
    ├── compat/ApkgWriter.kt              旧版 2 格式 .apkg 内容构造（模式 11、col JSON、笔记类型「kira词卡」、占位 anki2）
    ├── compat/SqliteReader.kt            只读 SQLite 文件格式解析器（纯 Kotlin，含 WITHOUT ROWID）
    ├── compat/ZstdDecoder.kt             Zstandard 解码器（RFC 8878，只解压）+ XXH64
    ├── compat/ApkgReader.kt              .apkg 两遍读取（新旧三代格式；collection + 媒体索引；按需媒体）
    ├── util/ProtoReader.kt               极简 protobuf 线格式读取器（新版包的媒体索引 / 笔记类型种类 / 包版本）
    ├── core/FileImportOps.kt             从文件读取文本 / 备份（编码识别：BOM / UTF-8 / GB18030 / UTF-16）
    ├── data/ImageRefs.kt  data/AudioRefs.kt  图片 MediaRef JSON 编解码；发音文件约定
    ├── ui/ApkgImportSection.kt           导入页的 .apkg 区块（状态机驱动）
    ├── data/VocabSchema.kt               DDL、索引、版本
    ├── data/VocabModels.kt               Deck / Note / NoteDraft / Card / CardView / ReviewLogEntry / SessionRow / DeckCounts、CardJson
    ├── data/VocabSql.kt                  全部 SQL 文本、行映射、PluginSqlTransaction 扩展（薄层，只做映射）
    ├── data/VocabRepository.kt           PluginDatabase 上的只读查询与 tx 入口
    ├── data/VocabSettings.kt             kv 读写与默认值（VocabSettingsSnapshot、VocabKeys）
    ├── core/VocabService.kt              用例层入口：词书 / 词条、设置、连续天数、每日目标、端口发送、变量计数、管道添加生词
    ├── core/LearnOps.kt                  学习会话用例（建立 / 恢复 / 每步落库 / 毕业评分 / 结束页）
    ├── core/ReviewOps.kt                 复习会话用例（队列 / 评分 / 撤销 / 搁置 / 暂停 / 难词 / 卡片信息 / 按日志重排）
    ├── core/ImportExportOps.kt           文本导入（分批事务、去重）、Anki / CSV / JSON 导出、备份恢复
    ├── core/StatsOps.kt                  今日概览与统计快照
    ├── session/ReviewSession.kt          复习会话状态机（纯逻辑，含 JSON 检查点）
    ├── fsrs/FsrsModels.kt  fsrs/FsrsScheduler.kt        ← 已完成并验证
    ├── session/LearnSessionEngine.kt     学习会话状态机（纯逻辑）
    ├── session/ReviewQueue.kt            队列构成与排序（纯逻辑）
    ├── session/DayIndex.kt               日界换算
    ├── session/ReviewGestures.kt         复习手势 / 音量键 → 动作的纯映射（v0.10）
    ├── session/SpellingCheck.kt          拼写比对：规范化 + 字符级最长公共子序列标记（v0.10）
    ├── compat/AnkiTextCodec.kt           TSV/CSV/Anki 头部 导入导出
    ├── compat/OptimizerRevlogCsv.kt      fsrs-optimizer CSV
    ├── compat/VocabBackupJson.kt         JSON 全量备份
    ├── util/MiniJson.kt                  极简 JSON 读写（无第三方库）
    └── ui/                               Compose 页面（12 个）
        ├── VocabUi.kt / Format.kt        页面骨架、选择器、步进器、确认框、文案与格式化
        ├── NoteMedia.kt                  卡面 / 编辑页共用的词条图片
        ├── SearchScreen.kt               跨词书搜索、重复词清理
        ├── ApkgImportSection.kt          导入页的 .apkg 区块
        ├── TodayScreen.kt                主票小面板：一行概览 + 两个按钮
        ├── LearnScreen.kt                准备 → 词卡阶段（遮盖芯片、逐项揭示、太简单 / 收藏 / 编辑 / 暂停）→ 列式自测 → 结束页
        ├── ReviewScreen.kt               准备 → 正面 / 显示答案 → 四按钮（预计间隔）→ 撤销 / 搁置 / 暂停 / ★ / 编辑 / 信息 → 结束页
        ├── DecksScreen.kt / DeckDetailScreen.kt   词书列表、新建；详情：搜索、标签芯片筛选、排序、分页、多选批量（含加 / 去标签）、标签管理、上移下移、词书设置对话框
        ├── NoteEditScreen.kt             词条字段、标签、收藏、选图（mediaStore）、发音文件（文件选择契约）、卡片状态与暂停
        ├── ImportExportScreens.kt        粘贴 → 解析预览 → 列映射 → 去重策略 → 导入；JSON 备份恢复；四种导出
        ├── StatsScreens.kt               统计页与单卡信息页
        └── SettingsScreen.kt             额度 / 日界 / 批大小 / 遮盖 / 排序 / 毕业模式 / 保留率滑块 / 阶梯 / 参数校验 / 难词 / 重排

plugins/plugin-vocab/src/test/kotlin/.../verification/   真实 SQLite 测试（v0.7 起随插件走；testImplementation sqlite-jdbc，不进 APK）
├── JdbcPluginDatabase.kt                  sqlite-jdbc 实现的 PluginDatabase（真实事务 / 回滚）
├── SqlitePluginContext.kt                 其余能力委托 FakePluginContext，替换 database 与 documents（FakeDocumentPicker）
└── *SqliteTest.kt                         业务流程、发音文件、.apkg 新旧格式全链路、解析器交叉比对、文件导入、自定义学习、标签与搜索

research/jvm-verification/                 沙盒验证脚本（不进插件模块）
├── run.sh                                 一键：编译 plugin-api → -Werror 编译插件 → 编译并运行全部测试 → 宿主实现类型检查 → 两种扫描
├── quick_zstd.sh                          .apkg 读取栈纯逻辑的秒级循环
├── install_toolchain.sh                   JDK / kotlinc / jar / android.jar / Media3 安装（run.sh 发现缺失时自动调用）
├── generated/GeneratedManifest.kt         build-logic 生成物的手写替身
├── boundary_scan.py                       本体 / 拓展区边界扫描（跨插件符号只能出现在 ext/）
└── forbidden_api_scan.py                  禁用 API 扫描（复刻 CheckPluginForbiddenApisTask）
```

### 10.2 `kernelPlugin` DSL

```kotlin
plugins { id("mk.plugin") }

kernelPlugin {
    id.set("vocab")
    displayName.set("词卡学习")
    dataVersion.set(1)
    sensitive.set(false)
    defaultEnabled.set(false)
    background.set(BackgroundPolicy.Deferrable)   // v0.9：每日提醒只用 WorkManager 一次性任务
    permissions(Permission.POST_NOTIFICATIONS)    // 与 src/main/AndroidManifest.xml 的 <uses-permission> 1:1
}
```

> 若仓库内 `kernelPlugin` 扩展的权限写法不是 `permissions(...)` 而是属性（`PLUGIN_DEV_GUIDE.md` 第 2 节示例用的是 `permissions(Permission.POST_NOTIFICATIONS)`），改成 `declaredPermissions.add(Permission.POST_NOTIFICATIONS)` 即可，`GeneratePluginManifestTask` 读的是 `declaredPermissions`。

### 10.3 分层：纯逻辑层 vs 适配层

- **纯逻辑层**（无 `plugin-api`、无 Android）：`fsrs/`、`session/`、`compat/`、`util/`。可在任何 JVM 上单测，也是本交付物已编译验证的部分。
- **适配层**：`VocabPlugin.kt`、`data/`、`ui/`。只做"调用纯逻辑 → 写库 → 渲染"，用 `FakePluginContext` 做集成测。
- 规则：纯逻辑层的函数全部以 epoch 毫秒、不可变数据类为输入输出；不读系统时间（由适配层传入 `nowMs`），保证可重放与可测试。

### 10.4 持久化规则

1. 一次评分 = 一个 `context.database.inTransaction { }`，内含 cards 更新、review_log 插入、sessions 检查点更新。
2. 导入每 200 行一个事务。
3. `kv` 只放设置与少量指针（活动会话 id、连续天数），业务数据不进 kv。
4. 撤销 = 事务内：读最后一条日志 → 用 `prev_card_json` 还原卡片 → 删除日志 → 回滚会话检查点中的计数。
5. 所有写入发生在用户操作当下；不依赖 `deactivate()`。

### 10.5 `dataVersion` 与迁移

- V1 = 1。任何表结构变更 +1，并实现 `migrateData(from, to, context)`：只做 `ALTER TABLE ADD COLUMN` / 新建表 / 回填，禁止删列；每个迁移配一个用 `FakePluginDatabase` 记录语句的测试。
- 降级由宿主锁定（`DATA_LOCKED`），插件不处理。

### 10.6 性能预算

- 目标：单设备 2 万词条 / 4 万卡片 / 50 万日志仍流畅。
- 到期查询走 `(queue, due_ms)` 索引；词条列表分页 100；统计预测按天聚合一次缓存到会话。
- 列式自测与词卡页只持有当前批（≤ 20 张）数据。

### 10.7 禁用 API 核对（本插件会碰到的）

| 需要 | 用法 | 是否触碰红线 |
|---|---|---|
| 随机（洗牌、模糊） | `kotlin.random.Random` | 否 |
| 哈希（guid、去重） | `java.security.MessageDigest`、`java.util.UUID` | 否 |
| 解压 apkg | `java.util.zip.ZipInputStream` 读取 `ByteArray`（`storage.openReadStream` 提供流） | 否（不是 `java.io.File`） |
| 时间 | 只用 `Long` 毫秒与 `java.util.TimeZone` 偏移；不用 `java.time` 也可 | 否 |
| JSON | 自写 `MiniJson`（`org.json` 在 JVM 单测里不可用） | 否 |
| 线程 | 只用 `context.pluginScope` 协程 | 否 |

### 10.8 测试策略

| 层 | 手段 | 覆盖 |
|---|---|---|
| 纯逻辑 | JUnit4（已随 `mk.plugin` 自动注入） | FSRS 一致性向量；会话状态机全路径（含恢复）；排序；编解码往返；日界 |
| 适配层 | `FakePluginRegistry` + `FakePluginContext`（`PluginTestHarness.kt`） | 入口与路由注册（6 个入口、12 个路由、`SUB_TICKET` 正确）；端口注册与 `invokeInputPort` 幂等；`FakePluginDatabase.executedStatements` 断言事务边界；kv 设置默认值；四态权限（V3）；`shutdown` 后 scope 取消 |
| 真机验收 | 鸿蒙 4.1 + API 28 模拟器 + 最新模拟器（`PLAN.md` 9.5） | 杀进程恢复会话；200% 字体下列式自测不截断；SQLCipher 真实事务；剪贴板导出 1 MB 文本 |

**已批准（v0.7）**：测试专用 `testImplementation("org.xerial:sqlite-jdbc:3.47.2.0")`（Apache-2.0，不进 APK），真实 SQL 测试已从 `research/` 移入两个插件的 `src/test`。核对过约定插件 `KernelPluginConventionPlugin` 的依赖检查只覆盖 `implementation / api / compileOnly / runtimeOnly` 及其 debug / release 变体，`testImplementation` 不在其列，无需改宿主。

### 10.9 需要用户批准的事项汇总

1. ~~新增 `plugin-api` 契约：文档选择器（导入文件）~~ — **已批准并交付**（`host-proposal/` 第 B 部分，待套用）。
2. ~~新增 `plugin-api` 契约：分享面板 / 另存为（导出文件）~~ — **已批准并交付**（v0.7，宿主提案第 B 部分的 `saveAs` / `share`，待套用）。
3. ~~测试依赖 `sqlite-jdbc`~~ — **已批准并落地**（v0.7，第 10.8 节）。
4. V3 声明 `BackgroundPolicy.Deferrable` + `POST_NOTIFICATIONS`（会出现后台保活引导页）。
5. 第 4.4 / 9 节的两个默认值决策。

---

## 11. 里程碑与验收

### V1 主体可用 `[代码完成 · 待仓库内构建与真机验收]`（目标：不连任何线即可每天用）

- 内容：词书 / 词条 CRUD；文本粘贴导入；学习会话（词卡 + 列式自测 + 补学循环 + 恢复）；复习会话（FSRS-6、四按钮预览、撤销、暂停、搁置、难词）；统计基础页；设置；剪贴板导出（Anki 文本、revlog CSV、JSON）。
- 验收：
  - `./gradlew :plugins:plugin-vocab:testDebugUnitTest` 与 `check deferredReport` 全绿，`git status` 仅改动 `plugins/plugin-vocab/`。
  - 粘贴 1000 行 TSV 导入 < 3 秒，重复导入不产生重复词条。
  - 学习 20 词 → 列式自测 → 强杀进程 → 重开可继续；毕业卡在复习页出现时间符合第 4.4 节表。
  - 复习 Again 的卡 10 分钟内重现；撤销后卡片状态与日志数回到之前。
  - 导出的 Anki 文本在桌面版 Anki 25.x 中导入成功（Basic），再导出回来按 guid 不重复。
- **v0.2 验收记录（沙盒 JVM，真实 SQLite）**：
  - 粘贴 1000 行 TSV 导入：`VocabServiceSqliteTest.import 1000 tsv rows fast and idempotent`，内存 SQLite 上远低于 3 秒；重复导入 1000 行全部跳过；带 `#guid column` 的行按 guid 更新不重复。✔
  - 学习 10 词 → 列式自测 → 补学 → 毕业：首次评分与第 4.4 节表一致（Easy 8.2956 / Good 2.3065 / Hard 1.2931 / 强制 Again 0.212），毕业卡进入 review 队列、`learned_day` = 今日、`review_log.kind = learn_session`。✔
  - 强杀进程恢复：新建 Service 实例从 `vocab_sessions.state_json` 恢复学习 / 复习会话，状态逐字段相等；被删除的卡在恢复时自动跳过。✔
  - 复习 Again 的卡 10 分钟后重现（主队列空时提前展示）；撤销后卡片状态与日志数回到之前。✔ 搁置次日回归、暂停不进队列、难词阈值触发暂停 + `leech` 标签 + `leech_detected` 端口。✔
  - 导出 Anki Basic 头部与行数正确、复制到剪贴板（非敏感）、留档 `exports/`；revlog CSV 可被自身解析器读回；JSON 备份导入全新库后词条 / 卡片状态 / 日志一致，二次导入按 guid 更新不重复。✔
  - 端口：`add_card` 幂等（同词书同单词返回 duplicated）、`add_cards_text` 复用解析器、`adjust_daily_quota` 两种作用域；FakePluginDatabase 下处理器返回失败回执且事务回滚，不抛异常。✔
  - 尚未执行：`./gradlew :plugins:plugin-vocab:testDebugUnitTest`、`check deferredReport`、真机 UI、SQLCipher、桌面版 Anki 实际导入。

### V2 数据兼容增强 `[导入侧代码完成 · 待宿主套用提案与真机验收]`

- 已完成：`.apkg` 三代格式（新版 zstd / Legacy 2 / Legacy 1）导入，含字段对应、guid 去重、revlog 重放 / 合成迁移进度、发音与图片随文件导入、后台任务（第 7.4 节）；.txt / .tsv / .csv 文件导入与 JSON 备份文件恢复（v0.5，编码自动识别）；导出「保存到… / 分享」与含发音的 zip 完整备份 / 恢复（v0.7，依赖宿主提案第 B 部分套用）。V2 至此没有未做项。
- **v0.5 验收记录（沙盒 JVM）**：
  - zstd 解码器：18 组 libzstd 参考向量逐字节一致（`ZstdDecoderTest`），含 2.2 MB 远距离重复、22 级、流式分块、多帧、校验和；拒绝截断 / 错误魔数 / 校验和被改 / 尾随垃圾 / 超上限。✔
  - 新版夹具 `latest-sample.apkg`（`tools/make_fixture_apkg.py`：schema 18 表结构、`WITHOUT ROWID` 的 `fields` / `templates`、protobuf 笔记类型配置与媒体索引、逐个 zstd 压缩的媒体、`meta{version=3}`，46 条笔记 / 49 张卡 / 7 条复习记录 / 4 个媒体）：格式识别、笔记类型与字段名、填空种类、牌组层级、媒体索引、计数全部正确；端到端导入与旧版夹具同样的结果（新增 46、词书 3、恢复进度 3、日志 6、发音 2、图片 1、缺失媒体 1）。✔
  - `SqliteReader`：`WITHOUT ROWID` 复合主键（列重排）、3000 行索引 B 树内部页、索引页溢出链、列级主键表。✔
  - 从文件导入：UTF-8 BOM 的 TSV、GB18030 的 CSV、UTF-16LE 带 BOM 均正确解码并导入；二进制文件拒绝；取消 / 宿主未开放的文案；缓存文件读后即删；JSON 备份文件恢复到新库。✔
  - 尚未执行：真机选择器与真实 AnkiDroid 导出包（夹具按 Anki 源码的格式描述构造，未用真实 Anki 生成）、Android Gradle 构建。
- 验收（真机）：AnkiDroid / Anki 导出的 Legacy 2 apkg（含 revlog）导入后，抽 20 张卡的 S/D 与 Anki 卡片信息对照（重放的卡与 Anki 的 FSRS 值不要求一致——算法参数与模糊不同；合成的卡 S 等于 Anki 间隔天数）；带发音的词条在复习页可播（需 D-04 与语音插件）；50 MB 以上的包不卡顿、取消后可重导。
- **v0.4 验收记录（沙盒 JVM，真实 SQLite，`plugin-vocab/src/test/.../verification/ApkgImportSqliteTest.kt`）**：
  - 夹具 `legacy-sample.apkg`（`tools/make_fixture_apkg.py` 生成：3 个笔记类型、3 个牌组、606 条笔记、609 张卡、7 条复习记录、5 个媒体文件、含 6000 字符的溢出页字段与 600 条触发多级 B 树的笔记）：摘要数字、字段对应猜测（`単語 / 読み / 意味 / 例文 / 備考` → 单词 / 读音 / 释义 / 例句 / 备注；`Front / Back`、`Text / Back Extra`）、牌组计数全部正确。✔
  - 导入：新增 606、新建词书 3（`日本語 / N2 単語`、`English Basic`、`Default`）、HTML 去标签与实体解码、填空题正文、筛选牌组归回原牌组、标签保留、超长备注完整。✔
  - 进度：有 4 条评分记录的卡重放为非新卡且日志 4 条（手动调整记录被忽略）；暂停的复习卡合成（S = 20，D 由熟练度 2100 映射，到期 = `crt + 30 天`，保持暂停）；在学无记录的卡按新卡处理并计数。✔
  - 媒体：发音 2 条写入 `audio/<sha256>.mp3` 并回填 `audio_ref`，图片 1 张进媒体库并回填 `image_ref`，包里缺失的 `missing.mp3` 计数 1。✔
  - 幂等：再导一次全部按 guid 更新（606）、不重复词条、不覆盖进度、不重复日志、不重复附件。✔
  - 单词书模式 + 只选一个笔记类型 + 关闭进度与媒体：3 条进指定词书、未对应字段附加到备注、全部为新卡。✔
  - 新版 `anki21b` 包：读取摘要即拒绝并说明原因，缓存文件删除；用户取消无提示；宿主未开放时给出文案。✔
  - 后台任务：`startApkgImport` 在 `pluginScope` 完成、状态到 `Done`、缓存文件删除。✔
  - 尚未执行：真机选择器（`MainActivity` 接线只做了类型检查）、`DeferredRegistryTest`、Android Gradle 构建。

### V3 连线与提醒 `[未开始]`

- 五个输出端口、三个输入端口；每日提醒；变量服务计数。
- 验收：在「连接配置」中把 `session_finished` 连到任一具备 `apply_delta` 输入端口的模块，完成一次复习后回执 `DELIVERED`；停用目标模块后回执 `SKIPPED_TARGET_UNAVAILABLE` 且会话不受影响。

### V4 进阶 `[部分完成]`

- 已完成：自定义学习（提前复习 / 遗忘回顾 / 随机抽查，v0.6，第 5.6 节）；新版 `anki21b` 导入（v0.5）；发音列（v0.3，经语音播放插件）。
- 未做：设备端 FSRS 参数优化器（第 6.5 节仍走导出 CSV）、按标签抽查、筛选牌组。
- **v0.6 验收记录（沙盒 JVM，真实 SQLite，`plugin-vocab/src/test/.../verification/CustomStudySqliteTest.kt` + `CustomStudyEngineTest`）**：
  - 提前复习：到期窗口随天数扩大（0 / 1 / 5 / 30 天 → 1 / 2 / 3 / 4 张）；评分真实落库（`last_review_ms`、`reps`、日志）、`session_finished(kind=review)`、连续天数 +1；窗口内无卡时给出"未来 N 天内没有到期的卡片"。✔
  - 遗忘回顾：普通复习里评「重来」的卡进入候选，2 天后仍可回顾；窗口 1 天则提示"没有评过「重来」的卡片"。✔
  - 随机抽查：含新卡的池 5 张抽 3 张；答错排队尾、撤销只回退会话、新实例可恢复（模式保留）；结束后卡片表与日志逐字段不变、无事件、连续天数为 0；只抽收藏与"范围内没有收藏"文案。✔
  - 参数持久化与越界收敛（60 天 / 500 张）。✔
  - 旧版会话检查点（无 `mode` 字段）按普通复习恢复。✔
- **v0.7 验收记录（真实 SQLite，`TagsAndSearchSqliteTest` / `VocabAudioSqliteTest`）**：
  - 标签：计数按数量降序；筛选精确匹配（`fru` 不命中 `fruit`）且可与关键词叠加；重命名 / 删除按词书或全部词书；多选去标签；非法标签（含空格）拒绝。✔
  - 按标签抽查：池计数、会话张数、无命中文案、参数持久化（空串视为不限）。✔
  - 跨词书搜索：单词 / 标签命中、空关键词为空、limit 生效；重复词按 `lower(trim(word))` 分组、组内按创建时间升序；「保留最早」只删其余并级联卡片与日志。✔
  - 发音文件：从文件添加（扩展名不区分大小写）、同内容共用一份、取消 / 无扩展名 / 不支持格式的文案、移除后仅在无人引用时删除文件。✔
  - 导出交付（`ExportDeliverySqliteTest`）：另存为的字节与留档一致、MIME 按扩展名、取消 / 文件不存在 / 非法名 / 宿主未开放各有结果；分享面板记录。✔
  - 完整备份 zip：条目 = `backup.json` + 被引用发音；新库恢复 2 条词条 + 1 个发音文件且 `audio_ref` 有效；重复恢复按 guid 更新、不重写文件；取消 / 非 zip 的处理。✔
  - 修正：JSON 备份此前不写 `imageRef` / `audioRef`，且按 guid 更新已有词条时会把本地引用清空；现在备份带引用、恢复时"有文件才接受、没有就保留本地"。✔
- **v0.8 验收记录（`StudyCalendarTest` + 真实 SQLite `VocabServiceSqliteTest.stats card info and reschedule`）**：
  - 周几以 1970-01-01 = 周四为锚、周一为 0；网格起点是本周周一再往前 11 周；今天之后的格子为空、没记录的天计 0；深浅分档随当期最大值单调。✔
  - 真实库：两天前学会 4 张 → 该日 4 条，今天复习 2 次 → 2 条，其他天无；分词书回忆率 1/2、目标 0.90；30 天到期柱状之和等于到期查询条数。✔
- **v0.9 验收记录（`VocabPluginTest` 替身 + 真实 SQLite `ReminderSqliteTest`）**：
  - 清单 `Deferrable` + `POST_NOTIFICATIONS`；任务处理器已注册；通知路由与入口常量一致。✔
  - 开启 → 申请权限 → 排到下一次 21 点（一次性、不随停用取消、参数带目标时刻与小时）；重复激活仍只有一份；关闭 → 取消并清掉下次时刻。✔
  - 到点无待复习：不发、重排；测试提醒：无待复习时发说明并落到「今日」。✔
  - 永久拒绝：状态如实、任务照排、测试提醒返回"没有权限"、可打开系统设置；拒绝后再次申请按脚本得到 DENIED / GRANTED；系统关闭通知 → 对应结果；非法小时拒绝。✔
  - 真实库：刚学会当天 20:00 不发（未到期）；一周后 4 张到期 → 「有 4 张卡片待复习」直达复习页并记下日界日；同一天再触发不重复；推迟 5 小时不补发但排到当天 20:00；测试提醒正文一致。✔
- **v0.10 验收记录（纯逻辑 `ReviewGesturesTest` / `SpellingCheckTest` + `VocabDataTest` 设置往返）**：
  - 手势：位移不足阈值无动作；取位移更大的轴；正面任何滑动 / 点按 = 显示答案，背面点按不响应；四方向映射；抽查忽略上下；音量键先翻面再评分。✔
  - 拼写：大小写与首尾空白不计、重音计；漏掉 / 多打对齐且同类合并（necessary / neccesary → 漏 s、多 c）；空输入 = 全部漏掉；超长输入有界；例句挖空整词优先、短词不挖。✔
  - 设置：四个新开关出厂关闭、往返一致。✔ 手势拦截与音量键是否被宿主先消费 → 待真机（第 11 节 F 项）。
- **v0.11 验收记录（`SqliteWriterTest` + 真实 SQLite `SqliteWriterJdbcTest` / `ApkgExportSqliteTest`）**：
  - 写入器：变长整数与读取器规则一致（含 9 字节负数）；3005 行 + 1 万字符溢出记录 + 各序列类型 + 无 rowid 别名表 + 空表，自家读取器逐值读回；真正的 SQLite `integrity_check = ok`、`page_count` 一致、查询值正确，并能继续 INSERT / CREATE INDEX / DELETE 后仍 `ok`。✔
  - 导出：包条目顺序 `meta`、`collection.anki21`、`collection.anki2`、`media`、`0`；meta 版本 2；发音字节一致；`col.ver = 11`、模型「kira词卡」含「正向」、牌组名正确；字段 7 个（换行 → `<br>`、特殊字符转义、`[sound:]`、图片空）、标签带空格包裹、sfld = 单词；良好 → type 2 / queue 2 / due 天数 / ivl ≥ 1 / left 0；重来 → type 3 且暂停 → queue −1、due 为 epoch 秒、data 带 s/d；新卡 type 0 / queue 0；复习记录数、ease 范围、学 / 复习种类、cid 全部关联、id 唯一。✔
  - 回读：自家导入器识别为旧版 2 格式，3 词条 / 3 卡片 / 2 张有进度 / 1 个媒体 / 字段对应自动命中；导入后单词 / 读音 / 释义（含 `<b>` 与换行）/ 例句 / 标签 / 发音一致，复习卡 reps = 2、重来卡暂停且 lapses = 1、新卡仍为新卡；空词书拒绝导出。✔
  - 未做：没有在真实 Anki / AnkiDroid 里导入过生成的包（沙盒没有 Anki）；请在真机验收 F 项里加一条。

---

## 12. 已做假设与待决策清单

| # | 事项 | 本计划采用的默认 | 备选 |
|---|---|---|---|
| 1 | "学习时自动检查词卡条目"的含义 | 默认全显核对 + 条目完整性检查（第 4.2 节） | 仅其一 |
| 2 | 学习毕业默认模式 | 直接毕业（学习步为空） | Anki 学习步 1m/10m |
| 3 | 反向卡 / 读音卡 | 每词书设置，默认只生成正向卡 | 默认双向 |
| 4 | 难词动作 | 标记 + 暂停 | 仅标记 |
| 5 | 主票面板内容 | 概览 + 两个按钮 | 加"今日难词"列表 |
| 6 | 是否声明后台策略 | v0.9 起 `Deferrable` + `POST_NOTIFICATIONS`（用户批准 A1 每日提醒；宿主会展示后台保活引导页） | 回到 `None`（删掉第 9 节与设置页「每日提醒」） |
| 7 | 插件 id / 名称 | `vocab` / 「词卡学习」 | `wordcards` 等 |
| 8 | 导出到 Anki 的默认笔记类型 | Basic 两列 | 五字段自定义类型 |
| 9 | 真实 SQL 测试放在哪里 | v0.7 起在插件 `src/test/.../verification/`（`testImplementation` sqlite-jdbc，`./gradlew test` 直接跑） | 留在 `research/` 只由沙盒脚本跑（v0.6 以前的做法） |
| 10 | 词条图片的存储方式 | `vocab_notes.image_ref` 存 `MediaRef` 的 JSON（sha256 / ext / mime / size），页面用 `AssetImage` 渲染 | 只存 `media://` URI，渲染时再查询媒体表 |
| 11 | 关闭词书的某个卡片方向时 | 只补不删：已有卡片与进度保留 | 删除该方向下 `reps = 0` 的新卡 |
| 12 | 每次复习评分的 `duration_ms` | 从显示正面到评分的时间，上限 10 分钟 | 不记录 |
| 13 | `.apkg` 导入：Anki 牌组 → 词书 | 默认按 Anki 牌组分别建词书（`父::子` → `父 / 子`），可切"全部导入到一本" | 默认合并 |
| 14 | `.apkg` 导入：没有对应的字段 | 附加到备注（"字段名：内容"），不丢信息 | 丢弃 |
| 15 | `.apkg` 导入：无复习记录的在学 / 重学卡 | 按新卡处理（阶梯无法可靠还原），报告里计数 | 按复习卡合成 |
| 16 | `.apkg` 导入：Anki `ord ≥ 2` 的卡（第三个模板起） | 忽略（本插件只有正向 / 反向 / 读音三种方向，且读音卡不对应 Anki 模板） | 映射到读音卡 |
| 17 | `.apkg` 选择器的 MIME 过滤 | 不过滤（`*/*`），自己校验 zip | 只列 `application/zip` + `application/octet-stream` |
| 18 | 新版 `.apkg` 的 zstd 解压 | 插件内从零实现的只解压解码器（RFC 8878；无第三方依赖、无本地库） | 要求用户导出时勾选「支持旧版 Anki」（v0.4 做法） |
| 19 | 文本文件编码 | BOM → 严格 UTF-8 → GB18030 → ISO-8859-1，并在提示里显示识别结果 | 只认 UTF-8 |
| 20 | 新版包里单个媒体文件的解压上限 | 与旧版一致：发音 3 MB、图片 5 MB，超限跳过并计数 | 跟随 `import_document_max_bytes` |
| 21 | 随机抽查的记忆语义 | 只练不记：不改卡片、不写日志、不计连续天数，答错的卡排队尾直到答对 | 像 Anki 筛选牌组那样按选项重排 |
| 22 | 提前复习 / 遗忘回顾是否受每日上限约束 | 不受（用户主动要求多复习） | 受 |
| 23 | 随机抽查是否包含新卡 | 包含（考前过一遍全部内容） | 只抽学过的 |

**本轮按推荐默认实现、仍可在设置页切换的项**：#2 直接毕业（`LearnMode.DIRECT`，可切 `ANKI_STEPS` 并编辑阶梯）、#4 难词"标记 + 暂停"（可切"仅标记"）、#3 默认只生成正向卡（词书设置里勾选反向 / 读音）。#6 后台策略保持 `None`，设置页"提醒"段只显示说明文字。

---

## 13. 发音：词条自带音频 + 通用语音播放插件 `[已完成·待真机]`（v0.3）

### 13.1 原则

- 词卡插件**自己保管发音文件、只发播放请求、不播放**：发音文件存在本插件的 `context.storage`（加密、路径受限），播放时把字节通过新输出端口 `play_request` 交给任何具备「播放音频」输入端口的模块（当前即 `plugin-voice` 的 `play_clip`）。词卡插件不 import、不假设对方存在；无连线或词条没有发音时 `requestAudio` 零开销返回 false，页面不显示播放按钮。
- 不做文字转语音：没有发音文件的词条就是没有声音（用户决定）。
- 字段名与 `play_clip` 同名（`audio_base64` / `mime` / `label` / `tag` / `priority`），内核按同名透传，用户建连线时无需字段映射。
- 真正出声依赖宿主 D-04 契约（`host-proposal/`），与词卡插件无关。
- **v0.4 边界**：本体只认识 `PronunciationPlayer` 接口（`isAvailable` / `statusHint` / `play(note, bytes, mime, tag, priority)`），`VocabService.requestAudio` 读出文件字节后交给它；端口 `play_request` 与"是否有连线"只存在于拓展区 `ext/VocabExtension.kt` 的 `PipePronunciationPlayer`。设置页的连线提示文案也由出口实现提供（`statusHint`）。

### 13.2 发音文件约定（`data/AudioRefs.kt`）

| 项 | 约定 |
|---|---|
| 存放 | `context.storage` 的 `audio/<sha256>.<ext>`，相同内容只存一份；`ext` ∈ mp3 / ogg / oga / opus / m4a / mp4 / aac / wav / flac / 3gp / amr |
| `vocab_notes.audio_ref` | `storage:audio/<sha256>.<ext>`；其他形式（文本导入保留的 Anki `[sound:xxx.mp3]` 文件名）只是占位，`AudioRefs.storagePath` 返回 null，不可播放 |
| 写入 | `VocabService.attachAudio(noteId, bytes, ext)`：校验非空、≤ 3 MB（与 `play_clip` 的 Base64 上限对齐）、格式；写文件（去重）后在事务内更新 `audio_ref` |
| 来源 | **`.apkg` 导入（v0.4，第 7.4 节）**：每条笔记第一个 `[sound:]` 引用的文件 → `audio/<sha256>.<ext>` + `audio_ref`（只写还没有发音的词条）；**词条编辑页从文件添加（v0.7）**：文件选择契约取文件 → `attachAudio`，可更换 / 移除，移除后无人引用的文件自动清理（`pruneUnreferencedAudio`）；文本粘贴导入没有文件 |
| 备份 | JSON 全量备份只含 `audio_ref` 字符串；**完整备份 zip（v0.7）** 把被引用的发音文件一起带上，恢复时写回同名路径，引用自动有效 |

### 13.3 端口

| `portId` | 字段 | 触发 |
|---|---|---|
| `play_request`（输出） | `audio_base64`（必填）、`mime`（按扩展名）、`label`（单词）、`tag`（`review:<cardId>` / `learn:<cardId>`）、`priority`（`interrupt`：换卡即停上一条；`normal`：排在后面） | 播放按钮、自动播放 |

### 13.4 页面行为（只对带发音文件的词条）

| 页面 | 有连线时 | 自动播放（设置开启时） |
|---|---|---|
| 复习 | 卡片下方「播放发音」 | 正面是单词的卡翻到即播；反向卡在显示答案后播（不用声音泄露答案） |
| 学习 · 词卡阶段 | 工具栏「播放发音」 | 单词可见时翻到即播；遮盖单词时不自动播，由用户点按 → 听音辨词 |
| 学习 · 列式自测 | 带发音的行显示「播放发音」；隐藏单词列时顶部提示"听音辨词" | 不自动 |
| 设置 | 「发音」段：自动播放开关、连线状态说明、发音来源说明 | — |

### 13.5 设置键

| 键 | 类型 | 默认 |
|---|---|---|
| `settings.auto_play_audio` | Boolean | false |

### 13.6 验收（待真机，依赖 D-04 接入与 V2 导入）

- 导入带发音的 `.apkg` 后，词条 `audio_ref` 为 `storage:audio/…`，相同音频的词条共用一个文件。
- 在「连接配置」建立 `vocab.play_request → voice.play_clip` 后，复习页出现「播放发音」；翻卡自动播放；列式自测隐藏单词列后逐行播放。
- 停用语音插件：按钮消失（`hasActiveWires` 为 false），复习流程不受影响。
- 沙盒已验证（真实 SQLite）：`attachAudio` 去重与 `audio_ref` 写回、非法格式 / 空文件 / 不存在词条的拒绝、`play_request` 的 Base64 字节与 `mime` 一致；`.apkg` 导入把夹具里的两个 `[sound:]` 文件写成 `audio_ref`（第 11 节 v0.4 记录）；不装拓展区时 `requestAudio` 恒为 false 且不触碰管道。

---

## 附录 A：页面清单（文字线框，UI 测试阶段不做要求）

- **今日词卡（主票）**：一行"待学 12 · 待复习 37 · 连续 5 天"，两个按钮"开始学习""开始复习"，无其他元素。
- **学习准备页**：词书下拉；"今日剩余 20 张"+"+5/+10"；排序下拉；批大小；"开始"；若有未完成会话显示"继续上次"。
- **词卡页**：顶部进度"第 2/3 批 · 3/7"；遮盖芯片组；卡片区域（单词 / 读音 / 释义 / 例句 / 图片）；底部"上一张 / 下一张"，工具栏"★ / 太简单 / 有问题 / 暂停"。
- **列式自测页**：列可见性开关（单词 / 读音 / 释义）；顺序切换；每行左侧揭示区右侧"认识 / 不认识"；底部"完成本批"。
- **复习页**：顶部"剩余 37（阶梯 2）"；正面；"显示答案"（或拼写模式的输入框 + 「核对」/「不会，看答案」）；四按钮带间隔；可选手势 / 音量键提示行；工具栏"撤销 / 搁置 / 暂停 / 编辑 / 信息"。准备页：范围、开始、拼写 / 听写开关、自定义学习面板。
- **词书详情**：搜索框；排序；词条列表（单词 / 释义摘要 / 状态点）；长按拖动排序；多选批量（删除、移动、标签、暂停）；"导入""导出"。
- **导入页**：粘贴框 → "解析" → 预览表格（前 50 行）+ 列映射下拉 + 去重策略 → "导入"。
- **统计页**：今日学 / 复习 / 用时；学习日历热力图（近 12 周，列为周、行为周一到周日，今天带框，4 档深浅，图例）；未来 7 天列表 + 30 天柱状（合计 / 日均 / 峰值）；近 30 天保留率；各词书进度条 + 近 30 天回忆率与目标保留率；难词清单；"导出复习日志"。
- **设置页**：额度、保留率滑块（0.70–0.97）、学习模式、参数文本框 + 校验提示、最大间隔、模糊、日界、难词、每日提醒（开关、提醒时间、权限四态与动作、下次提醒、测试提醒；v0.9）。

## 附录 B：DDL（`data/VocabSchema.kt` 同步维护）

```sql
CREATE TABLE IF NOT EXISTS vocab_decks (
  id INTEGER PRIMARY KEY AUTOINCREMENT,
  name TEXT NOT NULL,
  description TEXT NOT NULL DEFAULT '',
  sort_order INTEGER NOT NULL DEFAULT 0,
  archived INTEGER NOT NULL DEFAULT 0,
  new_per_day INTEGER,
  review_limit INTEGER,
  desired_retention REAL,
  card_directions TEXT NOT NULL DEFAULT 'forward',
  learn_order TEXT,
  review_order TEXT,
  fsrs_params TEXT,
  created_at_ms INTEGER NOT NULL,
  updated_at_ms INTEGER NOT NULL
);

CREATE TABLE IF NOT EXISTS vocab_notes (
  id INTEGER PRIMARY KEY AUTOINCREMENT,
  deck_id INTEGER NOT NULL,
  guid TEXT NOT NULL UNIQUE,
  word TEXT NOT NULL,
  reading TEXT NOT NULL DEFAULT '',
  meaning TEXT NOT NULL DEFAULT '',
  example TEXT NOT NULL DEFAULT '',
  note TEXT NOT NULL DEFAULT '',
  tags TEXT NOT NULL DEFAULT '',
  image_ref TEXT,
  audio_ref TEXT,
  starred INTEGER NOT NULL DEFAULT 0,
  manual_order INTEGER NOT NULL DEFAULT 0,
  source TEXT NOT NULL DEFAULT 'manual',
  created_at_ms INTEGER NOT NULL,
  updated_at_ms INTEGER NOT NULL
);
CREATE INDEX IF NOT EXISTS idx_vocab_notes_deck ON vocab_notes(deck_id, manual_order, id);
CREATE INDEX IF NOT EXISTS idx_vocab_notes_word ON vocab_notes(word);

CREATE TABLE IF NOT EXISTS vocab_cards (
  id INTEGER PRIMARY KEY AUTOINCREMENT,
  note_id INTEGER NOT NULL,
  direction TEXT NOT NULL,
  queue TEXT NOT NULL DEFAULT 'new',
  state TEXT NOT NULL DEFAULT 'LEARNING',
  step INTEGER,
  stability REAL,
  difficulty REAL,
  due_ms INTEGER NOT NULL,
  last_review_ms INTEGER,
  reps INTEGER NOT NULL DEFAULT 0,
  lapses INTEGER NOT NULL DEFAULT 0,
  leech INTEGER NOT NULL DEFAULT 0,
  learned_day INTEGER,
  buried_until_day INTEGER,
  UNIQUE(note_id, direction)
);
CREATE INDEX IF NOT EXISTS idx_vocab_cards_queue_due ON vocab_cards(queue, due_ms);
CREATE INDEX IF NOT EXISTS idx_vocab_cards_note ON vocab_cards(note_id);

CREATE TABLE IF NOT EXISTS vocab_review_log (
  id INTEGER PRIMARY KEY AUTOINCREMENT,
  card_id INTEGER NOT NULL,
  review_ms INTEGER NOT NULL,
  rating INTEGER NOT NULL,
  kind TEXT NOT NULL,
  state_before TEXT NOT NULL,
  optimizer_state INTEGER NOT NULL,
  scheduled_ms INTEGER NOT NULL,
  elapsed_ms INTEGER NOT NULL,
  duration_ms INTEGER,
  stability_after REAL,
  difficulty_after REAL,
  prev_card_json TEXT NOT NULL
);
CREATE INDEX IF NOT EXISTS idx_vocab_log_card ON vocab_review_log(card_id, review_ms);
CREATE INDEX IF NOT EXISTS idx_vocab_log_time ON vocab_review_log(review_ms);

CREATE TABLE IF NOT EXISTS vocab_sessions (
  id INTEGER PRIMARY KEY AUTOINCREMENT,
  kind TEXT NOT NULL,
  deck_id INTEGER,
  day_index INTEGER NOT NULL,
  started_ms INTEGER NOT NULL,
  finished_ms INTEGER,
  state_json TEXT NOT NULL
);
```

## 附录 C：端口字段定义（Kotlin 片段，放在拓展区 `ext/VocabPorts.kt`）

```kotlin
object VocabPorts {
    val SESSION_FINISHED = OutputPortSpec(
        portId = "session_finished",
        displayName = "会话完成",
        description = "一次学习或复习会话结束时发出",
        fields = listOf(
            PortFieldSpec("kind", "类型", PortFieldType.TEXT, required = true),
            PortFieldSpec("cards", "卡片数", PortFieldType.INT, required = true),
            PortFieldSpec("again_count", "重来次数", PortFieldType.INT),
            PortFieldSpec("duration_sec", "用时（秒）", PortFieldType.INT),
            PortFieldSpec("deck", "词书", PortFieldType.TEXT),
        ),
    )
    val ADD_CARD = InputPortSpec(
        portId = "add_card",
        displayName = "添加生词",
        description = "其他模块把一个生词投递到指定词书（默认「收件箱」）",
        fields = listOf(
            PortFieldSpec("word", "单词", PortFieldType.TEXT, required = true),
            PortFieldSpec("meaning", "释义", PortFieldType.TEXT),
            PortFieldSpec("reading", "读音", PortFieldType.TEXT),
            PortFieldSpec("example", "例句", PortFieldType.TEXT),
            PortFieldSpec("deck", "词书", PortFieldType.TEXT, defaultValue = PipeValue.Text("收件箱")),
            PortFieldSpec("tags", "标签", PortFieldType.TEXT),
        ),
    )
    // card_learned / daily_goal_reached / streak_updated / leech_detected / add_cards_text / adjust_daily_quota 同理
}
```

## 附录 D：导出样例

**Anki 文本（Basic）**

```
#separator:tab
#html:true
#notetype:Basic
#deck:日语N2核心词
#guid column:1
#tags column:4
#columns:guid	Front	Back	Tags
kira_7d3f…	勉強 [べんきょう]	学习<br>毎日日本語を勉強します。	n2 verb
```

**复习日志 CSV（fsrs-optimizer）**

```
card_id,review_time,review_rating,review_state,review_duration
1024,1764300000000,3,0,5200
1024,1764480000000,3,2,3100
```

## 附录 E：交付物内如何复跑验证

```bash
# 0.（v0.2）一键验证：编译 plugin-api → -Werror 编译插件（含 Compose 页面）→ 运行 68 项测试
#    需要 JDK 17、kotlinc 2.4.21、kotlin-compose-compiler-plugin-2.4.21.jar（非 embeddable）、
#    JUnit / coroutines / okio / sqlite-jdbc / slf4j jar，以及 CMP material3-desktop 及传递依赖；细节见脚本头部注释。
PLUGIN_API_SRC=<sky-app/plugin-api/src/main/kotlin> TOOLS=<jar 目录> COMPOSE_LIBS=<compose jar 目录> \
  ./research/jvm-verification/run.sh
#    预期输出末尾：OK (68 tests)

# 1. 重新生成一致性向量（需要 Python 3.11 + py-fsrs）
python3 -m venv venv && ./venv/bin/pip install fsrs
./venv/bin/python research/gen_fsrs_vectors.py
./venv/bin/python research/vectors_to_kotlin.py research/fsrs_conformance_fsrs6.json \
  plugin-vocab/src/test/kotlin/dev/planetarium/sky/plugin/vocab/fsrs/FsrsConformanceVectors.kt

# 2. 纯 Kotlin 层编译 + 测试（任意有 kotlinc 与 JUnit4 jar 的机器；本交付在 kotlinc 2.4.21 / JDK 17 下得到 OK (41 tests)）
kotlinc -Werror -jvm-target 17 -cp junit-4.13.2.jar -d out \
  plugin-vocab/src/main/kotlin/dev/planetarium/sky/plugin/vocab/{fsrs,session,compat,util,data}/*.kt \
  plugin-vocab/src/test/kotlin/dev/planetarium/sky/plugin/vocab/{fsrs,session,compat,util}/*.kt
java -cp out:junit-4.13.2.jar:hamcrest-core-1.3.jar:kotlin-stdlib.jar org.junit.runner.JUnitCore \
  dev.planetarium.sky.plugin.vocab.fsrs.FsrsSchedulerConformanceTest \
  dev.planetarium.sky.plugin.vocab.util.MiniJsonTest \
  dev.planetarium.sky.plugin.vocab.session.DayIndexTest \
  dev.planetarium.sky.plugin.vocab.session.LearnSessionEngineTest \
  dev.planetarium.sky.plugin.vocab.session.ReviewQueueBuilderTest \
  dev.planetarium.sky.plugin.vocab.compat.AnkiTextCodecTest \
  dev.planetarium.sky.plugin.vocab.compat.OptimizerRevlogCsvTest

# 3. 在 kira 仓库内（需要 Android SDK）
cp -r plugin-vocab sky-app/plugins/
cd sky-app && ./gradlew :plugins:plugin-vocab:testDebugUnitTest \
  :plugins:plugin-vocab:checkPluginManifestPermissions :plugins:plugin-vocab:checkDebugPluginForbiddenApis
```
