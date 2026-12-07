---
doc_id: KIRA-PLUGIN-SKYPKG
title: 外部 .skypkg 插件包格式、打包工具链与密码学验签规范
status: Mixed
owner_scope: plugin
normative: true
last_verified: 2026-12-07
baseline_ref: sky-app@5d9097d+20261207-worktree
---

# 外部 `.skypkg` 插件包格式、打包工具链与密码学验签规范

> **演进合并说明**：本文档统一整合了 `PLUGIN_IMPORT_PLAN.md`（2026-12-05，提交 `bcd33b9`）、`plugins/plugin-vocab/INSTALL.md` 与 `SKYPKG_VOCAB_EXTERNALIZATION_PLAN.md`（2026-12-07），并严格区分当前 `:plugin-loader` 已生效能力 `[As-Built]` 与待补齐收尾项 `[Approved-Target]`。

---

## 1. 定位与边界 `[As-Built]`

- **引入背景**：2026-12-05 用户批准修订 `PLAN.md` 第 1 节非目标，允许通过 `.skypkg`（离线原生 DEX + 资源压缩包）由用户自行导入并在**下一次冷启动**加载业务插件，从而避免每次修改业务插件都重新打包与重装 60 MB Debug / 10 MB Release 宿主 APK。
- **不变红线**：
  1. **纯离线侧载**：不设在线插件市场、不自动联网拉包（`D-01` 禁网依然生效）。
  2. **重启加载语义**：导入、升级或删除 `.skypkg` 仅修改磁盘仓库 `filesDir/ext-plugins/`，统一在下一次进程启动扫描时通过 `DexClassLoader` 挂载，**严禁**运行期热卸载类加载器。
  3. **契约与权限封顶**：外部包编译期仅针对 `:plugin-api` 编译；请求的权限必须是宿主 APK 已声明权限的子集（未包含 `SCHEDULE_EXACT_ALARM` 时，`BackgroundPolicy.Exact` 自动降级为 `Deferrable` 并写入 `coercionNotes`）。

---

## 2. `.skypkg` 物理归档结构与静态校验规则 `[As-Built]`

`.skypkg` 是标准 ZIP 归档，受 `SkypkgVerifier.verifyFile` 以下硬性门禁约束：

```text
<id>-<versionName>.skypkg
├── manifest.json                 # 必填，唯一且 <= 16 KB
├── classes.dex                   # 必填，DEX 039+（严禁包含宿主包名下的类定义！）
├── assets/plugins/<id>/**        # 可选，经 ProcessPluginAssetsTask 处理后的插件静态资源
└── signature.bin                 # [Approved-Target] Ed25519 密码学签名（见 §4.3）
```

### Manifest 版本与插件 API feature gate `[As-Built]`

- `apiVersion` 表示 `plugin-api` ABI，当前为 `1` 且仍严格匹配；schema 1 包不因本次新增事件类型而失效。
- manifest `schemaVersion=1` 是既有格式，不允许 `requiredFeatures`；宿主继续接受该格式。
- manifest `schemaVersion=2` 增加 `requiredFeatures`（最多 16 个、不重复）。宿主只接受实现过的 feature code；当前新增 `structured-diagnostics-v1`，只有声明该能力的宿主才接受。未知 feature、重复项及 schema 1 声明 feature 均拒绝。
- 调用 `PluginLogger.record(DiagnosticEvent)` 的外部插件包**必须**使用 schema 2 并声明 `requiredFeatures: ["structured-diagnostics-v1"]`。旧宿主仍只支持 schema 1，因此会在验证 manifest 时拒载合规声明的新包，而不是加载后遇到缺失方法。较新的宿主同时兼容 schema 1/API 1 旧包。
- 当前宿主的 `SkypkgVerifier` 还扫描 DEX `type_ids`：引用任何结构化诊断 API 类型却未声明 feature 的包会被拒载，避免新宿主误接收漏标包。旧宿主不具备此检测，所以发布者仍须正确填写 feature；当前 checkout 没有 `.skypkg` 发布器自动生成 schema 2 manifest。
- `structured-diagnostics-v1` 锁定本批公开符号/枚举集合；未来新增外部插件可能需要的符号时，必须增加独立版本化 feature gate，不能把新必需符号悄悄塞进 v1。

### 静态红线阈值（违反任一项立即 `Rejected`）
- 整包体积 `≤ 64 MB`（`MAX_PACKAGE_BYTES`），总解压大小 `≤ 128 MB`，单条目压缩比 `≤ 100×`。
- 严禁路径穿越（`..`、绝对路径、反斜杠）、重复 ZIP 条目。
- 严禁包含 `AndroidManifest.xml`、`res/`、`resources.arsc` 或任何 `.so` 原生库。
- `manifest.json` 内 `sha256sums` 必须与包内除自身外的每个文件逐字节匹配。
- `classes.dex` 类定义表扫描：**零** `Ldev/planetarium/sky/{pluginapi,kernel,capabilities,pluginloader}/` 定义（构建时 `:plugin-api` 必须作为 `--classpath` 传入 `d8`，绝不能打进 `classes.dex`）。
- **内置 ID 冲突保护**：若 `manifest.id` 存在于当前宿主编译期内置 `PluginIndex.entries`（`reservedIds`），导入直接拒绝（因此内置模块外置化前必须先从 `settings.gradle.kts` 摘除内置副本）。

---

## 3. 导入、目录监听与管理路径 `[As-Built]`

`ExternalPluginSource`（位于 `:plugin-loader`）提供三条离线进入通道：
1. **应用内单包导入（推荐）**：设置 → 插件管理 → 导入外部插件包 → SAF 选 `.skypkg` → `peekPackage()` 展示预览卡片（ID、版本、权限、SHA-256 指纹、降级提示）→ 用户确认后 `importFromUri()` 落入 `filesDir/ext-plugins/<id>-<versionCode>.skypkg` 并执行 `DexClassLoader.loadClass(entryClass)` 冒烟检查。
2. **SAF 投递文件夹（Drop Folder）**：通过 `importFromDropFolder` 记住持久化目录读权限，支持两趟依赖不动点解析（`dependsOn`），后续冷启动自动合并新包。
3. **开发期 Staging 目录**：推送至应用外部专属目录 `Android/data/dev.planetarium.sky/files/plugin-staging/`，冷启动自动校验并迁入内部仓。

### 打包工具链现状（文档历史声明未能在当前 checkout 复现）`[Needs-Revalidation]`

2026-12-07 归档文档曾记录 `scripts/build-skypkg.ps1` 可生成合规包，但当前工作树与 `git ls-files` 均未发现该脚本，也无 `.skypkg` 构建任务，因此该条不能作为当前可复现验收依据。新增 `structured-diagnostics-v1` 所需 schema 2 / feature 声明目前只能作为发布约束记录；外部包发布前必须由维护者验证 manifest 字段。后续如恢复打包器，应加入自动校验“事件 API 引用 ⇒ schema 2 + requiredFeatures”，防止漏声明。

---

## 4. 待合入关键收尾项 `[Approved-Target: PKG-EXT-P2..P4]`

在将 `plugin-vocab` 等主力业务插件彻底从内置模块切换为独立 `.skypkg` 分发前，必须完成以下三项已在 `SKYPKG_VOCAB_EXTERNALIZATION_PLAN.md` 查明的工程闭环：

### 4.1 组合根全路径统一（修复安全模式切换丢包） `[Approved-Target]`
- **现状缺陷**：`SkyApplication` 已拼接 `externalPluginEntries(this)`，但 `MainActivity` 重建 `PluginManager`（如切换安全模式 `forceRecreate`）处遗漏了外部插件条目。
- **目标修复**：收敛为唯一辅助函数统一提供 `builtIn + debug + external` 插件列表。

### 4.2 双资产根（`AssetRoot`: `ApkAssets` + `DirectoryRoot`） `[Approved-Target]`
- **现状缺陷**：`ExternalPluginSource` 已能把外部包 `assets/` 解包到内部存储（`.layout-v2`），但 `:capabilities:media` 的 `KernelAssetService` 与 `PluginWebViewSandboxAndPool.shouldInterceptRequest` 目前仅调用 `appContext.assets.open(...)`（只读宿主 APK 资产），导致外部包的 HTML/CSS/自带图标读取不到。
- **目标修复**：在 `KernelAssetService` 抽出 `AssetRoot`（先查 `filesDir/ext-plugins/...` 只读解包目录并做严格 canonical 前缀校验，再回落宿主 `ApkAssets`），保持 `/assets/plugins/<id>/...` URL 与跨插件 `403` 隔离语义零变化。

### 4.3 强制 Ed25519 密码学验签（升级当前自报字符串 TOFU） `[Approved-Target]`
- **现状风险**：当前 `trust.json` 仅比对 `manifest.json` 内自报的 64 位十六进制 `signerSha256` 字符串，未做非对称公钥验签。
- **目标修复**：打包时使用仓外开发私钥对排序后的 `(path, sha256)` 清单生成 `signature.bin`（Ed25519）并在 `manifest.json` 携带公钥；`SkypkgVerifier` 强制执行 Ed25519 验签，首次导入在 UI 明示公钥指纹并执行真正密码学级别的 TOFU 锁定。

### 4.4 内置转外置的数据连续性保障 `[Approved-Target]`
- 当某插件（如 `vocab`）从 `settings.gradle.kts` 移除内置编译、改为导入同 `id = "vocab"` 且 `dataVersion` 不降级的 `.skypkg` 时，其加密数据库与存储目录仍为 `filesDir/plugins/vocab/`，**严禁在摘除内置索引时误触发 `wipePluginData`**，必须通过「内置有数据 → 换装外部包 → 词书/进度/发音 100% 完好」回归用例。
