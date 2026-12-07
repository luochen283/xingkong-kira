---
doc_id: KIRA-OPS-RELEASE
title: kira 离线密钥管理、发版核验与归档规程（Release Runbook）
status: Mixed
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

---

## 4. P1 诊断契约本地验收包与待测试清单 `[Approved-Target / Local-Test]`

> 当前工程环境与自动化结果标记为 `[As-Built]`；本节本地执行步骤及通过标准为 `[Approved-Target]`。此清单用于用户本地复验当前 P1 变更，不代表已完成正式发版。P1 只增加 API/loader 契约与 feature gate，**没有 UI 或业务操作埋点**；因此 Release APK 当前不应期待出现业务结构化事件。本轮 Agent 环境没有可用 JDK/Android SDK，Release 构建命令在启动阶段因找不到 Java 失败，未生成 APK；没有读取、复制或创建任何签名凭据。用户本地具备工具链后可按下列步骤构建；签名版使用仓外签名配置。

### 4.1 先决环境

- JDK **21 完整开发包**（仓库构建验证文档实测版本基线 `21.0.13.1+2`）；确认 `java -version`、`javac -version` 和 `./gradlew --version` 都成功。
- Android SDK 与 Platform/Build Tools 满足仓库 `compileSdk=37`、`compileSdkMinor=2`；设置 `ANDROID_HOME` 与 `ANDROID_SDK_ROOT`，并确认 `adb`、`aapt`、`apksigner`、`zipalign` 可用。
- 发布签名配置只放在仓外 `~/.planetarium-signing/` 或通过 `PLANETARIUM_SIGNING_PROPS` 指向仓外文件。不要把正式 keystore、密码、签名属性放入仓库或聊天。

### 4.2 JVM / 工程回归（先运行，失败则停止发包）

Linux / macOS：

```bash
cd source/sky-app
java -version
javac -version
./gradlew --version
./gradlew --no-daemon \
  :plugin-api:testDebugUnitTest \
  :plugin-loader:testDebugUnitTest \
  :kernel:testDebugUnitTest \
  :plugins:plugin-audio:testDebugUnitTest \
  :plugins:plugin-connections:testDebugUnitTest \
  :plugins:plugin-sample:testDebugUnitTest \
  :plugins:plugin-vocab:testDebugUnitTest
./gradlew --no-daemon check deferredReport
python3 ../../docs/sky-app/scripts/check_docs_governance.py
python3 -m unittest scripts.tests.test_verify_release_apk -v
```

**P1 API/loader 必看用例：**`DiagnosticsContractTest`（有限码表、ID 父子关系、事件 512 字符上限、错误/恢复码、旧四方法 ABI 形态、Fake Logger）；`SkypkgManifestTest`（schema 1 旧包、schema 2 feature、未知/重复 feature）；`DexClassScannerTest` 与 `SkypkgVerifierTest`（新诊断类型 DEX 引用必须声明 feature、畸形偏移拒绝）。

### 4.3 Release APK 构建及签名规则

构建 Release 并跑仓库 APK 验收门：

```bash
# 外部发布签名配置存在时：产出 app-release.apk 并验证签名
PLANETARIUM_SIGNING_PROPS="$HOME/.planetarium-signing/signing.properties" \
  ./gradlew --no-daemon :app:verifyReleaseDistribution -PreleaseSignedCheck=true

# 无签名配置时，最多生成/验证 unsigned APK；unsigned APK 不可直接安装
./gradlew --no-daemon :app:verifyReleaseDistribution
```

- 验证文件在 `source/sky-app/app/build/outputs/apk/release/`；签名版为 `app-release.apk`，未签名版为 `app-release-unsigned.apk`。交付前运行 `sha256sum` 并记录版本、文件大小与签名状态。
- 未签名 APK 不可安装。不要在沙箱生成或使用正式密钥；如需临时测试签名，必须在本地仓外单独创建、仅安装到干净测试设备，并将其视为不同签名身份。临时签名包不能覆盖正式签名安装，也不能作为升级兼容性证据。
- 正式签名身份不匹配时，停止 `adb install -r`；不要为了安装而卸载用户日常包，因为卸载会清除本地数据。先在可靠设备上完成冷备。

### 4.4 本地安装后手测（每项记录 PASS / FAIL / N/A）

| ID | 场景 | 复现步骤 | 通过标准 |
|---|---|---|---|
| APK-01 | 包身份与完整性 | `aapt dump badging <apk>`、签名版执行 `apksigner verify --verbose <apk>`、`zipalign -c -P 16 4 <apk>` | applicationId=`dev.planetarium.sky`、versionCode=13、versionName=`0.8.0`；签名版 verify 成功，unsigned 版由 Release guard 确认确实未签名且标记为不可安装；无 debug/test-only 标志 |
| APK-02 | 干净启动 | 测试设备安装后冷启动；主界面完成稳定窗口后重新启动一次 | 无崩溃、安全模式误触发或启动恢复 banner；核心页面可进入 |
| APK-03 | 既有数据安全 | 只在已备份的测试安装上覆盖同签名版本；检查词书/进度/设置/外部插件索引 | 不发生意外清库、重复迁移或外部包丢失；签名不匹配时不尝试覆盖 |
| APK-04 | 离线与权限边界 | 关闭网络后启动；检查应用信息/合并清单权限 | 核心页面可用；Release 不含 INTERNET 权限；权限拒绝时有明确降级且不崩溃 |
| APK-05 | 外部插件旧包 | 用已备份的 API 1/schema 1 测试 `.skypkg` 导入并重启 | 新宿主仍接受旧包；拒绝原因为空或不明确时记录具体包与阶段 |
| APK-06 | 新 feature 与漏声明拒绝 | 准备 API 1/schema 2 且声明 `structured-diagnostics-v1` 的 fixture，再准备 DEX 引用诊断类型但未声明 feature 的 fixture | 前者通过静态校验；后者在类加载前拒载，并显示可定位原因；schema 1 旧包继续可用 |
| APK-07 | Android 版本 / 16 KB 页 | 最低 API 28 与当前 Android 15+ 16 KB 页设备各跑一次 | 安装与冷启动通过，无 native linker/page alignment 错误 |
| APK-08 | 用户反馈与日志边界 | 触发用户取消、权限拒绝、外部包拒绝、存储不可用等既有路径 | 当前版本按既有 UI 反馈工作；P1 尚未做业务埋点，不把“没有新结构化业务日志”误报为回归 |

### 4.5 本次可复现状态

- Python Release APK 验收器单测：`python3 -m unittest scripts.tests.test_verify_release_apk -v` — **5 项通过**。
- Release APK 构建、JVM/Gradle 测试、设备安装与手测：**本 Agent 工作区未运行/未产出 APK**，原因是当前容器无 `java`/`JAVA_HOME`、无 Android SDK 环境变量和 SDK 工具；未配置/读取仓外签名凭据。不得把 unsigned、陈旧或其他版本的 APK 当成本轮 Release 交付。
- 本地结果回填至少包含：JDK/SDK 版本、Gradle 命令与退出码、APK SHA-256/签名身份、设备型号/API/页大小、测试 ID、FAIL 复现步骤及脱敏日志。
