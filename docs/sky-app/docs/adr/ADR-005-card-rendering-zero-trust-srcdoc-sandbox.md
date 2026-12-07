---
doc_id: KIRA-ADR-005
title: ADR-005 第三方牌组卡片渲染采用零信任双跳 srcdoc Iframe 沙箱
status: Approved-Target
owner_scope: adr
normative: true
last_verified: 2026-12-07
baseline_ref: sky-app@5d9097d+20261207-worktree
---

# ADR-005：第三方牌组卡片渲染采用零信任双跳 `srcdoc` Iframe 沙箱

- **日期**：2026-12-07（源自 `CARD_SANDBOX_ZERO_TRUST.md`，取代早期 `VOCAB_FRONTEND_REDESIGN.md` §4 与 `CARD_RENDER_SANDBOX_PROPOSAL.md` 单层草案）
- **状态**：`[Approved-Target]` 架构方向已定，待 §7 三项参数最终签字后合入

## 背景
Anki `.apkg` 牌组自带不可信的第三方 `qfmt / afmt / css` 及交互 `<script>`。主票采用的零 JS `HtmlMode.Live` 无法运行牌组脚本；但若直接在插件同源顶层 WebView 开启 `unsafe-inline` 脚本，牌组 JS 将获得插件资产同源访问权，并可任意伪造评分动作。

## 决策
采用 **受控宿主外壳 `_host.html` + `<iframe sandbox="allow-scripts" srcdoc="...">` 不透明源（Opaque Origin `null`）双层隔离沙箱**：
1. 不可信牌组 HTML/CSS/JS 仅在 `Origin == null` 的 `srcdoc` 子帧内执行，CSP 锁死 `connect-src 'none'; frame-src 'none'; form-action 'none'`，仅允许读取**当前正展示卡片**白名单内的流式解密媒体图片。
2. 子帧通过结构化 `postMessage` 向父帧 `_host.html` 报告受控意图；父帧校验状态与节流后，附带不向子帧暴露的 **32-byte 随机一次性 Nonce** 触发 `kira://action/<nonce>/...` 拦截回调，全程**零 `addJavascriptInterface`**。
3. 3 秒未就绪自动降级为纯文本 Compose 卡片，保证极端坏模板不阻塞复习。
