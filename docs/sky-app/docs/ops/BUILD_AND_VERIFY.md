---
doc_id: KIRA-OPS-BUILD
title: kira 构建、单 JVM 内存预算与全量门禁手册
status: As-Built
owner_scope: ops
normative: true
last_verified: 2026-12-07
baseline_ref: sky-app@5d9097d+20261207-worktree
---

# kira 构建、单 JVM 内存预算与全量门禁手册

> **合并说明**：本文档整合了 `BUILD_MEMORY.md`（此前仅存在于 `workspace` 而缺失于 `workspace (1)`）、`gradle.properties`、`HANDOFF.md` §2/§5/§6 与 `REBUILD_NOTES_20261206.md`，根治容器构建 OOM、Lint `CodeCache` 崩溃与跨平台踩坑。

---

## 1. 核心原理：为什么采用单 JVM `in-process` 内存预算？ `[As-Built]`

在 2 GiB ~ 4 GiB 内存受限容器或开发机上，传统默认配置会同时拉起两个独立 JVM 守护进程：
- Gradle Daemon（`832m` 堆 + `352m` Metaspace + `64m` CodeCache + `~150m` Native ≈ `1,398 MB`）
- Kotlin Compiler Daemon（`320m` 堆 + `240m` Metaspace + `64m` CodeCache + `~150m` Native ≈ `774 MB`）
- **双 JVM 峰值合计 ≈ `2,172 MB` > `2,048 MB`** → 在 2 GiB 容器中必然触发内核 OOM Killer，无论如何微调参数均无解。

### 现行已锁定的四大内存不变量（`gradle.properties`，见 [`ADR-007`](../adr/ADR-007-single-jvm-in-process-kotlin-build-budget.md)）
1. **`kotlin.compiler.execution.strategy=in-process`**：Kotlin 编译器直接运行在 Gradle JVM 进程内，省去整个第二 JVM（立省 ~774 MB）。
2. **`-XX:ReservedCodeCacheSize=192m`（严禁压回 `64m`！）**：Android Lint 以 `NoIsolationWorkerFactory` 与编译器共享同一块 JIT `CodeCache`；历史上压至 `64m` 直接触发 `Out of space in CodeCache for adapters` + `MissingClassDetector` `VirtualMachineError` 必崩。**任何时候覆盖参数都必须保持 `ReservedCodeCacheSize >= 160m`！**
3. **`-XX:+UseSerialGC`**：小堆场景下 SerialGC 的 Native 元数据开销远低于 G1GC 区域表。
4. **`org.gradle.parallel=false` & `org.gradle.workers.max=1`**：严格串行执行，使内存峰值等于「单个最大任务」而非「多模块任务并发之和」。

---

## 2. 按机器内存分档的标准构建命令 `[As-Built]`

> **绝对禁令**：**严禁**执行 `pgrep -f java | xargs kill` 或 `pkill -9 java`（会误杀宿主 Agent / IDE 进程！如需停止空闲守护进程只准用 `./gradlew --stop`）。**严禁**并行开多个终端同时跑 `gradlew`！

### 2.1 标准 4 GiB+ 开发机（直接使用仓库 `gradle.properties` 默认档 `-Xmx1600m`）

**Linux / macOS**：
```bash
./gradlew --no-daemon check deferredReport
./gradlew --no-daemon :app:assembleDebug :app:assembleRelease
```

**Windows PowerShell（实测工具链路径参考）**：
```powershell
$env:JAVA_HOME='D:\toolchain\jdk21\jdk-21.0.13.1+2'   # 必须是完整 JDK 21，不能是 JRE
$env:ANDROID_HOME='D:\toolchain\android-sdk'
$env:ANDROID_SDK_ROOT='D:\toolchain\android-sdk'
cd D:\workspace\sky-app

.\gradlew.bat --no-daemon :plugins:plugin-vocab:testDebugUnitTest
.\gradlew.bat --no-daemon :kernel:testDebugUnitTest
.\gradlew.bat --no-daemon :app:assembleDebug
.\gradlew.bat --no-daemon :app:assembleRelease
```

### 2.2 受限 2 GiB 容器（LOWMEM 覆盖档 — 不要改写 `gradle.properties` 文件！）

通过命令行 `-Dorg.gradle.jvmargs` 临时覆盖（实测可跑通全量检查与 Release 打包，脚本见 `scripts/verify-lowmem.sh`）：
```bash
./gradlew --no-daemon \
  -Dorg.gradle.jvmargs="-Xmx960m -XX:MaxMetaspaceSize=544m -XX:ReservedCodeCacheSize=160m -XX:+UseSerialGC -Dfile.encoding=UTF-8" \
  check deferredReport
```

---

## 3. 全量自动化构建门禁清单（`assembleDebug` / `assembleRelease` 自动挂载） `[As-Built]`

每次执行全量构建与检查时，`build-logic` 自动强制运行以下门禁（**构建失败只准修代码，严禁放宽门禁规则**）：

| 门禁任务 | 校验内容 |
|---|---|
| `checkDebugKotlinxSerializers` / `checkReleaseKotlinxSerializers` | 扫描所有 `@Serializable` 类，强制断言字节码与 R8 产物存在对应 `$$serializer`（根治 M1 冷启动闪退） |
| `checkDebugPluginForbiddenApis` / `checkReleasePluginForbiddenApis` | 字节码级拦截插件调用 `File`、`Context`、`WebView`、`net`、`SharedPreferences`、`Build.BRAND` 等 |
| `checkPluginPerformancePatterns` | 拦截 `@Composable` 中未 `remember` 的高频分配与违规性能反模式 |
| `checkPluginManifestPermissions` | 强制 `kernelPlugin.permissions` 与插件 `AndroidManifest.xml` 1:1 对齐且无四大组件声明 |
| `process*PluginAssets` & Shell 离线扫描 | 校验 `assets.yaml` 100% 覆盖率、文件头魔数、体积配额（`asset-spec.toml`）、HTML 零外链/零内联脚本 |
| `checkReleaseMergedManifestSecurity` | 强制合并清单无 `INTERNET` 权限、`allowBackup=false`、导出组件严格匹配白名单 |
| `checkForceDarkDisabled` | 强制主题 `android:forceDarkAllowed="false"` |
| `checkReleaseNativeLib16KbAlignment` | `zipalign -c -P 16 4` + ELF `LOAD` 段对齐检查（兼容 Android 15+ 16 KB 页大小设备） |
| `DeferredRegistryTest` & `deferredReport` | 双向核验 `docs/spec/PLAN.md` §2 `D-01..D-06` 与源码 `@Deferred` 注解 100% 对齐 |
| `:app:lintVitalRelease` | Release 致命 Lint 静态分析 |
| `python3 scripts/check_docs_governance.py` | 文档体积预算、YAML 元数据头、SSOT 注册表无孤儿文件、死链与编号消歧门禁 |

---

## 4. Windows 与离线环境已知避坑清单 `[As-Built]`

1. **`services.gradle.org` 下载超时**：可从腾讯镜像拉取 `gradle-9.9.2-bin.zip` 放入 `~/.gradle/wrapper/dists/gradle-9.9.2-bin/<hash>/`；日常构建**不要盲加 `--offline`** 以免阻塞首次插件解析。
2. **`signing.properties` 路径斜杠**：Windows 下填写仓外密钥路径**必须使用正斜杠 `/`**（如 `C:/Users/Administrator/.planetarium-signing/planetarium-sky-release.jks`），否则 `java.util.Properties` 会吞掉反斜杠导致找不到文件。
3. **Windows 下无扩展名 `zipalign` / `apksigner` 查找**：`CheckNativeLib16KbAlignmentTask` 与 `scripts/verify-release-apk.py` 默认查找无扩展名 `zipalign` / `aapt` / `apksigner`；Windows 环境可在 `build-tools/37.0.0/` 放置一份同名副本，并搭配 `apksigner.bat verify` 复核。
4. **ZIP 解包导致的 `100755 -> 100644` 权限位漂移**：跨系统解压产生的文件模式变更（`gradlew`、`scripts/*.sh`）不含内容改动，切勿当作有效代码变更误提交。
5. **构建被中断后的陈旧产物校验**：若后台构建曾因超时或内存被中断，旧 `debug.apk` / `release.apk` 可能残留在磁盘，交付前**必须核对 APK 修改时间戳晚于最新源码修改时间**，并用 `apksigner verify` 确认签名有效（exit 0）。
