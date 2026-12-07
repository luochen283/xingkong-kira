---
doc_id: KIRA-ADR-004
title: ADR-004 受控 SAF 文档桥（PluginContext.documents）与 onTrimMemory(20) 保活修正
status: As-Built
owner_scope: adr
normative: true
last_verified: 2026-12-07
baseline_ref: sky-app@5d9097d+20261207-worktree
---

# ADR-004：受控 SAF 文档桥与 `onTrimMemory(20)` 保活修正

- **日期**：2026-12-06
- **状态**：`[As-Built]` 已落地生效（含 `M5ResourceLedgerMemoryAndLeakTest` 回归覆盖）

## 背景
1. `plugin-vocab` 需要导入用户手机上的 `.apkg`（可达上百 MB）与词表文件并导出备份，但根据安全红线，插件绝不能拿到 `Context`、`Uri`、`ContentResolver` 或 `java.io.File`。
2. 实机测试发现：打开系统 SAF 选择器（`DocumentsUI`）遮挡 `MainActivity` 时，Android 立即触发 `onTrimMemory(TRIM_MEMORY_UI_HIDDEN = 20)`；旧 `PluginManager` 将 `level >= 20` 全部当作内存高压强制停用前台插件，导致 `pluginScope` 被取消、文件选择 100% 静默中断。

## 决策
1. **新增 `PluginContext.documents: DocumentPicker`**：宿主代理执行 `ACTION_OPEN_DOCUMENT` / `ACTION_CREATE_DOCUMENT`，以固定块流式将外部文件直接加密写入（或从加密存储解密写出）调用方插件的 `PluginStorage`，受 `asset-spec.toml` 中 `import_document_max_bytes = 268435456`（256 MiB `[暂定·可扩展]`）硬配额保护。
2. **修正内存回收阈值**：`PluginManager` 与 `MainActivity` 仅在真实内存危急或后台回收档位（**`level == 15 || level >= 40`**）才强行停用当前可见插件；`level == 20 (UI_HIDDEN)` 仅通知释放非必要缓存并回收非当前可见插件，结合 `PluginWebViewPool.liveGeneration` 确保跨 Activity 选择文件与活跃票面渲染不被误杀。
