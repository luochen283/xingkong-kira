---
doc_id: KIRA-ARCH-SHELL
title: 星空票券主壳层、画质档位与插件 HTML/卡片渲染架构
status: Mixed
owner_scope: arch
normative: true
last_verified: 2026-12-07
baseline_ref: sky-app@5d9097d+20261207-worktree
---

# 星空票券主壳层、画质档位与插件 HTML/卡片渲染架构

> **职责边界**：本文档覆盖 `:app` 主壳层（`PlanetariumWebShell`）、首页主票/副票承载方式、画质三档控制，以及 `:capabilities:media` 中插件 HTML 槽位与零信任卡片沙箱的双层边界。

---

## 1. 宿主壳层与原生插件页面的职责切分 `[As-Built]`

1. **星空票券主壳层（`PlanetariumWebShell`）**：
   - 使用本地只读 `WebViewAssetLoader`（`https://appassets.androidplatform.net/assets/shell/...`）100% 离线承载定稿的星空主票/副票视觉前端（`index.html`、`styles.css`、`app.js`）。
   - 壳层与 Kotlin 宿主之间仅通过**严格校验自有源（Origin）的窄 `WebMessageListener`** 同步 `BridgeKernelSnapshotDto`（使用显式 `BridgeKernelSnapshotDto.serializer()` 序列化）与导航动作。
   - **渲染层铁律**：**严禁**对全屏壳层 `WebView` 调用 `setLayerType(View.LAYER_TYPE_HARDWARE, null)`（在 `2772×1344` 屏幕上会白白吃掉 ~15 MB 离屏 FBO 纹理并增加每帧整屏拷贝，且在折叠屏/软键盘高度跳变时触发 `Layer exceeds max. dimensions` 黑屏）；**严禁**全局调用 `WebView.enableSlowWholeDocumentDraw()`（参见 [`DEVICE_COMPAT_MATRIX.md`](../ops/DEVICE_COMPAT_MATRIX.md)）。
2. **插件页面、设置页、安全模式与恢复模式**：
   - 默认采用**原生 Jetpack Compose** 承载，统一适配全面屏 `WindowInsets`、Android 预测性返回手势（Predictive Back）、动态字号（200% `sp` 不截断）与 `forceDarkAllowed = false`（防止国产 ROM 强制反色破坏深空配色）。
   - 宿主外层 `PluginHostScreen` 不包无界 `verticalScroll`，由插件页面自行使用 `LazyColumn` 或受控滚动容器，杜绝嵌套滚动崩溃。

---

## 2. 画质与性能三档标准化 `[As-Built]`

早期原型曾混用过 `fluent / ultra / extreme` 命名，现已在 `PluginControlStore` 与壳层设置中统一收敛为以下 **3 个标准枚举档位**：

| 标准档位键 | UI 名称 | 渲染与粒子策略 | WebView / 动画预算 |
|---|---|---|---|
| `power_saver` | 省电模式 | 降帧星野背景、关闭毛玻璃实时高开销滤镜与次级粒子 | 优先静态快照或降级 Compose 视图 |
| `standard` | 标准模式（默认） | 标准星野帧率与单层票面材质透出 | 常驻池上限 2 个实例 |
| `ultra` | 极致模式 | 完整星图视差、光场与高刷过渡动画 | 允许完整 Lottie 与高帧率交互动效 |

---

## 3. 插件首页票面：`HtmlMode.Live` 零脚本受限模板 `[As-Built]`

对于插件需要在主票展示精致天文票券排版的场景（如 `plugin-vocab` 的「今日词卡」主票面板，见 `TodayScreen.kt` + `plugin-assets/html/today/`），当前生效机制如下：

### 3.1 安全约束（零 JS 静态视觉层）
- `PluginWebViewSandboxAndPool` 对普通插件 HTML 强制设置：`javaScriptEnabled = false`、CSP `default-src 'none'; style-src 'self' 'unsafe-inline'; img-src 'self' data:; script-src 'none'`、`allowFileAccess = false`、`allowContentAccess = false`、`domStorageEnabled = false`。
- 构建期 `HtmlAndScriptStaticScanner` 扫描 `plugin-assets/html/`：凡出现 `<script>`、内联 `on*=`、`javascript:`、`fetch/XHR/WebSocket` 或外部 URL，**直接构建失败**。
- 数据注入仅允许单向 `Kotlin -> HTML`：通过 `transformHtmlWithThemeAndParams` 对 `{{param}}` 做严格 HTML 转义替换，并自动注入 `--mk-*` 主题 CSS 变量。

### 3.2 交互热区叠加约定
- 由于 `HtmlMode.Live` 禁用 JS，票面按钮的点击由插件自身的**透明 Compose 热区图层**精确叠在底部承载。
- **几何同步不变量（以 `plugin-vocab` 今日主票为例）**：`today.css` 中 `.action-row`（高 `92px`、左右内边距 `14px`、列间距 `10px`）与 `TodayScreen.kt` 中 `Row(Modifier.padding(start=14.dp, end=14.dp, bottom=12.dp).height(92.dp), spacedBy(10.dp))` 必须成对同步修改（宿主 WebView 固定 `textZoom = 100`、零外边距，保证 `1 CSS px == 1 dp`）。

---

## 4. 原生卡片模板渲染：零信任双跳 `srcdoc` 沙箱 `[Approved-Target]`

> **演进关系**：本节记录由 `CARD_SANDBOX_ZERO_TRUST.md`（2026-12-07）确立的目标方案，用于渲染 `.apkg` 牌组自带的 `qfmt / afmt / css / <script>` 原生卡片模板；它**全面升级并取代**了早期 `VOCAB_FRONTEND_REDESIGN.md` §4 的粗粒度 `PluginCardHtmlHost` 草案与 `CARD_RENDER_SANDBOX_PROPOSAL.md` 的单层 WebView 初稿（详见 [`ADR-005`](../adr/ADR-005-card-rendering-zero-trust-srcdoc-sandbox.md)）。

### 4.1 为什么不能用单层同源 WebView 跑牌组脚本？
若直接在挂载了 `https://appassets.androidplatform.net/assets/plugins/vocab/...` 的顶层 WebView 开启 `script-src 'unsafe-inline'`，恶意 `.apkg` 模板中的 JS 将拥有与插件资产相同的同源身份（Origin），且可直接伪造任意 `kira://rate?ease=4` 动作篡改复习排程。

### 4.2 双层隔离拓扑（Host Shell + Opaque-Origin `srcdoc` Iframe）
```text
┌─ 顶层 WebView：_host.html（宿主内置只读受控外壳，无牌组代码） ────────────────┐
│ Origin: https://appassets.androidplatform.net                                │
│ 持有一次性 32-byte 随机 Session Nonce（不暴露给子帧）                          │
│  ┌─ <iframe sandbox="allow-scripts" srcdoc="..."> ─────────────────────────┐ │
│  │ Origin: null（Opaque Origin！无权访问父帧 DOM / Cookie / Storage / 同源资源）│ │
│  │ CSP: default-src 'none'; script-src 'unsafe-inline';                    │ │
│  │      style-src 'unsafe-inline'; img-src https://kira-card-media.local data:; │
│  │      connect-src 'none'; frame-src 'none'; form-action 'none'           │ │
│  │ 牌组 qfmt/afmt/css/JS 仅在此运行，通过 parent.postMessage 上报白名单意图    │ │
│  └─────────────────────────────────────────────────────────────────────────┘ │
│ _host.html 校验事件结构、节流与状态机合法性后，附上 Nonce 发起双跳导航：          │
│ location.href = "kira://action/<nonce>/<ANSWER|RATE|AUDIO|READY>?..."        │
└──────────────────────────────────────────────────────────────────────────────┘
```

### 4.3 核心安全防线
1. **零 `addJavascriptInterface`**：全程不注入任何 JVM/Kotlin 桥接对象，消除反射逃逸面。
2. **专属媒体伪域名隔离**：牌组图片重写至只读流式解密拦截前缀（仅放行**当前正展示卡片**关联的媒体文件名白名单，拒绝遍历牌组其他文件或插件资产）。
3. **一次性 32B Nonce 防伪造**：`shouldOverrideUrlLoading` 仅认领携带当前会话有效 Nonce 的 `kira://` URL；子帧即便尝试顶层跳转也因 `sandbox="allow-scripts"`（无 `allow-top-navigation`）被 Chromium 内核硬性阻断。
4. **超时与熔断兜底**：单动作节流防死循环，`CARD_READY` 超时 3 秒自动降级为纯文本 Compose 卡片渲染，确保任何畸形模板均不卡死学习流程。
5. **待用户最终签字合入点**：详见 [`CURRENT_STATE_20261207.md`](../handoff/CURRENT_STATE_20261207.md) §3（含 WebView 池上限是否由 `2` 调至 `3` 等三项确认点）。
