# M2 进展交接（累计 13 个 commit）

**产物**：`patches/0001..0013-*.patch` · `patches/all-in-one.diff`
**本轮新增**：`0012`（`PluginStateMachine`）、`0013`（`QuarantinePolicy` / `MemoryReclaimPolicy`）

---

## M2 的零风险保证

三个策略对象**全部没有生产调用方**，已逐个 grep 核实：

```
QuarantinePolicy       0 处
MemoryReclaimPolicy    0 处
PluginStateMachine     0 处
```

**删掉这四个文件，工程行为完全不变。** M2 只负责把隐式规则显式化并证明等价，
接线是 M6 第 6.4 步的事。

| 文件 | 行数 | 性质 |
|---|---:|---|
| `PluginStateMachine.kt` | 288 | 新增 |
| `KernelPolicies.kt` | 171 | 新增 |
| `PluginStateMachineEquivalenceTest.kt` | 393 | 新增 |
| `KernelPoliciesEquivalenceTest.kt` | 288 | 新增 |
| | | **35 个新 `@Test`** |

---

## `0012` — `PluginStateMachine`

`PluginState` 有 7 个状态，但合法迁移关系此前从未被声明过。
现在是一张 `(状态, 事件) → Transition` 表，16 个事件每个都标注了来源行号。

### 完整迁移矩阵

```
                            REGI  ACTI  INAC  DISA  UNIN  QUAR  DATA
Bootstrap                     ·     ·     ·     ·     ·     ·     ·    ← 走 initialState()
InstantiationFailed         QUAR    ·   QUAR    ·     ·     ·     ·
DowngradeDetectedOnActivate  DATA   ·   DATA    ·     ·     ·     ·
ActivateSucceeded           ACTI  ACTI  ACTI    ·     ·     ·     ·
ActivateFailed              QUAR    ·   QUAR    ·     ·     ·     ·
StopOperationFailed         DATA  DATA  DATA  DATA  DATA  DATA  DATA  ← 兜底，无守卫
Deactivate                    ·   INAC    ·     ·     ·     ·     ·
Disable                     DISA  DISA  DISA  DISA    ·   QUAR  DATA  ← 故障态保留
Enable                      REGI    ·   REGI  REGI    ·   REGI    ·
Uninstall                   UNIN  UNIN  UNIN  UNIN    ·   UNIN  UNIN
Reinstall                     ·     ·     ·     ·   REGI    ·     ·
ReinstallIntoDowngradeLock    ·     ·     ·     ·   DATA    ·     ·
Quarantine                  QUAR  QUAR  QUAR  QUAR    ·   QUAR  QUAR
LockData                    DATA  DATA  DATA  DATA    ·   DATA  DATA
RegisterFailed              QUAR    ·     ·     ·     ·     ·     ·
LazyRegisterFailed          QUAR    ·     ·     ·     ·     ·     ·
```
（`Enable` 列显示的是 `hasInstance = false` 的结果；为 true 时落 `INACTIVE`）

### 过程中改对了两处

**① `RegisterFailed` / `LazyRegisterFailed` 初版建模过宽。**
我一开始写成「任何状态 → QUARANTINED」，因为赋值语句本身确实没有守卫。
回查**调用点**之后收紧为「仅 `REGISTERED`」：

- `registerSinglePluginRecord` 唯一调用点是 `bootstrap(:327)`，
  而 `:318-325` 明确跳过了 `safeMode` / `DISABLED` / `UNINSTALLED` / `QUARANTINED` / `DATA_LOCKED`
- `ensurePluginRegisteredLocked` 的 `:566` / `:639` 都紧跟在把状态设为 `REGISTERED` 之后，
  且都带 `record.instance == null` 守卫

放宽是安全的超集，但**会丢掉「调用点用错了」的检测能力**。

**② `Transition.Reject` 的语义必须澄清。**
原实现里绝大多数"拒绝"是**幂等静默返回**，不是异常：

| 场景 | 原码 |
|---|---|
| `setPluginEnabled(true)` 对 ACTIVE | `return@withLock`（注释：must not create a second live session） |
| `uninstallPlugin` 对已卸载 | `return false` |
| `activatePlugin` 对 DISABLED | `return false` |

已在 KDoc 写明：**`Reject` = 保持原状态并按原约定返回，不得当成错误处理**。
M6 接线时搞错会把一批正常的幂等调用变成故障。

---

## `0013` — `QuarantinePolicy` / `MemoryReclaimPolicy`

### `QuarantinePolicy`

原逻辑与「读账本 → 更新计数 → fsync 写回 → 再判定」交织在 80 行函数里，
想验证滑动窗口边界必须先造出完整磁盘账本。拆成三个纯函数后可直接穷举。

**最易写错的一条**：`foldConsecutiveBootCrashes` ——
同一个 `bootSession` 内连崩多次**只计一次**。
否则一次启动里插件连崩 3 次就会被误判成「连续 3 次启动崩溃」而自动隔离。

**阈值用转引用而非复制**：

```kotlin
const val WINDOW_CRASH_THRESHOLD: Int = CrashAttributionEngine.WINDOW_CRASH_THRESHOLD
```

复制数值会产生双份事实源。唯一无法转引用的是 `MAX_RETAINED_TIMESTAMPS` ——
原实现 `:139` 是**裸字面量** `.takeLast(16)`，没有对应常量。
已在注释和测试断言里标注，M6 接线时应把那处字面量替换掉。

### `MemoryReclaimPolicy`

重点是 `reclaimsVisiblePlugin` 的**非单调性**。原码：

```kotlin
val forceAll = level >= 20 || level == 15
```

所以 **15 触发、16 不触发、20 又触发**。这种条件只测边界会漏，
用例逐档断言了 5 / 10 / 15 / 16 / 20 / 40 / 60 / 80。

`TrimLevel` 常量在本对象内重新声明，使纯核**不依赖 Android**，可在 JVM 单测直跑。

---

## 又一处自我更正

本次逐行核对后确认：我之前反复说的「**17 处散落赋值**」不准确。

精确区分后是 **15 处赋值 + 1 处构造**，其余 7 处（`:556` `:557` `:559` `:586` `:654` `:1022` `:1074`）
是**读取/守卫**，不是赋值。

这个数字我在《抽象结构》《里程碑编排》两份文档里都写过，口径应以本次为准。

---

## 未验证项

1. **四个文件都没编译过。** API 存在性、命名冲突、`import` 完整性都逐项核查过，
   但 `when` 穷尽性、`PluginState.entries`（需 Kotlin 1.9+，当前 2.4.21 满足）、
   `data object` 语法（需 1.9+）都没有编译器确认。
2. **等价性是"我读代码得出的"，不是"运行比对得出的"。**
   我用 Python 复刻了规则跑了 224 组合自洽性检查，但那验证的是
   「测试断言与我写的规则一致」，**不是**「我写的规则与 `PluginManager` 一致」。
   后者只有接线后跑原有 149 个测试才能真正确认。
3. **`QuarantinePolicy` 的三个转引用常量依赖 `CrashAttributionEngine` 的
   `companion object` 成员是 `public`** —— 已确认 `TEN_MINUTES_MS` /
   `WINDOW_CRASH_THRESHOLD` / `CONSECUTIVE_BOOT_CRASH_THRESHOLD` 都没有 `private`，
   但 `const val` 跨类引用在 Kotlin 里是编译期内联，若将来那边改成 `private` 会直接编译失败（这是好事）。
4. **`fault states are only escapable through explicit recovery paths` 这条用例
   是设计约束，不是从现有代码推导的。** 它断言「故障态不能直接 `ActivateSucceeded`」，
   这与 `activatePlugin` 的入口 `when` 一致，但我把它当成**应当保持**的性质写进了测试。
   如果你认为将来需要允许，这条要先改。

---

## 下一步

按里程碑顺序，M2 之后是 **M3（Compose 重构：`ShellViewModel` + 拆 483 行 `setContent`）**。

但有个前提问题：**M3 和 M6 都改状态归属，不该并行。** 而 M6 需要真实测试基线。
所以建议的顺序是：

1. 你在本地跑一次 `--rerun-tasks`，确认现有 149 + 新增 35 个测试的真实状态
2. 确认后做 M3（纯 `:app` 层，不碰 kernel）
3. 最后做 M6（接线 M2 的纯核 + 拆 `PluginManager`）

要我直接开始 M3 吗？它不依赖构建环境，但**会改 `MainActivity` 的真实行为**，
风险比 M1/M2 高一档。
