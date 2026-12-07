# 词卡学习插件 · 前端重设计（v0.1 评审稿，**未实现**）

> 状态：仅设计，等你评审。**未写任何代码、未动 `plugins/plugin-vocab`。**
> 设计稿：`/home/user/vocab-design/*.png`（6 张，未进仓库）。本文所有数值/文案/布局都可改。
> 数据层零改动：卡片、FSRS、导入导出、备份、`dataVersion=1` 全部沿用（分组部分例外，见 §7、§11）。
> 旧 UI 保留至确认后原位替换；壳层恒星渲染已回退基线（`a17b335`），不掺进本设计。

## 0. 设计输入（你给的原话口径）

- 副票（侧边栏）一级项：短按 → 插件主界面；**长按 → 向下原位展开**，展开后必须含「牌组分组」「设置」，其余插件功能可再加。
- 主界面即主票（毛玻璃）：左上「牌组」方框、右上「名称」、牌组与名称下「进度条」、左「学习」右「复习」。
- 学习 → 展示完全的卡面；**学习与复习都展示完整 CSS+HTML 前端**（卡片自带样式，非我重排版）。
- 设置：含「词卡导入」；按钮及组件使用**联票材质**；牌组分组同样联票材质。
- 牌组分组：用户在自己的 Anki 牌组里加标签，**导入后按标签检索归集成组**，不搞独立的"自定义牌组树"。
- 我可做除固定布局外的一切视觉/字体决定，可用生图出设计稿。

## 1. 设计语言（只复用壳层 token，不发明新品牌）

| 用途 | 取值（源自 styles.css / subticket-template.css） |
|---|---|
| 深空基底 | `--bg-cosmos-abyss hsl(234,48%,2.4%)` · 主票 `--bg-ticket-deep hsl(226,40%,4.2%)` |
| 毛玻璃面板 | `glass-sheet-surface`：`rgba(13,18,32,.62)` 级深蓝雾玻璃 + 顶部 1px 冰川青高光线 + 纸纹噪点(0.85) |
| 联票（SubTicket） | 不透明石墨夜蓝（`--st-backing-abyss hsl(226,40%,2.2%)` 起），**无毛玻璃**，盲压齿孔分隔，128px 纸纹 |
| 副票（Stub） | 石墨倾斜抽屉（66% 宽 / max 272px，-1.5°），与联票同源石墨色 |
| 主强调 | 冰川薄荷青 `--glass-ice-cyan hsl(192,88%,88%)` + 弱辉光 `hsla(192,84%,72%,.42)` |
| 复习强调（新） | 香槟暖金 `--star-spec-champagne hsl(38…72,88%,66..84%)`——学习=冰川青、复习=香槟金，一眼分得清 |
| 文字 | 主 `--text-primary hsl(214,32%,89%)` · 次 `hsla(215,26%,72%,.74)` · 弱 `hsla(218,20%,52%,.5)` |
| 字体 | 展示用 **Astral Ticket**（仓库内嵌 woff，数字/英文大字）+ **PingFang/鸿蒙黑体**（中文正文）+ **JetBrains Mono**（等宽：序列号、内存状态、coord） |

原则：禁渐变、禁紫色、禁纯白底；主票只用毛玻璃+冰川青，联票只用不透明石墨+冰川青，复习流用香槟金做唯一暖色差。

## 2. 副票入口与下位逻辑（实现要点）

现状：多入口插件在 `stubPluginNavSlot` 里渲染成「一级项 + 点击原位展开 `.stub-subitems-list`」（`host-bridge.js syncPluginsIntoShellSlots`），子项即各 `homeEntries`。

目标态：**一个**一级项「词卡学习」（secLabel `VOCAB`）：

- **短按**：`OPEN_PLUGIN_ROUTE pluginId=vocab path="today"` → 主票切入词卡主界面；
- **长按**：向下原位展开子项列表（复用 `.stub-subitems-list` 样式，不新做组件），内容固定为：
  1. `牌组分组`（icon `#icon-folder` 风格）→ 路由 `groups`，target `SUB_TICKET`
  2. `设置`（icon `#icon-gear` 风格）→ 路由 `settings`，target `SUB_TICKET`
  3. （预留）词卡导入直达、统计——评审后定；子项上限建议 ≤4。
- 触觉：长按触发瞬间轻震一次；位移 >10dp 取消；展开动画 240ms `--ease-out-expo`。
- 实现方式：`app.js` StubChapter 增加 long-press 识别（400ms timer + pointermove 阈值），`HomeEntrySpec` 增加 `expandOnLongPress: Boolean = false` 标志透传进 KERNEL_SNAPSHOT，仅词卡声明该标志。
  - **决策点 D1**：若不想动壳层 → 退而复用现有 tap-expand（短按=主票，再点一下=展开）。行为有别于你写的"长按"，但零壳层改动。评审时定。

## 3. 主界面（主票 · 毛玻璃）

```
┌─────────────────────────────┐  ← 星图背景（活跃的柔焦星图，沿用壳层 glass sheet）
│ ┌─────────┐   生 活 日 语    │  ← 左上牌组框 / 右上名称
│ │ ▤ 生活日 │   LIFE JP·BK03 │     名称=当前范围的名称（Astral Ticket，等宽副标）
│ │   语   ▾ │                │
│ └─────────┘                 │
│ ▓▓▓▓▓▓▓▓▓░░░░░░░░░░░░░░░░░░  │  ← 进度条（ice cyan，4px，圆角）
│ 已学 128 / 300 · 新词 12 · 到期 26 │  ← 等号用 JetBrains Mono
│                             │
│      （柔雾留白，可挂诗/剑星）     │
│                             │
│ ┌───────────┐ ┌───────────┐ │
│ │  学 习 ·12 │ │  复 习 ·26 │ │  ← 左 ice cyan 实心（新词剩余额度；0→「明日再来」禁用）
│ └───────────┘ └───────────┘ │     右 1.5px ice cyan 描边（到期数；0→描边变暗 +「无到期」）
└─────────────────────────────┘
```

- 左上「牌组」框点击 → 弹出**范围选择层**（覆盖主票下 60%，毛玻璃，从底部上浮 240ms）：
  固定行「全部牌组」+ 用户分组（带图标/进度环）+「未分组」+ 可搜索牌组平铺列表（分组按标签过滤）；底部「管理牌组分组 →」。
- 名称（右上）= 当前范围：分组名（如「旅行日语」）或牌组名；副标 `组 GLOSS · 3 牌组` / `DECK · N 词条`。
- 进度 = 当前范围内：**已学**=`learnedDay != null` 的卡片数 / 总卡片数；新词/到期口径同现状（新词=每日额度剩余，到期=FSRS due≤now 且 queue!=new）。
- 学习按钮：今日额度未尽 → 开始/继续学习会话（沿用 checkpoint 恢复）；用尽 → 禁用态显示 ✓「今日已完成」。
- 复习按钮：有到期 → 开始复习；无 → 描边暗色+「FSRS 稳住了」。
- 无牌组空态：占位文案「还没有牌组 · 导入第一副牌组」+ 主按钮「词卡导入 →」直达联票导入。
- 插件禁用/隔离：沿用壳层不可用分流（点击→高级设置·可靠性），不变。
- 持久化：当前范围写入 `VocabSettings.lastScopeKey/lastScopeName/lastScopeMode`（新增 KV key，向后兼容）。

## 4. 学习 / 复习 · 完整卡面（CSS+HTML 前端）

**布局固定**（mock 03/04）：顶精栏（左 `学习·第 3/20 张` / `复习·剩 8`，右 ✕ 关闭）→ 卡面区（容器宽，纵向居中）→ 底部 4 档评分（忘记/模糊/认识/简单；未翻面时为单一「显示答案」按钮）。

**卡面内容不经过 Compose 排版**——直接呈现卡片自带的完整 HTML+CSS（Anki 卡片模板，如 `语法 <ruby>Reading</ruby>` + 卡片自己的 `<style>`）。架构上需要宿主提供**受限**渲染能力，插件不持有 WebView（红线）：

### D2 · plugin-api 新增契约（草图，本期不实现）

```kotlin
// plugin-api，新 Service 挂进 ServiceLocator
interface PluginCardHtmlHost {
    @Composable fun Render(document: CardDocument, modifier: Modifier = Modifier)
}
data class CardDocument(
    val html: String,          // 已含 <style>，宿主不再拼样式
    val baseWidthPx: Int,      // 卡面目标宽度（dp→px，由宿主决定实际密度）
    val mediaResolver: ((String) -> String?)? = null, // 媒体文件名 → blob:/data: URI（宿主注入）
    val onNavigate: ((String) -> Unit)? = null        // 外链一律拒绝；可空
)
// 用法：services.findCardHtmlHost()?.let { host -> host.Render(doc, Modifier.fillMaxWidth()) }
```

宿主实现（app 模块）= `AndroidView { WebView }`：
- **JavaScript 全禁**；`WebViewClient.shouldOverrideUrlLoading` 一律 false（外链不跳转；可选上抛 onNavigate 由宿主决定，默认丢弃）；
- CSP：`default-src 'none'; style-src 'unsafe-inline'; img-src data: blob:; font-src data: blob:; media-src data: blob:`；
- HTML 白名单净化（宿主完成）：允许 `p/div/span/br/hr/ruby/rt/rp/b/strong/i/em/u/s/small/sub/sup/table/thead/tbody/tr/td/th/ul/ol/li/blockquote/pre/code/img[src=data:|blob:]/h1-h6/a[href=data:|blob:…实际仅显示]/font[face]`；剥 `script/iframe/object/embed/link/meta/base/style 外链/on* 事件/javascript:`；保留卡片自带 `class` 供其 `<style>` 命中；
- 媒体：`<img src="pic.png">` 文件名 → 宿主查 `imageRef/mediaStore/BlobRef` 转 `data:`/`blob:` URI 后注入，插件不碰文件路径；
- 尺寸：JS 禁用下不能先测量——**卡面区固定为容器宽 × 固定可滚高度（约 4:4.6）**，超出内部滚动（不缩字号、不压扁排版）；长笔记/大图卡不完美但不变形。替代方案见 D3。
- 与白名单同级的「降级路徑」：极端卡片净化失败 → 回退纯文本 Compose 渲染（escape 后 ListItem），永不白屏。

### D3 · 两个学习态的差异
- 未翻面：卡片只出 front 模板，底部单按钮「显示答案」（整卡可点）;
- 已翻面：front + back + 4 档评分（Forgot→again / 模糊→hard / 认识→good / 简单→easy，FSRS 调度，逻辑现成）;
- Esc/✕ → 确认弹层「结束本次？进度已保存」;
- 会话结束页：完成张数/用时/保持率预测 +「返回主票」（可继续学会清空队列则替换为「再来一组」）;
- 复习页一致布局，顶栏改「复习 · 剩 N」+ 香槟金强调，底部一行等宽小字 `D 7.2 · S 18.3d · R 91%`（FSRS 内存状态，mono 弱色）——可评审去留（D4）。

## 5. 设置（联票 SubTicket 材质）

整页宿主 `subticket-template.css` 同源材质：不透明石墨纸底 + 盲压齿孔分隔（**无毛玻璃**）+ 冰川青主按钮 + 纸纹。自上而下：

1. 页眉小标题：`词卡学习 · 设置` / mono 副标 `VOCAB · SETTINGS`；
2. **hero 卡「词卡导入」**：下载图标 + `APKG / TXT / JSON` + 副文 `支持 Anki 牌组与 CSV · 含媒体文件`，整卡 = 一个按钮（ice cyan 1.5px 描边/悬停填充）→ 导入流程页（import 页面复用现有解析/zip-bomb 防护/`#html:true` 处理逻辑，仅换皮肤）；
3. `学习参数` 卡：每日新词额度（20）· 复习上限（100）· 目标保留率（0.90）· 每日提醒（21:00 · 开）——行内编辑，± 步进器；
4. `牌组分组` 行：副文 `按标签实时归集`，右尖括号 → 分组列表（§6）；
5. `算法` 行：`FSRS 参数 · 默认 · 每牌组可覆盖` → 现有 FSRS 设置页（换皮肤）；
6. 底部版本线 `词卡学习 0.8.0 · dataVersion 1`（mono 弱色）。

## 6. 牌组分组（联票 SubTicket 材质）

**模型**：分组 = 名称 + 匹配模式 + 一组标签；成员牌组 = `Note.tagList 命中 分组标签` 的牌组动态聚合（不物化、不建关联表）。

- 固定分组「全部牌组」（星形图标）置顶；自动兜底「未分组」沉底（不属于任何分组的牌组）；
- 行：icon + 名称 + 副文 `#n3 #旅行 · 任一匹配 · 3 个牌组` + 右侧**进度环**（该组卡片 `learnedDay!=null` 占比，SVG 47px，ice cyan）；
- 新建/编辑分组（联票整页）：名称（≤16 字）+ 图标（SysAsset 星芒集选 8 个）+ 标签 chips 录入（空格/回车切词，# 前缀可选）+ 匹配模式（任一 `any` / 全部 `all`，segmented control）+ 排序（置顶 ≤3 / 手动拖动）;
- 任意牌组改名/归档/编辑标签后分组实时刷新（无需重启）；导入时即打入 `#标签`，天然参与分组；
- 进入路径：副票长按展开 →「牌组分组」直达；也可从设置 §5.4 进入；
- 「按你原话：用户自己在 Anki 里加标签，导入后检索标签暗访时分组」——即不维护牌组级自定义树；如果后续要「分组内再自定义排序」，在 P4 之后单独提案。

## 7. 数据与迁移（P4 才需要）

- 新增单表：`deck_groups(id INTEGER PK, name TEXT UNIQUE NOT NULL, match_mode TEXT NOT NULL DEFAULT 'any', tags_json TEXT NOT NULL DEFAULT '[]', icon TEXT NOT NULL DEFAULT '', pinned INTEGER NOT NULL DEFAULT 0, sort_order INTEGER NOT NULL DEFAULT 0, created_ms INTEGER NOT NULL)`（tags 用 MiniJson 存 list，v1 靠内存过滤，Note 量级足够，不建关联表）；
- `VocabSchema.DATA_VERSION 1 → 2`，`migrateData(1 → 2)` 仅 `CREATE TABLE IF NOT EXISTS`；FakePluginDatabase 录制测试（AGENTS.md 红线 7）；
- 旧数据零触碰；回滚路径：SDK 级 downgradeOutsideOurControl 由既有不可变备份覆盖（不新增迁移风险）。
- `lastScope*` 为 KV，不走 dataVersion。

## 8. 页面 / 路由清单

| 路由 | 票 | 说明 |
|---|---|---|
| `today` | 主票 | 主界面（§3）；现 `ROUTE_TODAY` 语义合并进此页（旧「今日」内容并入主票进度行+会话） |
| `learn` / `review` | 主票接管（决策点 D5） | 卡面全屏（§4） |
| `groups` | 联票 | 分组列表（§6） |
| `group_edit` | 联票 | 新建/编辑分组 |
| `settings` | 联票 | 设置（§5） |
| `decks`/`deck/{id}`/`import`/`export`/`stats`/`note`/`search`/`card_info` | 联票或既有 | 功能保留，逐页换皮肤，优先级最低 |

旧路由全部保留别名直到替换完成（`today` 直接是新主界面，不保留旧 TodayScreen 入口）。

## 9. 字体与图标

- Astral Ticket：仅用于名称大字、卡面数字索引（若卡片自带 CSS 指定字体则优先）；许可已随仓库内嵌，**插件不私自内嵌新字体**，引用复用宿主/壳层字体；
- 中文：`-apple-system / PingFang SC / 鸿蒙黑体 / Noto Sans CJK`（壳层现有栈）；数字等宽 `JetBrains Mono`；
- 图标：`SysAsset.Icon` 现有集（星芒/奖杯/书签/日历/下载等）；新增图标须走 CATALOG 提案流程，本期不新增。

## 10. 分阶段实现与验收

| 阶段 | 内容 | 验收 |
|---|---|---|
| P0 | **本文定稿**（评审） | 本文评审通过 |
| P1 | 壳层副票长按（D1）+ 主票 `today`（§3）+ `settings` 联票换皮肤（§5） | 装机可点：短按进主票/长按展开两子项；导入流程走通；截图与设计稿一致 |
| P2 | `CardHtmlHost` 契约（D2）+ 宿主实现 + 净化器 + 媒体替换 | 单测：XSS 白名单/CSP/`blob:` 注入/回退纯文本；真机空白率 0 |
| P3 | `learn`/`review` 接入卡面（§4） | 学习→翻面→评分→队列推进→结束页全链路；禁用 JS；长卡滚动可用 |
| P4 | 牌组分组（§6/§7）+ `groups`/`group_edit` | 建分组→导入带标签包→自动归集→进度环更新；dataVersion 2 迁移录像测试绿 |
| P5 | 其余页面换皮肤 + 空态/错误态统一 | 全量截图对比 |

## 11. 风险 · 未决事项（请逐条过目）

- **D1** 副票"长按展开"（改壳层 bridge，+long-press 手势） vs 复用 tap-expand（零壳层改）——你写的字面是长按，我按长按设计，等你定；
- **D2** `PluginCardHtmlHost` 进 plugin-api 新契约（否则插件不能渲染 HTML 且不破红线）——这是最大的工程量，约一个 P2 才能完整做完；
- **D3** 卡面自适应高度：JS 禁用前提下做不到准确测量——采用固定区+内滚（推荐），或放开"仅宿主 evaluator 的测量桥"（复杂且仍受限），或整卡固定纵横比；
- **D4** 复习页 `D/S/R` 内存状态小字对用户是否有价值——默认留，设置里可关；
- **D5** 学习/复习走主票接管（推荐）还是联票；两者WebView 能力一致，仅材质白/毛/不透明之别；
- **D6** 分组 `tags_json` 单表 vs 关联表 + SQL 检索（当前量级用内存过滤即可，P4 若实测慢再换）；
- **D7** 分组是否进 P1 顶上词卡导入，还是保持 P4——影响 MVP 周期；
- **D8** §3 范围选择层用"主票内上浮层"还是"联票整页"——设计上浮层更顺手，评审定。

## 12. 评审清单（你确认即 P0 完成）

- [ ] 副票：短按主票 / 长按展开（或 tap-expand 版本）
- [ ] 主票三要素 + 两个按钮的位置/文案（`学习 ·N` / `复习 ·N`）
- [ ] 学习/复习卡面：完整 HTML+CSS、4 档评分、结束页
- [ ] 设置页结构与「词卡导入」hero 位
- [ ] 牌组分组：标签归集模型、进度环、固定「全部牌组」/兜底「未分组」
- [ ] 冰川青=学习/主按钮、香槟金=复习，复习页内存状态小字去留
- [ ] 分阶段范围（P1 先上 vs 等 P2 卡面一起）

设计稿路径：`/home/user/vocab-design/01-stub-expand.png` · `02-main-ticket.png` · `03-learn-card.png` · `04-review-card.png` · `05-deck-groups.png` · `06-settings.png`（AI 生成，文字渲染以此稿为准、可能有细微笔误，正式稿以实现为准）。
