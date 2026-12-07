---
doc_id: KIRA-OPS-RELEASE
title: kira 离线密钥管理、发版核验与归档规程（Release Runbook）
status: As-Built
owner_scope: ops
normative: true
last_verified: 2026-12-07
baseline_ref: sky-app@5d9097d+20261207-worktree
---

# `kira` 离线密钥管理、发版核验与归档规程

> **合并说明**：整合原 `docs/RELEASE.md`、`scripts/init-offline-keystore.sh` 与 `scripts/verify-release-apk.py` 核验规范。

---

## 1. 仓外离线签名密钥规范（`D-02` 现阶段强制项） `[As-Built]`

1. **物理存储位置**：正式签名材料固定存放在**仓库外部**用户主目录 `~/.planetarium-signing/`：
   - `planetarium-sky-release.jks`（PKCS12 / JKS 密钥库）
   - `signing.properties`（权限 `0600`，Windows 下路径必须写正斜杠 `/`）
2. **首次初始化与双备份**：
   ```bash
   bash scripts/init-offline-keystore.sh
   ```
   **铁律**：生成后必须立即离线加密备份至少两份（如离线加密 U 盘 + 密码管理器）。一旦丢失正式 Keystore，所有已安装旧版 APK 的手机将无法直接覆盖升级！
3. **防泄露门禁**：仓库 `.gitignore` 永久屏蔽 `*.jks`、`*.keystore`、`signing.properties`、`local.properties`、`*.mkbak`；每次提交前强制运行 `gitleaks` 全量扫描（零密钥泄露）。若在临时云端沙箱构建测试签名包，测试密钥须在仓库外生成并在用毕后立即用 `shred -u -z -n 3` 销毁。

---

## 2. 版本号递增与发版前检查单 `[As-Built]`

发版前在 `app/build.gradle.kts` 确认：
- `versionCode`：每次正式出包必须严格单调递增（当前基线：`versionCode = 13`，`versionName = "0.8.0"`，`targetSdk = 37`）。
- 所有修改过的插件若涉及表结构或存储格式变更，确认对应 `kernelPlugin { dataVersion }` 已递增且包含 `migrateData` 单测。

### 标准串行发版命令流水线
```bash
# 1. 文档治理门禁（0 错误）
python3 scripts/check_docs_governance.py

# 2. 全仓单测、延后项双向校验与 Lint
./gradlew --no-daemon check deferredReport

# 3. 构建正式签名 Release 包（自动触发 R8、清单安全、16KB 对齐、禁止 API 全部检查）
./gradlew --no-daemon :app:assembleRelease

# 4. 独立二进制产物核验脚本
python3 scripts/verify-release-apk.py app/build/outputs/apk/release/app-release.apk
```

---

## 3. Release 产物五项必检出厂指标 `[As-Built]`

交付任何 `release.apk` 前，必须逐项确认并记录在交接/发布说明中：

| 检查项 | 合格标准 |
|---|---|
| **1. 时间戳新鲜度** | APK 修改时间必须晚于工作树最近一次源码修改时间（严防后台构建中断留下旧包） |
| **2. V2/V3 签名校验** | `apksigner verify --verbose release.apk` 返回码为 `0`（Verified using v2 & v3 scheme） |
| **3. 16 KB 原生页对齐** | `zipalign -c -P 16 4 release.apk` 通过，兼容 Android 15+ 16 KB 页面设备 |
| **4. 零调试痕迹残留** | DEX 与资源中**严禁**包含 `m1_debug`、`m5_debug`、`M1DiagnosticPlugin`、`M2DiagnosticRunner`、`leakcanary` 或 `x86_64` 模拟器冗余库（Release 仅保留 `arm64-v8a` 与 `armeabi-v7a`） |
| **5. 零联网权限与体积健康** | `aapt2 dump permissions release.apk` 确认**不含** `android.permission.INTERNET`；R8 压缩后 Release 体积约 `9 ~ 11.5 MB` |
