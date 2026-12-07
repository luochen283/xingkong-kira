---
doc_id: KIRA-ADR-003
title: ADR-003 跨插件解耦：隔离业务 VariableService 并升级 Event-Pipe v2 与 ScopedBlobBroker
status: Mixed
owner_scope: adr
normative: true
last_verified: 2026-12-07
baseline_ref: sky-app@5d9097d+20261207-worktree
---

# ADR-003：隔离业务 `VariableService`，升级 Event-Pipe v2 与 `ScopedBlobBroker`

- **日期**：2026-12-06（对应重构主计划 `DEC-01 / DEC-02`、`REF-P1`）
- **状态**：`Mixed`（Event-Pipe v2 与 `BlobContracts` 已 `[As-Built]`；彻底移除 `VariableService` 属 `[Approved-Target]`）

## 背景与历史矛盾
在 `VAR-M0..M5` 迭代中，`:plugin-api` 被塞入了强业务语义的 `VariableService.kt`（含代币、消耗品、徽章概念），且 `v0.8.0` 版 `PLUGIN_DEV_GUIDE.md` 曾引导业务插件直接耦合它。这违背了微内核领域中立原则，同时旧管道仅支持 `4096` 字符离散文本，无法传递状态流或二进制媒体。

## 决策
1. **升级统一响应式管道 Event-Pipe v2 `[As-Built]`**：
   - 在 `Pipeline.kt` 支持离散事件 `PipeChannelKind.EVENT` 与粘性最新状态信号 `PipeChannelKind.STATE_SIGNAL`（`observeStateSignal`）；
   - 内联负载上限明确为 `256 KiB`；大体积二进制一律走 `BlobContracts.kt`（`PluginBlobBroker.mintStorageBlob` -> `PipeValue.BlobRef`），基于激活周期（epoch）与 TTL 签发流式解密令牌，零堆拷贝、零明文临时文件。
2. **彻底隔离业务变量契约 `[Approved-Target: REF-P1]`**：
   - 严禁任何新插件依赖 `VariableService`；
   - 在 `REF-P1` 清理提交中，从 `:plugin-api` 与 `:kernel` 删除 `VariableService` / `VariableServiceAdapter`，清理 `plugins/plugin-variables` 与 `plugins/_isolated/plugin-variables` 的双份目录残留，一切跨插件联动统一回归用户显式连线的 Event-Pipe v2。
