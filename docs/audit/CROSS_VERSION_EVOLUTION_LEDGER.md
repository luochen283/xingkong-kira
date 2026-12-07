---
doc_id: KIRA-AUDIT-LEDGER
title: kira 全网盘跨历史版本文档演进轨迹与冲突清算总账
status: As-Built
owner_scope: audit
normative: false
last_verified: 2026-12-07
baseline_ref: sky-app@5d9097d+20261207-worktree
---

# `kira`（原 `星空 / Planetarium Sky`）跨历史版本文档演进与冲突清算总账

> **审计基准与范围**：本账本于 `2026-12-07` 对 Google Drive 内所有与 `kira` / `Planetarium Sky` 相关的活跃目录、归档目录与废弃测试分支进行了全量枚举、下载与逐行 `diff -u` 比对（已显式排除网盘中完全无关的 Python 仓库 `KiraAI`）。
> **涵盖目录源**：
> 1. `星空（已归档）`：`M0`、`M1`、`M2`、`M3`、`M4`（`v0.5.1` / `v0.5.2`）、`M5`、`M6`、`v0.7.1`、`v0.7.2`
> 2. `kira debug测试包 1017`：变量/连线测试分支（`m1test`、`m2` 等）
> 3. `workspace`（`kira-handoff-20261206` 交接树）
> 4. `workspace (1)`（`2026-12-07` 最新主工作树，含 `_handoff`、`google_drive (1)`、`skypkg-out`、根目录全部提案与排障报告）

---

## 一、 核心基线文档跨代逐版修改详情（Line-by-Line Diff Lineage）

### 1.1 `PLAN.md`（及前身 `星空.md`）—— 四代演进 + 一次致命静默回滚事故

| 代次 | 典型路径与时间 | 精确字节数 | 相较上一代的精确修改内容 | 发现的历史冲突 / 隐患 |
|---|---|---|---|---|
| **Gen-1** | `星空.md`（2026-11-20 初稿） | `53,630 B` | 确立微内核 + 编译期插件总纲；`M0–M6` 全部 `[未开始]`；`D-01..D-06` 登记表建立；第 7 节要求使用 `WebView.enableSlowWholeDocumentDraw()` 捕获快照。 | `enableSlowWholeDocumentDraw()` 在高分屏鸿蒙真机导致光栅化性能雪崩（后在 Gen-2 废止）。 |
| **Gen-2** | `星空（已归档）/M1~M3/.../PLAN.md`（2026-11-21 ~ 11-22） | `54,489 B` | 1. `M0–M3` 状态更新为 `[已完成]`；<br>2. 冷备恢复锁定 SQLCipher 原生 `sqlcipher_export`；<br>3. 经 `HUAWEI Mate 40 Pro (OCE-AN10)` 真机实测，**明令废除并禁止** `enableSlowWholeDocumentDraw()`，确立壳层 `WebViewAssetLoader` + 窄 `WebMessageListener` 融合方案。 | 此时应用仍叫「星空 / 星空票券」，`SkyKernelBootstrap` 仍在 `:kernel` 中。 |
| **Gen-3** | `v0.7.1 ~ v0.8.0` 及 `workspace (1)/sky-app/docs/PLAN.md`（2026-11-28 ~ 12-01） | `55,348 B` | 1. `M4–M6` 更新为 `[已完成]`；<br>2. 第 13 节追加 `v0.7.1` 决策：正式定名 **`kira`**、`SkyKernelBootstrap` 迁入 `:app`、引入第 7 态 `PluginState.UNINSTALLED` 与显式连线管道 `KernelPipelineBroker`；<br>3. 第 1 节非目标仍写死「不做第三方插件、不做运行时动态加载代码」；第 2 节 `D-04` 仍为 `[预留]`。 | 与 12-05 已落地的 `:plugin-loader` (`.skypkg`) 及 12-06 合入的 Media3 音频形成直接正面冲突！ |
| **Gen-4** | `workspace (1)/_handoff/.../PLAN.md`（2026-12-06 03:13 UTC） | `55,593 B` | 1. **第 1 节非目标修订**（2026-12-05 用户批准）：将原「第三方插件、运行时动态加载代码」替换为允许外部插件以 `.skypkg`（原生 dex，重启加载）由用户放置/导入（指向 `PLUGIN_IMPORT_PLAN.md`）；<br>2. **第 2 节登记表修订**：`D-04` 音频播放由 `[预留]` 更新为 `[进行中]`（注：下方 `### D-04` 小标题漏改仍残留 `[预留]` 字样）。 | **🚨 重大静默覆盖回退事故**：2026-12-06 18:54 用户/会话用早期 `0.8.0` 文件覆盖工作树时，`workspace (1)/sky-app/docs/PLAN.md` 被静默回退回了 Gen-3（`55,348 B`），导致上述两条关键修订在主目录丢失！**现已在治理版 `docs/spec/PLAN.md` (`60,266 B`) 100% 恢复并补齐 `### D-04 [进行中]` 与 §14 增量修订表。** |

---

### 1.2 `PLUGIN_DEV_GUIDE.md` —— 三代剧烈摇摆与 69% 内容截断事故

| 代次 | 典型路径 | 精确字节数 | 修改轨迹与核心差异 | 冲突清算与治理处置 |
|---|---|---|---|---|
| **Gen-1** | `M1` 早期骨架 | `2,774 B` | 仅有最简 `register()` 与 `Plugin` 接口示意。 | 已被完整版取代。 |
| **Gen-2** | `M6` 验收定稿版 & `workspace/sky-app/docs/PLUGIN_DEV_GUIDE.md` | `36,941 B` | 完整 11 章百科全书式指南：含 `newPlugin`、`kernelPlugin {}` 全部字段、`kv/storage/database`、`migrateData`、`PermissionGrantState` 四态处理、后台 Checkpoint 幂等、`FakePluginContext` 单测与 12 类构建报错排查表。 | 信息极其完整，但 (1) 尚未包含 12-06 新增的 `documents` SAF 桥、Event-Pipe v2 `BlobRef` 与 `@Stable` 规则；(2) 单文件 37 KB 对小上下文模型偏重。 |
| **Gen-3** | `workspace (1)/sky-app/docs/PLUGIN_DEV_GUIDE.md`（`v0.8.0` 改写版） | `11,506 B` | **体积暴跌 69%**：删掉了大量标准代码模板与报错对照表，反而大篇幅引导插件使用 `VariableService` 与旧管道耦合，且仍写着「只做编译期插件，禁止外部包」。 | **双重过时冲突**：既丢失了宝贵的权限/迁移/单测代码配方，又错误推广了已在 `KIRA_MASTER_REFACTOR_PLAN` 拍板隔离的 `VariableService`！<br>**✅ 治理处置**：拆分为精悍契约 [`PLUGIN_CONTRACT.md`](../sky-app/docs/plugin/PLUGIN_CONTRACT.md) + 完整现代配方库 [`PLUGIN_RECIPES.md`](../sky-app/docs/plugin/PLUGIN_RECIPES.md)，恢复全部精华模板并升级至 Event-Pipe v2 / SAF / Media3。 |

---

### 1.3 `AGENTS.md` —— 从极简到臃肿导致注意力稀释

| 代次 | 字节数 | 历史变化与问题 | 治理处置 |
|---|---|---|---|
| **Gen-1 (`M1`)** | `1,102 B` | 仅 5 条基础规则，缺少构建内存与真机红线。 | — |
| **Gen-2 (`v0.7.1 ~ v0.8.0`)** | `8,249 B` | 1. 要求每次开工前强制通读 `PLAN.md` + `PLUGIN_DEV_GUIDE.md` 等总计 **97.6 KB** 文档，导致模型上下文被稀释，实测多次漏写 Compose `remember` / `@Stable` 或写错 ICU 正则；<br>2. 含有危险进程清理习惯（曾引发 `pgrep -f java | xargs kill` 误杀宿主 JVM 与 `ReservedCodeCacheSize=64m` Lint 崩溃）。 | **✅ 治理处置**：重写根目录 [`AGENTS.md`](../sky-app/AGENTS.md) 严格控制在 **`≤ 4 KB`**，只放「按角色最小阅读路由表 + 8 条不可违背硬红线」，彻底根除盲读与误杀。 |

---

### 1.4 `INSTALL.md` 与 `BUILD_MEMORY.md` —— 分裂与命名遗留

| 原文档 | 字节数与分布 | 发现的历史缺陷 | 治理处置 |
|---|---|---|---|
| `docs/INSTALL.md` | `4,430 B` (`M0~M6`) → `4,823 B` (`0.8.0`) | `0.8.0` 虽补充了签名一致性与 `plugin_control_state` 升级提示，但正文中仍遗留未改干净的旧应用名 **「星空票券」**，且完全未提 `.skypkg` 外部包安装。 | 合并入 [`ops/INSTALL_AND_UPGRADE.md`](../sky-app/docs/ops/INSTALL_AND_UPGRADE.md)，统一正名为 `kira`。 |
| `plugins/plugin-vocab/INSTALL.md` | `4,462 B` | 单独放在插件子目录说明 `.skypkg` 导入与早期开发环境限制，与主 `INSTALL.md` 割裂。 | 合并入 [`ops/INSTALL_AND_UPGRADE.md`](../sky-app/docs/ops/INSTALL_AND_UPGRADE.md) §3 与 [`plugin/EXTERNAL_SKYPKG_SPEC.md`](../sky-app/docs/plugin/EXTERNAL_SKYPKG_SPEC.md)。 |
| `docs/BUILD_MEMORY.md` | `5,753 B`（仅在 `workspace/docs` 存在，`workspace (1)/docs` 曾缺失后又在 19:2x 补回） | 核心的单 JVM `in-process` 与 `ReservedCodeCacheSize >= 160m` 救命经验未同步进旧 `AGENTS.md`，导致不同会话反复重蹈 OOM 覆辙。 | 核心红线写入 `AGENTS.md` 第 6 条，完整原理与分档命令固化入 [`ops/BUILD_AND_VERIFY.md`](../sky-app/docs/ops/BUILD_AND_VERIFY.md) 与 [`ADR-007`](../sky-app/docs/adr/ADR-007-single-jvm-in-process-kotlin-build-budget.md)。 |

---

## 二、 业务插件、重构计划与排障文档的跨版本冲突总表

### 2.1 词卡（`plugin-vocab`）与卡片渲染四套方案演进清算

| 历史文档 | 大小 / 日期 | 历史主张 | 当前裁定状态 | 冲突点说明 |
|---|---|---|---|---|
| `VOCAB_PLUGIN_PLAN.md` (`v0.1` → `v0.2` → `v0.11`) | `54,776 B` → `63,920 B` → `114,733 B` | 逐步叠加 FSRS-6、旧/新 Zstd `.apkg` 导入、每日提醒、手势/拼写、`.apkg` 导出；早期写依赖 `plugin-voice` 发音与 `VariableService` 记账。 | 核心算法/存储 `[As-Built]`；发音与变量章节已演进 | 114 KB 巨型累加上下文包含大量已完成过程草稿；发音已改走宿主 Media3 + `plugin-audio`，变量解耦见 `ADR-003`。统一提炼为 [`VOCAB_PLUGIN_SPEC.md`](../sky-app/docs/plugin/VOCAB_PLUGIN_SPEC.md)。 |
| `VOCAB_FRONTEND_REDESIGN.md` | 2026-12-05 评审草案 | 提议重写词卡全套前端并新增粗粒度 `PluginCardHtmlHost`。 | **`[Superseded]` 已废弃** | 易被后续 Agent 误认为待照搬规范；实际上主票部分已由下方零 JS 方案实现，卡片部分已被零信任双跳沙箱取代。 |
| `VOCAB_MAIN_TICKET_HTML.md` | `10,665 B`（2026-12-06 15:55） | 主票采用零 JS `HtmlMode.Live` + 底部透明 Compose 双按钮（高 `92` / 左右 `14` / 间距 `10`），并顺带修复 `TRIM_MEMORY_UI_HIDDEN(20)` 与 ICU 裸 `}}` 崩溃。 | **`[As-Built]` 已上线** | 混杂了内核内存修复、ICU 正则修复与主票 UI 三件不同层级的修改，现已按职责分别归档入 `KERNEL_AND_RUNTIME.md`、`DEVICE_COMPAT_MATRIX.md` 与 `VOCAB_PLUGIN_SPEC.md`。 |
| `CARD_RENDER_SANDBOX_PROPOSAL.md` | `6,480 B`（2026-12-06 22:41） | 初版单层 WebView `HtmlSource.Inline` + 明文 `kira://rate?ease=3` 拦截提案。 | **`[Superseded]` 已被零信任版取代** | 单层 WebView 存在插件资产同源泄露与牌组脚本伪造评分 URL 风险。 |
| `CARD_SANDBOX_ZERO_TRUST.md` | `21,103 B`（2026-12-07 08:23） | 升级为 `_host.html` + `<iframe sandbox="allow-scripts" srcdoc>` 不透明源 + 32B 随机 Nonce 双跳 `kira://` 零信任架构。 | **`[Approved-Target]` 待最终签字合入** | 当前最优定稿方案，已固化入 [`SHELL_AND_RENDERING.md`](../sky-app/docs/arch/SHELL_AND_RENDERING.md) §4 与 [`ADR-005`](../sky-app/docs/adr/ADR-005-card-rendering-zero-trust-srcdoc-sandbox.md)。 |

---

### 2.2 音频、变量框架与主干重构系列文档演进清算

| 历史文档 | 大小 / 日期 | 历史主张与跨版冲突 | 当前裁定状态与归宿 |
|---|---|---|---|
| `VOICE_PLUGIN_PLAN_v0.4.md` | `26,985 B`（11-30） | 用 Base64 字符串把音频塞进文本管道发给 `plugin-voice` 插件播放。 | **`[Superseded]` 正式废弃**（Base64 击穿管道上限且未连线无声；由 [`AUDIO_AND_VOICE_SPEC.md`](../sky-app/docs/plugin/AUDIO_AND_VOICE_SPEC.md) 与 [`ADR-008`](../sky-app/docs/adr/ADR-008-audio-capability-vs-deprecated-voice-plugin.md) 取代）。 |
| `HOST_PROPOSAL_README.md` | `15,585 B`（12-05） | 宿主接入提案：A. `D-04` Media3 `AudioPlayer` 阶段 1；B. `PluginContext.documents` SAF 文档桥。 | **`[As-Built]` 已合入主工作树**（契约与实现均已在 `workspace (1)/sky-app` 编译通过）。 |
| `FRAMEWORK_WRAPUP_AND_OPENNESS.md` & `VARIABLE_FRAMEWORK_PLAN.md` | `v0.7.1`（11-28） | 引入 `UNINSTALLED` 态、早期 `PluginPipeEndpoint` v1（4096 字符限制）与内置 `:plugins:plugin-variables`。 | 框架开放性机制 `[As-Built]`；但早期 `VariableService` 侵入 `:plugin-api` 的做法已被下方重构计划修正。 |
| `kira_插件开发套件_重构分析.md` & `kira_重构与性能优化计划_v1.md` | `23,775 B` & `31,235 B`（12-01） | 诊断 97 KB 文档负担与 13 个性能补丁（`PERF-M0..M6`，含 `@Stable PluginContext`、`PluginWebViewPool.liveGeneration` 等）。 | 关键性能补丁已 `[As-Built]`；文档分层思想已在本治理套件彻底实现。 |
| `KIRA_MASTER_REFACTOR_PLAN.md` | `55,250 B`（12-06） | 拍板 `Phase 0–4`（现规范化为 `REF-P0..P4`）与 `D1–D6`（现规范化为 `DEC-01..06`）：隔离 `VariableService`、升级 Event-Pipe v2 (`STATE_SIGNAL` + `ScopedBlobBroker`)、内置无头 `plugin-audio`。 | **`Mixed`**：其中 `Pipeline.kt` v2、`BlobContracts.kt`、`plugin-audio` 已在工作树 `[As-Built]`；移除 `:plugin-api/VariableService.kt` 等清理尾项列为 `[Approved-Target]`（见 [`ADR-003`](../sky-app/docs/adr/ADR-003-inter-plugin-decoupling-and-event-pipe-v2.md)）。 |
| `SAF_PICKER_FIX_20261206.md` & `REBUILD_NOTES_20261206.md` | `21,217 B` & `5,199 B`（12-06 晚） | 完整记录了 12-06 18:54 旧包覆盖导致 `Pipeline.kt` / `PluginContext.kt` / `DeferredContracts.kt` / `libs.versions.toml` 回退报错，以及 19:2x 逐项恢复至 `HEAD` 并保留新增模块的抢救全过程。 | 抢救结果已在 `workspace (1)/sky-app` 生效；防覆盖红线已写入 `DOC_GOVERNANCE_SPEC.md`，当前双工作树差异已记入 [`CURRENT_STATE_20261207.md`](../sky-app/docs/handoff/CURRENT_STATE_20261207.md)。 |
| `PLUGIN_IMPORT_PLAN.md` & `SKYPKG_VOCAB_EXTERNALIZATION_PLAN.md` | `12-05` & `10,861 B`（12-07） | 前者落地 `:plugin-loader`；后者实测 `build-skypkg.ps1` 并查出「安全模式漏挂外部包」「`KernelAssetService` 无外部资产根」「`SkypkgVerifier` 仅比对自报字符串未做公钥验签」三大关键缺口。 | 统一整合进 [`EXTERNAL_SKYPKG_SPEC.md`](../sky-app/docs/plugin/EXTERNAL_SKYPKG_SPEC.md) 与 [`ADR-006`](../sky-app/docs/adr/ADR-006-external-skypkg-loader-and-ed25519-tofu.md)。 |

---

## 三、 历史五大编号撞车体系对照索引（Governance Namespace Mapping）

为方便查阅历史归档包日志或提交记录，下表给出旧编号与新受控命名空间的精确映射：

1. **旧 `PLAN.md` `M0–M6`（2026-11-20 ~ 11-28）** ➔ 现统一称 **`FW-M0` .. `FW-M6`**（基础框架里程碑；注：`FW-M4 v0.5.1` 曾短暂加入演示模块 `plugin-pomodoro` 与 `plugin-asset_lab`，在 `v0.5.2` 已正式删除）。
2. **旧 `kira debug测试包 1017` `M0–M5`（2026-11-28 ~ 11-30）** ➔ 现统一称 **`VAR-M0` .. `VAR-M5`**（早期变量与连线调试迭代）。
3. **旧 `kira_重构与性能优化计划_v1` `M0–M6`（2026-12-01）** ➔ 现统一称 **`PERF-M0` .. `PERF-M6`**（`0001..0013` 性能补丁序列）。
4. **旧 `PLUGIN_IMPORT_PLAN` `M1–M5`（2026-12-05 ~ 12-07）** ➔ 现统一称 **`PKG-M1` .. `PKG-M5`**（及外置化分期 `PKG-EXT-P1..P4`）。
5. **旧 `KIRA_MASTER_REFACTOR_PLAN` `Phase 0–4` & `D1–D6`（2026-12-06）** ➔ 现统一称 **`REF-P0` .. `REF-P4`** 与 **`DEC-01` .. `DEC-06`**（避免与源码 `@Deferred("D-01".."D-06")` 撞车）。
