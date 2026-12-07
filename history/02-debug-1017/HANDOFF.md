# 交接说明 · kira（Planetarium Sky）词卡 / 主票 / 构建

> 打包时间：2026-12-06 16:5x（Asia/Shanghai）。面向接手的 agent：读完这一页即可开工，不用重新摸索环境。
> 项目根：`sky-app/`（Gradle 多模块 Android 工程）。产物与报告分别在 `deliverables/`、`reports/`。

---

## 1. 这份包里有什么

```
kira-handoff-20261206/
├─ HANDOFF.md                    ← 本文件
├─ sky-app/                      ← 完整工作树（已排除 build/.gradle/.kotlin 产物，含 .git）
├─ deliverables/
│  ├─ debug.apk                  ← 61,555,220 B  sha256 B4A30269…D6C65AC（debug keystore, v2）
│  ├─ release.apk                ← 11,153,633 B  sha256 BC12D071…4ABD0CA9（离线 release keystore, v3）
│  ├─ preview-today-panel.png    ← 主票面板 500×430 预览（headless Chrome 实渲染）
│  └─ preview-today-panel-tall.png
├─ reports/
│  ├─ TASK2_VOCAB_FIX_REPORT.md      ← .apkg 崩溃根因 + 16 处补丁（原始留档）
│  ├─ TASK2_LOCAL_BUILD_README.md    ← 本地构建指引（原始留档）
│  ├─ TASK2_BUILD_RESULT.md          ← 补丁逐条核对 + 首次出包记录
│  └─ VOCAB_MAIN_TICKET_HTML.md      ← 最近三轮的完整记录（trim 修复 / 主票 HTML / ICU 正则）
└─ patches/
   ├─ tracked-uncommitted.diff   ← 相对 HEAD（5d9097d）的全部已跟踪改动，可直接 git apply
   └─ git-status.txt             ← 改动清单（含未跟踪目录）
```

工作树**未提交**。若在已有 checkout 上续做：`git apply patches/tracked-uncommitted.diff`，
再补上未跟踪的 `sky-app/plugins/plugin-vocab/src/main/plugin-assets/html/today/`（本包里已含）。

---

## 2. 环境（本机已装好，可直接构建）

| 项 | 路径 / 值 |
|---|---|
| JDK（完整 JDK 21） | `D:\toolchain\jdk21\jdk-21.0.13.1+2`（Temurin 21.0.13.1+2，**不是 JRE**） |
| Android SDK | `D:\toolchain\android-sdk`（`platforms;android-37.2` + `build-tools;37.0.0` + `platform-tools`；AGP 另自动装了 `build-tools;36.0.0`） |
| Gradle | 9.9.2（wrapper 缓存已灌好；发行包来自腾讯镜像，因为 `services.gradle.org` 超时） |
| 签名 | `C:\Users\Administrator\.planetarium-signing\{planetarium-sky-release.jks,signing.properties}`，由 `[D-02]` 规约从**仓库外**加载 |
| 仓库配置 | `sky-app/local.properties` → `sdk.dir=D\:\\toolchain\\android-sdk`（已改，勿提交） |

构建命令（**不要加 `--offline`**）：

```powershell
$env:JAVA_HOME='D:\toolchain\jdk21\jdk-21.0.13.1+2'
$env:ANDROID_HOME='D:\toolchain\android-sdk'; $env:ANDROID_SDK_ROOT='D:\toolchain\android-sdk'
cd D:\workspace\sky-app
.\gradlew.bat --no-daemon :plugins:plugin-vocab:testDebugUnitTest
.\gradlew.bat --no-daemon :app:assembleDebug
.\gradlew.bat --no-daemon :app:assembleRelease
```

内存只有 3.9 GiB，沿用仓库 `gradle.properties` 的 `-Xmx960m` 配方，**串行**执行，别并行开多个 gradle。

---

## 3. 已经做完的（不要重做）

1. **Task-2 `.apkg` 崩溃补丁**：16 处全部落位并与报告逐字一致；编译、单测、发布门禁全过。
   详见 `reports/TASK2_BUILD_RESULT.md` 第一节的核对表。
2. **「打开文件选择器就中断导入」**（真因，重要）：`PluginManager.onTrimMemory` 把
   `TRIM_MEMORY_UI_HIDDEN(20)` 当内存压力，连当前可见插件一起停用 → `pluginScope` 被取消 →
   SAF 选文件静默失败。已改为 `forceAll = level == 15 || level >= 40`，回归测试已同步
   （`M5ResourceLedgerMemoryAndLeakTest`）。
3. **主票（今日词卡）UI 改为受限 HTML/CSS**：`plugin-assets/html/today/{index.html,today.css}`
   + `HtmlContent(HtmlMode.Live)` 渲染；两个按钮的点击热区由 Compose 叠在底部
   （几何硬约定：**高 92 / 左右 14 / 间距 10**，CSS 与 `TodayScreen.kt` 必须同步改）。
   壳层 `app.js`/`styles.css`/`index.html` 一个字节没动。
4. **真机 `ExceptionInInitializerError`**：`AnkiTextCodec.CLOZE_REGEX` 用了裸 `}}`，
   Android 的 ICU 正则编译失败（JVM 能过）。已转义为 `\}\}`。
   **教训：给真机用的正则，右花括号一律转义；JVM 单测不能替代 ICU 语义。**

---

## 4. 下一步要做的（用户已提出、尚未实现）

### 4.1 学习/复习卡面：渲染 `.apkg` 自带的 HTML+CSS+JS，并加自写 JS 反馈

用户原话：「需要写关于学习/复习之类的 js 反馈，别抄示例文件里的；apkg 包里有自己的 html 和 css/js，也就是模板，需要适配一下」。

现状与缺口（详见 `reports/VOCAB_MAIN_TICKET_HTML.md` 与 `docs/VOCAB_FRONTEND_REDESIGN.md` §4/D2）：

| 层 | 要做的事 | 关键点 |
|---|---|---|
| **L1 抓取+存储** | `ApkgReader.parseNoteTypes` 目前只统计 `templateCount`，不保存模板。需解析：旧格式 `models[id].tmpls[].qfmt/afmt` + `models[id].css`；新格式（schema 15+）`templates` 表 `config` 的 protobuf | 新增 `vocab_note_types` 表；`VocabSchema.DATA_VERSION 1→2` 并用插件已有的 `migrateData` 钩子建表/回填 |
| **L2 宿主渲染契约** | 新增 plugin-api `HtmlDocument(html, baseUri, allowJavaScript, modifier)` + `KernelAssetRenderer.RenderHtmlDocument`；`capabilities/media` 用 `loadDataWithBaseURL` 实现 | CSP `<meta>`（`default-src 'none'`）、导航仍全拦、新写 HTML 清洗器（白名单标签/属性、剥 `on*`/`javascript:`/外链）、把卡片 `<img src>` 重写到 `media://` |
| **L3 卡片与 JS** | `script/card/` 模板 + JS（翻面、评分反馈、`playAudio()`）；`{{Field}}`/`{{FrontSide}}`/`{{cloze:}}` 字段替换；`LearnScreen`/`ReviewScreen` 卡片区换 `HtmlDocument`，评分按钮仍是 Compose 热区 | 卡片 JS 是否放行见 4.2 |

**注意红线**：新增 plugin-api 契约属于 `AGENTS.md` 第 1 条「需先提案获批」的范围。用户已提出该需求，
但**尚未对「卡片自带 `<script>` 是否放行」表态**——动 L2 前先确认。

### 4.2 待决策

- **放行卡片 JS（推荐）**：CSP `default-src 'none'` + 本应用**没有 INTERNET 权限**
  （`CheckMergedManifestSecurity` 强制移除，JS 无法外传），清洗器再挡危险属性。
- **不放行**：只渲染 HTML+CSS，交互由我们的模板用 `data-*` 驱动；兼容性差（很多牌组音频/翻面会失效）。

---

## 5. 踩过的坑（省你时间）

1. `services.gradle.org` 在本机超时 → 用 `https://mirrors.cloud.tencent.com/gradle/gradle-9.9.2-bin.zip`
   灌进 `~/.gradle/wrapper/dists/gradle-9.9.2-bin/<hash>/`（本机已灌好）。
2. `signing.properties` 里写 Windows 路径必须用**正斜杠**，否则 Java Properties 吃掉反斜杠 →
   `[D-02] Keystore file does not exist: C:UsersAdministrator...`。
3. `CheckNativeLib16KbAlignmentTask` 按文件名 `zipalign`（无扩展名）查找，Windows 上找不到 →
   本机已在 `build-tools/37.0.0/` 放了同内容无扩展名副本 `zipalign`（**没有改 build-logic**，红线）。
4. `scripts/verify-release-apk.py` 有同样的跨平台假设（只找无扩展名 `aapt`/`apksigner`），
   Windows 上会直接 FAIL；用 `aapt2 dump badging` + `apksigner.bat verify` 等价复核。
5. `reports/TASK2_LOCAL_BUILD_README.md` 里记的 `index.html` sha1（`22e15f660d0b…`）与工作树不一致
   （实测 `783a0d322ac1…`，大小 11,031 B 一致）。该文件未被改动，属文档偏差。
6. `git status` 里 `gradlew`/`.githooks/*`/`scripts/*.sh`/`verify-release-apk.py` 的 M 是**权限位**
   （100755→100644，zip 解包导致），无内容变化，别当成改动提交。
7. 后台构建有被手动/OOM 中断的风险：中断后 APK 可能还是旧的，**重跑并核对产物时间戳晚于源码改动**。

---

## 6. 验收口径（沿用本项目惯例）

```powershell
# 必过
.\gradlew.bat --no-daemon :plugins:plugin-vocab:testDebugUnitTest   # 34 类 / 144 用例
.\gradlew.bat --no-daemon :kernel:testDebugUnitTest                 # 16 类 / 51 用例
.\gradlew.bat --no-daemon :app:assembleDebug
.\gradlew.bat --no-daemon :app:assembleRelease                       # 含 R8 + lintVitalRelease

# 产物自查
apksigner.bat verify ..\..\debug.apk        # exit 0
# release 内不应出现 m1_debug / m5_debug / leakcanary 等调试痕迹
```

`assembleDebug`/`assembleRelease` 会自动跑：16 KB `.so` 对齐、清单安全（无 INTERNET、导出白名单）、
插件禁止 API、插件清单权限、raw assets yaml、force-dark、序列化器、shell assets 离线扫描。
