# `docs/HANDOFF.md` 溯源 + 构建故障追踪与解决方案

**分析基础**：`kira-main-ticket-source-update.zip`（723 KB）+ `kira_历史构建日志与测试回执_归档.zip`（651 KB，41 个构建日志）
**结论**：故障根因只有一个，但它伪装成了四种不同的报错。另外发现一条**证据链问题**，比故障本身更值得处理。

---

## 一、`docs/HANDOFF.md` 从哪来的

### 1.1 物理溯源

它**不是** Drive 里的独立文件。`星空（已归档）/` 根目录和全部 12 个子文件夹都没有它。
它只存在于一个压缩包内部：

```
google_drive/kira-main-ticket-source-update.zip   (Drive 修改时间 2026-11-29 11:54)
└── sky-app/docs/HANDOFF.md                        (包内时间戳 2026-11-29 11:54)
```

### 1.2 时间戳说明了它的性质

同一个包里 `docs/` 下的文件分成两批：

| 时间戳 | 文件 |
|---|---|
| **11:30** | `PLAN.md` · `PLUGIN_DEV_GUIDE.md` · `CATALOG.md` · `FRAMEWORK_WRAPUP_AND_OPENNESS.md` · `DEVICE_NOTES.md` · `INSTALL.md` · `RELEASE.md` · `VARIABLE_FRAMEWORK_PLAN.md` · `DEBUG_M1_M2_STARTUP.md` |
| **11:54**（晚 24 分钟） | **`HANDOFF.md`** · `test-receipts/main-ticket-app-unit.log` · `test-receipts/main-ticket-m5.log` |

**它是打包那一刻才生成的交接说明，不是工程文档。** 和它同时生成的还有两份"测试回执"。
这解释了为什么它的语气是"本次交付范围""本次改变与理由"——它是上一轮 AI 会话结束时写给下一轮（也就是我）的移交信。

### 1.3 它自己承认的最关键一句

> 当前快照未保留前次构建使用的 JDK 21、Android SDK 或 Gradle 缓存（**仅发现 JDK 11**），
> **本次没有重新执行 Android Gradle 编译、JVM 测试、Lint 或构建 APK**。

也就是说：**上一轮交付的源码，和我这一轮一样，从来没有被编译过。**
这不是我在找补——这是它白纸黑字写的。我上一轮交接文档里写"这些代码一行都没编译过"时还不知道这件事，现在看是同一个坑连续踩了两次。

---

## 二、构建故障追踪：四种报错，一个根因

41 个日志里真正 `BUILD FAILED` 的有 3 处。全部指向同一件事。

### 2.1 故障现场

#### 故障 A — `kira-release-final-build-lowmem.log:498`

```
> Task :app:lintVitalAnalyzeRelease FAILED

* What went wrong:
Execution failed for task ':app:lintVitalAnalyzeRelease'
  > Unexpected failure during lint analysis (this is a bug in lint or one of the libraries it depends on)
    Message: Unexpected failure during lint analysis of AndroidManifest.xml
    Message: Out of space in CodeCache for adapters          ← 真因
    The crash seems to involve the detector `MissingClassDetector`.
    You can try disabling it with something like this: ...    ← lint 给的建议是错的

2: Failed to notify build listener.
   > Out of space in CodeCache for adapters
3: Failed to notify build listener.
   > Out of space in CodeCache for method handle intrinsic

BUILD FAILED in 6m 39s
```

**lint 自己报的 "this is a bug in lint" 和 "试试禁用 MissingClassDetector" 都是误导。**
真正的原因是最后那行：JVM 的 JIT 代码缓存满了。

#### 故障 B — `kira-contrast-build.log:137`

```
The Daemon will expire after the build after running out of JVM Metaspace.
The currently configured max heap space is '466.6 MiB' and the configured max metaspace is '350 MiB'.
...
e: java.lang.OutOfMemoryError: Metaspace
* What went wrong:
Execution failed for task ':plugin-api:compileDebugKotlin'
  > Unable to get message for failure of type CompilationErrorException due to Metaspace
```

注意 `Unable to get message ... due to Metaspace`——**连报错信息本身都因为内存不足而生成不出来**。
如果当时只看这一行，会以为是 Kotlin 编译器 bug。

#### 故障 C — `kira-m4-gateway.log:69`

```
The Daemon will expire after the build after running out of JVM Metaspace.
The currently configured max heap space is '293.3 MiB' and the configured max metaspace is '300 MiB'.
...
Storing daemon stop event: after running out of JVM Metaspace
* What went wrong:
Gradle build daemon disappeared unexpectedly (it may have been killed or may have crashed)
```

#### 故障 D — `kira-m4-lint.log:151` / `kira-m4-lint-retry.log:488`

```
./gradlew: line 263: 25154 Killed    "$JAVACMD" "$@"
./gradlew: line 263: 36516 Killed    "$JAVACMD" "$@"
```

**没有任何 Java 异常，进程被 Linux OOM Killer 直接干掉。** 日志里只有一行 `Killed`。

### 2.2 根因

四种表现，一条链：

```
容器内存上限（约 2 GiB，0 swap）
   │
   ├─ 为了不被 OOM Killer 杀 → 把 JVM 参数压到极限
   │     org.gradle.jvmargs = -Xmx832m -XX:MaxMetaspaceSize=352m
   │                          -XX:ReservedCodeCacheSize=64m -XX:+UseSerialGC
   │     kotlin.daemon.jvmargs = -Xmx320m ... ReservedCodeCacheSize=64m
   │
   ├─ 结果 1：Metaspace 352m 不够 Kotlin 编译器加载类   → 故障 B、C
   ├─ 结果 2：CodeCache 64m 不够 Android Lint 的 JIT   → 故障 A
   └─ 结果 3：压到够用就超过容器总量 → OOM Killer       → 故障 D
```

**三个约束互相矛盾，按下葫芦浮起瓢。** 日志里能直接看到当时在反复手调参数——
七次构建观测到七个不同的堆配置：

```
max heap 213.3 MiB / metaspace 480 MiB
max heap 226.6 MiB / metaspace 400 MiB
max heap 253.3 MiB / metaspace 380 MiB
max heap 253.3 MiB / metaspace 400 MiB
max heap 293.3 MiB / metaspace 300 MiB
max heap 300.0 MiB / metaspace 520 MiB
max heap 466.6 MiB / metaspace 350 MiB
```

堆越调越小，Metaspace 越调越大——这是在和一个**总量固定**的约束做零和博弈。
`AGENTS.md` 第 3 节那一大段"低内存沙盒分步执行"的 shell 脚本（含 `pgrep ... | xargs kill` 手动杀 Kotlin daemon），就是这场博弈留下的疤痕。

### 2.3 `CodeCache` 这一条特别值得说

`ReservedCodeCacheSize=64m` 是整套配置里**最不该压的一项**，原因：

- CodeCache 存的是 JIT 编译后的机器码，**不占 Java 堆**，它在 JVM 的 native 内存区
- 压它省不下多少 RSS，但 Android Lint 要跑几百个 detector，JIT 产物量很大
- 耗尽之后 JVM 不会抛 `OutOfMemoryError`，而是**停止 JIT 并降级到解释执行**，
  表现成各种位置古怪的 `Failed to notify build listener`

AGP 默认不设 `ReservedCodeCacheSize`（用 JVM 默认 240m 左右）。**这一项是被人为压下来的，收益极小，代价是 lint 必崩。**

---

## 三、比故障更严重的：证据链问题

### 3.1 两份"测试回执"是同一份文件

交接包里 `docs/test-receipts/` 下两个文件：

```
main-ticket-app-unit.log   17,489 B
main-ticket-m5.log         17,489 B
```

`diff` 之后——**除了 `BUILD SUCCESSFUL in 18s` / `in 24s` 这一行的秒数，内容完全相同。**
同一次构建存了两个名字，看起来像两项独立验证。

### 3.2 回执里没有任何测试结果

两份日志里 `tests completed` / `PASSED` / `Test > ` 的命中数都是 **0**。全部内容就是任务清单加一行：

```
> Task :app:testDebugUnitTest

BUILD SUCCESSFUL in 18s
237 actionable tasks: 2 executed, 235 up-to-date
```

**这不是造假，是回执格式本身无法证明任何事。** 根因在构建脚本：

```
grep -rn "testLogging|junitXml|showStandardStreams" build-logic/ app/build.gradle.kts
→ 无输出
```

Gradle 的 `test` 任务**默认完全静默**，不配 `testLogging` 就永远不会打印测试数。
所以"跑过测试"和"测试任务是缓存命中跳过了"在日志上长得一模一样。

### 3.3 "40 组 143 项"查无实据

HANDOFF.md 说"完整模块 JVM 的 40 组 143 项通过发生于更早的 `b20f5d0` 阶段"。

- 全部 41 个归档日志里，`tests completed` 命中数 = **0**
- 仓库里 `@Test` 实际数量 = **149**，分布在 **42 个测试类**

149/42 和宣称的 143/40 对不上。可能是 `b20f5d0` 之后又加了 6 个测试、2 个类——**合理，但无从验证**，因为没有任何一份日志记录过测试计数。

> 我上一轮一直说"149 个测试全绿是安全网"。**现在必须收回这个说法**：
> 没有任何归档证据表明这 149 个测试在当前源码上跑过并通过。

### 3.4 HANDOFF 自相矛盾的一处

- 第 3 节说：「**本次没有重新执行** Android Gradle 编译、JVM 测试、Lint 或构建 APK」
- 最后一节「本次主票入口整理」说：「Debug Kotlin 编译及 app Debug JVM 单元测试、主/联票桥 Node 测试和发布检查脚本的 Python 测试**通过**」
- 而随包的两份回执**正是 Gradle `:app:testDebugUnitTest` 的日志**

三者不一致。最可能的解释：主票整理是在写 HANDOFF 之前单独做的（回执时间戳 11:54 和 HANDOFF 同时），第 3 节的"本次"指的是更窄的范围。**但读者无法从文档判断哪句对应哪个时间点。**

---

## 四、其余真实问题（非失败，但记在案）

| # | 现象 | 出处 | 性质 |
|---|---|---|---|
| 1 | 3 个 native 库无法 strip | `release-final-build-complete.log:557`<br>`libandroidx.graphics.path.so` / `libdatastore_shared_counter.so` / `libsqlcipher.so` | 体积偏大，非故障。与我之前算的「native 是 Release 包大头」互相印证 |
| 2 | Tink `serializeEncryptedKeyset` 已废弃 | `EnvelopeKeyManager.kt` 的 554/569/659/673/723 行，**5 处**，每次编译都刷 | F1 加密区，暂不动，但要登记 |
| 3 | `ConnectionsPlugin.kt:143` 多余的 `!!` | 非空接收者上的 `!!` | 一行可修 |
| 4 | 16 KiB 对齐检查通过 | `checkReleaseNativeLib16KbAlignment` 在多份日志中存在且无报错 | ✅ 这个门禁是有效的 |
| 5 | 最后一次完整 Release 构建成功 | `release-final-build-complete.log:594`<br>`BUILD SUCCESSFUL in 58s / 507 tasks: 54 executed, 453 up-to-date` | 但 453 个 up-to-date 说明是增量，不是干净构建 |

---

## 五、解决方案

### 🔴 S1 — 改 JVM 参数（直接消灭 A/B/C/D 四个故障）

**不要再在 2 GiB 容器里调参数了，这个零和博弈没有解。**

```properties
# gradle.properties —— 开发机/CI（≥ 8 GiB）默认
org.gradle.jvmargs=-Xmx4g -XX:MaxMetaspaceSize=1g -XX:+UseG1GC -Dfile.encoding=UTF-8
kotlin.daemon.jvmargs=-Xmx2g -XX:MaxMetaspaceSize=768m -XX:+UseG1GC
# ReservedCodeCacheSize 直接删掉，用 JVM 默认（约 240m）
org.gradle.parallel=true
org.gradle.workers.max=4
org.gradle.caching=true
org.gradle.configuration-cache=true
```

```properties
# gradle-lowmem.properties —— 只在 2 GiB 容器用，通过 -Dorg.gradle.jvmargs 覆盖
# 关键：CodeCache 不压到 64m，至少 128m；宁可牺牲 heap
org.gradle.jvmargs=-Xmx700m -XX:MaxMetaspaceSize=512m -XX:ReservedCodeCacheSize=128m -XX:+UseSerialGC
```

**三条具体理由**：
1. `ReservedCodeCacheSize=64m` → **删除或至少提到 128m**。它不占 Java 堆，压它省不下 RSS，却让 lint 必崩。这是本次最高性价比的一行改动。
2. `MaxMetaspaceSize` 从 352m 提到 ≥512m。Kotlin 编译器加载类量大，352m 在 13 个模块的工程上不够。
3. `UseSerialGC` 在 ≥2g 堆上换成 G1。SerialGC 只在极小堆才划算。

**如果 2 GiB 容器是硬约束**，那就承认「这个环境跑不了完整 `check`」，而不是靠分步 + 手动杀 daemon 硬凑。正确做法是把 lint 和 release 构建挪到 CI，本地只跑编译和单测。

### 🔴 S2 — 让测试回执能证明事情（根治 3.2/3.3）

```kotlin
// build-logic/.../AndroidLibraryConventionPlugin.kt 与 AndroidApplicationConventionPlugin.kt
tasks.withType<Test>().configureEach {
    testLogging {
        events("passed", "skipped", "failed")
        exceptionFormat = TestExceptionFormat.FULL
    }
    // 关键：无论成败都打印汇总，让日志本身成为可信回执
    afterSuite(KotlinClosure2<TestDescriptor, TestResult, Unit>({ desc, result ->
        if (desc.parent == null) {
            logger.lifecycle(
                "[test-summary] ${project.path} :: " +
                "${result.testCount} tests, ${result.successfulTestCount} passed, " +
                "${result.failedTestCount} failed, ${result.skippedTestCount} skipped"
            )
        }
    }))
}
```

然后把 `build/test-results/**/*.xml` 一起归档。
**验收标准**：任何一份回执必须能回答「跑了多少个、过了多少个」。做不到就不叫回执。

同时加一条规矩：**回执文件名必须和它实际记录的命令一一对应**，禁止一次运行存两个名字。

### 🟡 S3 — 区分"跑过"和"缓存命中"

`237 actionable tasks: 2 executed, 235 up-to-date` 里的 `testDebugUnitTest` 可能一个测试都没跑。
交付前的验证跑必须用：

```bash
./gradlew testDebugUnitTest --rerun-tasks   # 或至少先 cleanTest
```

否则回执证明的是"Gradle 认为不需要重跑"，不是"测试通过了"。

### 🟡 S4 — HANDOFF 格式改造

现在的问题是**叙述性文字无法区分时间点**。建议改成表格，每行必须有可验证出处：

| 验证项 | 命令 | 执行于（commit） | 时间 | 结果 | 回执文件 |
|---|---|---|---|---|---|
| Node 桥测试 | `node --test app/src/test/js` | `62f7635+2` | 11:48 | 12/12 pass | `receipts/node-bridge.log` |
| Gradle 单测 | — | — | — | **未执行** | — |
| Release 构建 | — | — | — | **未执行** | — |

**空着的格子比一段"本次没有重新执行……"的散文有用得多。**

### 🟢 S5 — 三个小修

1. `EnvelopeKeyManager.kt` 5 处 Tink 废弃 API：**不要现在改**（F1 加密冻结区）。加 `@Suppress("DEPRECATION")` 并在 `PLAN.md` 第 2 节登记一个 `D-07 Tink API 迁移`，让它从"每次编译刷屏的噪声"变成"有登记的待办"。
2. `ConnectionsPlugin.kt:143` 的多余 `!!`：删掉，一行。
3. 3 个无法 strip 的 native 库：和我之前提的 ABI splits 一起处理（Release 砍 `armeabi-v7a`），收益比 strip 大。

---

## 六、这次分析改变了我之前的两个判断

### ① 收回"149 个测试是拆分的安全网"

我在《里程碑编排》里把「149 个 `@Test` 全绿」写成 M1→M6 的准入条件和 `PluginManager` 拆分的安全网。
**现在证据不支持这个前提**：没有任何归档日志证明这些测试在当前源码上跑过。

**M1 必须加一条前置步骤**：先在恢复好的环境里跑一次 `--rerun-tasks` 的完整测试，
拿到带计数的回执，建立**真实基线**。在那之前，"149 全绿"只是一个假设。

### ② `docs/HANDOFF.md` 不该进 `docs/`

它是一次性的移交信，却和 `PLAN.md`（需求唯一来源）放在同一个目录，
而 `AGENTS.md` 又要求 AI 必读 `docs/` 下的多个文件。结果是：
**一份带时效性、含自相矛盾陈述的临时文档，获得了和需求文档同等的权重。**

建议挪到 `delivery-notes/HANDOFF-<date>-<commit>.md`，并在文件头第一行写明
「本文件记录某次交付的瞬时状态，不构成需求或接口约定；与 `PLAN.md` 冲突时以后者为准」。

---

## 七、我没能验证的

1. **这些日志对应的 commit 无法确认。** 日志里没有 commit hash，我只能按文件名推测阶段（m4/m5/release/contrast）。`b20f5d0` 和 `62f7635` 这两个 hash 只出现在 HANDOFF.md 的叙述里，归档日志里一次都没出现。
2. **没有 `build/test-results/` 的 XML。** 归档里只有 stdout 日志，所以"143 项"既不能证实也不能证伪。
3. **故障 D 的 `Killed` 没有 dmesg 佐证。** 我判断是 Linux OOM Killer，依据是「无 Java 异常 + 进程被 SIGKILL + 同批次日志显示内存紧张」，但没有内核日志。
4. **`CodeCache` 64m 是 lint 崩溃主因——这是我的推断。** 依据是报错原文 `Out of space in CodeCache for adapters` 和配置值直接对应，但我**没有通过改大参数重跑验证**（环境里没有 JDK）。建议你先只改这一项重跑一次 `lintVitalRelease` 验证。
5. **两份回执"同一次运行"是基于内容 diff 的判断。** 也可能是两次运行恰好产生了完全相同的 453 个 up-to-date 任务列表——但那同样说明回执没有区分度。

---

*本文件仅为分析。云盘内容未做任何修改。*
*配套：`kira_本轮改动交接.md` · `kira_重构里程碑编排.html` · `kira_插件开发套件_重构分析.md`*
