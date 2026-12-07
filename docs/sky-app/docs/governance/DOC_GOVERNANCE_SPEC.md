---
doc_id: KIRA-GOV-SPEC
title: kira 文档治理与防篡改规范（SSOT & Anti-Drift Standard）
status: As-Built
owner_scope: governance
normative: true
last_verified: 2026-12-07
baseline_ref: sky-app@5d9097d+20261207-worktree
---

# kira 文档治理与防篡改规范（SSOT & Anti-Drift Standard）

## 1. 背景与根治目标

在 2026-11-20 至 2026-12-07 的多会话迭代中，`kira`（原名 `Planetarium Sky` / `星空`）曾出现五类严重的文档治理事故：
1. **整包回滚静默抹除（Silent Overwrite Regression）**：例如 2026-12-06 18:54 用早期 `0.8.0` 归档覆盖工作树，导致 `PLAN.md` 从 `55,593 B` 静默退回 `55,348 B`（丢掉 `.skypkg` 非目标修订与 `D-04 [进行中]`），同时代码树出现分裂（详见 `SAF_PICKER_FIX_20261206.md` 与 `REBUILD_NOTES_20261206.md`）。
2. **同名文档跨分支截断失真**：`PLUGIN_DEV_GUIDE.md` 从 M6 完整版 `36,941 B` 在 `0.8.0` 被重写缩水至 `11,506 B`（丢失 69% 代码配方，且把即将隔离的 `VariableService` 写成推荐耦合方式）。
3. **五套里程碑与两套决策编号撞车**：5 个不同维度的计划全部使用裸 `M0–M6` / `M1–M5`，且 `PLAN.md` 的 `D-01..D-06` 与重构计划的 `D1–D6` 重名，极易引发 AI 误判。
4. **未合入提案与真实代码混写**：部分规划文档把尚在提案或部分落地的架构写成定局，而未标注哪些已在当前工作树生效、哪些待合入。
5. **根目录与 `docs/` 散落一次性排障日志**：如 `TASK2_*`、`REBUILD_NOTES_*`、`VOCAB_MAIN_TICKET_HTML.md` 散落在仓库内外，导致接手 Agent 盲读近 100 KB 上下文后遗漏核心红线（如漏写 `@Stable` / `remember` 或误杀 JVM）。

本规范通过**唯一权威源（SSOT）分层目录 + 强制 YAML 元数据头 + 生命周期四态标签 + 全局唯一命名空间 + `scripts/check_docs_governance.py` 自动化门禁**彻底终结上述混乱。

---

## 2. 目录拓扑与唯一权威源（SSOT）边界

仓库内所有文档必须且只能存放在以下受控位置；**严禁**在仓库根目录新增除 `AGENTS.md`（及可选简短 `README.md`）以外的任何 `.md` / `.txt` / `.html` 文件：

```text
sky-app/
├── AGENTS.md                              # [Tier-0 唯一入口] ≤ 4096 B！硬红线 + 按角色最小阅读路由
├── scripts/
│   └── check_docs_governance.py           # [自动化门禁] 校验体积、YAML 头、状态标签、死链、孤儿文件、撞车编号
└── docs/
    ├── 00_INDEX.md                        # [全局注册表] 所有活跃文档的唯一登记簿（未登记 = 孤儿文件 = 报错）
    ├── governance/
    │   └── DOC_GOVERNANCE_SPEC.md         # [本规范] 文档生命周期、命名空间、变更流程与门禁契约
    ├── spec/
    │   └── PLAN.md                        # [产品与系统总纲 SSOT] 唯一需求基线与 DEF-01..06 延后项总表
    ├── arch/                              # [内核/壳层/安全架构权威参考，仅核心维护会话读取]
    │   ├── KERNEL_AND_RUNTIME.md          # 微内核、7态状态机、生命周期、内存回收、管道 v1 vs v2
    │   ├── SHELL_AND_RENDERING.md         # 星空主壳层、受限 HTML 槽位 vs 零信任 srcdoc 卡片沙箱、主题与档位
    │   └── SECURITY_AND_SANDBOX.md        # 离线红线、SQLCipher 4 + Tink AEAD、SAF 桥、.skypkg 校验与 TOFU
    ├── plugin/                            # [插件开发分层套件，专为 AI 最小上下文窗口裁剪]
    │   ├── PLUGIN_CONTRACT.md             # [插件必读 1] 契约面、生命周期、Compose 稳定性与禁令清单
    │   ├── PLUGIN_RECIPES.md              # [插件必读 2] 标准代码配方（存储/管道/调度/通知/SAF/单测）
    │   ├── CATALOG.md                     # [按需查阅] :default-assets 系统公共图标/插画/Lottie 目录
    │   ├── EXTERNAL_SKYPKG_SPEC.md        # [按需查阅] .skypkg 包格式、打包脚本、资产解包与签名演进
    │   ├── VOCAB_PLUGIN_SPEC.md           # [业务插件规范] 词卡插件 FSRS-6、三代 .apkg 读写、本体/拓展隔离与卡面演进
    │   └── AUDIO_AND_VOICE_SPEC.md        # [能力与插件规范] D-04 Media3 宿主音频、加密流式播放与语音模块演进
    ├── ops/                               # [构建、安装、发版与真机兼容手册]
    │   ├── BUILD_AND_VERIFY.md            # 单 JVM 内存预算、Windows/Linux 构建命令与全量门禁清单
    │   ├── INSTALL_AND_UPGRADE.md         # APK 签名一致性升级铁律 + .skypkg 外部包导入/删除指南
    │   ├── RELEASE_RUNBOOK.md             # 离线密钥初始化、发版检查单与产物核验流程
    │   └── DEVICE_COMPAT_MATRIX.md        # HUAWEI OCE-AN10 (HarmonyOS 4.2) 等真机实测与 WebView/ICU 红线
    ├── adr/                               # [架构决策记录，不可变追加式，每次重大转向新增一篇]
    │   ├── ADR-001-app-rename-and-bootstrap-relocation.md
    │   ├── ADR-002-plugin-uninstalled-state-and-control-ledger.md
    │   ├── ADR-003-inter-plugin-decoupling-and-event-pipe-v2.md
    │   ├── ADR-004-saf-document-bridge-and-trim-memory-policy.md
    │   ├── ADR-005-card-rendering-zero-trust-srcdoc-sandbox.md
    │   ├── ADR-006-external-skypkg-loader-and-ed25519-tofu.md
    │   ├── ADR-007-single-jvm-in-process-kotlin-build-budget.md
    │   └── ADR-008-audio-capability-vs-deprecated-voice-plugin.md
    └── handoff/                           # [唯一运行态交接槽位]
        └── CURRENT_STATE_20261207.md      # 当前工作树状态、未决拍板项与下一步清单（新交接覆盖更新并归档旧快照）
```

> **一次性排障报告与历史提案去向**：任何单次 Bug 修复或阶段提案不再单独新建散装 `.md`；其**长期约束**必须并入对应的 `arch/`、`plugin/`、`ops/` 权威文档，其**架构取舍**记入 `adr/ADR-xxx.md`，其**当期交接状态**更新到唯一的 `handoff/CURRENT_STATE_*.md`。

---

## 3. 强制 YAML Frontmatter 元数据规范

`sky-app/` 下每一份受控 Markdown 文档（含 `AGENTS.md`）文件首行必须是以 `---` 包裹的标准 YAML 元数据头，包含以下 7 个必填字段：

```yaml
---
doc_id: KIRA-ARCH-KERNEL
title: 微内核、插件状态机与跨模块管道架构
status: Mixed
owner_scope: arch
normative: true
last_verified: 2026-12-07
baseline_ref: sky-app@5d9097d+20261207-worktree
---
```

### 字段取值约束（由 `check_docs_governance.py` 强制校验）
- `doc_id`：全局唯一大写标识，正则 `^KIRA-(ROOT|INDEX|GOV|SPEC|ARCH|PLUGIN|OPS|ADR|HANDOFF|AUDIT)-[A-Z0-9_-]+$`。
- `title`：非空文档标题。
- `status`：枚举值，仅限以下五种之一：
  - `As-Built`：全文描述 100% 对应当前工作树已生效代码。
  - `Approved-Target`：全文属于用户已拍板但尚未全量合入的架构目标或独立 ADR。
  - `Mixed`：文档同时包含 `[As-Built]` 现行基线与 `[Approved-Target]` / `[Deferred]` 章节（必须在对应章节标题显式标注状态标签！）。
  - `Deferred`：受 `PLAN.md` 延后登记表约束的预留设计。
  - `Superseded`：已被新方案取代的历史归档文档（必须额外提供 `superseded_by: <doc_id>` 字段）。
- `owner_scope`：`root | index | governance | spec | arch | plugin | ops | adr | handoff | audit`。
- `normative`：`true | false`（是否为工程强约束规范）。
- `last_verified`：`YYYY-MM-DD` 日期格式。
- `baseline_ref`：所对齐的代码提交或工作树快照标识。

---

## 4. 双轨诚实标注规范（严禁混淆“已实现”与“待合入”）

凡 `status: Mixed` 的权威文档，在涉及演进差异的小节标题或核心表格中**必须**使用以下四种标准方括号标签之一：

1. **`[As-Built]`（当前生效）**：已在 `2026-12-06/07` 工作树落地并通过编译/测试的真实代码行为。插件和日常修复会话**只能**调用 `[As-Built]` 接口。
2. **`[Approved-Target]`（已拍板·待合入）**：已在 `KIRA_MASTER_REFACTOR_PLAN`、`CARD_SANDBOX_ZERO_TRUST` 或 `SKYPKG_VOCAB_EXTERNALIZATION_PLAN` 中明确方向、但尚未全量合入工作树或尚有细节待签字的目标设计。**严禁**在未执行合入任务前假定这些类/字段已存在。
3. **`[Deferred: D-0x]`（显式延后预留）**：受 `:app` 中 `DeferredRegistryTest` 与 `./gradlew deferredReport` 双向锁定的预留项（代码保留 `@Deferred("D-0x")` 注解，在真机/全链路闭环前严禁擅自改成 `[已完成]`）。
4. **`[Superseded]`（已废弃/被取代）**：历史版本曾采用或提议、现已明确废弃的做法（仅在演进说明或防踩坑警告中提及，严禁新代码仿照）。

---

## 5. 全局编号命名空间消歧表（终结 `M*` 与 `D*` 撞车）

即日起，所有文档、提交说明与交接记录**严禁再裸写无前缀的 `M0–M6` 或裸 `D1–D6`**，必须使用以下带命名空间前缀的规范编号：

| 命名空间前缀 | 适用域 | 映射原历史编号 | 示例与当前真实状态 |
|---|---|---|---|
| **`FW-M0` .. `FW-M6`** | 微内核与壳层基础框架里程碑（2026-11-20 ~ 11-28） | `PLAN.md` §13 的 `M0–M6` | `FW-M0`..`FW-M6` 全部 `[As-Built]`（对应 `v0.1.0` ~ `v0.7.0-m6`） |
| **`VAR-M0` .. `VAR-M5`** | 变量与连线引擎早期迭代里程碑（2026-11-28 ~ 11-30） | `kira debug测试包 1017` 的 `M0–M5` | 产出 `VariableService` + `plugin-connections`（后续由 `REF-P1` 演进重构） |
| **`PERF-M0` .. `PERF-M6`** | 壳层与 Compose 13 补丁性能整治（2026-12-01） | `kira_重构与性能优化计划_v1.md` 的 `M0–M6` | `0001..0013` 性能补丁序列（含 `@Stable PluginContext`、`liveGeneration` 等） |
| **`PKG-M1` .. `PKG-M5`** | 外部 `.skypkg` 插件加载器里程碑（2026-12-05 ~ 12-07） | `PLUGIN_IMPORT_PLAN.md` 的 `M1–M5` | `PKG-M1..M4` 加载/SAF/TOFU 已在 `plugin-loader` 落地；`PKG-EXT-P1..P4` 外置化推进中 |
| **`REF-P0` .. `REF-P4`** | 主干解耦与零拷贝媒体重构阶段（2026-12-06 拍板） | `KIRA_MASTER_REFACTOR_PLAN.md` 的 `Phase 0–4` | 部分底层契约（`Pipeline.kt` v2 / `BlobContracts.kt` / `plugin-audio`）已在工作树就位，整体验收属 `[Approved-Target]` |
| **`D-01` .. `D-06`** | `PLAN.md` §2 未完工/预留契约登记项（**与代码 `@Deferred` 绑定**） | `PLAN.md` 的 `D-01..D-06` | **保持原名 `D-01..D-06`**（因 `DeferredRegistryTest` 强校验源码字符串！） |
| **`DEC-01` .. `DEC-06`** | 主干重构核心架构拍板项 | `KIRA_MASTER_REFACTOR_PLAN.md` 的 `D1–D6` | 原 `D1–D6` 统一改称 `DEC-01..DEC-06`，彻底消除与 `D-01..D-06` 的混淆 |

---

## 6. Agent 分层最小上下文预算（Tiered Minimal Context Budget）

为保护中小型模型与长任务的注意力精度，强制执行以下文件体积与阅读预算上限：

| 文档层级 | 目标文件 | 硬性字节上限 | 约束目的 |
|---|---|---|---|
| **Tier-0 入口** | `sky-app/AGENTS.md` | **≤ 4,096 B (4 KB)** | 任何会话首轮加载不超 ~1,200 tokens，8 条红线 100% 入脑 |
| **Tier-1 路由表** | `docs/00_INDEX.md` | **≤ 8,192 B (8 KB)** | 30 秒内定位唯一权威文档，杜绝全目录扫描 |
| **Tier-1 插件契约** | `docs/plugin/PLUGIN_CONTRACT.md` | **≤ 14,336 B (14 KB)** | 插件会话单文件掌握全部 API、Compose 稳定性与禁令 |
| **Tier-1 插件配方** | `docs/plugin/PLUGIN_RECIPES.md` | **≤ 18,432 B (18 KB)** | 即拷即用的标准模式，无需翻阅 `:kernel` 源码 |

---

## 7. 文档变更防回滚工作流与门禁命令

1. **先查后改，严禁整包覆盖**：任何跨机器或跨会话同步代码/文档前，必须运行 `git status` 与 `git diff`；**严禁**将旧 zip 解压直接覆盖工作目录（历史事故：`2026-12-06 18:54` 覆盖导致 15+ 核心文件回退）。
2. **契约联动更新原则**：
   - 修改 `:plugin-api` 公开接口 → 同次提交必须同步更新 `docs/plugin/PLUGIN_CONTRACT.md`（及必要时的 `PLUGIN_RECIPES.md`）。
   - 修改 `D-01..D-06` 状态 → 同次提交必须同步更新 `docs/spec/PLAN.md` §2 并通过 `./gradlew deferredReport`。
   - 拍板新的全局架构转向 → 新增 `docs/adr/ADR-00X-*.md` 并在 `docs/00_INDEX.md` 注册。
3. **提交前必跑治理门禁**：
   ```bash
   python3 scripts/check_docs_governance.py
   ```
   该脚本自动执行 7 项硬检查：`AGENTS.md` ≤ 4 KB 预算、全量受控文档 YAML 头完整性、`status` 合法枚举、`00_INDEX.md` 双向覆盖率（零孤儿文档、零死索引）、Markdown 相对链接存在性、禁用裸里程碑歧义写法检测，返回码为 `0` 方可交付。
