---
doc_id: KIRA-ARCH-SECURITY
title: 纯离线安全边界、信封加密、SAF 文档桥与外部包校验架构
status: Mixed
owner_scope: arch
normative: true
last_verified: 2026-12-07
baseline_ref: sky-app@5d9097d+20261207-worktree
---

# 纯离线安全边界、信封加密、SAF 文档桥与外部包校验架构

> **职责边界**：本文档覆盖 `:capabilities:security`、`:capabilities:storage`、`:capabilities:permission`、`:capabilities:media`（SAF 桥）及 `:plugin-loader` 的安全与隐私机制。

---

## 1. 威胁模型与编译期硬性安全门禁 `[As-Built]`

### 1.1 四层构建期阻断器（`build-logic`）
1. **零联网强制扫描（`CheckMergedManifestSecurityTask`）**：扫描 Debug 与 Release 合并后的最终 `AndroidManifest.xml`，若出现 `android.permission.INTERNET`（哪怕由传递依赖带入，亦须通过 `tools:node="remove"` 剥离）或 `allowBackup="true"`，立即终止构建（直至 `D-01` 经用户验收开启前永久生效）。
2. **导出组件白名单**：除启动 `MainActivity` 及显式登记在 `exported-allowlist.txt` 的系统接收器外，任何 `android:exported="true"` 组件一律阻断。
3. **插件禁用 API 字节码扫描（`CheckPluginForbiddenApisTask`）**：逐 `.class` 扫描所有编译期插件产物，严禁调用 `java.io.File`、`java.net.*`、`okhttp3.*`、`android.app.Activity`、`android.app.Service`、`android.webkit.*`、`SharedPreferences`、`SQLiteDatabase`、`System.loadLibrary`、`Runtime.exec`、`Build.MANUFACTURER/BRAND`。
4. **插件权限 1:1 双向核验（`CheckPluginManifestPermissionsTask`）**：插件 `build.gradle.kts` 中 `kernelPlugin { permissions(...) }` 声明必须与插件 `AndroidManifest.xml` 中的 `<uses-permission>` 完全一致，禁止暗藏权限。

---

## 2. 信封加密、按插件隔离存储与冷热备份 `[As-Built]`

### 2.1 密钥层级（Keystore Envelope Encryption）
- **根密钥（KEK）**：驻留在 Android 硬件 Keystore（优先尝试 StrongBox，不支持如鸿蒙 Kirin 9000 则自动回退 TEE 硬件隔离区），永不导出内存。
- **数据加密密钥（DEK）**：由 Google Tink 生成并经 KEK 信封加密落盘；通过 `master_canary.bin` 哨兵文件在启动时快速验证密钥可用性。
- **密钥丢失恢复模式（Recovery Mode）**：当刷机或系统故障导致 Keystore 密钥失效时，**绝不自动删除任何插件密文**，而是进入恢复模式允许用户导入此前的口令加密冷备包（`.mkbak`）。

### 2.2 按插件物理与密钥双重隔离
每个插件 `<id>` 拥有独立命名空间 `filesDir/plugins/<id>/` 与独立派生的子密钥，插件 A 在物理路径与密码学上均无法解密插件 B 的数据：
1. **`PluginDatabase`（SQLCipher 4）**：全库页级加密；跨设备恢复或冷备导出统一走原生 `sqlcipher_export` 管线，且连接池具备口令擦除与安全保活机制。
2. **`PluginKeyValueStore`**：基于 Tink AEAD 的加密键值存储，配置改动即时原子写入。
3. **`PluginStorage`（Tink Streaming AEAD）**：支持 `writeBytesAtomic` 与流式 `writeStreamAtomic` / `openReadStream`（支持 `inCache = false` 持久化区与 `inCache = true` 缓存区），写入过程先落 `.tmp`、刷盘后再 `renameTo`，保证任意时刻掉电或 `am force-stop` 均不产生半截损坏密文。
4. **`EncryptedPluginMediaStore`**：专为图片设计（校验 PNG / JPEG / WebP / GIF 魔数与文件名正则），流式加密存储并通过 `media://` 协议供 `PluginImage` 与受控视图消费。

### 2.3 应用锁、防截屏与脱敏日志
- **应用锁**：全局锁默认关闭；声明 `sensitive = true` 的敏感插件默认单独加锁；认证策略采用 `BIOMETRIC_WEAK | DEVICE_CREDENTIAL`（兼容国产手机 Class 2 人脸识别 + 锁屏密码回退），退后台超过 2 分钟自动重新上锁。
- **防截屏与剪贴板**：进入敏感插件页面自动对窗口施加 `WindowManager.LayoutParams.FLAG_SECURE`；复制敏感文本自动打上 Android 13+ `ClipDescription.EXTRA_IS_SENSITIVE` 掩码标记。
- **日志脱敏**：`PluginLogger` 经中央正则洗涤器过滤路径、口令与长串令牌后才写入诊断缓冲。

---

## 3. 受控 SAF 文档桥（`PluginContext.documents`） `[As-Built]`

为支持 `.apkg` 牌组、词表与完整备份 zip 的导入导出，同时坚守**插件永不接触 `Context` / `Uri` / `ContentResolver` / 宿主明文路径**的红线，`2026-12-06` 新增了 `DocumentContracts.kt` 与 `KernelDocumentPicker`（参见 [`ADR-004`](../adr/ADR-004-saf-document-bridge-and-trim-memory-policy.md)）：

| 操作 | 方法签名 | 安全隔离与流控机制 |
|---|---|---|
| **选文件导入** | `pickAndImport(mimeTypes, targetPrefix, inCache)` | 前台 `MainActivity` 拉起 `ACTION_OPEN_DOCUMENT`（无需任何存储权限）→ 宿主以固定缓冲块流式读取并通过 `PluginStorage.writeStreamAtomic` 直接加密写入调用方插件自己的存储区 → 超出配额（`build-logic/asset-spec.toml` 中 `import_document_max_bytes = 268435456` 即 256 MiB `[暂定·可扩展]`）立即中止并清理半成品 → 插件仅拿到清洗后的相对路径 `PickedDocument.relativePath`（字符集收敛至 `[A-Za-z0-9_.-]`）。 |
| **另存为导出** | `saveAs(sourceRelativePath, suggestedFileName, mimeType, inCache)` | 拉起 `ACTION_CREATE_DOCUMENT` → 宿主从调用方 `PluginStorage.openReadStream` 流式解密写出至用户选定位置，全程不落明文临时文件。 |
| **系统分享** | `share(sourceRelativePath, displayFileName, mimeType, chooserTitle)` | 仅允许分享持久化区（`inCache = false`）文件，复用 `PluginFileShare.createReadOnlyShareUri` 经内核 `FileProvider` 授予一次性临时读权限拉起系统 Chooser。 |

---

## 4. 外部 `.skypkg` 加载安全与 TOFU 信任锚 `[Mixed]`

### 4.1 `[As-Built]` 已落地的 8 层静态防线（`SkypkgVerifier` + `ExternalPluginSource`）
1. **包体积与防压缩炸弹**：单包 `≤ 64 MB`，解压总计 `≤ 128 MB`，单条目压缩比 `≤ 100×`，拒绝路径穿越（`..`）、重复条目、原生库（`.so`）、`res/` 与 `AndroidManifest.xml`。
2. **`manifest.json` 严格解析**：校验插件 `id`、包名、`apiVersion`、`dataVersion`、权限子集（不得超出宿主 APK 已声明权限；`Exact` 缺省权限时自动降级为 `Deferrable` 并记录 `coercionNotes`）。
3. **内置 ID 保护**：`reservedIds` 拦截任何试图冒充编译期内置插件 `id` 的外部包。
4. **DEX 命名空间隔离扫描**：解析 `classes.dex` 类定义表，严禁定义 `dev/planetarium/sky/{pluginapi,kernel,capabilities,pluginloader}` 宿主包名下的任何类。
5. **防降级保护**：若外部包 `versionCode` 低于已安装同 `id` 版本，直接拒绝覆盖。
6. **资产安全解包（`.layout-v2`）**：校验通过后将包内资产原子解包至宿主只读管理的目录并校验 canonical 路径前缀。
7. **TOFU 信任锚初版（`trust.json`）**：记录首次导入时的整包 `sha256` 与 `manifest.json` 中的 `signerSha256`；后续同 `id` 更新若自报指纹变化或未签名包哈希变化，一律拦截（`REJECT_SIGNER_CHANGED` / `REJECT_UNSIGNED_CHANGED`），除非用户先显式删除旧插件。
8. **重启生效语义**：导入、升级或删除外部包一律在下一次进程冷启动扫描时生效，绝不在运行期热替换已加载类。

### 4.2 `[Approved-Target]` 待补齐的密码学验签闭环（见 `EXTERNAL_SKYPKG_SPEC.md` §4）
> **关键审计发现（2026-12-07）**：当前 `SkypkgVerifier` 仅校验 `manifest.json` 内自报的 `sha256sums` 与 64 位十六进制格式的 `signerSha256`，**尚未进行公钥密码学签名验证**（攻击者可同时篡改 `classes.dex`、`sha256sums` 并保留原 `signerSha256` 字符串绕过 TOFU）。
> **已明确目标**：在 `.skypkg` 中引入 `signature.bin`（对排序后的条目哈希清单做 **Ed25519** 签名），在 `SkypkgVerifier` 中验证公钥签名并将真实公钥 SHA-256 指纹锁入 `trust.json`。在 Ed25519 验签合入前，**严禁导入来源不明的第三方 `.skypkg` 文件**。
