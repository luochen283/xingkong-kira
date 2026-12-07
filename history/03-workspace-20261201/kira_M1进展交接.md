# M1 进展交接（累计 11 个 commit）

**产物**：`patches/0001..0011-*.patch` · `patches/all-in-one.diff`
**本轮新增**：`0010`（M1①）、`0011`（M1⑤）

---

## 关于"先拿测试基线"这件事

上一轮我说 M1 第一步应该是你跑 `--rerun-tasks` 拿基线。**想了一下这个判断不完全对。**

M1 本身就是**写测试**。新写的测试不依赖旧测试是否可信 —— 恰恰相反，**它们正在建立基线**。
需要旧基线的是 M6（拆 `PluginManager` 时要确认"拆之前是绿的"），不是 M1。

所以直接做了。但有一条没变：**这两个新测试我也没跑过**，它们现在只是源码。

---

## `0010` — M1① 锁定 `teardownActiveLocked` 的 7 步顺序

### 为什么要写

那 7 步的顺序**本身就是安全保证**，源码注释写着
「Close admissions atomically before deactivate; never release resources under in-flight writes」，
但这个约束只存在于一个 38 行函数的语句排列里。

**更关键的是：已有测试覆盖不到它。** `M5ResourceLedgerMemoryAndLeakTest` 验的是终态
（账本归零、泄漏看守收两个对象、弱引用可回收）。把 `releaseAllForPlugin` 挪到
`deactivate()` 之前，**那个测试依然全绿**。

### 怎么做到不改 F0 一行

不新增任何生产钩子，只用两个已有观测点：

| 观测点 | 时刻 | 断言 |
|---|---|---|
| 插件自己的 `deactivate()` | 步骤 ② | 作用域仍活、服务仍可查、句柄与订阅仍在 |
| `deactivatedObjectLeakWatcher` | 步骤 ⑦ | 已全部释放 |

由此锁住「② 早于 ③④⑤」和「⑦ 晚于全部」。

两个用例：
1. 顺序序列断言 + deactivate 时刻的 4 项状态探测 + 终态断言
2. `deactivate()` 抛异常后剩余 4 步仍必须跑完（守住 `runCatching` 边界）

### 写的过程中我自己错了两次，都修了

**错误 1**：原本用 `getContextIfActive()` 判断"实例是否仍在"。
查 `runStopOperation` 发现它在进入 teardown **之前**就置了 `record.stopping = true`，
而 `getContextIfActive` 的实现是 `takeUnless { it.stopping || it.stopFailed }`，
所以此刻必然返回 `null`。**这是正确行为**（对外宣告插件正在停止），不是步骤提前。
断言已删除并在代码里写明原因。

**错误 2**：原本写了第三个用例验证 `NonCancellable`。
但 `deactivatePlugin` 内部是 `kernelScope.async(start = UNDISPATCHED)`，
而 `kernelScope` 持有自己的 SupervisorJob —— **调用方的取消根本传不进去**，
`withContext(NonCancellable)` 的效果被完全掩盖，从外部观测不到差异。

这个用例无论实现对错都会绿。**删了，并在文件里写明为什么不测** ——
留一个假绿比没有更糟。真要覆盖它需要能注入 `kernelScope`，那属于改 F0 结构，不在 M1 范围。

---

## `0011` — M1⑤ 消灭 `AtomicFileIo` 的数据丢失窗口

### 我上一轮提的方案是错的，先否掉

上一轮建议：启动时若 `X.tmp` 存在而 `X` 不存在，把 `.tmp` 提升为 `X`（前滚恢复）。

**不成立。** `writeBytesAtomic` 的序列是：

```
① FileOutputStream(tmp)   ← tmp 此刻已创建（内容为空）
② write + flush + fsync
③ moveAtomically
```

若在 ② 中途被杀**且 target 是首次写入**（原本不存在）→ `X` 缺失、`X.tmp` 残缺。
而「写一半崩」和「rename 前崩」**从文件系统状态上无法区分**。

无条件前滚会把残缺文件当成有效数据提升 —— 把「丢失一次未确认的写入」换成
「静默写入损坏数据」，**更糟**。

### 实际修法：消灭窗口，而不是事后恢复

第三层回退从 `delete + rename` 改为「让位 → 就位 → 清理」：

```
① target     -> target.rollback   让位（不删除）
② target.tmp -> target            就位（失败则立刻把 ① 放回去）
③ delete target.rollback          清理
```

**任何时刻磁盘上都至少有一份完整数据。** 启动清理据此分流：

| 残留 | 正式文件 | 处理 | 理由 |
|---|---|---|---|
| `X.tmp` | 任意 | 删除 | 完整性不可判定 |
| `X.rollback` | 存在 | 删除 | 新文件已就位，备份陈旧 |
| `X.rollback` | 缺失 | **恢复** | 备份必定是完整的、曾提交过的旧数据 |

**恢复对象只会是 `.rollback`，永远不会是 `.tmp`。** 这是两个方案的本质区别。

新增 `lastRestoredCount` 供诊断：不为 0 说明该设备上 `Files.move` 曾经真的失败过
—— 这个信号本身比恢复动作更有价值。

### 测试

7 个用例，覆盖三种崩溃时序 + 正常路径 + 失败路径 + 多根目录。
其中专门有一个 **`orphan tmp without rollback is deleted and never promoted`**，
就是用来锁死上面那个错误方案的。

### F0 改动边界

diff 显示删除行只有 9 行，全部集中在第三层回退分支和清理函数的实现里。
**未触碰**：前两层 `Files.move`、`writeBytesAtomic` / `writeStreamAtomic` 的 fsync 时序、
`FilterOutputStream` 包装（Tink 认证标签那段）。

---

## M1 剩余项与我的判断

| 项 | 状态 | 说明 |
|---|---|---|
| ① teardown 顺序断言 | ✅ `0010` | |
| ② `PluginResourceLedger` 回归 | ⚠️ **我之前判断错了** | 见下 |
| ③ `onTrimMemory` 链路 | ⚠️ **我之前判断错了** | 见下 |
| ④ `androidTest` | ❌ 未做 | 见下 |
| ⑤ `AtomicFileIo` 加固 | ✅ `0011` | |

### ②③ 的更正

我之前说「`PluginResourceLedger` 测试目录仅 3 行提及、`onTrimMemory` 仅 3 行」，
据此判断覆盖不足。**那是 grep 计数方式导致的误判。**

实际存在 `M5ResourceLedgerMemoryAndLeakTest.kt`，两个用例已经覆盖：
- 停用释放协程/订阅/未关流/任务 + 泄漏看守收到两个对象 + 弱引用可被 GC
- 空闲 5 分钟自动停用 + `onTrimMemory(20)` 转发 + `currentTrimLevel` 断言

**覆盖是够的，缺的只是"顺序"那一维** —— 已由 `0010` 补上。
所以 ②③ 我认为**不需要再加测试**，重复造轮子没有价值。

### ④ `androidTest` 我没做

需要连接设备或模拟器才有意义。在没有 SDK 的环境里写出来的 `androidTest`
只是永远不会被执行的源码，**写了反而会让人误以为有覆盖**。

建议等你本地环境恢复后，第一批写这三个（优先级从高到低）：
1. SQLCipher 真实事务 + 进程被杀后的恢复
2. `onTrimMemory` 在真机低内存下的实际触发链路
3. WebView 池的生命周期与 `purgeTransientGpuCaches`

---

## 验证顺序

```bash
# 这两个新测试跑起来不需要设备，只要 JVM
./gradlew :kernel:testDebugUnitTest --tests '*M1TeardownOrderInvariantTest*' --rerun-tasks
./gradlew :capabilities:security:testDebugUnitTest --tests '*M1AtomicFileIoCrashWindowTest*' --rerun-tasks

# 确认没有破坏既有测试
./gradlew testDebugUnitTest --rerun-tasks
```

**`0010` 的两个用例如果一上来就红**，大概率是我对 `UnconfinedTestDispatcher` 下
`resourceLedger` 快照时机的理解有偏差 —— 优先看 `handlesAtDeactivate` / `subscriptionsAtDeactivate`
的实际值，而不是直接改断言。

---

## 未验证项

1. **两个新测试文件都没编译过，更没跑过。** 所有 API 签名逐个比对过存在性，
   但类型推导、`suspend` 上下文、Compose `registerScreen` 的 lambda 签名都没验。
2. **`0011` 的三种崩溃状态是手工构造的磁盘布局**，不是真的杀进程产生的。
   真实验证需要在 `M3BackupMigrationAndKillStressTest` 的 100 次 kill 压测里
   注入「`renameTo` 前被杀」这个具体时序 —— 那需要能 mock `Files.move` 失败，
   我没做。
3. **第三层回退本身是否真的会被触发，仍然未知。** 我只是让它在被触发时不丢数据。
   `lastRestoredCount` 就是为了回答这个问题而加的。
4. **`ROLLBACK_SUFFIX` 文件可能被其他清理逻辑误删。** 我检查了
   `KernelStorageCoordinator.performStartupTmpCleanup` 的根目录列表，
   但没有全仓搜索所有 `deleteRecursively` 的调用点。
   如果 `.rollback` 落在某个会被整目录删除的路径下，恢复就失效了。

---

## 下一步

M1 的 ①⑤ 做完了，②③ 判定为已覆盖，④ 需要设备。
按里程碑，接下来是 **M2（纯核抽取：`PluginStateMachine` / `QuarantinePolicy` / `MemoryReclaimPolicy`）**
—— 纯新增文件、不接线、零风险，不依赖构建环境。

要我继续吗？
