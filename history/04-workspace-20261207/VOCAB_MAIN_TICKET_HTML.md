# 词卡主票 UI 重构（受限 HTML/CSS）+ 导入失败真因修复

> 生成时间：2026-12-06 15:55（Asia/Shanghai）。工作树 `D:\workspace\sky-app`，分支 `main`，HEAD `5d9097d`。
> 本轮交付合并进同一份 APK：`D:\workspace\debug.apk` / `D:\workspace\release.apk`。

---

## 一、先说「依旧无法导入」的真因（与词卡补丁无关）

你给的 `kira (2).log` 只有 7 行，但足够定位：

```
07:29:27 [INFO] Plugin.vocab: 词卡学习 0.8.0 已激活
07:29:35 [INFO] Kernel.MemoryTrim: onTrimMemory(level=20) deactivated 1 plugin(s): vocab
07:29:57 [INFO] Plugin.vocab: 词卡学习 0.8.0 已激活
07:30:17 [INFO] Kernel.MemoryTrim: onTrimMemory(level=20) deactivated 1 plugin(s): vocab
...
```

**`level=20` 是 `TRIM_MEMORY_UI_HIDDEN`**，含义是「进程 UI 不再可见」——点「选择 .apkg 文件」拉起系统文件选择器（DocumentsUI 盖住宿主 Activity）正好触发这一档。而 `PluginManager.onTrimMemory` 原来写的是：

```kotlin
val forceAll = level >= 20 || level == 15   // ← 把 UI_HIDDEN 当成内存压力，连「当前可见插件」一起停用
```

于是：**打开选择器 → 插件被停用 → `pluginScope` 随 `activeSupervisorJob.cancel()` 一起取消 → `pickAndImport()` 里 `CompletableDeferred.await()` 抛 `CancellationException` → 静默失败**，返回后插件再被重新激活，页面看起来「什么都没发生」。这也解释了日志里 9–20 秒一轮的「激活 → 停用」循环（用户反复重试）。

### 修复

`kernel/src/main/kotlin/dev/planetarium/sky/kernel/PluginManager.kt`

```kotlin
// 15 = RUNNING_CRITICAL、40/60/80 = 后台各档真实内存压力：连当前可见插件也必须停用。
// 20 = UI_HIDDEN 只表示「进程 UI 不再可见」（例如系统文件选择器盖住宿主 Activity），
// 与内存压力无关；若在这一档强制停用当前插件，SAF 选文件 / .apkg 导入这类跨 Activity 的流程
// 会连同 pluginScope 一起被取消而静默失败。
val forceAll = level == 15 || level >= 40
```

行为变化：`UI_HIDDEN` 时仍然调用每个插件的 `onMemoryPressure(20)` 让它释放 UI 缓存，**但只回收「非当前可见」的插件**；真正的内存压力（15/40/60/80）行为不变。

对应回归测试 `M5ResourceLedgerMemoryAndLeakTest` 已同步改写（原测试把「UI_HIDDEN 踢掉可见插件」当成期望值，等于把 bug 固化了）：

- `onTrimMemory(20)` + 插件可见 → 不回收，仍 `ACTIVE`
- `onTrimMemory(20)` + 插件已离开 → 回收
- `onTrimMemory(15)` + 插件可见 → 回收（真压力仍生效）

`:kernel:testDebugUnitTest` 全绿（16 个测试类 / 51 用例）。

> 边界提醒：这只修「打开选择器就死」这一条。若导入进行到一半用户自己离开插件页超过 5 分钟，内核的空闲回收（`scheduleIdleDeactivation`）仍会停用插件并中断导入——那是既有策略，不在本次改动范围。

---

## 二、主票 UI 重构：受限 HTML/CSS

### 2.1 能力边界（决定了方案形态）

宿主的 HTML 沙箱（`PluginWebViewSandboxAndPool` / `ComposeKernelAssetRenderer`）对插件模板是**只读视觉**：

| 限制 | 后果 |
|---|---|
| `javaScriptEnabled = false`，CSP `script-src 'none'` | HTML 里不能有逻辑 |
| `shouldOverrideUrlLoading` 一律返回 `true` | 链接/跳转 100% 拦死 |
| `allowFileAccess/ContentAccess = false`、`domStorage = false` | 无本地/网络能力 |
| 构建期 `HtmlAndScriptStaticScanner` | 出现 `<script>`、内联 `on*=`、`javascript:`、`fetch/XHR/WebSocket/import()`、外链或 `//` 协议相对地址 → **构建失败** |
| 仅 `{{param}}` 占位符 + `--mk-*` 主题变量注入 | 数据只能单向「Kotlin → HTML」 |

所以「HTML 里的按钮自己发事件」在当前红线内做不到（那需要放开 JS + 事件桥，属于改宿主安全策略）。采用的方案：

**票面视觉 100% 由受限 HTML/CSS 绘制；两个操作按钮的点击热区由插件自己的 Compose 图层叠在票面底部。**

几何用「写死的三个数」对齐，避免错位：`today.css` 的 `.action-row`（高 `92px`、左右内边距 `14px`、列间距 `10px`）与 `TodayScreen.kt` 的 `Row(Modifier.padding(start=14.dp, end=14.dp, bottom=12.dp).height(92.dp), spacedBy(10.dp))` 严格对应。CSS px 在宿主 WebView 里等于 dp（`textZoom=100`、无 wide-viewport 缩放、body margin 0），所以只要这三个数同步改，热区就不会飘。

### 2.2 新增/改动文件

| 文件 | 说明 |
|---|---|
| `plugins/plugin-vocab/src/main/plugin-assets/html/today/index.html` | 票面模板（7,140 B）：四角准星、牌组框（虚线 + 星图 + 编号）、OBSERVATION DECK / 名称 / 坐标、DISTANCE VERNIER 刻度 + 进度轨道 + 星芒游标 + 距离标度、底部双按钮（含盒内光场与天文线框图标） |
| `plugins/plugin-vocab/src/main/plugin-assets/html/today/today.css` | 受限样式表（9,470 B）：沿用样例的设计令牌（冰川青/星等色/月影灰蓝）、毛玻璃透明底（宿主票面材质直接透出，不叠加第二层模糊） |
| `plugins/plugin-vocab/src/main/plugin-assets/assets.yaml` | 两个文件按 `path/source/license` 登记（D-02 要求，缺一项构建即失败） |
| `plugins/plugin-vocab/src/main/kotlin/.../ui/TodayScreen.kt` | 从 506 行 Compose 手绘改为：数据 → `{{参数}}` → `HtmlContent(HtmlMode.Live)` + 底部两个透明热区；空状态/读取中/异常仍是 Compose 兜底 |

参数（Kotlin → HTML）：`code / title / meta / seen / total / percent / ly / learnSub / reviewSub`，全部经 `transformHtmlWithThemeAndParams` 做 HTML 转义后注入。

**没有改动壳层任何 UI**：`app.js`、`styles.css`、`index.html`、`subticket-template/*` 一个字节都没动（`git status` 里那两个 M 仍是你原本的工作副本改动）。

### 2.3 视觉预览（headless Chrome 实渲染，非手绘示意）

![主票面板预览](preview-today-panel.png)

（尺寸 500×430，参数取 136/200 · 68% · 17.0 ly · NEW 20 / DUE 18；宿主里底色是毛玻璃，这里为了看清边框填了深空底色。）

---

## 三、构建与验证

| 步骤 | 结果 |
|---|---|
| `:plugins:plugin-vocab:compileDebugKotlin` | ✅（含 `processDebugPluginAssets`：HTML/CSS 通过沙箱扫描，生成 `PluginAssets.Html.today`） |
| `:kernel:testDebugUnitTest` | ✅ 16 类 / 51 用例 / 0 失败 |
| `:app:assembleDebug` | ✅ 全部门禁（16 KB 对齐、清单安全、插件禁止 API、清单权限、raw assets yaml、force-dark、序列化器） |
| `:app:assembleRelease` | ✅ R8 + 资源裁剪 + `lintVitalRelease` |
| APK 内资源校验 | ✅ `assets/plugins/vocab/html/today/index.html`（7,140 B）、`today.css`（9,470 B）；占位符 `{{...}}` 原样保留（运行时才替换）；无 `<script>` |
| 发布包干净度 | ✅ release 无 `m1_debug`/`m5_debug`/`M1DiagnosticPlugin`/`leakcanary` 等调试痕迹 |

### 产物

| 文件 | 大小 | SHA-256 | 签名 |
|---|---|---|---|
| `D:\workspace\debug.apk` | 61,555,220 B（58.7 MiB） | `B4A30269…D6C65AC` | debug keystore（v2，`apksigner` exit 0） |
| `D:\workspace\release.apk` | 11,153,633 B（10.6 MiB） | `BC12D071…4ABD0CA9` | 本地离线 release keystore（v3，`apksigner` exit 0） |

两个包同源同版本（`dev.planetarium.sky` / versionCode 13 / 0.8.0 / targetSdk 37），`release.apk` 内含本轮全部改动：
Task-2 崩溃补丁 + 内核 trim 修复 + 主票 HTML 模板 + ICU 正则修复 + 你原有的三个 M 工作副本改动。

---

## 四、真机崩溃修复：Android ICU 正则不接受裸 `}`

真机报告（OCE-AN10 / API 31，中断阶段 `COMPOSE_SET_CONTENT`）：

```
java.lang.ExceptionInInitializerError
  at ApkgImportOpsKt.summarizeApkg(ApkgImportOps.kt:401)
Caused by: java.util.regex.PatternSyntaxException: Syntax error in regexp pattern near index 28
  \{\{c\d+::(.*?)(?:::[^}]*)?}}
```

根因在 `compat/AnkiTextCodec.kt` 的填空题正则：

```kotlin
private val CLOZE_REGEX = Regex("""\{\{c\d+::(.*?)(?:::[^}]*)?}}""")   // 裸 }} → ICU 编译失败
```

- **Android 的 `java.util.regex` 由 ICU 实现**，未转义的右花括号会直接抛 `PatternSyntaxException`；
  OpenJDK（单测/CI 的 JVM）能容忍，所以 `AnkiTextCodecTest` 8 个用例全绿也发现不了。
- 该 `Regex` 是文件级 `private val`，首次触达（`stripHtml` → `summarizeApkg`）才初始化 →
  抛 `ExceptionInInitializerError`，被内核归因到 `vocab` 插件，表现为「选完文件直接回主界面」。
- 它一直存在，只是以前导入根本走不到这一步（打开 SAF 时插件已被 trim 掉）。上一轮修掉 UI_HIDDEN 之后，
  导入第一次真正跑起来，这个潜伏 bug 才暴露。

修复：`\}\}`（`[^}]` 字符类里的 `}` 是字面量，ICU 允许）。已核对两个 APK 的 dex：
`escaped_cloze=True / raw_cloze=False`，包内即修复版；`AnkiTextCodecTest` 8/8 通过。

> 教训：给真机用的正则，右花括号一律转义；JVM 单测不能替代 ICU 语义验证。
> 同类风险已顺手排查：`AnkiTextCodec` 其余 5 个正则、`VocabService.HTML_RESIDUE`、`SqliteReader`
> 主键正则均无裸 `}`，暂不需改。

---

## 五、未验证 / 已知限制（诚实声明）

1. **没有真机或模拟器**：本机无 AVD system image、无连接设备。因此「点选择器不再中断导入」「HTML 票面在真机 WebView 里的实际渲染」都只有代码级与桌面 Chrome 级证据，没有设备端截图。
2. **热区几何依赖三个硬编码数值**（92px 高 / 14px 左右 / 10px 间距）：以后改 `today.css` 的 `.action-row` 必须同步改 `TodayScreen.kt`，否则点击区会与按钮错位。已在两处代码注释里写明。
3. **HTML 里的按钮无按压反馈**：`indication = null`（不做 Compose 涟漪），HTML 侧也没有 `:active` 视觉（CSS 状态在 WebView 里可用，但本次未加，避免与点击热区不同步）。
4. **空状态仍是 Compose**：没有词书时的「去词书与导入」页面没有做成模板（模板只覆盖有牌组时的主票）。
5. 桌面 Chrome 预览的字体与真机（PingFang/Noto）会有细微差异；WebView 的 `textZoom` 若被系统字体放大会影响文字排布（热区不受影响）。
6. `docs/VOCAB_FRONTEND_REDESIGN.md` 里 §4「学习/复习整卡面 HTML 渲染（`PluginCardHtmlHost`）」仍未实现——那是需要新增 plugin-api 契约的独立工程（文档 D2 已标注「约一个 P2」），不在本轮范围。
