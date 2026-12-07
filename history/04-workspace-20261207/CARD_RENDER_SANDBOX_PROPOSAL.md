# 受控卡片渲染 + 有限 JS 动作通道（plugin-api 提案，待批准）

> 状态：**提案**。按 `AGENTS.md` 红线 1，新增全局 `:plugin-api` 契约必须先获批；本文只列契约与安全边界，未改任何代码。
> 方向与另一路 agent 的结论一致：**B. 受控沙盒渲染 + 白名单动作回调**，页面不自行导航，也不给它任何原生桥对象。

## 1. 要解决的问题

`.apkg` 自带 `qfmt` / `afmt` / `css`（一份牌组就是一套模板）。现在导入只取纯文本字段，
用户看到的是插件自己的固定卡片，丢掉了牌组原本的排印（声调图、索引表、读音标注、例句分栏）。

要做到三件事，必须让模板里的一段受控脚本能表达状态变化：

1. **翻面**：正面 → 背面（`{{FrontSide}}`）；
2. **评分反馈**：Again / Hard / Good / Easy 的按下态、倒计时、进度环；
3. **媒体**：`[sound:]` 播放、图片按模板尺寸显示。

这三件事都是**本机交互**，不需要联网、不需要原生对象、不需要导航。

## 2. 契约（只加纯接口与数据类）

### 2.1 让 `HtmlContent` 能渲染「内联 HTML」而不只是打包资源

```kotlin
// plugin-api/.../Html.kt（新增）

/** HTML 模板来源：打包资源，或运行期拼好的内联文档（.apkg 的卡片模板）。 */
sealed interface HtmlSource {
    /** 走 APK 内 assets/plugins/<id>/ 命名空间（现有行为）。 */
    data class Bundled(val ref: AssetRef) : HtmlSource

    /**
     * 运行期拼好的整篇文档。baseAssetDir 只能是本插件自己的资源目录
     * （如 "card"），宿主把它作为 <base href> 与资源解析根，跨插件 / 外部 URL 一律 403。
     */
    data class Inline(val html: String, val baseAssetDir: String? = null) : HtmlSource
}
```

`HtmlContent(...)` 增加一个 `source: HtmlSource` 重载（现有 `ref: AssetRef` 重载保留并委托给它，零破坏）。

### 2.2 动作通道：URL 方案白名单，不用 `addJavascriptInterface`

```kotlin
/** 卡片里允许发起的宿主动作；白名单之外一律丢弃。 */
data class HtmlActionSpec(
    /** 自定义 scheme，固定 "kira"，宿主侧不接受 http(s)/file/content。 */
    val allowed: Set<HtmlActionName>,
    /** 宿主在主线程收到动作；返回 true 表示已处理。 */
    val onAction: (HtmlAction) -> Boolean,
) {
    companion object { val None = HtmlActionSpec(emptySet()) { false } }
}

enum class HtmlActionName { ANSWER, RATE, AUDIO, CARD_READY, CARD_FAILED }

data class HtmlAction(
    val name: HtmlActionName,
    /** 只允许短字符串键值；宿主做长度与字符集校验（≤64 字符 key，≤256 字符 value）。 */
    val args: Map<String, String>,
)
```

模板里的写法（**不经过 JS 桥，只是一个链接**）：

```html
<button onclick="location.href='kira://rate?ease=3&ms=1420'">Good</button>
```

宿主侧行为：

* `shouldOverrideUrlLoading` 拦截 `kira://<action>?...`，解析 → 校验 scheme 名在白名单里 → 回主线程回调 `onAction`；
* **其余一切 URL 仍然返回 true（丢弃）**，与现在一致：不导航、不加载外链；
* `onAction` 返回 false 时静默忽略并记一条 `WARN`。

这样「JS → 宿主」只有一条窄通道：**一个只读的 URL 字符串 + 枚举动作**，没有对象引用、没有反射面。

### 2.3 CSP（卡片模式单独一份策略）

```
default-src 'none';
script-src 'self' 'unsafe-inline';     /* 卡片模板自带的 <script> */
style-src  'self' 'unsafe-inline';
img-src    'self' data:;
media-src  'self';
connect-src 'none';                    /* 禁止 fetch / XHR / WebSocket */
frame-src  'none';
base-uri   'none';
form-action 'none';
```

* 卡片 WebView 仍然 `allowFileAccess = false`、`allowContentAccess = false`、`allowUniversalAccessFromFileURLs = false`；
* 宿主清单**没有 `INTERNET` 权限**，所以即使 CSP 被绕过也连不出去；
* 卡片面是**独立实例**，与「今日票面」的 `HtmlMode.Live` 池分开（池上限 2 → 需要评估是否提到 3）。

## 3. 插件侧怎么用（不需要新契约的部分）

* `vocab_note_types` 表存 `qfmt/afmt/css`（`DATA_VERSION 1 → 2` + `migrateData`）；
* 插件自己实现 `{{Field}}` / `{{FrontSide}}` / `{{#Field}}` / `{{^Field}}` / `{{cloze:...}}` 替换；
* 拼好的整篇 HTML 走 `HtmlSource.Inline(html, baseAssetDir = "card")`；
* `[sound:]` 改写成 `<audio src="kira-asset://card/xxx.mp3">` 或直接由 `onAction(AUDIO)` 交给插件；
* 评分按钮走 `kira://rate?ease=N`，宿主回调给插件 → 写复习记录 → 返回新的 HTML 局部刷新。

## 4. 安全评审要点（请重点看这几条）

| 风险 | 缓解 |
|---|---|
| 模板脚本读取本地数据 | 无 `addJavascriptInterface`、无 `file://`、`base-uri 'none'`、资源只走 `assets/plugins/<id>/` |
| 模板脚本联网 | CSP `connect-src 'none'` + 宿主无 `INTERNET` 权限（双保险） |
| 模板触发导航 / 钓鱼页 | `shouldOverrideUrlLoading` 仍一律拦截，只有 `kira://` 白名单动作例外 |
| 跨插件读取资源 | `resolveAllowedPluginAssetPath` 现有的 `/assets/plugins/<owner>/` 严格前缀（403 + WARN 日志） |
| 恶意大图/大音频 | 卡片面复用现有 `MAX_MEDIA_ENTRY_BYTES` 与 `import_single_max_bytes` 上限 |
| 无限循环 / 卡死 | 动作回调有 2s 节流；`CARD_READY` 超时 3s 回退到纯文本渲染 |

## 5. 工作量与分期（获批后）

| 阶段 | 内容 | 触点 |
|---|---|---|
| L1 | `.apkg` 解析出 `qfmt/afmt/css` 并入库（含迁移） | `plugins/plugin-vocab/**` 只 |
| L2 | `HtmlSource.Inline` + `HtmlActionSpec` + 卡片 CSP 策略 + 沙盒测试 | `plugin-api`、`capabilities/media`、`capabilities/media/src/test` |
| L3 | 学习/复习页换成卡片面 + 自写 JS 反馈（翻面、评分、音频） | `plugins/plugin-vocab/**` |

## 6. 需要你确认的三点

1. **是否允许卡片模板里的 `<script>`**（`script-src 'self' 'unsafe-inline'`，无桥、无网络）？
   不允许的话就只能做「无 JS 版」：翻面靠宿主替换文档、评分靠 Compose 热区，模板里 `<script>` 会被静态扫描拒收。
2. **是否同意新增 `HtmlSource` / `HtmlActionSpec` 两个纯契约**（不新增权限、不改动现有 API 行为）？
3. **WebView 池上限是否可以从 2 提到 3**（今日票面 1 + 卡片面 1 + 快照 1）？
