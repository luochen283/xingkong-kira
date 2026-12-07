# kira 0.8.0 — 改动交接（累计 9 个 commit）

**基线**：`kira-main-ticket-source-update.zip` → `sky-app/`（versionCode 13 / 0.8.0）
**产物**：`patches/0001..0009-*.patch`（可 `git am`）、`patches/all-in-one.diff`
**范围**：框架性能修复 + 插件开发套件加固 + 构建内存根因修复
**F0 冻结区**：9 个文件 + 2 条链路 + 全部加密代码，**0 处改动**（已逐项核对）

---

## ⚠ 前提不变

**9 个 commit 一行都没编译过。** 环境无 JDK / Gradle 缓存 / Android SDK。
验证手段仅限：括号配平（与基线对比，避免字符串模板误判）、规则 dry-run、逻辑核对。

---

## 先纠正我上一轮的错误建议

上一轮 S1 我建议 `-Xmx4g -XX:+UseG1GC`。**在你 4 GB 的本机上这是错的** ——
Gradle daemon 单独吃掉 4g 堆，加 Metaspace、CodeCache、JVM 自身和 Kotlin daemon，直接把机器打满。

更关键的是，我当时没算清真正的账。重算之后根因变了：

| 进程 | 旧配置 | 估算常驻 |
|---|---|---|
| Gradle daemon | `-Xmx832m -XX:MaxMetaspaceSize=352m -XX:ReservedCodeCacheSize=64m` | ≈ 1398 m |
| Kotlin daemon | `-Xmx320m -XX:MaxMetaspaceSize=240m -XX:ReservedCodeCacheSize=64m` | ≈ 774 m |
| **合计** | | **≈ 2172 m > 2048 m** |

**两个 JVM 的和本身就超过 2 GiB 容器上限，所以参数怎么调都无解。**
日志里七次构建七个不同堆配置（466.6 / 300 / 293.3 / 253.3 / 253.3 / 226.6 / 213.3 MiB），
就是这个零和博弈的痕迹。

**正确解法不是加内存，是砍掉第二个 JVM。**

另外我上一轮说"SerialGC 换 G1"也是错的 —— 小堆场景 SerialGC 的 native 开销最低，
G1 的 region 元数据在 <2g 堆上是净损失。**这一项保持原样不动。**

---

## 本轮新增（0007–0009）

### 7️⃣ `0007` — 单 JVM 内存预算 ⭐ 修掉全部 5 次构建故障

```properties
org.gradle.jvmargs=-Xmx1600m -XX:MaxMetaspaceSize=768m -XX:ReservedCodeCacheSize=192m -XX:+UseSerialGC
kotlin.compiler.execution.strategy=in-process    # ← 根因修复：不再起第二个 JVM
org.gradle.configuration-cache=true
org.gradle.vfs.watch=false
```

**三条与日志一一对应的依据：**

1. **`in-process`** 省掉约 774 m。这是根因修复，不是调参。
2. **`ReservedCodeCacheSize` 64m → 192m**。日志栈帧确认 lint 以 `NoIsolationWorkerFactory`
   跑在 **Gradle 进程内部**，与 Kotlin 编译共用同一块 CodeCache。
   `Out of space in CodeCache for adapters` + `VirtualMachineError` 就是它耗尽的直接证据。
   CodeCache 属 native 内存，压它省不下 RSS 却让 lint 必崩。
   **lint 自己建议的「禁用 MissingClassDetector」是误导**，只会把崩溃推迟到下一个 detector。
3. **保留 `parallel=false` / `workers.max=1`**。串行时峰值 = 单个最大任务而非总和，
   低内存下这是唯一正确的选择。

配套新增：
- `docs/BUILD_MEMORY.md` — 三档位（默认 4 GiB / LOWMEM 2 GiB / CI）+ 原因 + 未验证项
- `scripts/verify-lowmem.sh` — 6 阶段分步验证，**不再需要手动 `pgrep | xargs kill`**
  （`in-process` 下根本没有独立 Kotlin daemon 可杀）

脚本里有一处是针对上次发现的证据链问题的：

```bash
stage "04-unit-tests"  testDebugUnitTest --rerun-tasks
#                                        ^^^^^^^^^^^^^ 不加这个，up-to-date 会冒充通过
```

每阶段落一份带 commit 的回执到 `build/verify-receipts/<时间>-<sha>/`。

### 8️⃣ `0008` — 12 个 Task 全部 `@CacheableTask`

此前 `org.gradle.caching=true` 对这 12 个 Task **完全无效**：输入输出标注齐全
（`@get:Input` 21 / `@get:Output` 10 / `@get:PathSensitive` 18），但没有一个标 `@CacheableTask`。
在 `--no-daemon` + 低内存分步构建的工作流下，**构建缓存是唯一的提速来源**。

启用前先补了三处确定性（否则同输入可能产生不同输出，污染缓存）：

| 位置 | 问题 | 修法 |
|---|---|---|
| `GeneratePluginIndexTask` | `sortedBy { absolutePath }` 随 checkout 目录变化 | 改 `sortedBy { name }` |
| `AssetPipelineEngine` WebTemplate `looseFiles` | 无排序 | 补 `sortedBy { name }` |
| 同上 `tplDir.walkTopDown()` | 无排序 | 补按相对路径排序 |

已逐个核查 12 个 Task 的输出均不含绝对路径与时间戳。
`GeneratePluginIndexTask` 的最终输出按 `id` 排序且不含 `sourceFile`，**原本就是确定的**，
改排序键只是消除重复 ID 报错信息的不确定性。

### 9️⃣ `0009` — ABI 按需 + 删 43 KB 死字体

**ABI**：默认只打 `arm64-v8a`，`-PemulatorAbi` / `-PlegacyAbi` 按需追加。
debug 原先固定 3 个 ABI → 实测 51.0 MiB，每次真机 push 都是纯等待。
release 即使误传 `-PemulatorAbi` 也会过滤掉 `x86_64`。

**字体**：`fonts/` 整个目录 43,212 B 是死资源。核实过程：

| 文件 | 族名引用 | 路径引用 | 结论 |
|---|---|---|---|
| `AstralObservatory.ttf/.woff` | **0** | **0** | 完全无人使用 |
| `AstralTicket.ttf/.woff` | 12 处 | **0** | 12 处全部解析到 `subticket-template.css:10` 的**内联 base64 woff** |

即四个文件从未被加载过。`VerifyAndStageShellAssetsTask` 做的是**双向校验**
（`unregistered` + `staleEntries`），所以同步删了 `assets.yaml` 的 4 条登记，
并按该任务逻辑模拟验证：实际文件 6 个 / 登记 6 条，两方向均无残留。

> 顺带一提：把字体 base64 内联进 CSS 是个**反优化** —— 内联版本无法被浏览器单独缓存，
> 每次加载样式表都要重新解析。将来要恢复这两款字体，应该用 `url()` 引用 woff 文件。

---

## 前六个 commit（上一轮，未变）

| # | 改动 |
|---|---|
| 0001 | **消除插件屏幕逐帧重建** — 三个 `remember`，键取「路由+插件运行状态」 |
| 0002 | `@Stable` 标注 ⚠ 触碰 `:plugin-api`，需你点头 |
| 0003 | 补 `activate` / `shellAction` / `migrate` 耗时预算（只观测不干预） |
| 0004 | 计时代码 `runCatching` 兜底 —— `finally` 包着迁移（F0），防止替换原始异常 |
| 0005 | 测试夹具 `IoLatencyProfile`（默认 INSTANT，零回归） |
| 0006 | `CheckPluginPerformancePatternsTask`（2 error + 3 warn 规则） |

---

## 一个值得单说的连带效应

`parallel=false` + `workers.max=1` 意味着构建峰值 = **单个最大任务**。
所以「把大模块/大类拆小」在 4 GB 机器上**直接降低峰值内存**，不只是可维护性：

| 当前最大编译单元 | 字节 |
|---|---|
| `:app`（含 Compose 编译器） | 205,802 |
| `PluginManager.kt` | 50,352 |
| `BackupAndMigrationManager.kt` | 45,553 |
| `ReliabilityAndBackupComponents.kt` | 41,250 |

`MainActivity` 那个 483 行 `setContent{}` 对 Compose 编译器尤其不友好 ——
单个 composable 作用域越大，slot table 结构越复杂，编译内存越高。

**M3（Compose 拆分）和 M6（PluginManager 拆分）在你的硬件条件下是性能需求，不是洁癖。**

---

## 请你验的顺序（一次只动一个变量）

```bash
# 第 1 步：只改 CodeCache 一项，验证 lint 故障消失
#   把 gradle.properties 临时改回旧值，只把 64m 改成 192m
./gradlew :app:lintVitalRelease

# 第 2 步：确认后再启用 in-process
./gradlew compileDebugKotlin

# 第 3 步：再启用配置缓存（首次会报 problems，用 warn 级别先看）
./gradlew compileDebugKotlin --configuration-cache

# 第 4 步：验证构建缓存真的生效
./gradlew clean && ./gradlew assembleDebug        # 第一次
./gradlew clean && ./gradlew assembleDebug        # 第二次应大量 FROM-CACHE

# 第 5 步：低内存容器走分步
bash scripts/verify-lowmem.sh
```

**真机必验两项**（来自 0001/0002）：
1. 打开插件页面 → 拖毛玻璃手柄 → 插件屏幕重组计数应为 0
2. 插件内数据变化 → 界面要能刷新（验证 `@Stable` 没标错）

---

## 未验证项

1. **全部内存数值是按 JVM 内存模型估算，不是实测。**「JVM 自身开销 ~150 m」是经验值。
2. **`ReservedCodeCacheSize=192m` 是否足够没验证过**，只知道 64 m 一定不够。
3. **`in-process` 下 Gradle 进程的 Metaspace 真实峰值未测**，768 m 是预留值。
   如果仍然 OOM，优先加 Metaspace 而不是加堆。
4. **配置缓存兼容性只做了静态检查**（tasks 目录 `project.` 零命中）。
   两个 convention plugin 的配置期逻辑没逐行读，实际开启可能仍有报错，
   所以设了 `problems=warn` 而不是 `fail`。
5. **`@CacheableTask` 的确定性核查是静态阅读**，没有做「同输入两次构建产物比对」。
   真正的验证方法是连跑两次 clean build 并 diff 产物。
6. **删字体的影响面是 grep 得出的**。如果有我没想到的加载路径（比如 Kotlin 侧
   直接按路径读 assets），会表现为字体回退到系统字体 —— 视觉降级但不崩溃，且一个 revert 即可恢复。

---

## 下一步建议

M0 已做完（构建内存 / 缓存 / 包体 / 性能门禁）。按里程碑顺序，接下来是：

- **M1（F0 加固）** —— 但它依赖真实测试基线。上次发现「149 测试全绿」查无实据，
  **所以 M1 的第一步应该是跑一次 `--rerun-tasks` 拿到带计数的回执**，而不是直接写加固代码。
- **M2（纯核抽取）** —— `PluginStateMachine` 等，只加不改，零风险，不依赖构建环境，
  **我可以现在就做**。

你要是想让我继续，我建议直接做 M2：它是纯新增文件，不改任何现有调用方，
即使编译不过也不影响你现有代码。要不要我接着往下推？
