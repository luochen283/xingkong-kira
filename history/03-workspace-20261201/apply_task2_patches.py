#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
apply_task2_patches.py — Task-2 词卡插件 .apkg 崩溃修复补丁集（2026-12-06）

对应基线：git HEAD bcd33b9 工作树（含 3 个 M 工作副本文件）。
共 4 个文件 16 处替换 + 4 个防御性 import。所有替换均为逐块精确匹配（每块必须恰好匹配 1 处）。
兼容 Python 3.6+。

用法：
    cd <sky-app 根目录>（含 settings.gradle.kts 的目录）
    python3 apply_task2_patches.py

幂等：重复运行时已应用的块自动跳过；任何块匹配次数 != 1 则报错退出并提示人工核对。
详细背景与未验证声明见 docs/TASK2_VOCAB_FIX_REPORT.md（云端同目录）。
"""
import pathlib
import sys

REPO = pathlib.Path(".")


def apply(rel, repls, ensure_imports=()):
    p = REPO / rel
    if not p.exists():
        print("[FAIL] 找不到文件：%s" % rel)
        sys.exit(1)
    text = p.read_text(encoding="utf-8")
    crlf = False
    changed = 0
    for i, (old, new) in enumerate(repls, 1):
        if new in text and old not in text:
            print("  [skip] %s #%d 已应用过" % (rel, i))
            continue
        n = text.count(old)
        if n != 1 and "\r\n" in text:
            # Windows 签出的 CRLF 工作副本：统一成 LF 再试
            text = text.replace("\r\n", "\n")
            crlf = True
            n = text.count(old)
        if n != 1:
            print("[FAIL] %s 第 %d 块期望恰好 1 处匹配，实际 %d 处。" % (rel, i, n))
            print("       请对照 TASK2_VOCAB_FIX_REPORT.md 第二节人工应用该块。")
            sys.exit(1)
        text = text.replace(old, new)
        changed += 1
        print("  [ok]   %s #%d" % (rel, i))
    for imp in ensure_imports:
        if imp not in text:
            idx = text.find("import ")
            if idx < 0:
                idx = text.find("\n") + 1
            text = text[:idx] + imp + "\n" + text[idx:]
            changed += 1
            print("  [ok]   %s +import %s" % (rel, imp))
    with p.open("w", encoding="utf-8", newline="\n") as f:
        f.write(text)
    print("[done] %s: 共 %d 处变更%s" % (rel, changed, "（已从 CRLF 规范化为 LF）" if crlf else ""))


# ============================================================
# 1) core/ApkgImportOps.kt —— 异常边界 + 进度 + 媒体逐条容错
# ============================================================
APKG_IMPORT_OPS = "plugins/plugin-vocab/src/main/kotlin/dev/planetarium/sky/plugin/vocab/core/ApkgImportOps.kt"

ops_repls = [
    # (a) Inspecting 加 detail 字段
    (
        r'''sealed interface ApkgJobState {
    data object Idle : ApkgJobState
    data class Inspecting(val fileName: String) : ApkgJobState''',
        r'''sealed interface ApkgJobState {
    data object Idle : ApkgJobState
    data class Inspecting(val fileName: String, val detail: String = "") : ApkgJobState''',
    ),
    # (b) inspectApkg：子进度 + zip 条目回调（每 100 条/关键条目节流）+ 摘要前阶段提示
    (
        r'''suspend fun VocabService.inspectApkg(document: PickedDocument): String? {
    apkgState.value = ApkgJobState.Inspecting(document.displayName)
    try {
        val pkg = withContext(Dispatchers.IO) {
            val stream = context.storage.openReadStream(document.relativePath, document.inCache)
                ?: throw VocabException("导入的文件已不存在，请重新选择")
            stream.use { ApkgReader.readPackage(it) }
        }
        val inspection = withContext(Dispatchers.Default) { summarizeApkg(document, pkg) }''',
        r'''suspend fun VocabService.inspectApkg(document: PickedDocument): String? {
    apkgState.value = ApkgJobState.Inspecting(document.displayName, "正在解压并解析牌组数据…")
    try {
        val pkg = withContext(Dispatchers.IO) {
            val stream = context.storage.openReadStream(document.relativePath, document.inCache)
                ?: throw VocabException("导入的文件已不存在，请重新选择")
            stream.use { input ->
                var seen = 0
                ApkgReader.readPackage(input) { entryName ->
                    seen++
                    // 大包可能有上万条媒体条目：只在关键条目或每 100 条时更新一次，避免刷爆重组。
                    if (seen <= 5 || seen % 100 == 0 || entryName.startsWith("collection") || entryName == "media" || entryName == "meta") {
                        apkgState.value = ApkgJobState.Inspecting(
                            document.displayName,
                            "正在解压并解析牌组数据…（已扫描 $seen 个条目：$entryName）",
                        )
                    }
                }
            }
        }
        apkgState.value = ApkgJobState.Inspecting(document.displayName, "正在分析笔记类型、牌组与媒体…")
        val inspection = withContext(Dispatchers.Default) { summarizeApkg(document, pkg) }''',
    ),
    # (c) inspectApkg 尾部：OOM + Exception 兜底
    (
        r'''    } catch (e: CancellationException) {
        withContext(NonCancellable) { discardApkgDocument(document) }
        apkgState.value = ApkgJobState.Idle
        throw e
    } catch (e: IllegalArgumentException) {
        discardApkgDocument(document)
        apkgState.value = ApkgJobState.Idle
        return e.message ?: "文件无法解析"
    } catch (e: IllegalStateException) {
        discardApkgDocument(document)
        apkgState.value = ApkgJobState.Idle
        return e.message ?: "读取文件失败"
    }
}''',
        r'''    } catch (e: CancellationException) {
        withContext(NonCancellable) { discardApkgDocument(document) }
        apkgState.value = ApkgJobState.Idle
        throw e
    } catch (e: IllegalArgumentException) {
        discardApkgDocument(document)
        apkgState.value = ApkgJobState.Idle
        return e.message ?: "文件无法解析"
    } catch (e: IllegalStateException) {
        discardApkgDocument(document)
        apkgState.value = ApkgJobState.Idle
        return e.message ?: "读取文件失败"
    } catch (e: OutOfMemoryError) {
        // 复杂 / 巨大的牌组包在解析期把内存打满：转成可读错误，绝不能放任其炸掉宿主进程（弹回主界面）。
        discardApkgDocument(document)
        apkgState.value = ApkgJobState.Idle
        return "内存不足：这个牌组文件的解压内容或媒体过多，超出了当前可用内存。请先关闭其他插件页面后重试，或改用拆分后的小牌组。"
    } catch (e: Exception) {
        // 兜底：解析器或宿主文件层抛出的任何非预期异常都不能穿透到 UI 协程（会直接杀死宿主 Activity）。
        discardApkgDocument(document)
        apkgState.value = ApkgJobState.Idle
        return "读取文件失败（${e.javaClass.simpleName}）：${e.message ?: "未知错误"}"
    }
}''',
    ),
    # (d) startApkgImport job：OOM + Exception 兜底（防 CoroutineShield 归因隔离）
    (
        r'''        } catch (e: CancellationException) {
            apkgState.value = ApkgJobState.Failed("已取消；已写入的词条保留，重新导入会按 guid 去重")
            throw e
        } catch (e: IllegalArgumentException) {
            apkgState.value = ApkgJobState.Failed(e.message ?: "导入失败")
        } catch (e: IllegalStateException) {
            apkgState.value = ApkgJobState.Failed(e.message ?: "导入失败")
        } finally {''',
        r'''        } catch (e: CancellationException) {
            apkgState.value = ApkgJobState.Failed("已取消；已写入的词条保留，重新导入会按 guid 去重")
            throw e
        } catch (e: IllegalArgumentException) {
            apkgState.value = ApkgJobState.Failed(e.message ?: "导入失败")
        } catch (e: IllegalStateException) {
            apkgState.value = ApkgJobState.Failed(e.message ?: "导入失败")
        } catch (e: OutOfMemoryError) {
            // 内存打满不能穿透 CoroutineExceptionHandler（会被计入插件崩溃归因，两次即隔离、踢回主界面）。
            apkgState.value = ApkgJobState.Failed("导入失败：内存不足。已写入的词条保留（按 guid 去重）；请重试时关闭「导入发音与图片」或改用拆分后的小牌组。")
        } catch (e: Exception) {
            apkgState.value = ApkgJobState.Failed("导入失败（${e.javaClass.simpleName}）：${e.message ?: "未知错误"}；已写入的词条保留，重新导入会按 guid 去重")
        } finally {''',
    ),
    # (e) flushNotes 批次捕获：CancellationException 先放行 + Exception 兜底
    (
        r'''        } catch (e: VocabException) {
            failed += batch.size
            err("笔记 ${batch.first().id} 起的一批导入失败：${e.message}")
        } catch (e: IllegalArgumentException) {
            failed += batch.size
            err("笔记 ${batch.first().id} 起的一批导入失败：${e.message ?: "数据格式错误"}")
        } catch (e: IllegalStateException) {
            failed += batch.size
            err("笔记 ${batch.first().id} 起的一批导入失败：${e.message ?: "写入失败"}")
        }''',
        r'''        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // 一批失败不中断整体：记录后继续下一批（与计划 7.2 第 7 条一致）。注意 CancellationException
            // 继承自 IllegalStateException，必须先放行，否则「取消导入」会被当成批次失败吞掉。
            failed += batch.size
            err("笔记 ${batch.first().id} 起的一批导入失败（${e.javaClass.simpleName}）：${e.message ?: "未知错误"}")
        }''',
    ),
    # (f) 学习进度批捕获：同款修复
    (
        r'''            } catch (e: IllegalArgumentException) {
                err("学习进度一批导入失败：${e.message ?: "数据格式错误"}")
            } catch (e: IllegalStateException) {
                err("学习进度一批导入失败：${e.message ?: "写入失败"}")
            }''',
        r'''            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                err("学习进度一批导入失败（${e.javaClass.simpleName}）：${e.message ?: "未知错误"}")
            }''',
    ),
    # (g) 学习进度段加阶段回调
    (
        r'''    if (options.importProgress && localNoteId.isNotEmpty()) {
        val wanted = LinkedHashMap<Long, ApkgCard>()
        for (card in pkg.cards()) {
            if (card.ord > 1 || !card.hasProgress) continue
            if (!localNoteId.containsKey(card.noteId)) continue
            wanted[card.id] = card
        }
        val logsByCard = HashMap<Long, MutableList<ApkgRevlog>>()
        if (wanted.isNotEmpty()) {
            for (log in pkg.revlog()) {''',
        r'''    if (options.importProgress && localNoteId.isNotEmpty()) {
        onProgress(ApkgProgress("扫描卡片", 0, 0))
        val wanted = LinkedHashMap<Long, ApkgCard>()
        for (card in pkg.cards()) {
            if (card.ord > 1 || !card.hasProgress) continue
            if (!localNoteId.containsKey(card.noteId)) continue
            wanted[card.id] = card
        }
        val logsByCard = HashMap<Long, MutableList<ApkgRevlog>>()
        if (wanted.isNotEmpty()) {
            onProgress(ApkgProgress("扫描复习记录", 0, 0))
            for (log in pkg.revlog()) {''',
    ),
    # (h) 媒体段：逐条容错 + 整段兜底
    (
        r'''        if (present.isNotEmpty()) {
            val maxBytes = maxOf(VocabService.MAX_AUDIO_BYTES, MAX_IMAGE_BYTES).toLong()
            val stream = context.storage.openReadStream(handle.document.relativePath, handle.document.inCache)
                ?: throw VocabException("导入文件已被清理，媒体未导入")
            withContext(Dispatchers.IO) {
                stream.use { input ->
                    ApkgReader.streamMedia(input, pkg.mediaIndex, present, maxBytes, compressed = pkg.mediaCompressed) { fileName, bytes ->
                        val audioIds = audioWanted[fileName].orEmpty()
                        val imageIds = imageWanted[fileName].orEmpty()
                        if (bytes == null || bytes.isEmpty()) {
                            mediaSkipped++
                        } else {
                            if (audioIds.isNotEmpty()) {
                                val attached = attachAudioToNotes(fileName, bytes, audioIds, now)
                                if (attached == null) mediaSkipped++ else audioAttached += attached
                            }
                            if (imageIds.isNotEmpty()) {
                                val attached = attachImageToNotes(fileName, bytes, imageIds, now)
                                if (attached == null) mediaSkipped++ else imagesAttached += attached
                            }
                        }
                        doneMedia++
                        onProgress(ApkgProgress(PHASE_MEDIA, doneMedia, totalMedia))
                    }
                }
            }
        }''',
        r'''        if (present.isNotEmpty()) {
            val maxBytes = maxOf(VocabService.MAX_AUDIO_BYTES, MAX_IMAGE_BYTES).toLong()
            val stream = context.storage.openReadStream(handle.document.relativePath, handle.document.inCache)
                ?: throw VocabException("导入文件已被清理，媒体未导入")
            withContext(Dispatchers.IO) {
                stream.use { input ->
                    try {
                        ApkgReader.streamMedia(input, pkg.mediaIndex, present, maxBytes, compressed = pkg.mediaCompressed) { fileName, bytes ->
                            try {
                                val audioIds = audioWanted[fileName].orEmpty()
                                val imageIds = imageWanted[fileName].orEmpty()
                                if (bytes == null || bytes.isEmpty()) {
                                    mediaSkipped++
                                } else {
                                    if (audioIds.isNotEmpty()) {
                                        val attached = attachAudioToNotes(fileName, bytes, audioIds, now)
                                        if (attached == null) mediaSkipped++ else audioAttached += attached
                                    }
                                    if (imageIds.isNotEmpty()) {
                                        val attached = attachImageToNotes(fileName, bytes, imageIds, now)
                                        if (attached == null) mediaSkipped++ else imagesAttached += attached
                                    }
                                }
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                // 单个媒体条目失败只跳过该条，绝不让复杂包的个别坏条目掀翻整个导入。
                                mediaSkipped++
                                err("媒体「$fileName」导入失败（${e.javaClass.simpleName}）：${e.message ?: "未知错误"}")
                            }
                            doneMedia++
                            onProgress(ApkgProgress(PHASE_MEDIA, doneMedia, totalMedia))
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        err("媒体导入中断（${e.javaClass.simpleName}）：${e.message ?: "未知错误"}；已导入的发音 / 图片保留")
                    }
                }
            }
        }''',
    ),
    # (i) 词条段起始进度
    (
        r'''    val batch = ArrayList<ApkgNote>(APKG_BATCH)''',
        r'''    val batch = ArrayList<ApkgNote>(APKG_BATCH)
    onProgress(ApkgProgress(PHASE_NOTES, 0, totalNotes))''',
    ),
]

# ============================================================
# 2) ui/VocabUi.kt —— guarded() 根因修复（覆盖全部词卡页面）
# ============================================================
VOCAB_UI = "plugins/plugin-vocab/src/main/kotlin/dev/planetarium/sky/plugin/vocab/ui/VocabUi.kt"

ui_repls = [
    (
        r'''    } catch (e: IllegalStateException) {
        context.logger.w("词卡学习：${e.message}")
        onError("操作失败，请返回后重试")
        null
    }''',
        r'''    } catch (e: IllegalStateException) {
        context.logger.w("词卡学习：${e.message}")
        onError("操作失败，请返回后重试")
        null
    } catch (e: OutOfMemoryError) {
        // 内存打满转成可展示文案；放任上抛会直接杀死宿主 Activity（表现为“弹回主界面”）。
        onError("内存不足：请关闭其他页面后重试，或改用更小的数据")
        null
    } catch (e: Exception) {
        // 兜底：非预期异常（解析器越界、SQL 运行时异常等）同样只提示、不掀翻宿主。
        context.logger.w("词卡学习：${e.javaClass.simpleName}: ${e.message}")
        onError("操作失败（${e.javaClass.simpleName}）：${e.message ?: "未知错误"}")
        null
    }''',
    ),
]

# ============================================================
# 3) ui/ApkgImportSection.kt —— 前端进度显示 + 安全 launch
# ============================================================
APKG_SECTION = "plugins/plugin-vocab/src/main/kotlin/dev/planetarium/sky/plugin/vocab/ui/ApkgImportSection.kt"

section_repls = [
    # (a) 选择按钮 launch 加护栏
    (
        r'''                    scope.launch {
                        try {
                            error = service.pickAndInspectApkg()
                        } finally {
                            picking = false
                        }
                    }''',
        r'''                    scope.launch {
                        try {
                            error = service.pickAndInspectApkg()
                        } catch (e: kotlinx.coroutines.CancellationException) {
                            throw e
                        } catch (e: OutOfMemoryError) {
                            error = "内存不足：文件过大或结构过于复杂，请关闭其他页面后重试"
                        } catch (e: Exception) {
                            // 兜底：任何非预期异常都不能穿透到 Compose 协程（会直接杀死宿主 Activity，表现为“弹回主界面”）。
                            error = "读取失败（${e.javaClass.simpleName}）：${e.message ?: "未知错误"}"
                        } finally {
                            picking = false
                        }
                    }''',
    ),
    # (b) 丢弃按钮走 guarded
    (
        r'''            onDiscard = { scope.launch { service.discardApkg() } },''',
        r'''            onDiscard = { scope.launch { service.guarded({ error = it }) { discardApkg() } } },''',
    ),
    # (c) Inspecting 显示明细
    (
        r'''        is ApkgJobState.Inspecting -> Loading("正在读取 ${s.fileName}…")''',
        r'''        is ApkgJobState.Inspecting -> Loading("正在读取 ${s.fileName}…${if (s.detail.isNotBlank()) "\n${s.detail}" else ""}")''',
    ),
    # (d) Running 面板：百分比 + 阶段名 + 后台继续提示
    (
        r'''        is ApkgJobState.Running -> {
            val p = s.progress
            Text(if (p.total > 0) "${p.phase} ${p.done} / ${p.total}" else p.phase)
            LinearProgressIndicator(
                progress = { if (p.total > 0) p.done.toFloat() / p.total.toFloat() else 0f },
                modifier = Modifier.fillMaxWidth(),
            )
            OutlinedButton(onClick = { service.cancelApkgImport() }) { Text("取消") }
        }''',
        r'''        is ApkgJobState.Running -> {
            val p = s.progress
            val percent = if (p.total > 0) (p.done * 100 / p.total) else null
            Text(
                if (p.total > 0) "${p.phase} ${p.done} / ${p.total}（$percent%）" else "${p.phase}…",
                style = MaterialTheme.typography.titleSmall,
            )
            LinearProgressIndicator(
                progress = { if (p.total > 0) p.done.toFloat() / p.total.toFloat() else 0f },
                modifier = Modifier.fillMaxWidth(),
            )
            Hint("导入在后台继续，离开此页面不会中断；大型牌组的词条、学习进度与媒体分阶段导入，可随时取消。")
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = { service.cancelApkgImport() }) { Text("取消导入") }
            }
        }''',
    ),
]

# Running 面板用到的符号：确保 import 存在（已存在则跳过；重复 import 在 Kotlin 中合法）
SECTION_IMPORTS = (
    "import androidx.compose.foundation.layout.Arrangement",
    "import androidx.compose.foundation.layout.Row",
    "import androidx.compose.material3.MaterialTheme",
    "import androidx.compose.ui.unit.dp",
)

# ============================================================
# 4) compat/ApkgReader.kt —— readPackage 观测回调（默认参数，不影响现有测试）
# ============================================================
APKG_READER = "plugins/plugin-vocab/src/main/kotlin/dev/planetarium/sky/plugin/vocab/compat/ApkgReader.kt"

reader_repls = [
    (
        r'''    /**
     * 第一遍：读 collection 与媒体索引，不读媒体内容。阻塞 IO，请在 IO 调度器上调用。
     * @throws IllegalArgumentException 不是 zip / 不是 Anki 牌组 / collection 超限或损坏 / 触发压缩炸弹防护
     */
    fun readPackage(input: InputStream, maxCollectionBytes: Long = MAX_COLLECTION_BYTES): ApkgPackage {''',
        r'''    /**
     * 第一遍：读 collection 与媒体索引，不读媒体内容。阻塞 IO，请在 IO 调度器上调用。
     * @param onEntry 每读到一个 zip 条目回调一次条目名（供 UI 显示解析进度；纯观测，不影响解析）。
     * @throws IllegalArgumentException 不是 zip / 不是 Anki 牌组 / collection 超限或损坏 / 触发压缩炸弹防护
     */
    fun readPackage(input: InputStream, maxCollectionBytes: Long = MAX_COLLECTION_BYTES, onEntry: ((String) -> Unit)? = null): ApkgPackage {''',
    ),
    (
        r'''                while (true) {
                    val entry = zip.nextEntry ?: break
                    entries++
                    if (entries > MAX_ZIP_ENTRIES) {
                        throw IllegalArgumentException("不是有效的 .apkg 文件：压缩包条目数超过 $MAX_ZIP_ENTRIES 上限")
                    }''',
        r'''                while (true) {
                    val entry = zip.nextEntry ?: break
                    entries++
                    if (entries > MAX_ZIP_ENTRIES) {
                        throw IllegalArgumentException("不是有效的 .apkg 文件：压缩包条目数超过 $MAX_ZIP_ENTRIES 上限")
                    }
                    onEntry?.invoke(entry.name)''',
    ),
]


def main():
    print("== Task-2 词卡 .apkg 崩溃修复补丁 ==")
    apply(APKG_IMPORT_OPS, ops_repls)
    apply(VOCAB_UI, ui_repls)
    apply(APKG_SECTION, section_repls, ensure_imports=SECTION_IMPORTS)
    apply(APKG_READER, reader_repls)
    print("")
    print("全部补丁应用完成。建议验证：")
    print("  grep -n 'OutOfMemoryError' plugins/plugin-vocab/src/main/kotlin/dev/planetarium/sky/plugin/vocab/core/ApkgImportOps.kt")
    print("  grep -n 'onEntry' plugins/plugin-vocab/src/main/kotlin/dev/planetarium/sky/plugin/vocab/compat/ApkgReader.kt")
    print("然后按 TASK2_LOCAL_BUILD_README.md 构建 debug / release。")


if __name__ == "__main__":
    main()
