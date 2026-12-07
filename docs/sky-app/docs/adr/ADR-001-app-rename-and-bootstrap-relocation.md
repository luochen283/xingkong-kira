---
doc_id: KIRA-ADR-001
title: ADR-001 应用正式定名 kira 与 SkyKernelBootstrap 宿主装配根归位
status: As-Built
owner_scope: adr
normative: true
last_verified: 2026-12-07
baseline_ref: sky-app@5d9097d+20261207-worktree
---

# ADR-001：应用正式定名 `kira` 与 `SkyKernelBootstrap` 宿主装配根归位

- **日期**：2026-11-28（`v0.7.1` 收尾升级）
- **状态**：`[As-Built]` 已落地生效

## 背景
早期里程碑 `FW-M0..M6` 使用临时桌面名称「星空 / 星空票券」（工程代号 `Planetarium Sky`），且启动装配辅助类 `SkyKernelBootstrap` 曾放在 `:kernel` 模块中，导致 `:kernel` 间接感知具体能力层装配细节。

## 决策
1. **显示名与包名分离**：面向用户的应用显示名称正式统一为 **`kira`**（修正所有旧安装文档中遗留的「星空票券」称呼）；底层 Android `applicationId` 与基础包名保持 **`dev.planetarium.sky`** 永不更改，确保已安装设备平滑覆盖升级且不丢失硬件 Keystore 密钥。
2. **微内核彻底纯化**：将 `SkyKernelBootstrap` 迁入 `:app` 模块，使 `:kernel` 仅依赖 `:plugin-api` 与 `:kernel:compat`，不包含任何具体存储、媒体或安全实现类耦合。
3. **清理过渡测试插件**：移除 `FW-M4 v0.5.1` 临时引入的演示插件 `plugin-pomodoro` 与 `plugin-asset_lab`（`v0.5.2` 起清理），保持主干仅保留受控核心与正式插件。
