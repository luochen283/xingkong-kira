# Task-2 审查结论 + 本地打包结果（debug.apk / release.apk）

> 生成时间：2026-12-06（Asia/Shanghai）。工作树：`D:\workspace\sky-app`（分支 `main`，HEAD `5d9097d`）。
> 依据文档：`TASK2_VOCAB_FIX_REPORT.md`（根因 + 16 处补丁）、`TASK2_LOCAL_BUILD_README.md`（构建指引）。

---

## 一、Task-2 代码审查结论（debug 任务）

### 1.1 补丁落盘情况：16/16 全部就位，且与报告逐字一致

逐块核对 `TASK2_VOCAB_FIX_REPORT.md` 第二节与工作树实际代码（`git diff` 对照 HEAD）：

| # | 报告条目 | 文件:位置 | 状态 |
|---|---|---|---|
| a | `Inspecting(fileName, detail)` 增加 detail | `core/ApkgImportOps.kt:190` | ✅ 一致 |
| b | 读取期子进度 + `onEntry` 节流回调（≤5 / 每 100 / 关键条目） | `ApkgImportOps.kt:254-273` | ✅ 一致 |
| c | `inspectApkg` 追加 OOM + `Exception` 兜底 | `ApkgImportOps.kt:295-305` | ✅ 一致 |
| d | `startApkgImport` job 追加 OOM + `Exception` 兜底 | `ApkgImportOps.kt:328-332` | ✅ 一致 |
| e | `flushNotes` 先放行 `CancellationException`，再兜底 `Exception` | `ApkgImportOps.kt:535-542` | ✅ 一致 |
| f | 学习进度批次同款取消修复 | `ApkgImportOps.kt:606-610` | ✅ 一致 |
| g | 「扫描卡片」「扫描复习记录」阶段回调 | `ApkgImportOps.kt:564,573` | ✅ 一致 |
| h | 媒体逐条容错 + 整段兜底 | `ApkgImportOps.kt:636-665` | ✅ 一致 |
| i | 词条段起始进度 `PHASE_NOTES 0/total` | `ApkgImportOps.kt:500` | ✅ 一致 |
| 2.2 | `guarded()` 追加 OOM + `Exception`（覆盖全部词卡页面） | `ui/VocabUi.kt:57-66` | ✅ 一致 |
| 2.3a | 选择按钮 `scope.launch` 三层捕获 | `ui/ApkgImportSection.kt:62-75` | ✅ 一致 |
| 2.3b | 「放弃」改走 `guarded` | `ui/ApkgImportSection.kt:85` | ✅ 一致 |
| 2.3c | Inspecting 显示 detail | `ui/ApkgImportSection.kt:80` | ✅ 一致 |
| 2.3d | Running 百分比 + 后台提示 + 取消按钮 | `ui/ApkgImportSection.kt:87-102` | ✅ 一致 |
| 2.4 | `readPackage(..., onEntry)` 观测回调 | `compat/ApkgReader.kt:200,217` | ✅ 一致 |

异常捕获顺序也已确认正确：`CancellationException`（继承自 `IllegalStateException`）总是排在
`IllegalArgumentException` / `IllegalStateException` / `Exception` 之前，因此「取消导入」不会被当成批次失败吞掉——
这正是报告 1.3 指出的那个坑。

### 1.2 「未验证声明 #1：代码可编译」已由编译器证伪

报告中唯一存在技术风险的一条（补丁未经编译验证、可能有笔误级错误）**实测不成立**：

- `:plugins:plugin-vocab:compileDebugKotlin` → BUILD SUCCESSFUL
- `:app:compileDebugKotlin` → BUILD SUCCESSFUL
- `:app:assembleRelease`（含 R8 混淆/裁剪、`lintVitalRelease`）→ BUILD SUCCESSFUL
- 仅有既有告警（Tink 弃用、`Slider` 弃用、`PasswordVisualTransformation` 弃用等），**无任何错误**，本次未改动任何源码。

**结论：Task-2 的崩溃修复无需再改代码，补丁本身完整、可编译、可通过发布门禁。**

### 1.3 审查中发现的真实问题（均为构建环境侧，已修复，未改仓库代码）

这三条不是词卡逻辑缺陷，但会直接阻断「本地出包」，且文档的构建指引没有覆盖：

1. **`local.properties` 指向 Linux 路径**：原值 `sdk.dir=/var/tmp/android-sdk`，Windows 上必然失败。
   已改为 `sdk.dir=D\:\\toolchain\\android-sdk`（该文件属于本机配置，不入 git）。
2. **`signing.properties` 里 Windows 路径被 Java Properties 吞掉反斜杠**：
   `C:\Users\...\.planetarium-signing\planetarium-sky-release.jks` 被解析成
   `C:UsersAdministrator.planetarium-signingplanetarium-sky-release.jks`，AGP 抛
   `[D-02] Keystore file does not exist`。已改用正斜杠 `C:/Users/.../planetarium-sky-release.jks`。
3. **`CheckNativeLib16KbAlignmentTask` 在 Windows 上永远找不到 zipalign**：任务按文件名 `zipalign`
   （无扩展名）查找，而 Windows 上是 `zipalign.exe`，于是 `assembleDebug` 在打包完成后倒在
   `[16KB Alignment Check] Could not locate 'zipalign'`。`AGENTS.md` 第 5 条禁止改动 `build-logic/` 的检查任务，
   因此**没有改构建逻辑**，而是在 SDK 侧加了同内容无扩展名副本
   `build-tools\37.0.0\zipalign`（PE 可执行文件无扩展名同样能被 CreateProcess 拉起），检查逻辑本身保持原样、照常生效。

> 另注：`scripts/verify-release-apk.py` 也有同一类跨平台假设（`tool("aapt")` / `tool("apksigner")` 只找无扩展名文件），
> 在 Windows 上会直接 `FAIL: ... not found`。未改脚本，改用等价的 `aapt2 dump badging` + `apksigner.bat verify`
> 逐项复核（见 2.4），结论与脚本的检查项一一对应。

### 1.4 基线自检（对照 README 第 2 节）

| 文件 | 文档值 | 实测 | 结论 |
|---|---|---|---|
| `app.js` | 158,069 B | 158,069 B | ✅ |
| `styles.css` | 32,620 B | 32,620 B | ✅ |
| `TodayScreen.kt` | 19,892 B | 19,892 B | ✅ |
| `index.html` | 11,031 B / sha1 `22e15f660d0b…` | 11,031 B / sha1 `783a0d322ac1…` | ⚠️ 大小一致、sha1 不一致 |

`index.html` 在 `git status` 中是**未修改**（与 HEAD 一致），全树也找不到 sha1 前缀为 `22e15f660d0b` 的文件。
推测文档里的 sha1 源于沙盒中另一份同等长度副本（或换行归一化前的版本），属**文档记载偏差**，不影响构建：
`verifyAndStage*ShellAssets`（离线 URL 扫描 + assets.yaml 登记）在两个变体上均通过。

---

## 二、打包结果

### 2.1 产物

| 文件 | 大小 | SHA-256 |
|---|---|---|
| `D:\workspace\debug.apk` | 61,555,220 B（58.7 MiB） | `2FB5B14273412C453AEB363CBF75A62F522B43069E2241FB26AADA036D955D12` |
| `D:\workspace\release.apk` | 11,153,640 B（10.6 MiB） | `E37E6E48A7B05AB1263A7EE438726565A1990EC4C2E4753022620477402F3577` |

> 这两个数值是 15:5x 的重建结果（已含后续的内核 trim 修复与主票 HTML 模板）。15:0x 首次出的包为
> `59,878,578 B` / `11,148,186 B`，已被覆盖。后续变更见 `VOCAB_MAIN_TICKET_HTML.md`。

原始产物位置：`app/build/outputs/apk/debug/app-debug.apk`、`app/build/outputs/apk/release/app-release.apk`。

### 2.2 三个 M 工作文件确实进了包

直接从 APK 内解出并对比源码哈希（不只看时间戳）：

| APK 内条目 | 大小 | 与工作树一致 |
|---|---|---|
| `assets/shell/planetarium/app.js` | 158,069 B | ✅ 是（sha256 `1d4c885a5b339c1f…`） |
| `assets/shell/planetarium/styles.css` | 32,620 B | ✅ 是（sha256 `9f29ba66c12ecba2…`） |
| `assets/shell/planetarium/index.html` | 11,031 B | ✅ 是（sha256 `663e4d0a4047e12b…`） |

`TodayScreen.kt` 属 Kotlin 源码，已随 `:plugins:plugin-vocab` 编译进 dex（其 486 行新增改动在
`compileDebugKotlin` / `compileReleaseKotlin` 中编译通过）。两个包都还包含其它未提交改动：
`ApkgImportOps.kt`、`ApkgImportSection.kt`、`ApkgReader.kt`、`VocabUi.kt`。

### 2.3 版本与包信息

- `package: name='dev.planetarium.sky' versionCode='13' versionName='0.8.0'`
- `targetSdkVersion 37`，`compileSdk 37.2`，`minSdk 28`
- debug：694 个条目 / 24 个 dex（含 M1、M5 诊断插件与 LeakCanary，符合 debug 设计）
- release：517 个条目 / 1 个 dex（R8 混淆 + 资源裁剪）

### 2.4 校验

| 检查 | debug | release |
|---|---|---|
| `apksigner verify` | ✅ Verifies（v2 方案） | ✅ Verifies（v3 方案） |
| 签名证书 SHA-256 | `3dcd2dc03540eb5b…`（debug keystore） | `e4d4cfcd5bf2b01b…`（本地离线 release keystore） |
| 16 KB `.so` 对齐（`zipalign -c -P 16 4` + ELF `PT_LOAD`） | ✅ 任务通过 | ✅ 任务通过 |
| `lintVitalRelease` | — | ✅ 通过 |
| 调试/测试残留扫描（`m1_debug`/`m5_debug`/`M1DiagnosticPlugin`/`template_ping`/`leakcanary`/`Debug 测试脚本`） | 预期存在 | ✅ 全部未命中 |
| `application-debuggable` / `testOnly` | 有（debug） | ✅ 无 |
| 插件门禁（禁止 API、清单权限、raw assets yaml） | ✅ 4 个插件全通过 | ✅ 全通过 |
| 单测 `:plugins:plugin-vocab:testDebugUnitTest` | ✅ 34 个测试类 / 144 个用例 / 0 失败 0 错误 | — |

单测里直接覆盖本次改动面的是 `compat.ApkgReaderTest`（7 用例）、`AnkiTextCodecTest`（8）、
`SqliteReaderTest`（7）、`ZstdDecoderTest`（5）——即 .apkg 解析链路。

### 2.5 构建环境（可复现信息）

| 项 | 值 |
|---|---|
| JDK | Eclipse Temurin **21.0.13.1+2**（完整 JDK，非 JRE；`java -version` 21.0.13.1，`javac` 同版本） |
| Gradle | 9.9.2（仓库自带 wrapper；因 `services.gradle.org` 超时，分布包改由腾讯镜像取回后灌入 wrapper 缓存，仍走 `gradlew.bat`） |
| AGP / Kotlin | 9.5.2 / 2.4.21（与 `gradle/libs.versions.toml` 一致） |
| Android SDK | `D:\toolchain\android-sdk`：`platforms;android-37.2` + `build-tools;37.0.0`（另 AGP 自动补装 `build-tools;36.0.0`）+ `platform-tools` |
| 内存 | 3.9 GiB 物理内存，沿用仓库 `-Xmx960m` 低内存配方，串行 `--no-daemon` 分步构建 |
| 构建参数 | 全程**未使用 `--offline`**（依赖全部在线解析） |
| 日志 | `D:\toolchain\logs\`（step1/step2/step3/step4/step5 + keytool） |

release 签名密钥（本地离线生成，不入库、不在仓库内）：
`C:\Users\Administrator\.planetarium-signing\planetarium-sky-release.jks`
（PKCS12 / RSA 4096 / 有效期 10000 天 / alias `planetarium_sky_release`），
其 `signing.properties` 由构建脚本按 `[D-02]` 规约从仓库外加载。

---

## 三、仍未验证的部分（诚实声明）

1. **真机/模拟器行为未验证**：本机无 AVD system image、无连接设备，未做安装与「复杂 .apkg 导入不再弹回主界面」的端到端复现。
   崩溃修复的有效性目前由「代码路径审查 + 编译 + 单测 + 发布门禁」支撑，不等同于设备验证。
2. **OOM 向量仍未抓真机 tombstone/日志**（报告第五节第 6 条，依旧成立）。
3. **播放侧（WarmAudioEngineHub 实际解码）未在设备验证**（报告第五节第 7 条）。
4. **release 用的是本地新生成的签名密钥**，与历史发布包的签名连续性无法确认（首次本地出包）。
5. `index.html` 的 sha1 与 README 记载不一致（见 1.4），本次未改动该文件。
6. `VOCAB_FRONTEND_REDESIGN` 相关 UI（`TodayScreen.kt` 486 行新增）只验证了编译与打包，未做界面走查。
