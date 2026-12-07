---
doc_id: KIRA-ADR-002
title: ADR-002 插件状态机引入第 7 态 UNINSTALLED 与持久化控制账本
status: As-Built
owner_scope: adr
normative: true
last_verified: 2026-12-07
baseline_ref: sky-app@5d9097d+20261207-worktree
---

# ADR-002：插件状态机引入第 7 态 `UNINSTALLED` 与持久化控制账本

- **日期**：2026-11-21 ~ 2026-11-28
- **状态**：`[As-Built]` 已落地生效

## 背景
1. `FW-M2` 排障发现：安全模式中用户关闭故障插件的 `disabledIds` 若仅保存在内存，退出安全模式或重启进程即丢失。
2. 用户要求参照 DeepSeek Harness 模块主权原则：内置默认插件（`defaultEnabled = true`）开箱即用，但用户若不需要，必须能随时停用甚至彻底卸载（并可一键重装）。

## 决策
1. **扩展第 7 状态 `PluginState.UNINSTALLED`**：即使编译进 APK 的内置插件，用户也可在「插件管理」中执行逻辑卸载（可选同步调用 `wipePluginData` 清除其私有加密目录），卸载后跳过 `register()` 且零后台/零 UI 痕迹，随时可重新安装。
2. **原子控制账本 `PluginControlStore`**：在 `filesDir/kernel/plugin_control_state.json` 通过 `AtomicFileIo` 原子持久化 `disabledIds`、`quarantinedIds`、`uninstalledIds` 及壳层画质档位（`power_saver / standard / ultra`）；该账本不依赖插件级 DEK，确保在安全模式与 Keystore 恢复模式下依然 100% 可读可控。
