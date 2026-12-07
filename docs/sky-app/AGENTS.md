---
doc_id: KIRA-ROOT-AGENTS
title: kira (Planetarium Sky) — AI Agent Entry & Hard Red Lines
status: As-Built
owner_scope: root
normative: true
last_verified: 2026-12-07
baseline_ref: sky-app@5d9097d+20261207-worktree
---

# kira (`dev.planetarium.sky`) — Agent 入口与硬红线

> **Tier-0 极简门禁（≤ 4 KB）**：为杜绝长上下文稀释注意力与多会话冲突，请**仅按下方路由表读取对应角色文档**，切勿盲读全仓文档。

## 1. 角色按需阅读路由（Tiered Minimal Reading）

| 任务角色 | 必读文档（严禁跳过） | 按需查阅（仅当涉及时） |
|---|---|---|
| **A. 插件开发 / 修复**（仅改 `plugins/plugin-<id>/`） | `docs/plugin/PLUGIN_CONTRACT.md`、`docs/plugin/PLUGIN_RECIPES.md` | 图标：`docs/plugin/CATALOG.md`；外置包：`docs/plugin/EXTERNAL_SKYPKG_SPEC.md`；词卡/音频：`VOCAB_PLUGIN_SPEC.md` / `AUDIO_AND_VOICE_SPEC.md` |
| **B. 内核 / 能力层 / 壳层维护** | `docs/00_INDEX.md`、`docs/spec/PLAN.md`、`docs/handoff/CURRENT_STATE_20261207.md` | 对应模块：`docs/arch/KERNEL_AND_RUNTIME.md`、`SHELL_AND_RENDERING.md`、`SECURITY_AND_SANDBOX.md` |
| **C. 构建 / 打包 / 真机排障** | `docs/ops/BUILD_AND_VERIFY.md`、`docs/handoff/CURRENT_STATE_20261207.md` | 安装：`docs/ops/INSTALL_AND_UPGRADE.md`；发版：`RELEASE_RUNBOOK.md`；真机：`DEVICE_COMPAT_MATRIX.md` |
| **D. 编写或修改任何文档** | `docs/governance/DOC_GOVERNANCE_SPEC.md`、`docs/00_INDEX.md` | 历史版本对照：`../audit/CROSS_VERSION_EVOLUTION_LEDGER.md` |

## 2. 八条硬红线（违反任一条即构建失败或打回）

1. **模块隔离红线**：插件开发只准修改 `plugins/plugin-<id>/`；修改 `:plugin-api`、`:kernel`、`:capabilities:*`、`:app` 或 `build-logic` **必须先提交提案获用户批准**。插件严禁依赖其他插件或第三方运行时库，字节码扫描禁止出现 `android.app.Activity`、`android.webkit.WebView`、`java.io.File`、`java.net.*`、`SharedPreferences`、`SQLiteDatabase`、`System.loadLibrary`。
2. **纯离线红线**：全仓严禁申请 `android.permission.INTERNET`（`checkReleaseMergedManifestSecurity` 强制阻断）；禁止任何 CDN、外链字体、在线 API 或遥测 SDK。
3. **双轨诚实标注红线**：文档与代码注释严禁把未合入/未实机验证的方案写成“已完成”。当前真实代码标 `[As-Built]`；已拍板待合入方案（如 `REF-P0..P4` / `DEC-01..06`）标 `[Approved-Target]`；预留契约标 `[Deferred]`（受 `DeferredRegistryTest` 双向校验）。
4. **Compose 与 Android ICU 质量红线**：所有读 `PluginContext` 数据的状态必须用 `remember` / `StateFlow` 持有，严禁在 `@Composable` 顶层裸调业务计算；正则表达式中的右花括号 `}` 必须转义为 `\}`（Android ICU 正则引擎直接抛 `PatternSyntaxException`，JVM 单测无法检出）。
5. **内存回收与后台生存红线**：任何数据改动必须在操作当下经 `database.inTransaction` 或 `kv` 落盘，严禁依赖 `deactivate()` 保存状态；`onTrimMemory` 严禁在 `level == 20`（`UI_HIDDEN`）强杀当前可见插件或销毁活跃池化 WebView（否则 SAF 选文件必中断）。
6. **构建单 JVM 与防杀进程红线**：严格串行执行 Gradle，**严禁**执行 `pgrep -f java | xargs kill`（会误杀宿主环境）；低内存容器覆盖参数时必须保持 `kotlin.compiler.execution.strategy=in-process` 且 `-XX:ReservedCodeCacheSize >= 160m`（低于 160m 必触发 Lint `MissingClassDetector` 崩溃）。
7. **密钥与签名隔离红线**：Release 签名库仅允许存放在仓库外 `~/.planetarium-signing/`；严禁向仓库提交 `.jks` / `.keystore` / 私钥，提交前必跑 `gitleaks`。
8. **文档防篡改与治理门禁红线**：**严禁**用旧归档包整目录覆盖当前工作树；**严禁**在根目录或 `docs/` 平铺散落临时报告（如 `FIX_*.md`、`TASK2_*.md`）；每次改动文档后必须运行 `python3 scripts/check_docs_governance.py` 确保零错误。
