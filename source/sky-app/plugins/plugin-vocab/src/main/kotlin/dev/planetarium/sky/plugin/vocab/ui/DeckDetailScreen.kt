package dev.planetarium.sky.plugin.vocab.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import dev.planetarium.sky.plugin.vocab.VocabPlugin
import dev.planetarium.sky.plugin.vocab.core.VocabService
import dev.planetarium.sky.plugin.vocab.data.Card
import dev.planetarium.sky.plugin.vocab.data.Deck
import dev.planetarium.sky.plugin.vocab.data.Note
import dev.planetarium.sky.plugin.vocab.data.NoteSort
import dev.planetarium.sky.plugin.vocab.data.VocabSchema
import dev.planetarium.sky.plugin.vocab.session.CardQueue
import dev.planetarium.sky.plugin.vocab.session.LearnOrder
import dev.planetarium.sky.plugin.vocab.session.ReviewOrder
import dev.planetarium.sky.pluginapi.PluginScreenContext
import kotlinx.coroutines.launch

/**
 * 词书详情（附录 A）：搜索、排序、词条列表（分页 100）、多选批量、手动排序（上移 / 下移）、词书设置、导入导出。
 */
@Composable
internal fun DeckDetailScreen(screen: PluginScreenContext, service: VocabService) {
    val deckId = screen.params["id"]?.toLongOrNull()
    val scope = rememberCoroutineScope()
    var deck by remember { mutableStateOf<Deck?>(null) }
    var notes by remember { mutableStateOf<List<Note>>(emptyList()) }
    var cards by remember { mutableStateOf<Map<Long, List<Card>>>(emptyMap()) }
    var total by remember { mutableStateOf(0) }
    var query by remember { mutableStateOf("") }
    var appliedQuery by remember { mutableStateOf("") }
    var sort by remember { mutableStateOf(NoteSort.MANUAL) }
    var page by remember { mutableStateOf(0) }
    var selected by remember { mutableStateOf(emptySet<Long>()) }
    var selecting by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var message by remember { mutableStateOf<String?>(null) }
    var reloadKey by remember { mutableStateOf(0) }
    var showSettings by remember { mutableStateOf(false) }
    var confirmDeleteDeck by remember { mutableStateOf(false) }
    var confirmDeleteNotes by remember { mutableStateOf(false) }
    var moveDialog by remember { mutableStateOf(false) }
    var tagDialog by remember { mutableStateOf(false) }
    var removeTagDialog by remember { mutableStateOf(false) }
    var tagManager by remember { mutableStateOf(false) }
    var tagFilter by remember { mutableStateOf<String?>(null) }
    var tagCounts by remember { mutableStateOf<Map<String, Int>>(emptyMap()) }
    var busy by remember { mutableStateOf(false) }

    LaunchedEffect(service, deckId, reloadKey, appliedQuery, sort, page, tagFilter) {
        if (deckId == null) {
            error = "缺少词书参数"
            return@LaunchedEffect
        }
        service.ensureSchema()
        service.guarded({ error = it }) {
            deck = getDeck(deckId)
            tagCounts = tagCounts(deckId)
            total = countNotes(deckId, appliedQuery, tagFilter)
            val loaded = (0..page).flatMap { listNotes(deckId, appliedQuery, sort, it, tag = tagFilter) }
            notes = loaded
            cards = cardsForNotes(loaded.map { it.id })
            screen.pluginContext.logger.i("词书详情加载：total=$total，渲染=${loaded.size}，page=$page")
        }
    }

    fun act(block: suspend VocabService.() -> String?) {
        if (busy) return
        busy = true
        scope.launch {
            try {
                val result = service.guarded({ error = it }) { block() }
                if (result != null) message = result
                reloadKey++
            } finally {
                busy = false
            }
        }
    }

    /** 星标切换：本地乐观更新，避免整列重载（后端 IO 与前端重组都省）。失败时回滚。 */
    fun starNote(note: Note) {
        val target = !note.starred
        notes = notes.map { if (it.id == note.id) it.copy(starred = target) else it }
        scope.launch {
            val ok = service.guarded({ error = it }) { setStarred(note.id, target) }
            if (ok == null) notes = notes.map { if (it.id == note.id) it.copy(starred = note.starred) else it }
        }
    }

    /** 手动排序：本地交换 + 后台落库，不触发重载。 */
    fun moveNote(index: Int, delta: Int) {
        val j = index + delta
        if (j !in notes.indices || j == index) return
        val swapped = notes.toMutableList().also { l -> l[index] = l[j].also { l[j] = l[index] } }
        notes = swapped
        scope.launch {
            service.guarded({ error = it }) { reorderNotes(swapped.map { n -> n.id }) }
        }
    }

    val d = deck
    if (d == null) {
        VocabPage("词书", screen) {
            Message(error, isError = true)
            if (error == null) Loading()
        }
    } else {
        VocabListPage(d.name, screen, subtitle = d.description.ifBlank { null }) {
        item(key = "messages") {
            Column {
                Message(error, isError = true)
                Message(message)
            }
        }
        item(key = "actions") {
        Row(modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = { screen.go(VocabPlugin.ROUTE_NOTE, mapOf("new" to "1", "deck" to d.id.toString())) }) { Text("添加词条") }
            OutlinedButton(onClick = { screen.go(VocabPlugin.ROUTE_IMPORT, mapOf("deck" to d.id.toString())) }) { Text("导入") }
            OutlinedButton(onClick = { screen.go(VocabPlugin.ROUTE_EXPORT, mapOf("deck" to d.id.toString())) }) { Text("导出") }
            OutlinedButton(onClick = { showSettings = true }) { Text("词书设置") }
        }
        }
        item(key = "search") {
        Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                label = { Text("搜索单词 / 释义 / 读音 / 标签") },
                singleLine = true,
                modifier = Modifier.weight(1f),
            )
            OutlinedButton(onClick = { page = 0; appliedQuery = query.trim() }) { Text("搜索") }
        }
        }
        if (tagCounts.isNotEmpty() || tagFilter != null) {
            item(key = "tags") {
            Row(modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                FilterChip(selected = tagFilter == null, onClick = { tagFilter = null; page = 0 }, label = { Text("全部标签") })
                tagCounts.entries.take(20).forEach { (tag, n) ->
                    FilterChip(selected = tagFilter == tag, onClick = { tagFilter = if (tagFilter == tag) null else tag; page = 0 }, label = { Text("$tag $n") })
                }
                TextButton(onClick = { tagManager = true }) { Text("管理标签") }
            }
            }
        }
        item(key = "sort") {
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            OptionPicker("排序", NoteSort.entries, sort, Format::noteSort) { sort = it; page = 0 }
            TextButton(onClick = { selecting = !selecting; selected = emptySet() }) { Text(if (selecting) "退出多选" else "多选") }
        }
        }
        item(key = "count") {
        Text(
            "共 $total 条" + (if (appliedQuery.isNotBlank()) "（搜索「$appliedQuery」）" else "") + (tagFilter?.let { "（标签「$it」）" } ?: ""),
            style = MaterialTheme.typography.bodySmall,
        )
        }
        if (selecting) {
            item(key = "selecting") {
            Row(modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = { selected = notes.map { it.id }.toSet() }) { Text("全选已加载") }
                OutlinedButton(onClick = { confirmDeleteNotes = true }, enabled = selected.isNotEmpty() && !busy) { Text("删除 (${selected.size})") }
                OutlinedButton(onClick = { moveDialog = true }, enabled = selected.isNotEmpty() && !busy) { Text("移动到…") }
                OutlinedButton(onClick = { act { selected.forEach { setNoteSuspended(it, true) }; "已暂停 ${selected.size} 条" } }, enabled = selected.isNotEmpty() && !busy) { Text("暂停") }
                OutlinedButton(onClick = { act { selected.forEach { setNoteSuspended(it, false) }; "已恢复 ${selected.size} 条" } }, enabled = selected.isNotEmpty() && !busy) { Text("恢复") }
                OutlinedButton(onClick = { tagDialog = true }, enabled = selected.isNotEmpty() && !busy) { Text("加标签") }
                OutlinedButton(onClick = { removeTagDialog = true }, enabled = selected.isNotEmpty() && !busy) { Text("去标签") }
            }
            }
        }
        item(key = "divider") { HorizontalDivider() }
        itemsIndexed(notes, key = { _, note -> note.id }) { index, note ->
            Column {
            NoteRow(
                note = note,
                cards = cards[note.id].orEmpty(),
                selecting = selecting,
                checked = note.id in selected,
                manualSort = sort == NoteSort.MANUAL && appliedQuery.isBlank(),
                canUp = index > 0,
                canDown = index < notes.lastIndex,
                onToggle = { selected = if (note.id in selected) selected - note.id else selected + note.id },
                onOpen = { screen.go(VocabPlugin.ROUTE_NOTE, mapOf("id" to note.id.toString())) },
                onStar = { starNote(note) },
                onMove = { delta -> moveNote(index, delta) },
            )
            HorizontalDivider()
            }
        }
        if (notes.size < total) {
            item(key = "load-more") { OutlinedButton(onClick = { page++ }) { Text("加载更多（已显示 ${notes.size}/$total）") } }
        }
        item(key = "delete-deck") { TextButton(onClick = { confirmDeleteDeck = true }, enabled = !busy) { Text("删除整本词书") } }
        }
    }

    if (showSettings && d != null) {
        DeckSettingsDialog(d, busy, onDismiss = { showSettings = false }) { updated ->
            act { updateDeck(updated); showSettings = false; "词书设置已保存" }
        }
    }
    if (confirmDeleteDeck && d != null) {
        ConfirmDialog("删除词书「${d.name}」？", "词条、卡片与复习记录都会删除，无法恢复。", "删除", onConfirm = {
            confirmDeleteDeck = false
            scope.launch {
                val ok = service.guarded({ error = it }) { deleteDeck(d.id); true }
                if (ok == true) screen.navigateBack()
            }
        }, onDismiss = { confirmDeleteDeck = false })
    }
    if (confirmDeleteNotes) {
        ConfirmDialog("删除 ${selected.size} 条词条？", "对应卡片与复习记录一起删除，无法恢复。", "删除", onConfirm = {
            confirmDeleteNotes = false
            act { deleteNotes(selected); selected = emptySet(); "已删除" }
        }, onDismiss = { confirmDeleteNotes = false })
    }
    if (moveDialog) {
        var targets by remember { mutableStateOf<List<Deck>>(emptyList()) }
        LaunchedEffect(Unit) { targets = service.listDecks().filter { it.id != deckId } }
        AlertDialog(
            onDismissRequest = { moveDialog = false },
            title = { Text("移动到词书") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    if (targets.isEmpty()) Text("没有其他词书。")
                    targets.forEach { t ->
                        TextButton(onClick = {
                            moveDialog = false
                            act { moveNotes(selected, t.id); selected = emptySet(); "已移动到「${t.name}」" }
                        }) { Text(t.name) }
                    }
                }
            },
            confirmButton = {},
            dismissButton = { TextButton(onClick = { moveDialog = false }) { Text("取消") } },
        )
    }
    if (tagDialog) {
        var tag by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { tagDialog = false },
            title = { Text("添加标签") },
            text = { OutlinedTextField(value = tag, onValueChange = { tag = it }, label = { Text("标签（空格分隔）") }, singleLine = true) },
            confirmButton = {
                TextButton(onClick = {
                    tagDialog = false
                    act {
                        val ids = selected.toList()
                        for (id in ids) {
                            val n = getNote(id) ?: continue
                            updateNote(id, n.toDraft().copy(tags = (n.tagList + tag.split(' ').filter { it.isNotBlank() }).distinct().joinToString(" ")))
                        }
                        "已为 ${ids.size} 条添加标签"
                    }
                }, enabled = tag.isNotBlank()) { Text("添加") }
            },
            dismissButton = { TextButton(onClick = { tagDialog = false }) { Text("取消") } },
        )
    }
    if (removeTagDialog) {
        var tag by remember { mutableStateOf(tagFilter.orEmpty()) }
        AlertDialog(
            onDismissRequest = { removeTagDialog = false },
            title = { Text("去掉标签") },
            text = { OutlinedTextField(value = tag, onValueChange = { tag = it }, label = { Text("要去掉的标签（空格分隔）") }, singleLine = true) },
            confirmButton = {
                TextButton(onClick = {
                    removeTagDialog = false
                    act {
                        val n = removeTagsFromNotes(selected, tag.split(' ').filter { it.isNotBlank() })
                        "已从 $n 条词条去掉标签"
                    }
                }, enabled = tag.isNotBlank()) { Text("去掉") }
            },
            dismissButton = { TextButton(onClick = { removeTagDialog = false }) { Text("取消") } },
        )
    }
    if (tagManager && deckId != null) {
        TagManagerDialog(
            tags = tagCounts,
            busy = busy,
            onDismiss = { tagManager = false },
            onRename = { from, to ->
                act {
                    val n = renameTag(deckId, from, to)
                    if (tagFilter == from) tagFilter = to
                    "已将 $n 条词条的「$from」改为「$to」"
                }
            },
            onDelete = { tag ->
                act {
                    val n = removeTag(deckId, tag)
                    if (tagFilter == tag) tagFilter = null
                    "已从 $n 条词条去掉「$tag」"
                }
            },
        )
    }
}

@Composable
private fun TagManagerDialog(
    tags: Map<String, Int>,
    busy: Boolean,
    onDismiss: () -> Unit,
    onRename: (String, String) -> Unit,
    onDelete: (String) -> Unit,
) {
    var renaming by remember { mutableStateOf<String?>(null) }
    var newName by remember { mutableStateOf("") }
    var deleting by remember { mutableStateOf<String?>(null) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("管理标签（本词书）") },
        text = {
            Column(modifier = Modifier.verticalScrollCompat(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                if (tags.isEmpty()) Text("本词书还没有标签。")
                tags.forEach { (tag, n) ->
                    Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Text("$tag（$n）", modifier = Modifier.weight(1f))
                        TextButton(onClick = { renaming = tag; newName = tag }, enabled = !busy) { Text("重命名") }
                        TextButton(onClick = { deleting = tag }, enabled = !busy) { Text("删除") }
                    }
                }
                renaming?.let { from ->
                    OutlinedTextField(value = newName, onValueChange = { newName = it }, label = { Text("「$from」改为") }, singleLine = true)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        TextButton(onClick = { onRename(from, newName.trim()); renaming = null }, enabled = newName.isNotBlank() && newName.trim() != from) { Text("确定") }
                        TextButton(onClick = { renaming = null }) { Text("取消") }
                    }
                }
                Hint("重命名 / 删除只影响本词书的词条；标签不能含空格或逗号。")
            }
        },
        confirmButton = {},
        dismissButton = { TextButton(onClick = onDismiss) { Text("关闭") } },
    )
    deleting?.let { tag ->
        ConfirmDialog("从本词书去掉标签「$tag」？", "只去掉标签，不删除词条。", "去掉", onConfirm = { deleting = null; onDelete(tag) }, onDismiss = { deleting = null })
    }
}

internal fun Note.toDraft() = dev.planetarium.sky.plugin.vocab.data.NoteDraft(
    word = word, reading = reading, meaning = meaning, example = example, note = note, tags = tags,
    imageRef = imageRef, audioRef = audioRef, starred = starred, guid = guid, source = source,
)

@Composable
private fun NoteRow(
    note: Note,
    cards: List<Card>,
    selecting: Boolean,
    checked: Boolean,
    manualSort: Boolean,
    canUp: Boolean,
    canDown: Boolean,
    onToggle: () -> Unit,
    onOpen: () -> Unit,
    onStar: () -> Unit,
    onMove: (Int) -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth().clickable { if (selecting) onToggle() else onOpen() }.padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (selecting) Checkbox(checked = checked, onCheckedChange = { onToggle() })
        Column(modifier = Modifier.weight(1f)) {
            Text(
                note.word + if (note.reading.isNotBlank()) "  ${note.reading}" else "",
                style = MaterialTheme.typography.bodyLarge,
                fontWeight = FontWeight.Medium,
            )
            Text(note.meaning.lineSequence().firstOrNull().orEmpty(), style = MaterialTheme.typography.bodyMedium, maxLines = 1)
            Hint(statusLine(cards) + if (note.tagList.isNotEmpty()) " · ${note.tagList.joinToString(" ")}" else "")
        }
        TextButton(onClick = onStar) { Text(if (note.starred) "★" else "☆") }
        if (manualSort) {
            TextButton(onClick = { onMove(-1) }, enabled = canUp) { Text("▲") }
            TextButton(onClick = { onMove(1) }, enabled = canDown) { Text("▼") }
        }
    }
}

private fun statusLine(cards: List<Card>): String {
    if (cards.isEmpty()) return "无卡片"
    return cards.groupingBy { it.queue }.eachCount().entries
        .sortedBy { it.key.ordinal }
        .joinToString(" · ") { (q, n) -> if (cards.size == 1) Format.queue(q) else "${Format.queue(q)} $n" }
}

@Composable
private fun DeckSettingsDialog(deck: Deck, busy: Boolean, onDismiss: () -> Unit, onSave: (Deck) -> Unit) {
    var name by remember { mutableStateOf(deck.name) }
    var description by remember { mutableStateOf(deck.description) }
    var directions by remember { mutableStateOf(deck.cardDirections.toSet()) }
    var newPerDay by remember { mutableStateOf(deck.newPerDay?.toString().orEmpty()) }
    var reviewLimit by remember { mutableStateOf(deck.reviewLimit?.toString().orEmpty()) }
    var retention by remember { mutableStateOf(deck.desiredRetention?.toString().orEmpty()) }
    var learnOrder by remember { mutableStateOf(deck.learnOrder) }
    var reviewOrder by remember { mutableStateOf(deck.reviewOrder) }
    var params by remember { mutableStateOf(deck.fsrsParams.orEmpty()) }
    var archived by remember { mutableStateOf(deck.archived) }
    var localError by remember { mutableStateOf<String?>(null) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("词书设置") },
        text = {
            Column(modifier = Modifier.verticalScrollCompat(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(value = name, onValueChange = { name = it }, label = { Text("名称") }, singleLine = true)
                OutlinedTextField(value = description, onValueChange = { description = it }, label = { Text("说明") })
                Text("卡片方向", style = MaterialTheme.typography.labelLarge)
                VocabSchema.Direction.ALL.forEach { dir ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(
                            checked = dir in directions,
                            onCheckedChange = { on -> directions = if (on) directions + dir else (directions - dir).ifEmpty { setOf(VocabSchema.Direction.FORWARD) } },
                        )
                        Text(Format.direction(dir))
                    }
                }
                Hint("关闭方向不会删除已有卡片的进度；新开启的方向会为所有词条补卡。")
                OutlinedTextField(value = newPerDay, onValueChange = { newPerDay = it.filter { c -> c.isDigit() } }, label = { Text("每日新词覆盖（留空沿用全局）") }, singleLine = true)
                OutlinedTextField(value = reviewLimit, onValueChange = { reviewLimit = it.filter { c -> c.isDigit() } }, label = { Text("每日复习上限覆盖（0 不限）") }, singleLine = true)
                OutlinedTextField(value = retention, onValueChange = { retention = it }, label = { Text("期望保留率覆盖 0.70–0.97") }, singleLine = true)
                OptionPicker("学习排序", listOf<LearnOrder?>(null) + LearnOrder.entries, learnOrder, { it?.let(Format::learnOrder) ?: "沿用全局" }) { learnOrder = it }
                OptionPicker("复习排序", listOf<ReviewOrder?>(null) + ReviewOrder.entries, reviewOrder, { it?.let(Format::reviewOrder) ?: "沿用全局" }) { reviewOrder = it }
                OutlinedTextField(value = params, onValueChange = { params = it }, label = { Text("FSRS 参数覆盖（留空沿用全局）") })
                LabeledSwitch("归档（不出现在学习 / 复习选择里）", archived) { archived = it }
                Message(localError, isError = true)
            }
        },
        confirmButton = {
            TextButton(enabled = !busy, onClick = {
                val ret = retention.trim().toDoubleOrNull()
                if (retention.isNotBlank() && ret == null) {
                    localError = "期望保留率格式不正确"
                    return@TextButton
                }
                onSave(
                    deck.copy(
                        name = name,
                        description = description.trim(),
                        cardDirections = VocabSchema.Direction.ALL.filter { it in directions },
                        newPerDay = newPerDay.toIntOrNull(),
                        reviewLimit = reviewLimit.toIntOrNull(),
                        desiredRetention = ret,
                        learnOrder = learnOrder,
                        reviewOrder = reviewOrder,
                        fsrsParams = params.trim().ifBlank { null },
                        archived = archived,
                    ),
                )
            }) { Text("保存") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } },
    )
}

/** AlertDialog 内容区可滚动。 */
@Composable
private fun Modifier.verticalScrollCompat(): Modifier = this.verticalScroll(rememberScrollState())
