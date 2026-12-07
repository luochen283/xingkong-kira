package dev.planetarium.sky.plugin.vocab.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import dev.planetarium.sky.plugin.vocab.core.ApkgDeckMode
import dev.planetarium.sky.plugin.vocab.core.ApkgImportOptions
import dev.planetarium.sky.plugin.vocab.core.ApkgInspection
import dev.planetarium.sky.plugin.vocab.core.ApkgJobState
import dev.planetarium.sky.plugin.vocab.core.DuplicatePolicy
import dev.planetarium.sky.plugin.vocab.core.VocabService
import dev.planetarium.sky.plugin.vocab.core.cancelApkgImport
import dev.planetarium.sky.plugin.vocab.core.discardApkg
import dev.planetarium.sky.plugin.vocab.core.pickAndInspectApkg
import dev.planetarium.sky.plugin.vocab.core.resetApkg
import dev.planetarium.sky.plugin.vocab.core.startApkgImport
import dev.planetarium.sky.plugin.vocab.data.Deck
import kotlinx.coroutines.launch

/**
 * 导入页的「从 Anki 牌组文件导入」区块（计划第 7.2 节 V2）。
 * 选择文件走宿主的 PluginContext.documents；读取、确认、导入的状态都在 VocabService.apkgState 里，离开页面不中断。
 */
@Composable
internal fun ApkgImportSection(service: VocabService, decks: List<Deck>, onChanged: () -> Unit) {
    val scope = rememberCoroutineScope()
    val state by service.apkgState.collectAsState()
    var error by remember { mutableStateOf<String?>(null) }
    var picking by remember { mutableStateOf(false) }
    val available = service.context.documents.available

    Hint(
        "支持 Anki / AnkiDroid 导出的 .apkg：新版（Anki 2.1.50+ 默认，zstd 压缩的 collection.anki21b）与旧版（collection.anki21 / anki2）均可直接导入。" +
            "词条按 guid 去重，可重复导入；学习进度按复习记录用 FSRS 重算；[sound:] 发音与图片随文件一起导入。",
    )
    Message(error, isError = true)
    when (val s = state) {
        ApkgJobState.Idle -> {
            if (!available) Hint("当前运行环境暂不支持系统文件选择器，无法从 .apkg 文件导入。")
            Button(
                onClick = {
                    if (picking) return@Button
                    picking = true
                    error = null
                    scope.launch {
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
                    }
                },
                enabled = available && !picking,
            ) { Text(if (picking) "正在选择…" else "选择 .apkg 文件") }
        }
        is ApkgJobState.Inspecting -> Loading("正在读取 ${s.fileName}…${if (s.detail.isNotBlank()) "\n${s.detail}" else ""}")
        is ApkgJobState.Ready -> ApkgReadyPanel(
            inspection = s.inspection,
            decks = decks,
            onStart = { options -> service.startApkgImport(options) },
            onDiscard = { scope.launch { service.guarded({ error = it }) { discardApkg() } } },
        )
        is ApkgJobState.Running -> {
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
        }
        is ApkgJobState.Done -> {
            Message("导入完成：${s.report.summary()}")
            if (s.report.errors.isNotEmpty()) {
                SectionTitle("未导入的内容")
                s.report.errors.take(20).forEach { Text(it, style = MaterialTheme.typography.bodySmall) }
            }
            Button(onClick = {
                service.resetApkg()
                onChanged()
            }) { Text("完成") }
        }
        is ApkgJobState.Failed -> {
            Message(s.message, isError = true)
            OutlinedButton(onClick = {
                service.resetApkg()
                onChanged()
            }) { Text("关闭") }
        }
    }
}

@Composable
private fun ApkgReadyPanel(
    inspection: ApkgInspection,
    decks: List<Deck>,
    onStart: (ApkgImportOptions) -> Unit,
    onDiscard: () -> Unit,
) {
    var options by remember(inspection) { mutableStateOf(ApkgImportOptions.defaults(inspection)) }

    Card(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(inspection.fileName, style = MaterialTheme.typography.titleSmall)
            Hint(inspection.format.label)
            KeyValueRow("词条", "${inspection.totalNotes}")
            KeyValueRow("卡片", "${inspection.totalCards}（有进度 ${inspection.cardsWithProgress}）")
            KeyValueRow("复习记录", "${inspection.revlogEntries}")
            KeyValueRow("媒体文件", "${inspection.mediaFiles}（带发音的词条 ${inspection.notesWithAudio}，带图片的 ${inspection.notesWithImages}）")
            inspection.warnings.forEach { Text("提示：$it", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.tertiary) }
        }
    }

    SectionTitle("词书")
    OptionPicker(
        "导入到",
        ApkgDeckMode.entries,
        options.deckMode,
        { if (it == ApkgDeckMode.PER_ANKI_DECK) "按 Anki 牌组分别建词书" else "全部导入到一本词书" },
    ) { options = options.copy(deckMode = it) }
    if (options.deckMode == ApkgDeckMode.PER_ANKI_DECK) {
        inspection.decks.take(8).forEach { KeyValueRow(it.localName, "${it.noteCount} 条") }
        if (inspection.decks.size > 8) Hint("…… 共 ${inspection.decks.size} 个牌组")
    } else if (decks.isEmpty()) {
        Hint("还没有词书，请先在上方创建一本。")
    } else {
        OptionPicker("目标词书", decks, decks.firstOrNull { it.id == options.targetDeckId } ?: decks.first(), { it.name }) {
            options = options.copy(targetDeckId = it.id)
        }
    }

    SectionTitle("字段对应")
    inspection.noteTypes.forEach { nt ->
        val includedSet = options.includedNoteTypes ?: inspection.noteTypes.map { it.id }.toSet()
        val included = nt.id in includedSet
        LabeledSwitch("${nt.name}（${nt.noteCount} 条${if (nt.isCloze) "，填空题" else ""}）", included) { on ->
            options = options.copy(includedNoteTypes = if (on) includedSet + nt.id else includedSet - nt.id)
        }
        if (included) {
            val m = options.mappings[nt.id] ?: nt.suggested
            val columnOptions: List<Int?> = listOf<Int?>(null) + nt.fieldNames.indices.toList()
            fun label(i: Int?): String {
                if (i == null) return "忽略"
                val sample = nt.sample.getOrNull(i)?.takeIf { it.isNotBlank() }
                return nt.fieldNames[i] + (if (sample != null) "（$sample）" else "")
            }
            fun put(updated: dev.planetarium.sky.plugin.vocab.core.ApkgFieldMapping) {
                options = options.copy(mappings = options.mappings + (nt.id to updated))
            }
            OptionPicker("单词", columnOptions, m.word, ::label) { put(m.copy(word = it)) }
            OptionPicker("释义", columnOptions, m.meaning, ::label) { put(m.copy(meaning = it)) }
            OptionPicker("读音", columnOptions, m.reading, ::label) { put(m.copy(reading = it)) }
            OptionPicker("例句", columnOptions, m.example, ::label) { put(m.copy(example = it)) }
            OptionPicker("备注", columnOptions, m.note, ::label) { put(m.copy(note = it)) }
        }
    }
    Hint("没有对应的字段会附加到备注里，不会丢失；[sound:] 与图片从所有字段里提取。")

    SectionTitle("选项")
    LabeledSwitch("导入学习进度", options.importProgress, hint = "按复习记录用 FSRS 重算；本地已有进度的卡不覆盖") { options = options.copy(importProgress = it) }
    LabeledSwitch("导入发音与图片", options.importMedia) { options = options.copy(importMedia = it) }
    OptionPicker(
        "同词书同单词已存在时",
        DuplicatePolicy.entries,
        options.duplicatePolicy,
        {
            when (it) {
                DuplicatePolicy.SKIP -> "跳过"
                DuplicatePolicy.UPDATE -> "更新释义等字段"
                DuplicatePolicy.APPEND -> "作为新词条追加"
            }
        },
    ) { options = options.copy(duplicatePolicy = it) }

    val canStart = options.deckMode == ApkgDeckMode.PER_ANKI_DECK || decks.isNotEmpty()
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Button(
            onClick = {
                val resolved = if (options.deckMode == ApkgDeckMode.SINGLE_DECK && options.targetDeckId == null) {
                    options.copy(targetDeckId = decks.firstOrNull()?.id)
                } else options
                onStart(resolved)
            },
            enabled = canStart,
        ) { Text("开始导入 ${inspection.totalNotes} 条") }
        OutlinedButton(onClick = onDiscard) { Text("放弃") }
    }
}
