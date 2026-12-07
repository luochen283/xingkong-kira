# Task-2 本地构建指引（debug + release）

> 面向：本地 agent。基线 = git HEAD `bcd33b9` 工作树（含 3 个 M 工作副本）。生成日期 2026-12-06。

## 0. 交付物（与本文件同目录，docs 文件夹）

| 文件 | 用途 |
|---|---|
| `apply_task2_patches.py` | 词卡 .apkg 崩溃修复补丁脚本（4 个文件 16 处精确替换，幂等，CRLF 兼容） |
| `TASK2_VOCAB_FIX_REPORT.md` | 崩溃根因分析 + 逐块补丁内容 + 音频链路调研 + 未验证声明清单 |
| `TASK2_LOCAL_BUILD_README.md` | 本文件 |

## 1. 应用补丁

```bash
cd <sky-app 根目录>          # 含 settings.gradle.kts 的目录
python3 apply_task2_patches.py
```

- 脚本对每块做**恰好 1 处**匹配校验；重复运行自动跳过已应用块（幂等）。
- 任何块匹配失败会报错退出，请对照报告第二节人工核对（不要盲改）。
- 涉及文件：
  - `plugins/plugin-vocab/src/main/kotlin/dev/planetarium/sky/plugin/vocab/core/ApkgImportOps.kt`
  - `plugins/plugin-vocab/src/main/kotlin/dev/planetarium/sky/plugin/vocab/ui/VocabUi.kt`
  - `plugins/plugin-vocab/src/main/kotlin/dev/planetarium/sky/plugin/vocab/ui/ApkgImportSection.kt`
  - `plugins/plugin-vocab/src/main/kotlin/dev/planetarium/sky/plugin/vocab/compat/ApkgReader.kt`

## 2. 基线自检（打补丁前建议做一次）

- 3 个 M 文件必须是**工作副本**（不是 zip/index 旧版）：
  - `app/src/main/shell-assets/planetarium/app.js` = 158,069 B
  - `app/src/main/shell-assets/planetarium/styles.css` = 32,620 B
  - `plugins/plugin-vocab/src/main/kotlin/dev/planetarium/sky/plugin/vocab/ui/TodayScreen.kt` = 19,892 B
- `app/src/main/shell-assets/planetarium/index.html` = 11,031 B（修复版；sha1 `22e15f660d0b…`）。
- 如果本地树是从 git 检出的干净树，确认包含 HEAD `bcd33b9` 的未提交工作副本改动（以上 3 个 M 文件）。

## 3. 环境要求

- **JDK 21**。
- Android SDK：**`platforms;android-37.2`**（注意：compileSdk=37 + compileSdkMinor=2，仓库里没有纯 `platforms;android-37` 包）+ `build-tools;37.0.0` + platform-tools。
- `local.properties` → `sdk.dir=<SDK 路径>`（或 `ANDROID_SDK_ROOT` 环境变量）。
- Gradle 用仓库自带 wrapper（9.9.2）；AGP 9.5.2、Kotlin 2.4.21。

## 4. 构建 debug 包

```bash
cd <sky-app 根目录>
./gradlew --no-daemon :app:assembleDebug
# 产物：app/build/outputs/apk/debug/*.apk
```

先跑模块编译做快速反馈（可选）：

```bash
./gradlew --no-daemon :plugins:plugin-vocab:compileDebugKotlin
./gradlew --no-daemon :app:compileDebugKotlin
```

## 5. 构建 release 包

```bash
# 一次性：离线 keystore（仓库脚本，不要改 keystore 配置）
bash scripts/init-offline-keystore.sh

./gradlew --no-daemon :app:assembleRelease
# 产物：app/build/outputs/apk/release/*.apk

# 验证 release APK（仓库自带脚本）
python3 scripts/verify-release-apk.py
```

另建议跑发布 lint：`./gradlew --no-daemon :app:lintVitalRelease`。

## 6. 低内存机器（可选）

仓库 `gradle.properties` 已含 2 GiB 级低内存配方（`-Xmx960m -XX:MaxMetaspaceSize=480m -XX:ReservedCodeCacheSize=192m -XX:+UseSerialGC` + in-process Kotlin + workers.max=1）。若仍 OOM：

- 降到 `-Xmx720m -XX:MaxMetaspaceSize=384m`（**CodeCache 不要低于 192m**）；
- 严格串行：`--no-daemon`、每次只跑一个 gradle 命令（如第 4 节的分步编译）。

## 7. 单测（建议）

```bash
./gradlew --no-daemon :plugins:plugin-vocab:testDebugUnitTest
```

fixtures 位于 `plugins/plugin-vocab/src/test/resources/fixtures/`（latest-sample.apkg 267,007 / legacy-sample.apkg 243,849 / new-format.apkg 1,741 / types-1024.db / utf16le.db）。

## 8. 未验证声明（务必知悉）

补丁代码**未经编译器验证**（产出环境沙盒失联）；可能存在笔误级编译错误——编译报错时请对照 `TASK2_VOCAB_FIX_REPORT.md` 第二节逐块核对修正，补丁意图以报告为准。其余 7 项未验证声明见报告第五节（单测未跑、OOM 向量未抓真机日志等）。
