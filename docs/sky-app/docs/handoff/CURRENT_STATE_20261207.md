---
doc_id: KIRA-HANDOFF-20261207
title: kira 当前运行态交接快照、双工作树核查与待拍板清单（2026-12-07）
status: Mixed
owner_scope: handoff
normative: true
last_verified: 2026-12-07
baseline_ref: sky-app@5d9097d+20261207-worktree
---

# `kira` 当前运行态交接快照（2026-12-07）

> **致接手的 Agent / 开发者**：本文件是当前仓库运行态的**唯一交接入口**。开始写代码前，请先确认你所挂载的工作树副本并核对下方第 1 节。

---

## 1. Google Drive 现有两个工作区目录的状态对比（防选错基线！） `[As-Built]`

经 2026-12-07 全量审计，Google Drive 根目录下同时存在两个同名工程树，状态差异显著：

| 对比维度 | `workspace (1)/sky-app` (`1vCk1WziknYhAl1AW24KNUYo07ErM-sHW`) — **✅ 最新主工作树** | `workspace/sky-app` (`1auIrFO03zyQXeajQgty-4jnmFQ07HYIm`) — **⚠️ 早期交接包快照** |
|---|---|---|
| **最后活跃时间** | **2026-12-07 00:58 UTC**（北京时间 12-07 08:58） | 2026-12-06 08:44 UTC（对应 `kira-handoff-20261206`） |
| **12-06 18:54 旧包覆盖事故修复** | **已于 19:2x 修复完成**（见 `REBUILD_NOTES_20261206.md`）：已恢复 `Pipeline.kt` v2、`BlobContracts.kt`、`AudioContracts.kt`、`DocumentContracts.kt`、`PluginContext`（含 `@Stable` + `blobs` + `documents`），并实测编出新 `debug.apk` / `release.apk` | 停留在 12-06 下午快照（`gradle.properties` 仍为 769 B 旧版） |
| **`:plugins:*` 当前模块** | `plugin-audio`、`plugin-connections`、`plugin-sample`、`plugin-variables`（注：同时存在 `_isolated/plugin-variables`）、`plugin-vocab` | 缺少后续合入的完整重整内容 |
| **`.skypkg` 打包验证产物** | 已含 `scripts/build-skypkg.ps1` 与 `skypkg-out/vocab-0.8.0-release.skypkg` (`730,175 B`)，且 `ExternalPluginSource.kt` 已升至 `44,001 B`（含 `trust.json` TOFU + `.layout-v2` 资产解包） | 尚未包含 12-07 `.skypkg` 产物 |
| **遗留小偏差（本治理套件已修正）** | 原 `docs/PLAN.md` 仍停留在被覆盖后的 `55,348 B`（丢了 2 行修订）；`plugins/` 与 `plugins/_isolated/` 下 `plugin-variables` 并存；工作树尚有未 `git commit` 的增量改动 | 原 `docs/BUILD_MEMORY.md` 曾缺失 |

> **接手第一步动作**：以 **`workspace (1)/sky-app`** 为唯一代码基准，将本治理套件 `kira-docs-governed-20261207/sky-app/{AGENTS.md, docs/, scripts/check_docs_governance.py}` 合入，运行 `git status` 清理 `100755 -> 100644` 纯权限位假变更后做一次干净的基准 Git 提交。

---

## 2. 已完成验证、请勿重复返工的事项 `[As-Built]`

1. **SAF 打开文件选择器中断导入根因已彻底修复**：`PluginManager.onTrimMemory` 已改为 `forceAll = level == 15 || level >= 40`（`level=20 UI_HIDDEN` 不再强杀可见插件），`M5ResourceLedgerMemoryAndLeakTest` 已同步回归全绿。
2. **真机 `AnkiTextCodec.CLOZE_REGEX` ICU 裸 `}}` 崩溃已修复**：已转义为 `\}\}`，APK DEX 字节码已核验无裸 `}}`。
3. **词卡主票受限 HTML/CSS 票面已上线**：`plugin-assets/html/today/{index.html,today.css}` + `TodayScreen.kt` 透明双按钮热区已打入 `0.8.0` APK。
4. **`APKG_CLEANUP_FIX` 退栈保护已就位**：`NonCancellable` 块中 best-effort 删除临时缓存且不覆盖原异常。
5. **`D-04` 阶段 1 宿主 Media3 音频 + `DocumentPicker` SAF 桥 + Event-Pipe v2 底层契约已通过编译与门禁**。

---

## 3. 下一步待推进工程与需用户拍板确认点 `[Approved-Target]`

### 3.1 零信任卡片沙箱合入前待用户确认的 3 个细节（源自 `CARD_SANDBOX_ZERO_TRUST.md` §7）
在改动 `:plugin-api` 与 `:capabilities:media` 落地 `.apkg` 原生 `qfmt/afmt/css/JS` 卡片渲染前，先向用户确认：
1. **WebView 池容量**：是否同意将插件 WebView 池上限从 `2` 调至 `3`（主票 `1` + 学习/复习卡片沙箱 `1` + 快照机动 `1`），还是进入复习页时优先复用释放空闲槽位保持上限 `2`？
2. **牌组内联脚本总开关**：是否在词卡设置页提供一个「允许运行牌组自带脚本（默认开启，遇异常可一键切纯静态模式）」的用户开关？
3. **`dataVersion 1 -> 2` 存量牌组模板处理**：已导入的旧牌组（未存 `qfmt/afmt`）升级到 `v2` 后，自动回填内置标准正反面模板，重新导入同 `.apkg` 时支持无损补全原模板——是否认可该兼容策略？

### 3.2 `plugin-vocab` 外置化为 `.skypkg` 待办序列（`PKG-EXT-P2..P4`）
1. 统一 `SkyApplication` 与 `MainActivity`（含安全模式重建路径）的 `externalPluginEntries` 组合根；
2. 合入 `KernelAssetService` + `PluginWebViewSandboxAndPool` 双资产根 `AssetRoot`（外部解包目录优先 + APK 回退）；
3. 为 `.skypkg` 补齐 **Ed25519 `signature.bin` 密码学验签**（修复当前自报字符串 `signerSha256` 缺口）；
4. 验证内置数据零丢失接管后，从 `settings.gradle.kts` 移除内置 `:plugins:plugin-vocab`。

### 3.3 `REF-P1` 变量服务收尾清理
- 确认所有插件不再引用 `:plugin-api` 中的 `VariableService.kt` 后，将其移出核心契约层，并合并消除 `plugins/plugin-variables` 与 `plugins/_isolated/plugin-variables` 的重复目录。
