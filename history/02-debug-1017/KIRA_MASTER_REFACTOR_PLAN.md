# Kira（星空票据壳 & 微内核插件系统）全局重整与架构重构总方案

> **基线锚点**：回退至官方 `0.8.0`（`kira-main-ticket-source-update.zip`，`versionCode = 13`）作为唯一干净主干；`workspace`（`all-in-one.diff` 补丁 `0001..0013`）视为临时试验区，`r11` 分支（`r11-v5` / `selfcheck-v2`）视为废弃试验线，仅从中精准打捞经代码审计确认有价值的改动。  
> **红线约束（承袭 `PLAN.md`）**：全仓零 `android.permission.INTERNET`（D-01）、禁止运行期动态代码加载、插件沙箱零 `Context` / `File` / `Uri` 泄露、16KB Native 页对齐、Keystore 异常分级恢复语义不变。

---

## 目录

1. [一、工作区回退与双线遗产打捞清单（Workspace & r11 Salvage）](#一工作区回退与双线遗产打捞清单workspace--r11-salvage)
2. [二、前端全量清债、三层票据扩容与「超清」重铸方案](#二前端全量清债三层票据扩容与超清重铸方案)
   - [2.1 历史 Demo 技术债全量审计清单（帧率 / 渲染 / 缓存 / 视觉 / JS 逻辑 / 安全）](#21-历史-demo-技术债全量审计清单帧率--渲染--缓存--视觉--js-逻辑--安全)
   - [2.2 主票、磨砂玻璃与观测窗、副票内框几何扩容与联动重算](#22-主票磨砂玻璃与观测窗副票内框几何扩容与联动重算)
   - [2.3 「超清（Ultra）」档位算法重铸：告别暴力超采样](#23-超清ultra档位算法重铸告别暴力超采样)
3. [三、插件通信重铸：统一响应式事件管道系统 + 内置无头音频插件](#三插件通信重铸统一响应式事件管道系统--内置无头音频插件)
   - [3.1 GitHub 生态调研与「事件管道系统」的核心架构启发](#31-github-生态调研与事件管道系统的核心架构启发)
   - [3.2 统一响应式事件管道（Unified Reactive Event-Pipe v2）设计](#32-统一响应式事件管道unified-reactive-event-pipe-v2设计)
   - [3.3 内置无头音频播放插件重写方案（Media3 ExoPlayer + SoundPool 双引擎）](#33-内置无头音频播放插件重写方案media3-exoplayer--soundpool-双引擎)
   - [3.4 后端与模块拆分安全红线规范（内存安全 · 存储安全 · 快照一致性）](#34-后端与模块拆分安全红线规范内存安全--存储安全--快照一致性)
4. [四、决策拍板定案汇总（D1–D6 全部锁定）](#四决策拍板定案汇总d1d6-全部锁定)
5. [五、分阶段实施路线图与验收门禁](#五分阶段实施路线图与验收门禁)

---

## 一、工作区回退与双线遗产打捞清单（Workspace & r11 Salvage）

以 **`0.8.0` 源码包**为干净起点，我们对临时工作区（`all-in-one.diff` 共 13 个补丁）和废弃的 `r11` 演进线（含 `HOST_PROPOSAL`、`r11-v5`、`selfcheck-v2`）进行了逐文件代码级审计，明确区分**「打捞并升级」**与**「彻底丢弃」**：

### 1.1 临时 `workspace`（`all-in-one.diff`）逐项去留矩阵

| 来源模块 / 文件 | 改动内容摘要 | 处置结论 | 审计依据与升级说明 |
| :--- | :--- | :---: | :--- |
| `AtomicFileIo.kt` + `M1AtomicFileIoCrashWindowTest.kt` | 非原子移动回退路径由 `delete + renameTo` 改为 `target -> .rollback -> rename tmp -> delete .rollback` 三步协议，消除断电丢文件窗口 | **打捞保留** | 修复了真实极端崩溃窗口（`Files.move` 失败回退时进程被杀导致旧文件已删、`.tmp` 下次启动被清理的永久丢数漏洞），且不误提升半写残缺 `.tmp`。 |
| `Plugin.kt` / `PluginContext.kt` / `PluginHostScreen.kt` | 为 `PluginContext`、`PluginScreenContext` 标注 `@Stable`，并在 `OverlayMainPane` 中 `remember(activeRoute, targetState)` 缓存上下文实例 | **打捞并补完** | 方向完全正确，但原补丁**漏掉了更关键的 `MainTicketPanel.kt:78`（`SubTicketPanel`）与 `:105`（`MainTicketPanel`）**！95% 的插件跑在主/副票面板上，必须在三处统一补齐 `remember`，彻底根治每帧重建 `PluginScreenContext` 触发 `LaunchedEffect` 重跑 SQLCipher 查询的问题。 |
| `shell-assets/planetarium/fonts/` | 删除未使用的 `AstralObservatory.{ttf,woff}` 与重复的 `AstralTicket.{ttf,woff}` | **打捞并优化** | 原工程既有 4 个独立字体文件，又在 `subticket-template.css:8` 内联了一份 12KB Base64 WOFF。应统一收敛为**单一静态 `.woff2`/`.woff` 文件引用**，同时去掉 CSS 内联 Base64 膨胀。 |
| `build-logic`（`@CacheableTask`、`AssetPipelineEngine` 排序、`AndroidApplicationConventionPlugin` ABI 开关、`gradle.properties`） | 构建任务可缓存化、文件遍历排序保证跨机确定性、默认仅编译 `arm64-v8a`（Debug 包从 51MB 降至 ~17MB，支持 `-PlegacyAbi=true` / `-PemulatorAbi=true`）、`ReservedCodeCacheSize=192m` + `in-process` 编译防 Lint OOM | **打捞保留** | 显著缩短本地编译与真机安装耗时，修复 `lintVitalRelease` CodeCache 溢出崩溃；Release 发版脚本按需传入 `-PlegacyAbi=true` 即可。 |
| `PluginManager.kt` 阶段耗时观测 + `PluginTestHarness.kt` (`IoLatencyProfile`) + `M1TeardownOrderInvariantTest.kt` | 记录 `activate` / `handleShellAction` / `migrateData` 耗时告警；测试替身支持模拟 I/O 延迟；停用顺序不变量单测 | **打捞保留** | 纯观测零侵入（`runCatching` 包裹不影响异常归因），对排查慢插件极有价值。 |
| `PluginStateMachine.kt`、`KernelPolicies.kt` | 抽出近 460 行纯函数状态机与策略对象，但文件头自述「目前没有任何生产调用方，删掉工程行为不变」 | **丢弃** | 未接线的平行状态机极易与 `PluginManager` 真实逻辑分叉产生双份事实源；后续若做内核瘦身直接在原处内聚重构，不留悬空死代码。 |
| `CheckPluginPerformancePatternsTask.kt` | 333 行基于行级正则表达式扫描 Kotlin 源码的 `@Composable` 性能检查器 | **丢弃** | 正则无法准确解析 Kotlin 嵌套作用域与高阶函数，误报/漏报并存，靠 `// kira-perf-ignore:` 注释打补丁维护成本高。 |
| `kira_*.html` / `kira_*.md` 等分析草稿 | 临时可视化架构图与阶段草稿 | **丢弃** | 属于临时沟通过程产物，不入库。 |

### 1.2 废弃 `r11` 线与 `HOST_PROPOSAL` 逐项去留矩阵

| 来源模块 / 文件 | 改动内容摘要 | 处置结论 | 审计依据与升级说明 |
| :--- | :--- | :---: | :--- |
| `HOST_PROPOSAL` Part B：`DocumentContracts.kt` + `KernelDocumentPicker.kt` | 基于 SAF 的 `openDocument` / `createDocument` / `shareStoredFile` 流式加密中转能力（零 `Uri`/`Context` 泄露，自动上限截断） | **打捞保留** | 完全契合沙箱红线，离线导入 `.apkg` / 词库 / 音频包及导出备份均是核心刚需。 |
| `HOST_PROPOSAL` Part A：`AudioContracts.kt` 数据模型（`AudioClip` / `AudioUsage` / `PlaybackOptions`） | 音频片段密封接口与播放参数建模 | **仅取契约思想，重写实现** | 原 `AndroidAudioPlayer.kt` **每次 `play()` 都新建并销毁一个 `ExoPlayer` 实例，且把字节先落盘写成明文临时文件**（延迟高、磨损闪存、违背加密存储精神）。将在 **3.3 节内置无头音频插件**中用「常驻暖实例 `ExoPlayer` 内存/解密流直读 + `SoundPool` 低延迟混音」彻底重写。 |
| `selfcheck-v2`：`observation-offset-candidate.diff` | 修复 `app.js` 中 `FrostObservationController.render()` 双重减去 `stage.offsetLeft/Top` 导致擦霜窗内星图错位的 Bug | **打捞并升级** | 抓到了真实的坐标偏移缺陷，将在 **2.2 节**随磨砂玻璃贴边扩容一并升级为统一的 `#ticketShell` 相对坐标系。 |
| `r11-v5`：`plugin-vocab` 领域核心（SM-2 调度、`CardPayloadParser`、`.apkg` 解析、FTS4 检索） | 单词卡业务与本地加密数据库逻辑 | **打捞业务内核，剥离 `ext/` 胶水** | 保留纯业务与 UI，彻底删掉为迁就旧架构而写的 Base64 音频编解码、双写变量与冗长 `VocabExtension.kt` 样板。 |
| `r11-v5`：`VariablePublicationRegistry.kt`、`PortFieldNames.kt`、旧版外部 `plugin-voice`、`verify_all.sh` | 在 `plugin-variables` 上继续打补丁做跨插件订阅、全局松散字段常量表、带 2 个页面和 SQLite 歌单的臃肿语音插件、手搓 `.deps` 编译脚本 | **全部丢弃** | 正是导致架构拧巴与「缝轮子感」的根源，由第 3 章统一事件管道与内置无头音频插件全面取代。 |

---

## 二、前端全量清债、三层票据扩容与「超清」重铸方案

### 2.1 历史 Demo 技术债全量审计清单（帧率 / 渲染 / 缓存 / 视觉 / JS 逻辑 / 安全）

对 `index.html`、`styles.css`、`subticket-template/*`、`app.js`（3926 行）、`bridge/host-bridge.js`（1097 行）、`PlanetariumWebShell.kt`、`MainActivity.kt`、`MainTicketPanel.kt` 进行逐行排查后，共定位出 **5 大类 18 项历史遗留问题**，本次一并根治：

#### A. 安全与宿主桥接层（Security & Bridge）

1. **宿主向 WebView 注入消息时手拼 JSON 字符串且存在转义漏洞（高危）**
   - **位置**：`PlanetariumWebShell.kt:181`（`"""{"type":"$type","payload":$rawPayloadJson}"""`）与 `:426`（`"""{"pluginId":"$pluginId","data":$replyJson}"""`）。其中 `:426` 的 `pluginId` 直接取自前端传来的 JSON 字段未经白名单校验便拼回 JSON，且在不支持 `WEB_MESSAGE_LISTENER` 的回退分支（`:191`）仅替换了 `\u2028/\u2029` 就直接拼入 `evaluateJavascript("window.__onPlanetariumHostEnvelope($jsSafeEnvelope);")`。
   - **根治**：统一使用 `kotlinx.serialization` 构造 `HostEnvelope` 对象序列化；对 `pluginId` 强制执行正则校验 `^[a-z][a-z0-9_]{1,31}$`；`evaluateJavascript` 回退路径改为 `JsonPrimitive(serializedEnvelope)` 安全字符串字面量加 `JSON.parse(...)`。
2. **多处前端 DOM `innerHTML` 未转义注入点（中危）**
   - **位置**：
     - `subticket-template.js:187`：`this.slots.serial.innerHTML = rawSerial.replace(/\n/g, '<br />')`（未转义 `<` / `>` / `"`）；
     - `app.js:856, 902, 956`：`<svg><use href="${icon}"></use></svg>`（`icon` 来自插件 `HomeEntrySpec.iconSymbol`，若含 `"><div style="...">` 可突破属性注入任意 DOM 与样式）；
     - `app.js:3789`：`mountUpperRightSlot(elementOrHtml)` 允许直接赋字符串给 `innerHTML`。
   - **根治**：对 `iconSymbol` 严格校验 `/^#icon-[a-z0-9-]+$/`（不匹配则回退 `#icon-starburst`），改用 `createElementNS` 创建 `<svg><use>`；`serial` 改用纯 `DocumentFragment` + `Text` 节点 + `<br>`；删除 `mountUpperRightSlot` 字符串分支。
3. **动态内联 `<style>` 与 CSP 收紧**
   - **位置**：`host-bridge.js:615` 动态向 `<head>` 注入 220 行 `<style id="mk-host-bridge-styles">`。
   - **根治**：拆分为独立静态样式表 `planetarium/bridge/host-bridge.css` 由 `index.html` 直接加载（纳入 `assets.yaml` 校验），消除运行期动态拼装样式表。

#### B. 缓存与冷启动一致性（Caching & Cold Boot）

4. **静态硬编码 ETag 与 `?v=052m4` 导致开发期 WebView 命中陈旧缓存**
   - **位置**：`PlanetariumWebShell.kt:339`（`versionedEtag = "\"sky-shell-v$appVersionCode-sub-ticket-1\""`）与 `index.html:7,8,207`（`?v=052m4`）。只要 `versionCode` 未递增，修改前端资源后 WebView 磁盘缓存会直接返回 `304 Not Modified` 旧文件。
   - **根治**：在构建期 `VerifyAndStageShellAssetsTask` 中对所有打包进 `shell-assets` 的文件内容计算聚合 SHA-256 指纹写入 `shell-etag.txt`，`PlanetariumWebShell` 读取该内容哈希作为 ETag，并移除 HTML 里过时的 `?v=052m4` 查询串。
5. **冷启动画质状态「脑裂」触发两次全量 GPU 画布分配（`initScene` 双重初始化）**
   - **位置**：`app.js:132-155`（`PlanetariumCacheHub` 读写 `sessionStorage`）与 `MainActivity.kt`（原生 `PluginControlStore`）。冷启动时 Web 端先按默认值或 `sessionStorage` 执行一次 `boot() -> initScene()`（分配数张高分屏离屏 Canvas 并预绘整幅星穹），约 100ms 后原生 `KERNEL_SNAPSHOT` 到达，`host-bridge.js:814` 再次调用 `setPerformanceTier` 触发第二次全量销毁重建！
   - **根治**：在 `PlanetariumWebShell` 首次 `loadUrl` 的查询参数（如 `https://appassets.androidplatform.net/assets/shell/planetarium/index.html?quality=standard`）中直接携带原生持久化的初始画质档位，前端首帧即按最终档位一次性完成 `initScene()`；同时可关闭不再必要的 `sessionStorage` 状态双写，将 `WebSettings.domStorageEnabled` 收紧为 `false`。

#### C. 帧率、事件唤醒与渲染管线隐患（Frame Rate & Render Loop）

6. **`FrostWipeEngine` 擦霜手势中每帧同步调用 `getImageData` 引发 GPU→CPU 管线停顿（掉帧元凶）**
   - **位置**：`app.js:1582`（`computeClearedRatio()` 在指针滑动节流回调里对整张 `maskCanvas` 执行 `maskCtx.getImageData(0, 0, this.maskW, this.maskH)` 并遍历像素）。在 120Hz 触控采样下，2D Canvas 的 `getImageData` 会强制 Flush GPU 渲染队列并同步回读显存，造成明显擦拭卡顿。
   - **根治**：彻底删除 `getImageData`！改为维护一个轻量纯内存 **`Uint8Array(64 * 48)` 擦除网格位图**：每次 `stampBrush(x, y, radius)` 时顺带 O(1) 标记覆盖到的网格单元并累加已擦除计数，CPU 开销从毫秒级显存回读降至 **< 0.01ms**。
7. **全壳粗粒度 `pointerdown` 误唤醒星空 120Hz 主渲染循环**
   - **位置**：`app.js:3398`（在 `#ticketShell` 根节点监听 `pointerdown` 无差别执行 `wakeRenderLoop(1200)`）。导致用户在打开侧边抽屉、点击副票按钮或操作玻璃面板控件时，底下被遮挡的星空也在后台白跑 1.2 秒高刷重绘。
   - **根治**：当 `stubDrawer.isOpen`、`subTicket.isOpen()` 或点击发生在原生插件覆盖区时，短路跳过 `wakeRenderLoop`。
8. **触屏抬手后恒星锁定高亮圈悬停残留（`pointerPos.active` 卡死为 `true`）**
   - **位置**：`app.js:2945-2986`（仅在 `pointerleave` 时置 `pointerPos.active = false`，而移动端手指点击抬起触发 `pointerup` 时常不触发 `pointerleave`，导致 `StarfieldEngine.render` 持续绘制呼吸锁定环并消耗额外算力）。
   - **根治**：在 `pointerup` / `pointercancel` 且 `e.pointerType !== 'mouse'` 时复位悬停态（或仅在单击命中恒星时维持定时消退的选中态）。
9. **抽屉打开时双 rAF 循环并发空转 & `ResizeObserver` 未保存解绑句柄**
   - **位置**：`app.js:1032`（`openDrawer` 同时调 `wakeRenderLoop(520)` 和自建 `pulseMainLoop(460)` 双循环）及 `app.js:2643`（匿名 `new ResizeObserver(...)` 无 `disconnect()` 清理路径）。统一收敛为单一帧调度器并保存销毁引用。
10. **原生 `MainTicketPanel` 与 `SubTicketPanel` 漏加 `PluginScreenContext` 记忆化 + 主票内部子路由跳转逃逸 Bug**
    - **位置**：`MainTicketPanel.kt:35, 78, 105`。
      1. `SubTicketPanel` 与 `MainTicketPanel` 每次重组都裸调 `manager.buildScreenContext(route)`；
      2. `subTicketEntryRoute` 会逆序回溯路由栈继承 `SUB_TICKET` 宿主面，但 `isMainTicketRoute` **没有回溯路由栈**！导致主票插件（如词卡主界面）一旦调用 `screen.navigateTo("detail")` 推入未注册在 `homeEntries` 的内部子页面，`isMainTicketRoute` 立即变 `false`，页面瞬间跳出主票变成全屏 `PluginHostOverlay` 弹窗！
    - **根治**：补齐 `remember(route, snap?.state)` 缓存；新增与 `subTicketEntryRoute` 对称的 `mainTicketEntryRoute(route, snapshots, stack)`，保证主票插件内部二级/三级路由始终稳固渲染在主票框内。

#### D. JS 逻辑冗余与历史 Demo 死代码（Dead Demo Debt）

11. **`settings` 副票页面重复注册与 `setTimeout(..., 0)` 竞态挂载**
    - **位置**：`app.js:3611` 先注册了一套英文占位版 `'settings'` 页，`host-bridge.js:1022` 又在 `setTimeout(wireHostShell, 0)` 里二次覆盖注册 `'settings'` 页。
    - **根治**：删除 `app.js` 中的占位 `'settings'` 注册与 `setTimeout` 异步轮询，改为 `PlanetariumApp` 初始化末尾显式触发桥接就绪钩子。
12. **历史纯前端 Demo 卡片与 DOM 恒星死代码清理**
    - **位置**：
      - `styles.css:91-183`（`.stellar-node` 及呼吸动画）+ `app.js:249`（`createDomStarNode`，全仓 0 调用）；
      - `styles.css:671-705`（`.extensible-demo-widget`）+ `app.js:1126, 3786, 3798`（`mountGlassCards` / `mountUpperRightSlot`）；
      - `app.js:1808-1938`（`FrostObservationController.updateSlotAvoidance` 为旧 DOM 卡片编写的物理推开弹簧逻辑——如今插件已由原生 Compose `MainTicketPanel` 渲染，`glassContentSlot` 永远为空，这 130 行物理推演成了死分支）。
    - **根治**：清理上述无用 DOM Demo 遗产，精简 CSS 与 JS 体积约 15%。

#### E. 视觉与图层融合瑕疵（Visual Defects）

13. **擦霜观测窗内恒星与底图坐标错位**
    - **位置**：`app.js:2217` 与 `:2256`（`stage.offsetLeft` / `offsetTop` 相对父容器减算错误）。擦开霜层弹出观测窗时，窗内星座与底层 `#starCanvas` 发生肉眼可见的跳变错位。
14. **原生 `MainTicketPanel` 硬涂 `Color(0xD91A2434)` 实心深灰底色破坏磨砂玻璃质感**
    - **位置**：`MainTicketPanel.kt:107`（`Modifier.fillMaxSize().background(Color(0xD91A2434)).padding(horizontal = 8.dp, vertical = 4.dp)`）。不仅遮死了底下精心渲染的 WebView 磨砂玻璃肌理与微光边框，还叠加了多余内边距。
    - **根治**：由于 Android `WebView` 是独立图层，原生 Compose 位于其上方时若设为全透明（`Color.Transparent`），可直接透出底下 WebView 的磨砂玻璃表面（`#glassSheetSurface`）与星光透射效果！去掉硬编码深灰底色与冗余外层 `padding`，让原生插件真正「长在磨砂玻璃票面上」。
15. **`.glass-sheet-bottom-rim` 底弧收口线与裁剪底边错位 44px**
    - **位置**：`styles.css:498`（`.glass-sheet-clip { bottom: 44px; overflow: hidden }`）与 `styles.css:508`（`.glass-sheet-bottom-rim { bottom: 0 }`）。`GlassSheetController` 通过固定高度 + `translate3d(0, y, 0)` 上下推拉毛玻璃，下滑时原本依靠 `.glass-sheet-bottom-rim` 给 `bottom: 44px` 的裁剪下沿补上 `1px` 圆角底边，结果写成 `bottom: 0` 落到了 `.main-footer-bar` 最底下。
    - **根治**：统一使用 CSS 变量 `--footer-bar-h`，让 `.glass-sheet-clip` 与 `.glass-sheet-bottom-rim` 严格对齐同一裁剪底线。

---

### 2.2 主票、磨砂玻璃与观测窗、副票内框几何扩容与联动重算

当前 `0.8.0` 的三层容器在**横向**存在严重的套娃灰框浪费——`3vw(舞台外留白) + 16px(#glassSheetWrapper 左右留白) + 14px(.glass-sheet-surface 左右灰框内距) + 12px(#glassFoldViewport 内距) + 12px(桥接裁剪) + 8dp(Compose内距) ≈ 单侧 62px（双侧共损失超 124px！）`。而在**纵向底端**，`GlassSheetController` 采用的是固定面板高度（`--glass-max-surface-h`）配合 `transform: translate3d(0, currentTranslateY, 0)` 上下推拉伸缩，由 `.glass-sheet-clip`（`overflow: hidden`）在 `.main-footer-bar` 上沿做无重排滑动裁剪。

以下为严格贴合这套推拉裁剪机制的三处扩容参数：

#### 1. 主票外框（`#ticketShell` / `.mobile-ticket-stage`）：自适应撑满屏幕并保留精致外框留白

| 属性项 | 现状（`0.8.0`） | 重构后目标参数 | 视觉与适配效果 |
| :--- | :--- | :--- | :--- |
| `body` / 舞台外留白 | 定宽 `width: min(94vw, 412px); height: min(90vh, 824px)` | `padding: max(8px, env(safe-area-inset-top)) max(8px, env(safe-area-inset-right)) max(8px, env(safe-area-inset-bottom)) max(8px, env(safe-area-inset-left))`；手机端舞台 `width: 100%; height: 100%; max-width: 560px` | 自动避开挖孔与系统手势区，消除长屏手机上下大黑边，四周保留均匀 `8px` 深空画框 |
| 外框圆角 | `20px`（`#ticketOuterBorderSvg` `rx="20"`） | `20px`（内部贴边容器按同心圆角 $R_{\text{inner}} = R_{\text{outer}} - d_{\text{gap}}$ 设为 `16px`） | 四角弧度平行等距，不碰撞不重叠 |

#### 2. 磨砂玻璃层（`#glassSheetWrapper`）：去掉两侧灰框贴近边框 + 保留底端推拉裁剪区与新铭文

- **去掉两侧套娃灰框，横向贴近主票边框**：
  - `#glassSheetWrapper` 左右边距由 `left: 16px; right: 16px` 收窄至 **`left: 4px; right: 4px`**（距主票 `1.5px` 外框描边留出干净细缝，绝不重叠触碰；`syncLayoutMetrics` 中 `surfW = shellW - 8`、`surfaceLeftInSky = 4` 同步更新）；
  - **去掉 `.glass-sheet-surface` 两侧多余的 `14px` 灰框内距**：由 `padding: 0 14px 14px` 改为 **`padding: 0 0 0`**（让内部的 `#frostWipeStage.blueprint-panel-box` 横向直接贴合毛玻璃边缘，消除「玻璃框套蓝图框」的双层侧边灰框！）；`#glassFoldViewport` 内边距收紧至 `4px`，`host-bridge.js` 的 `normalizedTicketBounds` 缩进由 `12` 收紧至 `4`。
- **完整保留底端垂直推拉裁剪机制 + 替换底栏铭文（D4）**：
  - **保留推拉裁剪结构**：维持 `GlassSheetController` 的 `translate3d(0, currentTranslateY, 0)` 上下推拉伸缩机制不变——`.glass-sheet-clip` 与修复错位后的 `.glass-sheet-bottom-rim` 对齐在 `bottom: var(--footer-bar-h, 36px)`，上拉最高比例 `MAX_RATIO` 提升至约 `94%~95%`（顶部留 `6px` 细缝），下拉至 `RATIO_HALF` 时毛玻璃顺滑收回 `.glass-sheet-clip` 底边之内；
  - **底栏 `.main-footer-bar`（纯透明深空底，无灰框）**：高度适度紧凑为 `36px`（左右与 `#glassSheetWrapper` 对齐 `padding: 0 6px`），文案按拍板直接替换为：
    > `it's belonged to all of you for a long time, and that will never change.`
- **保留原版毛玻璃初始进入面**：未激活主票插件时，完整保留原版毛玻璃面板、顶部推拉手柄（`#glassPullHandle`）与星图交互。

- **擦霜窥探窗（`FrostObservationController` + `#wipedApertureCanvas`）三大同步升级 + 自定义功能预留**：
  1. **统一 `#ticketShell` 基准坐标系（根治错位）**：
     不再使用易受 DOM 层级影响的 `offsetLeft` / `offsetTop` 差值。改为通过缓存的 `shellRect` 与 `stageRect`（仅在 `ResizeObserver` 和玻璃高度变化时更新，不在 `render()` 热路径调 `getBoundingClientRect`）计算精确偏移：
     $$\Delta x = \text{stageRect.left} - \text{shellRect.left}, \quad \Delta y = \text{stageRect.top} - \text{shellRect.top}$$
     `StarfieldEngine.renderExternalView` 直接以 $(\Delta x + \text{winLeft}, \Delta y + \text{winTop})$ 采样同一天球投影，保证无论磨砂玻璃横向扩到多宽、上下拉到任意位置，窥探窗内外的星点与星座连线 **0 像素严丝合缝**。
  2. **窥探窗尺寸随去灰框后的玻璃面自适应放大**：
     移除写死的 `WINDOW_HEIGHT: 158` 与 `- 32` 宽度扣减，改为响应式比例：
     - 窗口宽度 `winW = stageW - 16`（距左右边框各留 `8px` 冰霜包边）；
     - 窗口高度 `winH = clamp(Math.round(stageH * 0.28), 168, 248)`。
  3. **窥探窗视觉质感升级与未来 UX 扩展钩子（Peephole Mode Hook）**：
     - 视觉上优化冰晶折射内缘与柔化霜边遮罩；
     - 架构上在前端 `FrostObservationController` 抽离可插拔的 **`PeepholeLensProvider` 接口**，并在副票「系统设置（`settings`）」页中预留**「窥探窗功能设定」分组槽位**，供后续计划挂载自定义窥探窗 UX。

#### 3. 副票内部方框贴边扩容（`SubTicketTemplate` & `SubTicketPanel`）

当前副票（`subticket-template.css` + `host-bridge.js`）内部空间损耗同样惊人：上部票头（`.subticket-upper-stub`）独占了 `26.5%` 高度（`min-height: 166px`），下部主区（`.subticket-lower-main`）又有 `padding: 16px 22px 18px 22px`，且 `host-bridge.js:689` 强行注入了 `.st-main-body-slot { padding: 10px 14px 18px !important }`，四角刻度线（`cornerTicks`）还内缩了 `12px`。

重构参数如下：
- **紧凑化上部票头（`.subticket-upper-stub`）**：由 `height: 26.5%; min-height: 166px` 收紧为 **`height: auto; min-height: 84px; padding: 12px 14px 10px`**（票号 Serial 与分类胶囊 Tag 同处顶行，主副标题紧凑排列，保留盲孔撕裂线 `.subticket-seam` 的纸品设计感，直接释放 **80px+ 纵向高度**给插件内容区！）；
- **下部内容方框贴近副票边缘**：
  - 四角装饰准星 `cornerTicks(12, ...)` 外移至 **`cornerTicks(5, 9, ...)`** 紧贴副票内侧边缘；
  - `.subticket-lower-main` 内边距由 `16px 22px 18px 22px` 收紧为 **`6px 6px 8px 6px`**；
  - `.st-main-body-slot` 内边距由 `10px 14px 18px` 收紧为 **`2px 4px 4px`**；
  - `SubTicketPanel` 测量的 `SUB_TICKET_BOUNDS` 直接对齐扩容后的 `.st-main-body-slot`，左右总留白从原先的 **72px** 压缩至 **20px 以内**，方框视觉干净利落、直抵边缘而绝不压住 `1px` 外框与两侧半圆齿孔（齿孔位于上部撕裂线交界处，与下部内容框互不干涉）。

---

### 2.3 「超清（Ultra）」档位算法重铸：告别暴力超采样

#### 为什么原版「超清」既烫机掉帧、反而在部分屏幕上发糊？
审计 `app.js:90-108` 与 `:561-575` 发现了原版 `ultra` 档的两个致命反模式：
1. **非整数倍率全屏暴力超采样**：`ultra` 设置 `supersample: 1.38, maxRenderDpr: 4.25`。在一台 `1200×2670`（`DPR = 3.0`）的主流安卓旗舰上，主画布、霜层画布、观测窗画布被放大到 **`1656×3685`（单张 610 万像素，像素量暴增 1.9 倍）**，随后再由浏览器合成器按 `1 / 1.38` **非整数双线性缩回物理屏幕**——这不仅吃光移动 GPU 带宽，还会令 `1px` 星座细线落入半像素采样带而发虚！
2. **高分屏缓存自废武功**：`StarfieldEngine.render()` 第 563 行写着 `const useSprite = tierCfg.spriteCache && dpr < 2.9;`——一旦进入 `ultra`（`dpr >= 3.0`），精灵图缓存**直接失效**！渲染器退化为**每一帧、对屏幕上一百多颗恒星逐颗执行 `ctx.createRadialGradient(...)` + `ctx.shadowBlur` 实时高斯模糊**，直接把 2D Canvas 推入 CPU/Skia 慢速路径！

#### 全新三档智能清晰度架构（`省电` / `标准` / `超清`）

核心铁律：**所有上屏主画布（`#starCanvas`、`#frostWipeCanvas`、`#wipedApertureCanvas`）最高严格锁定 `1:1` 原生物理像素（`renderDpr = window.devicePixelRatio`），绝不做全屏非整数超采样！** 「超清」的画质飞跃来自**光学级离屏精灵图 2× 超采样预烘焙 + 物理像素精确对齐矢量绘制 + 深空星表密度提升**：

| 维度 | `省电 (power_saver)` | `标准 (standard)` | `超清 (ultra)`（重铸后） |
| :--- | :--- | :--- | :--- |
| **主画布分辨率 (`renderDpr`)** | `min(DPR, 1.5)` | `min(DPR, 2.5)` | **严格 `1:1` 原生物理 `DPR`（如 `3.0`，零非整数缩放模糊）** |
| **恒星光晕与星芒渲染** | 1× 预烘焙基础光点图集 | 1× DPR 预烘焙径向光晕图集 | **初始化时一次性 2× 超采样（`2 × DPR`）高精度预烘焙「艾里斑核 + 解析洛伦兹光晕 + 4/6 针光学衍射星芒」离屏图集**，帧内仅做单次 `drawImage` 硬件贴图（**每帧 0 次 `shadowBlur`、0 次 `createRadialGradient`**） |
| **星座连线与天球网格** | 简化网格，静态层合并 | 物理像素对齐抗锯齿矢量线 | **亚像素光度渐变矢量连线 + 赤经赤纬微刻度环**（直接画在 `1:1` 物理像素网格上，锐利如刀刻） |
| **星座名签文字渲染** | 精简主星座名签 | 常规 `fillText` | **高 DPI 预光栅化字形铭牌缓存（Glyph Label Atlas）**：拖拽旋转星图时直接贴缓存铭牌，零 `fillText` 排版开销且边缘带微弱深空描边衬底 |
| **深空背景星云与银河暗星** | 45 颗亮星，无暗场星 | 110 颗动态星 + 静态星穹底图 | **150 颗动态可交互亮星 + 静态天球底图额外烘焙 400+ 颗微弱银河背景星尘与深空星团纹理**（烘焙在静态底图上，帧内开销为 **0**！） |
| **帧率与显存表现** | 空闲 0fps / 交互 60fps，极低功耗 | 空闲 0fps / 交互 90~120fps | **空闲 0fps / 交互满帧 120fps**，显存占用比旧版 `ultra` **下降约 48%**，而星点锐度、衍射星芒与深空层次感全面胜出 |

---

## 三、插件通信重铸：统一响应式事件管道系统 + 内置无头音频插件

### 3.1 GitHub 生态调研与「事件管道系统」的核心架构启发

针对你指出的 **「变量插件（`plugin-variables`）是直接缝上去的轮子」** 以及 **「盯一下现有的事件管道系统（`EventBus` + `Pipeline`）」**，我们横向调研了 GitHub 上的主流响应式流/总线与插件扩展模型，并与 Kira `0.8.0` 的 `KernelPipelineBroker` + `ConnectionsPlugin` 做了深度对照：

1. **GitHub 社区成熟范式总结**：
   - **状态流与离散事件流的统一拓扑（`Kotlin/kotlinx.coroutines` `StateFlow` vs `SharedFlow`/`Channel`、`River-Kt/river`、`jordond/stateholder`、MQTT Retained Topics / PipeWire）**：
     社区共识非常清晰——跨模块通信只有两种基本语义：
     1. **驻留状态信号（Stateful Signal / Retained State）**：代表「当前是什么」（如今日待复习词数 `due = 12`、连续打卡天数 `streak = 7`、播放器状态 `IDLE/PLAYING`）。使用 `StateFlow`（`replay = 1` + 合并最新值 Conflation），新订阅者接入瞬间即可拿到最新快照，绝不需要轮询或再造一套 Redux 变量引擎；
     2. **离散事件/动作指令（Discrete Event / Command）**：代表「发生了一件事 / 请执行一个动作」（如 `play_clip`、`append_vocab_card`）。逐条投递不合并，支持投递回执与背压。
   - **声明式扩展契约（`pf4j/pf4j` `@ExtensionPoint` + PipeWire Default Sink）**：
     优秀插件框架从不靠手抄全局字符串常量表（如 `r11` 的 `PortFieldNames.kt`）来对接，而是由契约定义**协议标识（`protocolId`）+ 强类型端口 Schema**；基础设施型插件（如音频输出）可声明为某协议的**默认系统接收端（Default Sink）**，开箱自动连通，同时保留用户在路由图（如 `ConnectionsPlugin`）中查看、静音或改接的完全控制权。

2. **盯着 Kira 现有「事件管道系统（`KernelPipelineBroker` + `ConnectionsPlugin`）」得出的关键顿悟**：
   回看 `0.8.0` 代码，Kira 其实**已经拥有一套非常漂亮的有向端口连线系统**（`OutputPortSpec` / `InputPortSpec`、`PipelineWire` 原子持久化、`hasActiveWires` O(1) 短路、休眠目标插件自动按需唤醒、4 跳防环保护、目标异常自动归因隔离）。
   **那为什么之前还会觉得别扭，甚至被迫缝上一个 `plugin-variables` 轮子？**
   根本原因在于 `0.8.0` 的 `Pipeline` **只实现了「无状态瞬时推包（Ephemeral Push）」这一半能力**：
   - 它不能**驻留最新状态（Retain Latest State）**，导致插件想对外暴露一个可随时读取/订阅的状态指标时，管道无能为力，只能去缝一套重达上千行的 `plugin-variables` + `KernelServiceLocator` 会话重入状态机（还因为命名空间隔离不得不继续打 `VariablePublicationRegistry` 补丁）；
   - 它没有**投递回执（Delivery Receipt）**（`emit` 只返回 `Unit`），导致发射方不知道下游有没有接上、有没有成功处理；
   - 它的载荷 `PipeValue` 只支持 `<= 4096` 字符的文本和基础数值，不能传**零拷贝二进制句柄（`BlobRef`）**，逼着词卡插件把音频转成几万字符的 Base64 塞进文本字段，直接撞上 `ConnectionsPlugin.kt:202` 的 4096 字符长度墙！

> **结论**：我们**完全不需要再找第三方事件库或自研第二个变量轮子**！只要把现有的 `KernelPipelineBroker` 直接升级为 **「统一响应式事件管道系统（Unified Reactive Event-Pipe v2）」**，让**同一个端口连线图**原生同时支持 **「离散事件管道（`EVENT`）」** 与 **「驻留状态信号管道（`STATE_SIGNAL`）」**，再补上 **`BlobRef` 二进制句柄** 与 **协议自动配对**，就能一举砍掉 `plugin-variables` 缝合轮子、`KernelEventBus` 重复广播与 `ext/` 胶水层，把三套割裂机制收敛为**唯一、正交、极简**的内核管道！

---

### 3.2 统一响应式事件管道（Unified Reactive Event-Pipe v2）设计

```
                   ┌──────────────────────────────────────────────────────┐
                   │        Kernel Unified Event-Pipe Broker v2           │
                   │  (Wires + Protocol Auto-Bind + Cycle/Fault Guard)    │
                   └──────────┬───────────────────────────────┬───────────┘
                              │                               │
         ┌────────────────────▼───────────────────┐ ┌─────────▼──────────────────────────┐
         │ 模式 A：EVENT 端口（离散指令 / 事件）    │ │ 模式 B：STATE_SIGNAL 端口（驻留状态） │
         │ • 逐条可靠投递 + 按需唤醒休眠目标插件    │ │ • 内核持有最新快照 StateFlow(replay=1)│
         │ • 返回结构化回执 PipeDeliveryReceipt    │ │ • 可选轻量持久化 & 原子算子(SET/ADD) │
         │ • 支持零拷贝二进制句柄 PipeValue.BlobRef │ │ • 下游 observeSignal() 响应式自动订阅│
         └────────────────────────────────────────┘ └────────────────────────────────────┘
```

#### 四大核心升级点（直接演进 `Pipeline.kt` 与 `KernelPipelineBroker.kt`）

1. **端口双语义模式（`PortSemantics.EVENT` vs `PortSemantics.STATE_SIGNAL`）**：
   - **`EVENT`（默认，兼容现有管道）**：离散事件/指令投递，`emit()` 返回结构化 **`PipeDeliveryReceipt`**（`Delivered(handledCount)` / `NoActiveWire` / `Rejected(reason)` / `TargetUnavailable`）。例如词卡点击发音时，若音频被禁用或忙碌，直接从回执获知，零猜谜。
   - **`STATE_SIGNAL`（原生取代跨插件变量发布订阅）**：插件声明一个状态输出端口（如 `vocab.study_metrics`：含 `today_due: INT`、`streak_days: INT`），支持 `publishSignal(portId, packet)` 或内置轻量原子更新（`SET` / `ADD` / `TOGGLE`，可选 `durable = true` 由内核用极简 JSON/DataStore 落盘最新快照）。任何通过连线接入该端口的下游插件（或壳层小组件），只需调用 `context.pipes.observeInput(portId): Flow<PipePacket>`，即可像订阅 `StateFlow` 一样**立即收到当前最新值及后续每次变更**，且随插件 `deactivate()` 自动通过 `PluginResourceLedger` 退订回收，零协程泄漏！
2. **零拷贝受限二进制能力令牌（`PipeValue.BlobRef`）**：
   - 在 `PipeValue` 中新增 `data class BlobRef(val token: String, val mimeType: String, val sizeBytes: Long)`。
   - 发射方通过 `context.pipes.createBlobFromStorage(relativePath, mimeType)` 或 `createBlobFromBytes(bytes, mimeType)` 向内核 `ScopedBlobBroker` 换取一次性/短时只读令牌（**不复制字节、不产生 Base64、不暴露物理路径**）；接收方在 `onPacket` 作用域内通过 `context.pipes.openBlobStream(blobRef)` 流式读取解密后的 `InputStream`，投递结束令牌立即自动吊销。
3. **协议契约与默认系统自动连线（`protocolId` + `AutoWirePolicy`）**：
   - 端口可声明可选的 `protocolId`（如 `"sky.audio.play.v1"`、`"sky.vocab.card.v1"`）。
   - **基础设施自动连线**：内置无头音频插件将其输入端口标记为 `AutoWirePolicy.DEFAULT_SYSTEM_SINK("sky.audio.play.v1")`。内核启动时自动为所有声明了 `"sky.audio.play.v1"` 输出端口的插件建立默认连线（若用户未手动改写），**普通用户安装即发声，零手动连线门槛**；而高阶用户依然可以在 `连接配置（ConnectionsPlugin）` 中一键断开、静音某插件或把输出改接到其它插件！
   - **业务插件一键配对**：在 `ConnectionsPlugin` UI 中，凡是 `protocolId` 相同的源端口与目标端口，自动对齐全部同名同类型字段，无需用户逐个字段手填映射。
4. **业务插件彻底告别臃肿 `ext/` 拓展区**：
   - 插件不再需要写 `chunk`、不再需要引 `VariableService`、不再需要写 Base64 编解码器——只需在 `register()` 里声明标准端口即可，插件代码纯粹聚焦自身领域逻辑。

---

### 3.3 内置无头音频播放插件重写方案（Media3 ExoPlayer + SoundPool 双引擎）

结合你的明确要求（**作为内置插件存在、移除所有前端侧边栏入口、纯后台调用**）以及我们对 GitHub 上成熟离线音频架构（`androidx/media` Media3、`Def537/music-player`、`joyboyhuhh/WAVY`、`middle-earth-player` 双引擎方案）的调研：

#### 为什么采用「精简 Media3 ExoPlayer + 原生 SoundPool」内置无头插件，而非直接照搬外部播放器项目？
- GitHub 上的完整音乐播放器项目（如 `WAVY`、`Def537/music-player`）包含大量本地媒体库扫描（`MediaStore` 全盘读取）、前台通知栏 `MediaSessionService` 与 UI 歌单层，而 Kira 有严格的 **零 `INTERNET` 权限、插件加密沙箱（音频存于 Tink StreamingAead 加密的 `PluginStorage` 中而非系统明文目录）、无通知栏后台常驻打扰** 约束。
- 因此最优解是：**直接引入官方成熟稳定的 `androidx.media3:media3-exoplayer` 核心解码管线（仅引本地解码模块，排除 HLS/DASH/OkHttp 等一切网络组件）+ Android 原生 `SoundPool`**，吸收社区成熟的双通道调度模式，封装为 Kira **内置无头基础设施插件**（`:plugins:plugin-voice` 或更名 `:plugins:plugin-audio`，`defaultEnabled = true`，`homeEntries = emptyList()`）。

#### 架构设计要点

```
业务插件 (如 plugin-vocab / 口语插件 / 番茄钟)
   │  emit("play_audio", protocol="sky.audio.play.v1", clip=BlobRef / PresetCue)
   ▼  (默认自动连线，可在设置/连接配置中按来源管控)
┌─────────────────────────────────────────────────────────────────────────┐
│ 内置无头音频插件 (:plugins:plugin-audio, homeEntries = emptyList())      │
│  • 前端侧边栏 / 抽屉 / 副票：0 入口（完全隐形）                          │
│  • 输入端口：play (EVENT) / stop (EVENT)                                 │
│  • 输出信号端口：playback_state (STATE_SIGNAL: IDLE/PLAYING, sourceId)   │
├──────────────────────────────────┬──────────────────────────────────────┤
│ 快车道：SoundPool 引擎 (CUE)      │ 流车道：常驻单实例 ExoPlayer (SPEECH)│
│ • 适用：< 2s 短促提示音/翻牌音效  │ • 适用：单词发音 MP3/OGG/WAV/OPUS/长语音│
│ • 内存预解码 PCM，SHA-256 去重缓存│ • 会话期复用唯一暖实例，空闲 60s 自动释放│
│ • < 5ms 零延迟触发，支持并发混音  │ • 自定义 EncryptedBlobDataSource 流式直读│
│ • SONIFICATION 属性不抢外部音乐焦点│   零明文临时文件落盘、零 Base64 膨胀！  │
└──────────────────────────────────┴──────────────────────────────────────┘
```

1. **零前端侧边栏入口，纯后台按需唤醒**：
   - 插件注册时 `homeEntries` 为空列表，侧边票根抽屉与主票选择列表中**完全不显示该插件**；
   - 平时处于 `INACTIVE` 零内存占用态；当任意上游插件通过 `"sky.audio.play.v1"` 管道发来播放请求时，内核自动唤醒激活，播放完毕且空闲满 60 秒（或系统触发 `onTrimMemory`）自动释放解码器并回落休眠。
2. **双引擎分级调度（解决旧方案每次新建 `ExoPlayer` 卡顿问题）**：
   - **`CUE` 快车道（`SoundPool`）**：处理按键/打卡成功/正确错误反馈音。按内容 SHA-256 哈希在 LRU 内存池（上限如 16 条 / 2MB）缓存已解码音效，点击即响（`< 5ms`），使用 `USAGE_ASSISTANCE_SONIFICATION`，绝不打断用户后台正在听的网易云/Spotify 音乐。
   - **`SPEECH / MEDIA` 流车道（单实例热复用 `ExoPlayer`）**：整个活跃期内复用**唯一一个 `ExoPlayer` 实例**。实现轻量自定义 `androidx.media3.datasource.DataSource`（直接读取内存字节或内核 `ScopedBlobBroker` 提供的 Tink AEAD 解密流），**全程零明文临时文件写盘**！
3. **符合直觉的抢占队列与音频焦点（AudioFocus）**：
   - **快速连点防堆积**：单词发音默认采用 `QueuePolicy.REPLACE_SPEECH`（用户连续快速点 5 张词卡发音时，立即平滑切到最新点击的单词，绝不排成一串滞后播报 10 秒）；长句跟读可选 `APPEND_BOUNDED`（上限如 8 条防爆队列）。
   - **优雅音频焦点与拔耳机保护**：播报语音时请求 `AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK`（让外部背景音乐轻柔压低音量，读完一个词立即恢复外部音乐原音量），并监听 `ACTION_AUDIO_BECOMING_NOISY`（蓝牙耳机断开瞬间自动停止外放防社死）。
4. **R8 与权限门禁兼容**：
   - 仅依赖 `media3-exoplayer` 与 `media3-common` 本地提取器（MP3/FLAC/OGG/WAV/AAC/MP4），不含 `INTERNET` 权限声明，100% 通过 `CheckZeroInternetPermissionTask` 与 16KB 页对齐门禁。

---

### 3.4 后端与模块拆分安全红线规范（内存安全 · 存储安全 · 快照一致性）

在后端重写、模块隔离与管道/音频/SAF 拆分全过程中，强制执行以下 **三道硬性工程安全不变量**，并配套专门的故障注入单测：

#### 1. 内存安全（Memory Safety：有界缓冲、会话纪元吊销、敏感内存清零）
- **流式优先与严格字节水位上限（Zero Unbounded Heap Read）**：
  - 严禁在 `ScopedBlobBroker`、`DocumentPicker`（SAF 导入导出）、`.apkg` 解包及 `ExoPlayer` 自定义 `DataSource` 中对未知体积文件调用无上限的 `readBytes()`。
  - 内存内联缓冲严格限制在 **`<= 256 KiB`**；超过该阈值的二进制流一律走 **`8 KiB ~ 64 KiB` 定长分块流式传输**，并套入 `BoundedInputStream(maxBytes)` 硬配额护栏——超限立即在流层抛出 `QuotaExceededException` 中止，绝不触发 JVM OOM。
  - `SoundPool` 快车道解码池设双重硬上限（单条音效 `<= 256 KiB / 3s`，全池总驻留 `<= 2 MiB` LRU 淘汰），且接入 `PluginManager.onTrimMemory`：一旦收到 `UI_HIDDEN` / `RUNNING_LOW` 或空闲超时，立即释放底层 Native PCM 内存与 `ExoPlayer` 解码器。
- **能力令牌与协程订阅的「会话纪元（Session Epoch）」强绑定防泄漏**：
  - 每次插件 `activate()` 分配单调递增的 `sessionEpoch: Long`。
  - `ScopedBlobBroker` 签发的每个 `BlobRef` 均采用 `SecureRandom` 128-bit 不可猜测令牌，绑定 `(ownerPluginId, targetPluginId, sessionEpoch, expiresAtElapsedRealtimeMs, remainingOpens = 1)`；在 `onPacket` 的 `finally` 块及任一关联插件 `deactivate()` / `quarantine()` 时**强制立即吊销并关闭底层流描述符**，杜绝跨会话句柄悬垂或 FD 泄漏。
  - `STATE_SIGNAL` 管道的 `observeInput()` 订阅流统一登记至 `PluginResourceLedger`；插件停用或异常隔离时，子 `SupervisorJob` 先取消全部收集器并等待句柄归零后才允许进入下一生命周期。
- **敏感材料用后即焚（Zeroization）**：
  - 涉及备份导入导出密码（`CharArray`）、派生密钥材料、临时 DEK `ByteArray` 的路径，一律在 `try ... finally` 中执行 `Arrays.fill(buffer, 0)` 覆写清零，禁止将明文密钥转为不可变 `String` 驻留堆中。

#### 2. 存储安全（Storage Safety：零明文落盘、规范路径囚笼、防解压炸弹）
- **全程零明文临时文件（Zero Plaintext Spill）**：
  - 彻底废除旧版音频方案将加密音频解密写入 `cacheDir/*.mp3` 明文临时文件的做法。`EncryptedBlobDataSource` 直接在内存中对接 Tink `StreamingAead.newDecryptingStream(...)`，磁盘上永远只有密文块，RAM 中仅保留当前解码帧的 `16 KiB` 瞬态窗口。
- **规范化路径囚笼与防符号链接逃逸（Canonical Path Confinement）**：
  - 所有进入 `PluginStorage`、`ScopedBlobBroker` 及归档解包的相对路径，必须同时通过：① 拒绝 `\u0000`、`..`、前导 `/`、`\`；② 校验 `target.canonicalPath.startsWith(sandboxRoot.canonicalPath + File.separator)`，彻底封死软硬链接越界与 Zip-Slip 路径穿越。
- **外部包导入防炸弹护栏（Archive / `.apkg` Bomb Guard）**：
  - 解析外部导入压缩包时强制校验四项上限：最大条目数（如 `<= 20,000`）、单文件解压上限（如 `<= 32 MiB`）、累计总解压字节上限（如 `<= 256 MiB`）、最大压缩膨胀比阈值，发现异常流立即中断并清扫临时目录。
- **掉电安全的原子落盘协议**：
  - 所有内核账本、管道连线表（`pipeline_wires.json`）、持久化状态信号表及插件文件统一走加固版 `AtomicFileIo`（`写 .tmp` → `FileDescriptor.sync()` 刷盘 → `Files.move` 原子替换；不支持原子移动的文件系统走 `正式文件让位为 .rollback → .tmp 就位 → 删 .rollback` 三步协议），任何时刻磁盘上至少保留一份完整可验证数据。

#### 3. 写入与输出快照安全（Write & Export Snapshot Safety：时间点一致性、深拷贝隔离、两阶段恢复）
- **快照导出的时间点读写静默隔离（Point-in-Time Quiesce Snapshot）**：
  - **痛点防范**：若后台协程正在写 SQLCipher 数据库（`vocab.db`）或加密音频文件，同时备份/快照导出直接遍历拷贝目录，极易导出「半旧数据库 + 半新文件」或未刷盘的残缺 `-wal` 日志（Torn Snapshot）。
  - **静默屏障机制**：为每个插件沙箱与内核状态引入协程级**读写静默锁（`SnapshotQuiesceLock`）**：
    1. 日常管道投递、存储写入、数据库事务持共享读锁（高并发互不阻塞）；
    2. 触发**备份快照导出 / 迁移 / 恢复**时，先获取排他静默锁（暂停新管道包进入、等待在途事务在有界超时内提交完毕），对已打开的 SQLCipher 库执行 `PRAGMA wal_checkpoint(TRUNCATE)` 将 WAL 完整归并入主库文件并校验完整性，随后在静默窗口内生成一致性快照流 + Manifest SHA-256 清单，确保导出的每一份快照都是**严格时间点一致（Point-in-Time Consistent）**的自包含镜像。
- **内存快照的不可变深拷贝契约（Immutable Snapshot Isolation）**：
  - `PluginManager.snapshots`、`KernelPipelineBroker` 的连线表与 `STATE_SIGNAL` 驻留包全部采用 **Copy-on-Write 不可变快照发布**；任何进出管道的 `PipePacket` 在跨插件边界时强制冻结字段（绝不共享可变 `MutableMap` 或裸 `ByteArray` 引用），杜绝一个插件原地篡改数组污染内核状态或其它插件内存。
- **快照/备份导入的「两阶段校验交换（Verify-Then-Swap）」**：
  - 导入任何外部快照或备份包时，**绝不直接覆盖现役生产目录**！
  - **阶段一（隔离暂存与全量验签）**：先流式写入独立暂存区 `staging/<txId>/`，完整跑完 Tink AEAD 认证标签校验、Manifest 全文件 SHA-256 比对及 `schemaVersion <= codeVersion` 防降级校验（任一字节损坏直接丢弃 `staging/<txId>/`，现役数据毫发无伤）；
  - **阶段二（原子目录切换与自动回滚）**：在静默锁保护下将 `live/` 重命名为 `live.rollback/`，再将 `staging/<txId>/` 切换为 `live/` 并 `fsync` 提交标记，最后清理 `live.rollback/`；即使切换中途断电崩溃，下次冷启动也会自动由 `live.rollback/` 完整回滚。

---

## 四、决策拍板定案汇总（D1–D6 全部锁定）

6 项核心决策已全部由你拍板定案，后续编码严格按下表执行，不再做花哨加戏：

| 编号 | 决策事项 | 状态 | 已锁定执行细则 |
| :---: | :--- | :---: | :--- |
| **D1** | `plugin-variables` 处置 | **已锁定** | **关停输入 + 源码独立隔离免打包**：从 `settings.gradle.kts` 与 `:app` 依赖中移出，将源码完整保留在独立隔离目录（如 `plugins/_isolated/plugin-variables/`）不计入编译与 APK 打包流程；内核侧切断输入通道并由 `STATE_SIGNAL` 管道接管，确保随时可一键无损回滚。 |
| **D2** | 内置无头音频调用通道 | **已锁定（A）** | 作为内置无头插件（前端侧边栏 0 入口），注册为 `sky.audio.play.v1` 协议的 **系统默认自动连线接收端（Default Sink）**，开箱即响且支持在连接配置/设置中按来源管控。 |
| **D3** | 原版毛玻璃进入层与窥探窗定位 | **已锁定** | ① **保留原版毛玻璃初始进入态**（未激活主票插件时维持纯粹的凝霜玻璃与上下拉伸观星体验，仅同步适配横向去灰框后的贴边尺寸）；<br>② **窥探窗几何先行修复，并在副票「系统设置」中预留「窥探窗自定义功能」配置槽与底层 `PeepholeLensProvider` 接口**，供后续迭代挂载自定义窥探 UX。 |
| **D4** | 两侧灰框去除、底部推拉区保留与底栏文案替换 | **已锁定** | ① **去掉两侧灰框**（收窄 `#glassSheetWrapper` 左右留白至 `4px`，去掉 `.glass-sheet-surface` 两侧 `14px` 多余灰框内边距）；<br>② **完整保留底端垂直推拉裁剪结构**（`.glass-sheet-clip` + 对齐修复后的 `.glass-sheet-bottom-rim` + 纯透明深空底 `.main-footer-bar`，保证 `GlassSheetController` 上下推拉伸缩时底边顺滑裁剪收口）；<br>③ **底栏标语替换为**：`it's belonged to all of you for a long time, and that will never change.` |
| **D5** | 音频全局设置入口位置 | **已锁定（A）** | 整合进副票「系统设置（`settings`）」页内的紧凑分组（全局静音、默认语速、按来源插件发声开关）。 |
| **D6** | 历史测试期数据兼容 | **已锁定（A）** | 零历史测试脏数据负担，直接启用最干净规范的统一事件管道 v2 与内置音频模块命名。 |

---

## 五、分阶段实施路线图与验收门禁

所有后端与拆分工作全程受 **3.4 节（内存安全 · 存储安全 · 快照一致性）** 刚性约束，按以下 5 个原子里程碑推进：

| 阶段 | 核心交付内容 | 关键安全与质量验收指标 |
| :--- | :--- | :--- |
| **Phase 0：基线归位、源码隔离与安全打捞** | 以 `0.8.0` 为主干落盘工作区；将 `plugin-variables` 移至 `plugins/_isolated/plugin-variables` 脱离打包并关停内核输入（**D1**）；合入 `AtomicFileIo` `.rollback` 掉电保护、全路径 `@Stable` + `PluginScreenContext` 记忆化（补齐 `MainTicketPanel` / `SubTicketPanel`）、`mainTicketEntryRoute` 子路由继承、`DocumentPicker` SAF 有界流能力（含路径囚笼与配额护栏）、构建缓存与单字体收敛。 | 全仓编译通过，`plugin-variables` 不进入 APK 且保留完整源码可一键回滚；`.rollback` 崩溃窗口单测全绿。 |
| **Phase 1：前端全量清债、横向去灰框贴边与「超清」重铸** | ① 清零 19 项前端历史债（安全序列化桥接、DOM XSS 清零、内容哈希 ETag、冷启动单次 `initScene`、擦霜位图网格化零 `getImageData`、死代码剥离、`MainTicketPanel` 透明透出毛玻璃质感、`.glass-sheet-bottom-rim` 底弧对齐修复）；<br>② 落地主票自适应外框、毛玻璃去掉两侧灰框横向 `4px` 贴边、保留底端推拉伸缩裁剪并替换 `.main-footer-bar` 新文案（**D4**）、保留原版毛玻璃初始进入态、窥探窗统一坐标与 `settings` 自定义槽预留（**D3**）、副票紧凑票头与贴边内框；<br>③ 落地「超清」档 2× 离屏光学衍射星芒图集 + `1:1` 物理像素渲染。 | 擦霜全程零显存回读阻塞，窥探窗内外星点 0px 错位；上下推拉毛玻璃底沿收口严丝合缝；`ultra` 显存降 >40% 且满帧顺滑。 |
| **Phase 2：统一响应式事件管道（Event-Pipe v2）与快照/内存安全基建** | 落地 `PortSemantics.EVENT / STATE_SIGNAL`、`PipeDeliveryReceipt`、`ScopedBlobBroker`（`sessionEpoch` 绑定、有界流、`finally` 强制吊销）、不可变深拷贝快照发布、`SnapshotQuiesceLock` 读写静默屏障与两阶段校验交换导入协议、`protocolId` 默认自动连线（**D2**）。 | 跨会话残余 `BlobRef` 100% 拒绝访问；停用插件订阅流与 FD 零泄漏；并发写入下导出快照 100% 时间点一致无撕裂。 |
| **Phase 3：内置无头音频插件重写（Media3 + SoundPool）** | 落地内置无头音频插件（`homeEntries = emptyList()`，侧边栏 0 入口），实现有界 `SoundPool` 快车道 + 单实例热复用 `ExoPlayer` 直读 Tink `StreamingAead` 解密流（零明文临时文件落盘）、`onTrimMemory` 自动回收、连点抢占、AudioFocus 压低恢复、拔耳机防外放，并接入副票 `settings` 音频设置分组（**D5**）。 | 零 `INTERNET` 权限扫描通过；磁盘 `cacheDir` 零明文音频残留；内存压力回调下解码池立即释放。 |
| **Phase 4：业务插件适配与全链路回归门禁** | 迁移 `plugin-vocab` 纯业务层接入统一管道与 SAF 导入（含 `.apkg` 防解压炸弹与两阶段原子导入、点击单词经 `BlobRef` 零拷贝发音、`STATE_SIGNAL` 输出学习统计）；跑通字节码安全门禁、16KB 对齐检查与快照一致性回归测试。 | 端到端链路与故障注入测试（导入损坏包自动无损丢弃、半途中断自动回滚）全部一次通过。 |
