package dev.planetarium.sky.plugin.vocab.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import dev.planetarium.sky.plugin.vocab.compat.ImportParseResult
import dev.planetarium.sky.plugin.vocab.core.DuplicatePolicy
import dev.planetarium.sky.plugin.vocab.core.ExportDelivery
import dev.planetarium.sky.plugin.vocab.core.ExportResult
import dev.planetarium.sky.plugin.vocab.core.ImportMapping
import dev.planetarium.sky.plugin.vocab.core.ImportReport
import dev.planetarium.sky.plugin.vocab.core.MAX_BACKUP_FILE_BYTES
import dev.planetarium.sky.plugin.vocab.core.TextFileResult
import dev.planetarium.sky.plugin.vocab.core.VocabService
import dev.planetarium.sky.plugin.vocab.core.exportAnkiBasic
import dev.planetarium.sky.plugin.vocab.core.exportAnkiFiveFields
import dev.planetarium.sky.plugin.vocab.core.exportApkg
import dev.planetarium.sky.plugin.vocab.core.exportBackupJson
import dev.planetarium.sky.plugin.vocab.core.exportBackupZip
import dev.planetarium.sky.plugin.vocab.core.exportRevlogCsv
import dev.planetarium.sky.plugin.vocab.core.importBackupJson
import dev.planetarium.sky.plugin.vocab.core.importBackupZip
import dev.planetarium.sky.plugin.vocab.core.importParsed
import dev.planetarium.sky.plugin.vocab.core.parseImport
import dev.planetarium.sky.plugin.vocab.core.pickTextFile
import dev.planetarium.sky.plugin.vocab.core.previewDrafts
import dev.planetarium.sky.plugin.vocab.core.saveExportAs
import dev.planetarium.sky.plugin.vocab.core.shareExport
import dev.planetarium.sky.plugin.vocab.data.Deck
import dev.planetarium.sky.pluginapi.PluginScreenContext
import kotlinx.coroutines.launch

/**
 * 导入页（计划第 7.2 节）：粘贴 → 解析预览 → 列映射 → 去重策略 → 导入；Anki .apkg 文件导入（V2，见 ApkgImportSection）；JSON 备份恢复。
 */
@Composable
internal fun ImportScreen(screen: PluginScreenContext, service: VocabService) {
    val scope = rememberCoroutineScope()
    var decks by remember { mutableStateOf<List<Deck>>(emptyList()) }
    var deckId by remember { mutableStateOf(screen.params["deck"]?.toLongOrNull()) }
    var newDeckName by remember { mutableStateOf("") }
    var text by remember { mutableStateOf("") }
    var parsed by remember { mutableStateOf<ImportParseResult?>(null) }
    var mapping by remember { mutableStateOf(ImportMapping()) }
    var policy by remember { mutableStateOf(DuplicatePolicy.SKIP) }
    var report by remember { mutableStateOf<ImportReport?>(null) }
    var backupText by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    var message by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var reloadKey by remember { mutableStateOf(0) }
    val documentsAvailable = service.context.documents.available

    LaunchedEffect(service, reloadKey) {
        service.ensureSchema()
        service.guarded({ error = it }) {
            decks = listDecks().filterNot { it.archived }
            if (deckId == null || decks.none { it.id == deckId }) deckId = decks.firstOrNull()?.id
        }
    }

    fun act(block: suspend VocabService.() -> String?) {
        if (busy) return
        busy = true
        scope.launch {
            try {
                val r = service.guarded({ error = it }) { block() }
                if (r != null) message = r
            } finally {
                busy = false
            }
        }
    }

    VocabPage("文本导入", screen, subtitle = "粘贴 Anki 导出的文本、TSV / CSV，或每行「单词 释义」。") {
        Message(error, isError = true)
        Message(message)
        SectionTitle("目标词书")
        if (decks.isEmpty()) {
            Text("还没有词书，先在下面创建一本。")
        } else {
            OptionPicker("导入到", decks, decks.firstOrNull { it.id == deckId } ?: decks.first(), { it.name }) { deckId = it.id }
        }
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(value = newDeckName, onValueChange = { newDeckName = it }, label = { Text("或新建词书") }, singleLine = true, modifier = Modifier.weight(1f))
            OutlinedButton(onClick = {
                act {
                    val d = createDeck(newDeckName)
                    deckId = d.id
                    newDeckName = ""
                    reloadKey++
                    "已创建「${d.name}」"
                }
            }, enabled = !busy && newDeckName.isNotBlank()) { Text("创建") }
        }

        SectionTitle("粘贴文本")
        OutlinedTextField(
            value = text,
            onValueChange = { text = it },
            label = { Text("每行一个词条；支持 #separator / #html / #guid column 等 Anki 头部") },
            minLines = 6,
            modifier = Modifier.fillMaxWidth(),
        )
        Row(modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = {
                error = null
                report = null
                val p = service.parseImport(text)
                parsed = p
                mapping = ImportMapping.forColumns(p.regularColumnCount)
            }, enabled = text.isNotBlank() && !busy) { Text("解析") }
            OutlinedButton(onClick = {
                // 从文件读取（.txt / .tsv / .csv；宿主文件选择契约），读入后直接解析
                act {
                    when (val r = pickTextFile()) {
                        is TextFileResult.Loaded -> {
                            text = r.text
                            report = null
                            val p = parseImport(r.text)
                            parsed = p
                            mapping = ImportMapping.forColumns(p.regularColumnCount)
                            "已读取「${r.fileName}」（${r.charset}，${Format.kb(r.sizeBytes.toInt())}）"
                        }
                        TextFileResult.Cancelled -> null
                        is TextFileResult.Failed -> {
                            error = r.message
                            null
                        }
                    }
                }
            }, enabled = !busy && documentsAvailable) { Text("从文件读取") }
            OutlinedButton(onClick = { text = ""; parsed = null; report = null }, enabled = !busy) { Text("清空") }
        }
        if (!documentsAvailable) Hint("当前运行环境暂不支持文件选择，可直接粘贴文本导入。")

        val p = parsed
        if (p != null) {
            SectionTitle("预览（${p.rows.size} 行）")
            Hint("分隔符：${describeSeparator(p.separator)} · HTML：${if (p.html) "是（已去标签）" else "否"} · 常规列数：${p.regularColumnCount}")
            p.warnings.forEach { w -> Text("提示：$w", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.tertiary) }
            val media = p.rows.sumOf { it.images.size + it.sounds.size }
            if (media > 0) Hint("$media 个图片 / 音频引用无法随文本导入，将只保留文字。")
            val columnOptions: List<Int?> = listOf<Int?>(null) + (0 until p.regularColumnCount).toList()
            val sample = p.rows.firstOrNull()?.fields.orEmpty()
            fun label(i: Int?): String = if (i == null) "忽略" else "第 ${i + 1} 列" + (sample.getOrNull(i)?.take(12)?.let { "（$it）" } ?: "")
            OptionPicker("单词", columnOptions, mapping.word, ::label) { mapping = mapping.copy(word = it) }
            OptionPicker("释义", columnOptions, mapping.meaning, ::label) { mapping = mapping.copy(meaning = it) }
            OptionPicker("读音", columnOptions, mapping.reading, ::label) { mapping = mapping.copy(reading = it) }
            OptionPicker("例句", columnOptions, mapping.example, ::label) { mapping = mapping.copy(example = it) }
            OptionPicker("备注", columnOptions, mapping.note, ::label) { mapping = mapping.copy(note = it) }
            OptionPicker("同词书同单词已存在时", DuplicatePolicy.entries, policy, ::describePolicy) { policy = it }
            Hint("有 guid 列的行始终按 guid 更新，不会重复。")
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    p.previewDrafts(mapping, 20).forEach { d ->
                        Text(
                            listOf(d.word, d.reading, d.meaning.lineSequence().firstOrNull().orEmpty()).filter { it.isNotBlank() }.joinToString("  ·  "),
                            maxLines = 1,
                        )
                    }
                    if (p.rows.size > 20) Hint("…… 仅显示前 20 行")
                }
            }
            Button(onClick = {
                val id = deckId
                if (id == null) {
                    error = "请先选择或创建词书"
                } else {
                    act {
                        val r = importParsed(id, p, mapping, policy)
                        report = r
                        "导入完成：${r.summary()}"
                    }
                }
            }, enabled = !busy && mapping.word != null && deckId != null) { Text("导入 ${p.rows.size} 行") }
        }
        report?.let { r ->
            if (r.errors.isNotEmpty()) {
                SectionTitle("未导入的行")
                r.errors.take(20).forEach { Text(it, style = MaterialTheme.typography.bodySmall) }
            }
        }

        HorizontalDivider()
        SectionTitle("从 Anki 牌组文件（.apkg）导入")
        ApkgImportSection(service, decks, onChanged = { reloadKey++ })

        HorizontalDivider()
        SectionTitle("从备份恢复")
        Hint("粘贴本插件导出的备份 JSON，或选择 JSON / zip（含发音）备份文件；按词条 guid 合并，不会重复，也不会覆盖本地已有进度。")
        OutlinedTextField(value = backupText, onValueChange = { backupText = it }, label = { Text("备份 JSON") }, minLines = 3, modifier = Modifier.fillMaxWidth())
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = {
                act {
                    val r = importBackupJson(backupText)
                    backupText = ""
                    reloadKey++
                    "恢复完成：${r.summary()}" + if (r.errors.isNotEmpty()) "；${r.errors.first()}" else ""
                }
            }, enabled = !busy && backupText.isNotBlank()) { Text("恢复") }
            OutlinedButton(onClick = {
                act {
                    when (val f = pickTextFile(MAX_BACKUP_FILE_BYTES)) {
                        is TextFileResult.Loaded -> {
                            val r = importBackupJson(f.text)
                            reloadKey++
                            "已从「${f.fileName}」恢复：${r.summary()}" + if (r.errors.isNotEmpty()) "；${r.errors.first()}" else ""
                        }
                        TextFileResult.Cancelled -> null
                        is TextFileResult.Failed -> {
                            error = f.message
                            null
                        }
                    }
                }
            }, enabled = !busy && documentsAvailable) { Text("从 JSON 文件恢复") }
            OutlinedButton(onClick = {
                act {
                    val r = importBackupZip()
                    if (r == null) {
                        null
                    } else {
                        reloadKey++
                        "已从 zip 备份恢复：${r.summary()}" + if (r.errors.isNotEmpty()) "；${r.errors.first()}" else ""
                    }
                }
            }, enabled = !busy && documentsAvailable) { Text("从 zip 备份恢复") }
        }
    }
}

private fun describeSeparator(c: Char): String = when (c) {
    '\t' -> "制表符"
    ',' -> "逗号"
    ';' -> "分号"
    '|' -> "竖线"
    ' ' -> "空格"
    ':' -> "冒号"
    else -> "'$c'"
}

private fun describePolicy(p: DuplicatePolicy): String = when (p) {
    DuplicatePolicy.SKIP -> "跳过"
    DuplicatePolicy.UPDATE -> "更新释义等字段"
    DuplicatePolicy.APPEND -> "作为新词条追加"
}

/**
 * 导出页（计划第 7.3 节）：Anki 文本（Basic / 五字段）、复习日志 CSV、JSON 全量备份；
 * 结果留档到 exports/ 并复制到剪贴板。
 */
@Composable
internal fun ExportScreen(screen: PluginScreenContext, service: VocabService) {
    val scope = rememberCoroutineScope()
    var decks by remember { mutableStateOf<List<Deck>>(emptyList()) }
    var deckId by remember { mutableStateOf(screen.params["deck"]?.toLongOrNull()) }
    var result by remember { mutableStateOf<ExportResult?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var message by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    val documentsAvailable = service.context.documents.available

    fun deliver(block: suspend VocabService.() -> ExportDelivery) {
        if (busy) return
        busy = true
        error = null
        scope.launch {
            try {
                when (val d = service.guarded({ error = it }) { block() }) {
                    is ExportDelivery.Saved -> message = "已保存为「${d.displayName}」（${Format.kb(d.sizeBytes.toInt())}）"
                    ExportDelivery.Shared -> message = "已打开分享面板"
                    is ExportDelivery.Failed -> error = d.message
                    ExportDelivery.Cancelled, null -> Unit
                }
            } finally {
                busy = false
            }
        }
    }

    LaunchedEffect(service) {
        service.ensureSchema()
        service.guarded({ error = it }) {
            decks = listDecks()
            if (deckId == null || decks.none { it.id == deckId }) deckId = decks.firstOrNull()?.id
        }
    }

    fun run(block: suspend VocabService.() -> ExportResult) {
        if (busy) return
        busy = true
        error = null
        scope.launch {
            try {
                result = service.guarded({ error = it }) { block() }
            } finally {
                busy = false
            }
        }
    }

    VocabPage("导出 / 备份", screen, subtitle = "导出结果会复制到剪贴板，并留档在插件私有目录 exports/ 下。") {
        Message(error, isError = true)
        if (decks.isNotEmpty()) {
            OptionPicker("词书", decks, decks.firstOrNull { it.id == deckId } ?: decks.first(), { it.name }) { deckId = it.id }
        } else {
            Text("还没有词书。")
        }
        Row(modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = { deckId?.let { id -> run { exportAnkiBasic(id) } } }, enabled = !busy && deckId != null) { Text("Anki 文本（Basic）") }
            OutlinedButton(onClick = { deckId?.let { id -> run { exportAnkiFiveFields(id) } } }, enabled = !busy && deckId != null) { Text("Anki 文本（五字段）") }
            OutlinedButton(onClick = { deckId?.let { id -> run { exportApkg(id) } } }, enabled = !busy && deckId != null) { Text("Anki 牌组（.apkg，含发音与进度）") }
        }
        Row(modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = { run { exportRevlogCsv() } }, enabled = !busy) { Text("复习日志 CSV（优化器）") }
            OutlinedButton(onClick = { run { exportBackupJson() } }, enabled = !busy) { Text("JSON 全量备份") }
            OutlinedButton(onClick = { run { exportBackupZip() } }, enabled = !busy) { Text("完整备份（zip，含发音）") }
        }
        Message(message)
        result?.let { r ->
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text("已生成 ${r.fileName}（${Format.kb(r.bytes)}）" + if (r.isBinary && r.audioFiles > 0) "，含发音文件 ${r.audioFiles} 个" else "")
                    if (r.isBinary) {
                        if (r.notes > 0) Hint("词条 ${r.notes} · 卡片 ${r.cards} · 复习记录 ${r.logs}；Anki 里会出现笔记类型「kira词卡」（正向 / 反向 / 读音三个模板），进度按 Anki 字段折算，Anki 23.10+ 开启 FSRS 后可直接沿用记忆状态。")
                        if (r.imagesSkipped > 0) Hint("有 ${r.imagesSkipped} 条词条带图片：宿主媒体库只能显示、不能读出文件，图片没有随包导出。")
                        if (r.audioSkipped > 0) Hint("有 ${r.audioSkipped} 个发音文件因超出单次导出的内存上限未包含。")
                        Hint("zip 不进剪贴板，请用下面的「保存到…」或「分享」。")
                    } else {
                        Text(if (r.copiedToClipboard) "已复制到剪贴板，可直接粘贴到电脑或 Anki 导入框。" else "超过 1 MB，未复制到剪贴板；请保存为文件，或按词书分别导出。", color = if (r.copiedToClipboard) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error)
                    }
                    Hint("留档路径：exports/${r.fileName}")
                    if (documentsAvailable) {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedButton(onClick = { deliver { saveExportAs(r.fileName) } }, enabled = !busy) { Text("保存到…") }
                            OutlinedButton(onClick = { deliver { shareExport(r.fileName) } }, enabled = !busy) { Text("分享") }
                        }
                    } else {
                        Hint("当前运行环境暂不支持系统文件保存或分享。")
                    }
                }
            }
        }
        SectionTitle("与 Anki 的差异说明")
        Hint("• 学习会话（词卡 + 列式自测）不是 Anki 的学习步，导出到 Anki 后只包含词条，不含学习历史。")
        Hint("• 复习日志 CSV 面向 fsrs-optimizer，不是 Anki 的 revlog；Anki 文本导入本身不支持导入历史。")
        Hint("• 反向卡 / 读音卡是本插件的“方向”，导出到 Basic 时只导正向；五字段笔记类型需先在 Anki 中创建同名类型「kira词卡」。")
    }
}
