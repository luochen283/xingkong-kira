# source · 源码与历史

本目录存放 `kira` 的 Android 工程与完整 Git 历史。**构建需要 JDK 17+ 与 Android SDK**，本目录不含 `local.properties`（本机 SDK 路径按规范不入库）。

```
source/
├── sky-app/                    # 2026-12-06 16:44 交接工作树（489 文件 / 6.0 MB）
└── sky-app-history.bundle      # 同一棵树的完整 Git 历史（2.3 MB，main + 8 tags）
```

## 1. `sky-app/` 是什么状态

- 上游基线：`main@5d9097d`（2026-12-05，「docs: 词卡学习前端重设计 v0.1」）。
- 外加交接时**尚未提交的 19 项改动**（TASK2 词表修复、SAF DocumentPicker 修复、`release.apk` 0.8.0 出包准备、`app.js`/`styles.css` 前端微调等），已在 bundle 中落为归档快照提交 `7a18d1b`。
- 与 `git clone source/sky-app-history.bundle` 的结果**逐字节一致**（`diff -r --exclude=.git` 无输出）。
- 已排除：`.git/`（用 bundle 代替）、`build/`、`.gradle/`、`.kotlin/`、`local.properties`、`*.jks`、`*.keystore`。

模块一览（来自 `settings.gradle.kts`）：

| 模块 | 作用 |
|---|---|
| `:app` | Compose 壳层、`SkyKernelBootstrap`、票面/卡片宿主、shell-assets（`planetarium/` 为前端定稿） |
| `:kernel` | 插件状态机（含 `UNINSTALLED` 第 7 态）、资源账本、`KernelPipelineBroker`、`VariableService`、SAF 文档桥 |
| `:plugin-api` | 插件契约、`@Stable` 规则、Event-Pipe v2 `BlobRef` |
| `:plugin-loader` | 外部 `.skypkg` 加载（DexClassLoader、Ed25519 TOFU 验签、重启生效） |
| `:capabilities` | 宿主能力（音频 Media3、文档选择器等） |
| `:plugins:plugin-vocab` | 词卡学习插件（FSRS-6、`.apkg` 导入导出、手势/拼写、每日提醒） |
| `:build-logic` | 构建约束（单 JVM in-process、插件模式检查任务） |
| `docs/` | **12-06 时期的旧版文档**（治理前）：`PLAN.md`、`PLUGIN_DEV_GUIDE.md`、`INSTALL.md` 等扁平结构 |

> 12-07 治理后的权威文档在仓库根的 [`docs/`](../docs/)，与本目录的 `docs/` 是**治理前/后**两版，可直接 diff 观察重构（见 [`CROSS_VERSION_EVOLUTION_LEDGER.md`](../docs/audit/CROSS_VERSION_EVOLUTION_LEDGER.md)）。

## 2. 还原完整历史

```bash
git clone source/sky-app-history.bundle kira-sky-app
cd kira-sky-app
git log --date=short --pretty='%h %ad %s' | head -20
git tag -l                        # v0.4.0-m3 … v0.7.2-kira
git log --oneline v0.7.0-m6..main # M6 之后的演进
```

查看某个版本当时的源码：

```bash
git checkout v0.7.2-kira && git log -1
```

> bundle 里的 `main` 顶端 `7a18d1b` 是本库补的**归档快照提交**（`archive:` 前缀），非上游真实提交；上游最后真实提交是 `5d9097d`。

## 3. 构建与校验

```bash
./gradlew --no-daemon check deferredReport      # 单测 + 延后项双向校验
./gradlew --no-daemon :app:assembleRelease      # 正式签名 Release（需仓库外 keystore）
python3 scripts/check_docs_governance.py        # 注：本目录为治理前文档，此项会报错，请改用 ../../docs/sky-app
```

红线（详见 [`docs/sky-app/docs/ops/BUILD_AND_VERIFY.md`](../docs/sky-app/docs/ops/BUILD_AND_VERIFY.md)）：

- **单 JVM `in-process` 构建**，禁止起第二个 Gradle/Kotlin daemon；`ReservedCodeCacheSize >= 160m`，否则 Lint 会因 CodeCache 耗尽崩溃。
- 禁止 `pgrep -f java | xargs kill` 之类粗暴清理，会误杀宿主 JVM。
- Release 出包五项必检（时间戳新鲜度、V2/V3 签名、16 KB 页对齐、零调试痕迹、零联网权限）见 [`RELEASE_RUNBOOK.md`](../docs/sky-app/docs/ops/RELEASE_RUNBOOK.md) §3。

## 4. 缺失的东西去哪找

| 缺失 | 位置 |
|---|---|
| APK（各版本 debug / release） | Google Drive，清单见 [`MANIFEST.md`](../MANIFEST.md#21-安装包apk) |
| 混淆映射 `mapping-0.8.0.txt.gz` | Drive `1cM1k7s9uSeR-AVXS7wZRVywEPx27YHKf` |
| 正式签名 keystore | 仓库外 `~/.planetarium-signing/`（`RELEASE_RUNBOOK` §1） |
| 12-07 之后的源码增量 | Drive：`kira-main-ticket-source-update.zip`、`kira-plugins-refactor-r11-v5.zip` 等投放包 |
