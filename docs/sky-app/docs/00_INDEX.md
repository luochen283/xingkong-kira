---
doc_id: KIRA-INDEX-MAIN
title: kira 全局权威文档索引与按需阅读注册表（SSOT Registry）
status: As-Built
owner_scope: index
normative: true
last_verified: 2026-12-07
baseline_ref: sky-app@5d9097d+20261207-worktree
---

# kira 全局权威文档索引（SSOT Registry）

> **唯一真值原则**：本表登记了 `sky-app/` 下全部受控文档。任何未在此表登记的 `.md` 均视为违规孤儿文件（`scripts/check_docs_governance.py` 会直接拦截报错）。请先看根目录 [`../AGENTS.md`](../AGENTS.md) 确定你的任务角色，再按需打开对应文档。

## 1. 入口与治理层（Root & Governance）

| 文档 ID | 路径 | 状态 | 适用读者與职责边界 |
|---|---|---|---|
| `KIRA-ROOT-AGENTS` | [`../AGENTS.md`](../AGENTS.md) | `As-Built` | **所有会话首读（≤ 4 KB）**：角色阅读路由 + 8 条不可逾越工程红线 |
| `KIRA-INDEX-MAIN` | [`00_INDEX.md`](00_INDEX.md) | `As-Built` | **本文件**：全局 SSOT 登记簿与文档状态总览 |
| `KIRA-GOV-SPEC` | [`governance/DOC_GOVERNANCE_SPEC.md`](governance/DOC_GOVERNANCE_SPEC.md) | `As-Built` | 文档目录规范、YAML 头、双轨状态标签、`FW-M*`/`REF-P*`/`DEC-*` 编号消歧与门禁规则 |

## 2. 产品总纲与系统架构层（Spec & Architecture）

| 文档 ID | 路径 | 状态 | 唯一权威职责（SSOT） |
|---|---|---|---|
| `KIRA-SPEC-PLAN` | [`spec/PLAN.md`](spec/PLAN.md) | `Mixed` | 产品目标/非目标、`D-01..D-06` 未完工预留总表、模块拓扑与 `FW-M0..M6` 验收基线 |
| `KIRA-ARCH-KERNEL` | [`arch/KERNEL_AND_RUNTIME.md`](arch/KERNEL_AND_RUNTIME.md) | `Mixed` | 微内核启动、7 态插件状态机、`onTrimMemory` 回收策略、管道 v1/v2 与 `ScopedBlobBroker` |
| `KIRA-ARCH-SHELL` | [`arch/SHELL_AND_RENDERING.md`](arch/SHELL_AND_RENDERING.md) | `Mixed` | 星空 Web 票券主壳层、画质三档、受限 `HtmlMode` 槽位与零信任 `srcdoc` 卡片沙箱 |
| `KIRA-ARCH-SECURITY` | [`arch/SECURITY_AND_SANDBOX.md`](arch/SECURITY_AND_SANDBOX.md) | `Mixed` | 纯离线Manifest门禁、Tink+SQLCipher 4 加密、SAF 文档桥、`.skypkg` 静态校验与 TOFU |

## 3. 插件开发套件层（Plugin Suite — 面向插件 AI 会话最小化裁剪）

| 文档 ID | 路径 | 状态 | 唯一权威职责（SSOT） |
|---|---|---|---|
| `KIRA-PLUGIN-CONTRACT` | [`plugin/PLUGIN_CONTRACT.md`](plugin/PLUGIN_CONTRACT.md) | `Mixed` | **[插件必读 1]** `:plugin-api` 全量契约、`@Stable` 规则、权限/资产限制与字节码黑名单 |
| `KIRA-PLUGIN-RECIPES` | [`plugin/PLUGIN_RECIPES.md`](plugin/PLUGIN_RECIPES.md) | `As-Built` | **[插件必读 2]** 加密 KV/SQL、Event-Pipe v2、SAF 选文件、音频播放、后台提醒与单测标准代码模板 |
| `KIRA-PLUGIN-CATALOG` | [`plugin/CATALOG.md`](plugin/CATALOG.md) | `As-Built` | `:default-assets` 公共矢量图标（90）、插画（6）、占位图（4）、Lottie（3）速查目录 |
| `KIRA-PLUGIN-SKYPKG` | [`plugin/EXTERNAL_SKYPKG_SPEC.md`](plugin/EXTERNAL_SKYPKG_SPEC.md) | `Mixed` | `.skypkg` 外置插件包结构、`build-skypkg.ps1`、双资产根与 Ed25519 验签目标规范 |
| `KIRA-PLUGIN-VOCAB` | [`plugin/VOCAB_PLUGIN_SPEC.md`](plugin/VOCAB_PLUGIN_SPEC.md) | `Mixed` | `plugin-vocab` FSRS-6 调度、三代 `.apkg` 读写、本体/`ext/` 隔离、主票 HTML 与卡面演进 |
| `KIRA-PLUGIN-AUDIO` | [`plugin/AUDIO_AND_VOICE_SPEC.md`](plugin/AUDIO_AND_VOICE_SPEC.md) | `Mixed` | `D-04` Media3 音频契约、内置无头 `plugin-audio` 接收槽与旧 `plugin-voice` 废弃对照 |

## 4. 构建、运维与真机兼容层（Operations & Compatibility）

| 文档 ID | 路径 | 状态 | 唯一权威职责（SSOT） |
|---|---|---|---|
| `KIRA-OPS-BUILD` | [`ops/BUILD_AND_VERIFY.md`](ops/BUILD_AND_VERIFY.md) | `As-Built` | 单 JVM `in-process` 内存预算、4 GiB/2 GiB 分档参数、串行构建与 8 项自动化门禁 |
| `KIRA-OPS-INSTALL` | [`ops/INSTALL_AND_UPGRADE.md`](ops/INSTALL_AND_UPGRADE.md) | `As-Built` | `kira` APK 签名一致性覆盖升级铁律、用户加密数据保护与 `.skypkg` 安装/卸载指引 |
| `KIRA-OPS-RELEASE` | [`ops/RELEASE_RUNBOOK.md`](ops/RELEASE_RUNBOOK.md) | `As-Built` | 仓外签名库初始化、R8 混淆与 16 KB `.so` 对齐核验、版本递增与发布归档规程 |
| `KIRA-OPS-DEVICE` | [`ops/DEVICE_COMPAT_MATRIX.md`](ops/DEVICE_COMPAT_MATRIX.md) | `As-Built` | `HUAWEI Mate 40 Pro`（HarmonyOS 4.2）实机排障结论、WebView 禁用清单与 ICU 正则铁律 |
| `KIRA-OPS-OBSERVABILITY-ROADMAP` | [`ops/OBSERVABILITY_AND_HARDENING_ROADMAP.md`](ops/OBSERVABILITY_AND_HARDENING_ROADMAP.md) | `Mixed` | `[As-Built]` 盘查基线 + `[Approved-Target]` 综合日志/trace/错误反馈闭环与安全、性能、拓扑审查的原子阶段、代码范围、依赖顺序和量化验收门禁 |

## 5. 架构决策记录（ADR — 不可变历史拍板档案）

| 文档 ID | 路径 | 状态 | 核心决策摘要 |
|---|---|---|---|
| `KIRA-ADR-001` | [`adr/ADR-001-app-rename-and-bootstrap-relocation.md`](adr/ADR-001-app-rename-and-bootstrap-relocation.md) | `As-Built` | 显示名由「星空」改为 `kira`，保留包名 `dev.planetarium.sky`，`SkyKernelBootstrap` 迁入 `:app` |
| `KIRA-ADR-002` | [`adr/ADR-002-plugin-uninstalled-state-and-control-ledger.md`](adr/ADR-002-plugin-uninstalled-state-and-control-ledger.md) | `As-Built` | 插件状态机扩展第 7 态 `UNINSTALLED`，以原子文件 `plugin_control_state.json` 持久化状态 |
| `KIRA-ADR-003` | [`adr/ADR-003-inter-plugin-decoupling-and-event-pipe-v2.md`](adr/ADR-003-inter-plugin-decoupling-and-event-pipe-v2.md) | `Mixed` | 隔离 `:plugin-api` 中的业务 `VariableService`，升级为 Event-Pipe v2 + `ScopedBlobBroker` |
| `KIRA-ADR-004` | [`adr/ADR-004-saf-document-bridge-and-trim-memory-policy.md`](adr/ADR-004-saf-document-bridge-and-trim-memory-policy.md) | `As-Built` | 新增受限 `PluginContext.documents` SAF 桥，修正 `onTrimMemory(20)` 误杀可见插件与 WebView |
| `KIRA-ADR-005` | [`adr/ADR-005-card-rendering-zero-trust-srcdoc-sandbox.md`](adr/ADR-005-card-rendering-zero-trust-srcdoc-sandbox.md) | `Approved-Target` | `.apkg` 原生卡片模板采用 `_host.html` + `<iframe sandbox="allow-scripts" srcdoc>` 零信任双跳沙箱 |
| `KIRA-ADR-006` | [`adr/ADR-006-external-skypkg-loader-and-ed25519-tofu.md`](adr/ADR-006-external-skypkg-loader-and-ed25519-tofu.md) | `Mixed` | 修订初始非目标以支持离线 `.skypkg` 加载，确立双资产根与强制 Ed25519 + TOFU 验签 |
| `KIRA-ADR-007` | [`adr/ADR-007-single-jvm-in-process-kotlin-build-budget.md`](adr/ADR-007-single-jvm-in-process-kotlin-build-budget.md) | `As-Built` | 启用 `kotlin.compiler.execution.strategy=in-process` 与 `ReservedCodeCacheSize=192m` 根治构建 OOM |
| `KIRA-ADR-008` | [`adr/ADR-008-audio-capability-vs-deprecated-voice-plugin.md`](adr/ADR-008-audio-capability-vs-deprecated-voice-plugin.md) | `Mixed` | 采用宿主 Media3 `AudioPlayer` + 无头 `plugin-audio` 流式播放，废弃 Base64 管道的 `plugin-voice` |

## 6. 当前运行态交接与跨版本审计账本（Handoff & Audit）

| 文档 ID | 路径 | 状态 | 说明 |
|---|---|---|---|
| `KIRA-HANDOFF-20261207` | [`handoff/CURRENT_STATE_20261207.md`](handoff/CURRENT_STATE_20261207.md) | `Mixed` | 2026-12-07 工作树双快照差异（`workspace` vs `workspace (1)`）、待办事项与待用户签字确认点 |
| `KIRA-AUDIT-LEDGER` | [`../../audit/CROSS_VERSION_EVOLUTION_LEDGER.md`](../../audit/CROSS_VERSION_EVOLUTION_LEDGER.md) | `As-Built` | 全网盘历史归档（M0–M6、`0.7.x`、`0.8.0`、各重构提案）逐文件变更轨迹与历史冲突清算总账 |
