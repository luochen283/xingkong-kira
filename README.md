# kira（原「星空 / Planetarium Sky」）· 归档版本库

本项目是一个 Android **微内核 + 插件化**应用：

- **宿主（sky-app）**：Compose 壳层 + `:kernel` 内核（插件状态机、资源账本、SAF 文档桥、Media3 音频能力）。
- **插件**：编译期插件（`:plugins:plugin-vocab` 词卡学习等）与运行期外部插件 `.skypkg`（DexClassLoader 加载、重启生效、Ed25519 TOFU 验签）。
- **命名沿革**：`星空 / 星空票券 / planetarium-sky` → `v0.7.1` 起正式定名 **`kira`**。

本仓库**不是**源码开发仓库的替代品，而是把散落在 Google Drive（「项目（含废弃和已归档）」）里的**最新快照 + 历史版本文档 + 关键文件**整理成可版本化、可检索、可校验的归档库。

---

## 1. 目录导航

| 目录 | 内容 | 来源 | 规模 |
|---|---|---|---|
| [`docs/`](docs/) | **最新治理快照（2026-12-07，权威文档）**：`AGENTS.md`、`00_INDEX.md`、`spec/ arch/ adr/ governance/ handoff/ ops/ plugin/` 共 27 个受治理文档 + `audit/` 演进账本 + `scripts/check_docs_governance.py` | 云盘 `kira-docs-governed-20261207/` | 28 文件 / 288 KB |
| [`source/sky-app/`](source/sky-app/) | **最新源码工作树**（2026-12-06 16:44 交接包，HEAD `5d9097d` + 未提交改动）：`app kernel plugins plugin-api plugin-loader capabilities build-logic config default-assets gradle scripts` | 交接包 `kira-handoff-20261206.zip` → `sky-app/` | 489 文件 / 6.0 MB |
| [`source/sky-app-history.bundle`](source/sky-app-history.bundle) | **完整 Git 历史**（2.3 MB / 26 提交）：`main`（12-05 baseline → 12-06 快照）+ `legacy-m0-m2`（11-22 最早起点）+ 8 个版本 tag | 云盘 `sky-app.bundle` ∪ 交接包 `.git` ∪ `planetarium-sky-m0-m1-m2.bundle` | 2.3 MB |
| [`source/bundles/`](source/bundles/) | 上述合并前的**原始 bundle 存档**：`planetarium-sky-m0-m1-m2.bundle`（357 KB，M0-M2 源头）、`planetarium-sky-v0.4.0-m3.bundle`（445 KB） | 云盘 `星空（已归档）` 各阶段目录 | 788 KB |
| [`history/01-framework-m0-m6/`](history/01-framework-m0-m6/) | 框架里程碑 `M0–M6` / `v0.4.0–v0.7.0` 阶段说明、验收手册、deferred 报告、`星空.md` 初稿（53 KB） | 云盘 `星空（已归档）/` | 21 文件 |
| [`history/02-debug-1017/`](history/02-debug-1017/) | 变量/连线调试分支：`KIRA_MASTER_REFACTOR_PLAN.md`、重构分析、`TASK2` 报告、v0.8.0 期 `AGENTS.md` | 云盘 `kira debug测试包 1017/` | 10 文件 |
| [`history/03-workspace-20261201/`](history/03-workspace-20261201/) | 12-01 交接树 + **13+2 个重构补丁**（`patches/`、`all-in-one.diff` 158 KB） | 云盘 `workspace/` | 25 文件 |
| [`history/04-workspace-20261207/`](history/04-workspace-20261207/) | 12-07 最新工作树根目录文档：`CARD_SANDBOX_ZERO_TRUST.md`、`SAF_PICKER_FIX_20261206.md`、`SKYPKG_VOCAB_EXTERNALIZATION_PLAN.md`、`tracked-uncommitted.diff` | 云盘 `workspace (1)/` | 15 文件 |
| [`history/05-vocab-voice-plans/`](history/05-vocab-voice-plans/) | **词卡/语音插件设计稿完整演进链**：`VOCAB_PLUGIN_PLAN.md` → `v0.2 … v0.11`（54 KB → 115 KB）、`VOICE_PLUGIN_PLAN` 系列、宿主音频提案 | 云盘 `kira-插件开发用/plugin-vocab …/` | 15 文件 / 1.1 MB |
| [`history/06-frontend-versions/`](history/06-frontend-versions/) | **票面前端的多个历史版本**（云盘中散落 4 份不同 `app.js`）：`v4-gpu-cached/`（定稿包，含 Astral 字体 woff/ttf、插槽模板、里程碑插件）、`today-variant/`（最新 158 KB 版 + `today.css`）、`planetarium-variant/`（`tracked.diff` + README）、`planetarium-latest-variant/`（151 KB 版三件套，zip 之外的后续改动）、两份 `planetarium-standard-preview.html`（220 KB / 219 KB） | 云盘 `星空（已归档）/01_前端定稿…`、`新建文件夹 (2)/google_drive`、`kira-插件开发用/planetarium` | 25 文件 / 1.2 MB |
| [`history/07-early-stage/`](history/07-early-stage/) | 早期 M1/M2 现场：`DEBUG_M1_M2_STARTUP.md`（冷启动闪退根治）、`M2_VERIFICATION_MANIFEST.md`、`plugin-vocab` 单文件工作副本（`ApkgReader/AnkiTextCodec/ApkgImportSection/VocabUi`） | 云盘 `03_M1-M2_…v0.3.1/`、`01_Android工程源码与Git归档_M2/`、`新建文件夹 (2)/google_drive` | 6 文件 / 96 KB |
| [`special/`](special/) | 不可再生或难以重建的关键文件：`web-prototype/`（早期前端 `app.js` 110 KB + `styles.css` + 天文馆深空票 HTML）、`reference-kotlin/`（12-06 中午的 10 个核心 `.kt` 工作副本）、`tools/`（`ktstrip.py`、`perfscan.py`）、`config/.gitleaks.toml`、`mapping/mapping-0.8.0.txt.gz`（**v0.8.0 Release 混淆映射 4 MB，崩溃栈还原必需**） | 多处 | 18 文件 / 4.4 MB |
| [`MANIFEST.md`](MANIFEST.md) | **云盘 ↔ 仓库逐目录对照表**、校验结果、**未搬运的二进制清单**（含 Drive 文件 ID） | — | — |

> 二进制（APK / 测试 ZIP / PNG 截图 / `debug.keystore` / `local.properties`）**未入库**，仍留在云盘，清单与 ID 见 [`MANIFEST.md`](MANIFEST.md#2-未搬运的二进制与敏感文件)。

---

## 2. 三种用法

**① 只读文档**
从 [`docs/sky-app/docs/00_INDEX.md`](docs/sky-app/docs/00_INDEX.md)（SSOT 索引）入手；按 `AGENTS.md` 的「按角色最小阅读路由表」跳转。

**② 校验文档治理（0 错误）**

```bash
cd docs/sky-app && python3 scripts/check_docs_governance.py
# ✅ Documentation Governance Check PASSED (27 governed files verified, 0 errors)
```

校验项：上下文字节预算、frontmatter 必填字段与 `doc_id` 唯一性、`Mixed` 文档必须同时含 `[As-Built]`/`[Approved-Target]`、`docs/00_INDEX.md` 双向 SSOT 覆盖、全库相对链接可解析、`PLAN.md` 中 `D-01..D-06` 完整性。

**③ 还原完整 Git 历史 / 构建源码**

```bash
git clone source/sky-app-history.bundle kira-sky-app   # 含 main + 8 个版本 tag
git -C kira-sky-app log --oneline                      # 至 12-06 工作树快照
git -C kira-sky-app tag -l                             # v0.4.0-m3 … v0.7.2-kira

cd source/sky-app        # 直接用工作树构建
./gradlew --no-daemon check deferredReport
./gradlew --no-daemon :app:assembleRelease
```

> 构建红线（不要改）：单 JVM `in-process` 构建、`ReservedCodeCacheSize >= 160m`、构建前 `python3 scripts/check_docs_governance.py`。详见 [`docs/sky-app/docs/ops/BUILD_AND_VERIFY.md`](docs/sky-app/docs/ops/BUILD_AND_VERIFY.md) 与 [`ADR-007`](docs/sky-app/docs/adr/ADR-007-single-jvm-in-process-kotlin-build-budget.md)。本机 `local.properties`（指向本机 SDK）按规范不入库，需自行生成。

---

## 3. 版本时间线

统一命名空间见 [`CROSS_VERSION_EVOLUTION_LEDGER.md`](docs/audit/CROSS_VERSION_EVOLUTION_LEDGER.md) §3。

| 时间 | 里程碑 | 版本 / Tag | 关键事件 |
|---|---|---|---|
| 11-20 | 初稿 | — | `星空.md` 53,630 B：微内核 + 编译期插件总纲，`M0–M6` 全部未开始 |
| 11-21 ~ 11-22 | `FW-M0…M3` | `v0.4.0-m3` | SQLCipher 备份/恢复；Mate 40 Pro 实测**废除** `enableSlowWholeDocumentDraw()`，改用 `WebViewAssetLoader` + `WebMessageListener` |
| 11-23 | `FW-M4…M6` | `v0.5.0-m4` / `v0.5.1-m4` / `v0.5.2-m4` / `v0.6.0-m5` / `v0.7.0-m6` | 资源与媒体管线、后台通知诊断、AI 开发模板与框架收官（`v0.5.2` 删掉演示用 `plugin-pomodoro` / `plugin-asset_lab`） |
| 11-26 ~ 11-27 | `v0.7.1` / `v0.7.2` | `v0.7.1-kira` / `v0.7.2-kira` | **正式定名 `kira`**；`SkyKernelBootstrap` 迁入 `:app`；引入第 7 态 `PluginState.UNINSTALLED` 与 `KernelPipelineBroker` |
| 11-27 | `v0.8.0` | `sky-app.bundle` HEAD `a15a8a6` | 源码收尾与 AI 交接；变量批量/快照版本校验、限定变量链保护、主票插件槽位 |
| 12-01 | `PERF-M0…M6` | — | 13 个性能补丁（构建/资产 ABI/测试）→ `history/03-workspace-20261201/patches/` |
| 12-03 ~ 12-06 | `PKG-M1…M5` | HEAD `bcd33b9` → `5d9097d` | `:plugin-loader` + `.skypkg`（DexClassLoader、TOFU 验签、重启生效）；`plugin-vocab` v0.8.0 落地（FSRS-6、`.apkg` 导入导出、SAF DocumentPicker、Zip-Bomb 防护、Media3 音频） |
| 12-06 | `REF-P0…P4` | snapshot commit `7a18d1b`（本库） | `KIRA_MASTER_REFACTOR_PLAN`：Event-Pipe v2、卡片零信任 `srcdoc` 沙箱、SAF 修复、`TASK2` 词表修复；16:44 出交接包 |
| 12-07 | 文档治理 | — | `docs/` 重构为 `spec/arch/adr/governance/handoff/ops/plugin` 分层 + `00_INDEX` SSOT + `check_docs_governance.py`；修复「旧包覆盖导致 `PLAN.md` 静默回退」事故 |

---

## 4. 归档策略与已知取舍

1. **文档全量、二进制不入库**：文本类（`.md .html .kt .py .js .css .diff .patch .txt`）逐字节搬运，APK/ZIP/PNG 只登记不搬运。所有搬运文件字节数与云盘元数据逐一核对一致。
2. **`docs/` 为规范根**：云盘快照多套了一层 `sky-app/`，且 `00_INDEX.md` 与 `audit/` 在原包顶层。本库按 `check_docs_governance.py` 的路径约定归位（`sky-app/{AGENTS.md,docs,scripts}` + `audit/`，`00_INDEX.md` 置于 `sky-app/docs/`），因此**相对链接全部可解析、lint 可复现 0 错误**。文件内容未作任何改写。
3. **`source/sky-app/` 保持原样**：12-06 交接包里的工作树（含未提交改动）原封保存，**不叠加** 12-07 治理文档 —— 因为叠加后会引入 5 处历史遗留的非治理 `.md`（`docs/test-receipts`、`plugins/*/NOTICE.md`、`plugins/_isolated/*/RESTORE.md`）导致 lint 失败。治理前后两版文档因此都能在库内看到。
4. **12-07 之后没有完整源码快照**：云盘上 12-07 的源码改动以投放包形式存在（`kira-main-ticket-source-update.zip`、`kira-plugins-refactor-r11-v5.zip` 等，见 MANIFEST），内容已基本包含于 12-06 16:44 交接树；`special/reference-kotlin/` 保留了 12-06 中午那批**更早**的工作副本（其中 6 个文件与交接树不同，`ApkgImportOps.kt` 反而更大），仅作对照，不代表最新状态。
5. **敏感项排除**：`debug.keystore`、`local.properties`、`*.jks`、`*.keystore` 未搬运；提交前已用 `.gitleaks.toml` 规则做私钥/口令字样扫描。
6. **前端 `app.js` 有 4 个互不相同的版本**（109,520 / 139,146 / 151,755 / 158,069 B），云端并没有"唯一最新版"：`special/web-prototype/` 存 109 KB 早期版，`history/06-frontend-versions/` 存 139 KB（v4 定稿包，含字体）+ 158 KB（`today-today` 变体）。151,755 B 那一版（`kira-插件开发用/planetarium/` 顶层，比 zip 里的定稿包更新）存于 `history/06-frontend-versions/planetarium-latest-variant/`。四版**互不包含**，不要用体积推断先后。
7. **Git 历史是两条独立根**：`5ec8373`（2026-11-22 `chore(m0)` 起点，经 M0→M2→…→`v0.7.2-kira`）与 `d25f545`（2026-12-05 `chore: baseline 0.8.0` 重建仓库的新根，即当前 `main`）。二者无共同祖先，合并后的 bundle 用 `refs/heads/main` + `refs/heads/legacy-m0-m2` 分别承载，切勿假设可以线性 `git log` 贯通。

8. **云盘收尾（2026-12-07）**：非 APK 的签名材料、设计稿（8 张 PNG）、插件包、0.8.0 校验和已归并进 Drive 的 `kira-docs-governed-20261207/`（`00_VAULT_INDEX.md` 为该目录索引）；四棵旧目录树（`星空（已归档）`、`kira debug测试包 1017`、`workspace`、`workspace (1)`）整体进回收站，30 天内可还原。明细见 `MANIFEST.md` §7。

---

## 5. 许可证

见 [LICENSE](LICENSE)。
