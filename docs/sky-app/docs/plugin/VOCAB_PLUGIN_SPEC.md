---
doc_id: KIRA-PLUGIN-VOCAB
title: 词卡学习插件（plugin-vocab）架构、格式兼容与前端演进规范
status: Mixed
owner_scope: plugin
normative: true
last_verified: 2026-12-07
baseline_ref: sky-app@5d9097d+20261207-worktree
---

# 词卡学习插件（`plugin-vocab`）架构、格式兼容与前端演进规范

> **合并说明**：本文档统一收敛了 `VOCAB_PLUGIN_PLAN`（`v0.1` → `v0.2` → `v0.11`）、`plugins/plugin-vocab/{README,RELEASE_NOTES,NOTICE}.md`、`APKG_CLEANUP_FIX.md`、`VOCAB_MAIN_TICKET_HTML.md`、`VOCAB_FRONTEND_REDESIGN.md` 及 `CARD_SANDBOX_ZERO_TRUST.md`，消除多份历史计划书与补丁报告之间的版本冲突。

---

## 1. 模块身份与版本号口径消歧 `[As-Built]`

- **插件标识**：`id = "vocab"`，展示名 `「词卡学习」`，包名 `dev.planetarium.sky.plugin.vocab`。
- **版本号双口径说明（切勿混淆）**：
  - **运行时发布版本**：`VocabPlugin.VERSION = "0.8.0"`（r3 起设置 `defaultEnabled = true`，安装即在副票目录可见，支持随时停用/卸载）。
  - **历史交付迭代号**：旧文档中的 `v0.1` ~ `v0.11` 仅代表开发交付轮次（`v0.1` FSRS 核心 → `v0.4` 旧版 `.apkg` → `v0.5` Zstd 新版 `.apkg` → `v0.9` 每日提醒 → `v0.10` 手势/拼写 → `v0.11` `.apkg` 导出），与 `VocabPlugin.VERSION` 无关。
- **权限与后台声明**：`BackgroundPolicy.Deferrable` + `Permission.POST_NOTIFICATIONS`（与插件 `AndroidManifest.xml` 1:1 对齐，用于每日待复习卡片提醒）。
- **零第三方生产依赖**：FSRS-6 调度器（MIT `py-fsrs` 100 向量一致性通过）、只读/只写 SQLite B-Tree 引擎（`SqliteReader` / `SqliteWriter`）、RFC 8878 `ZstdDecoder` + `XXH64`、极简 `ProtoReader` 全部为插件内纯 Kotlin 从零实现（详见代码仓 `NOTICE.md`）；`org.xerial:sqlite-jdbc` 仅限 `testImplementation`。

---

## 2. 本体与拓展区（`ext/`）严格解耦边界 `[As-Built]`

为确保无任何其他插件时 100% 独立运行，`plugin-vocab` 强制执行机械扫描边界（`boundary_scan` 零违规）：

| 分层 | 包路径 | 允许接触的契约 | 严禁出现的引用 |
|---|---|---|---|
| **纯逻辑层** | `fsrs/`、`session/`、`compat/`、`util/` | 纯 Kotlin 不可变数据类与外部传入的 epoch 毫秒 | 严禁读系统时钟、`PluginContext` 或任何外部插件符号 |
| **数据与用例本体** | `data/`、`core/`、`ui/` | 仅 `PluginContext` 基础宿主能力（`database`、`kv`、`storage`、`documents`、`mediaStore`、`scheduler`、`notifications`）；向外仅暴露纯接口 `VocabEvents` 与 `PronunciationPlayer` | **严禁**出现 `pipes`、`PipeValue`、`VariableService` 或 `import ...ext.*` |
| **跨模块拓展区** | `ext/`（`VocabPorts`、`VocabExtension`） | 实现 `VocabEvents` / `PronunciationPlayer` 并桥接 `PluginContext.pipes`（5 个输出口 + 3 个输入口；注：旧 `VariableService` 写入将在 `REF-P1` 移除） | 未连线时全部退化为空操作 |
| **唯一装配点** | `VocabPlugin.kt` | 将 `VocabExtension` 注入 `VocabService` | — |

---

## 3. 核心业务与 `.apkg` 三代格式读写不变量 `[As-Built]`

1. **崩溃可恢复会话状态机**：`VocabService` 不依赖内存驻留保存学习/复习进度；每次翻面或评分均在单个 `context.database.inTransaction {}` 中原子更新卡片 FSRS 状态、追加复习日志并重写 `vocab_sessions.state_json` 检查点，随时杀进程重进均可无损续接。
2. **三代 Anki `.apkg` 全兼容流式导入（`ApkgReader` + `ApkgImportOps`）**：
   - 兼容 `collection.anki2`、`collection.anki21` 及当前 Anki 默认导出的 **`collection.anki21b`（Zstandard 压缩 + `WITHOUT ROWID` 表 + Protobuf 配置）**。
   - 采用两遍 ZIP 流式读取 + `PluginContext.documents.pickAndImport` 受控加密缓存，峰值内存受控。
   - **异常与取消清理铁律（`APKG_CLEANUP_FIX`）**：导入退栈清理运行在 `withContext(NonCancellable)` 的 `finally` 块中，`PluginStorage.delete()` 为 best-effort 记录日志，绝不吞掉或替换原始导入结果或 `CancellationException`。
   - **Android ICU 正则铁律**：`AnkiTextCodec.CLOZE_REGEX` 中的右花括号必须转义为 `\}\}`（严禁裸写 `}}`，否则在 Android/HarmonyOS 真机触发 `ExceptionInInitializerError: PatternSyntaxException`）。
3. **`.apkg` 导出（`ApkgWriter` + `SqliteWriter`）**：生成通过原生 SQLite `PRAGMA integrity_check` 的标准归档（含 FSRS 进度映射与词条发音文件；注：因宿主加密媒体库单向导入设计，相册配图暂不随 `.apkg` 导出，完整发音备份亦支持导出 zip）。

---

## 4. 前端界面三阶段演进状态对照 `[Mixed]`

历史上曾先后出现多份前端改造文档，其真实落地状态严格区分如下：

| 界面区域 / 方案来源 | 当前真实状态 | 技术实现与约束 |
|---|---|---|
| **A. 主票「今日词卡」面板**（源自 `VOCAB_MAIN_TICKET_HTML.md`，2026-12-06） | **`[As-Built]` 已在包内生效** | 由 `plugin-assets/html/today/{index.html,today.css}` 配合 `HtmlContent(HtmlMode.Live)` 零 JS 渲染天文观测台票面（毛玻璃透底 + `DISTANCE VERNIER` 游标）；底部双按钮由 `TodayScreen.kt` 透明 Compose 热区承载，**几何硬约束（高 `92` / 左右 `14` / 间距 `10`）CSS 与 Kotlin 必须同步修改**。空词书状态仍由 Compose 兜底。 |
| **B. 12 个副票管理与常规学习/复习页** | **`[As-Built]` 原生 Compose** | `ui/` 下 12 个 Compose 页面（词书详情、标签筛选、跨词书查重、拼写/听写、12周热力图等）全部就位。 |
| **C. `VOCAB_FRONTEND_REDESIGN.md`（早期 2026-12-05 评审稿）** | **`[Superseded]` 已被拆分取代** | 其中「主票受限 HTML 化」已由上方 A 落地；其中 §4 提议的粗粒度 `PluginCardHtmlHost` 已被更安全的零信任双跳沙箱取代，不再按原稿实施。 |
| **D. 学习/复习页渲染 `.apkg` 原生 `qfmt/afmt/css/JS` 卡片模板**（源自 `CARD_SANDBOX_ZERO_TRUST.md`，2026-12-07） | **`[Approved-Target]` 待签字合入** | 分三步推进：`L1` 解析保存 `qfmt/afmt/css` 入 `vocab_note_types`（`dataVersion 1 -> 2` 迁移）；`L2` 宿主合入 `_host.html` + `<iframe sandbox="allow-scripts" srcdoc>` 零信任双跳 `kira://` 沙箱（见 [`SHELL_AND_RENDERING.md`](../arch/SHELL_AND_RENDERING.md) §4）；`L3` 接入翻面、四档评分与发音触发。 |
| **E. 外置化为独立 `vocab-0.8.0-release.skypkg`** | **`[Approved-Target]` P1 脚本已验证，P2–P4 待合入** | 详见 [`EXTERNAL_SKYPKG_SPEC.md`](EXTERNAL_SKYPKG_SPEC.md) §4（需先合入双资产根 `AssetRoot` 与 Ed25519 验签后再从 `settings.gradle.kts` 移除内置模块）。 |
