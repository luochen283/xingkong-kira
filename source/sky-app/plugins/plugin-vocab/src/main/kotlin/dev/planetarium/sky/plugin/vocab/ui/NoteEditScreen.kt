package dev.planetarium.sky.plugin.vocab.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.Button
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
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import dev.planetarium.sky.plugin.vocab.VocabPlugin
import dev.planetarium.sky.plugin.vocab.core.PlayPriority
import dev.planetarium.sky.plugin.vocab.core.VocabService
import dev.planetarium.sky.plugin.vocab.core.pickAudioForNote
import dev.planetarium.sky.plugin.vocab.data.Card
import dev.planetarium.sky.plugin.vocab.data.Deck
import dev.planetarium.sky.plugin.vocab.data.ImageRefs
import dev.planetarium.sky.plugin.vocab.data.Note
import dev.planetarium.sky.plugin.vocab.data.NoteDraft
import dev.planetarium.sky.plugin.vocab.session.CardQueue
import dev.planetarium.sky.pluginapi.AssetImage
import dev.planetarium.sky.pluginapi.MediaRef
import dev.planetarium.sky.pluginapi.PluginScreenContext
import kotlinx.coroutines.launch

/**
 * 词条编辑（route `note`，params id 或 new=1&deck=）：字段、标签、收藏、图片（mediaStore 选图）、卡片状态。
 */
@Composable
internal fun NoteEditScreen(screen: PluginScreenContext, service: VocabService) {
    val noteId = screen.params["id"]?.toLongOrNull()
    val newDeckId = screen.params["deck"]?.toLongOrNull()
    val scope = rememberCoroutineScope()
    var note by remember { mutableStateOf<Note?>(null) }
    var deck by remember { mutableStateOf<Deck?>(null) }
    var decks by remember { mutableStateOf<List<Deck>>(emptyList()) }
    var cards by remember { mutableStateOf<List<Card>>(emptyList()) }
    var draft by remember { mutableStateOf(NoteDraft(word = "")) }
    var targetDeckId by remember { mutableStateOf(newDeckId) }
    var loaded by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var message by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf(false) }
    var reloadKey by remember { mutableStateOf(0) }

    LaunchedEffect(service, noteId, reloadKey) {
        service.ensureSchema()
        service.guarded({ error = it }) {
            decks = listDecks().filterNot { it.archived }
            if (noteId != null) {
                val n = getNote(noteId)
                note = n
                if (n != null) {
                    if (!loaded) draft = n.toDraft()
                    deck = getDeck(n.deckId)
                    cards = cardsForNote(n.id)
                } else {
                    error = "词条不存在或已删除"
                }
            } else {
                deck = targetDeckId?.let { getDeck(it) } ?: decks.firstOrNull()
                targetDeckId = deck?.id
            }
            loaded = true
        }
    }

    fun act(block: suspend VocabService.() -> String?) {
        if (busy) return
        busy = true
        scope.launch {
            try {
                val result = service.guarded({ error = it }) { block() }
                if (result != null) message = result
            } finally {
                busy = false
            }
        }
    }

    VocabPage(if (noteId == null) "添加词条" else "编辑词条", screen) {
        Message(error, isError = true)
        Message(message)
        if (!loaded) {
            Loading()
            return@VocabPage
        }
        if (noteId == null) {
            if (decks.isEmpty()) {
                Text("还没有词书，请先创建。")
                return@VocabPage
            }
            OptionPicker("词书", decks, decks.firstOrNull { it.id == targetDeckId } ?: decks.first(), { it.name }) { targetDeckId = it.id }
        } else {
            Hint("词书：${deck?.name ?: "—"} · 来源：${note?.source ?: "—"}")
        }
        OutlinedTextField(value = draft.word, onValueChange = { draft = draft.copy(word = it) }, label = { Text("单词（必填）") }, singleLine = true, modifier = Modifier.fillMaxWidth())
        OutlinedTextField(value = draft.reading, onValueChange = { draft = draft.copy(reading = it) }, label = { Text("读音") }, singleLine = true, modifier = Modifier.fillMaxWidth())
        OutlinedTextField(value = draft.meaning, onValueChange = { draft = draft.copy(meaning = it) }, label = { Text("释义") }, modifier = Modifier.fillMaxWidth())
        OutlinedTextField(value = draft.example, onValueChange = { draft = draft.copy(example = it) }, label = { Text("例句") }, modifier = Modifier.fillMaxWidth())
        OutlinedTextField(value = draft.note, onValueChange = { draft = draft.copy(note = it) }, label = { Text("备注") }, modifier = Modifier.fillMaxWidth())
        OutlinedTextField(value = draft.tags, onValueChange = { draft = draft.copy(tags = it) }, label = { Text("标签（空格分隔）") }, singleLine = true, modifier = Modifier.fillMaxWidth())
        LabeledSwitch("收藏", draft.starred) { draft = draft.copy(starred = it) }

        SectionTitle("图片")
        val mediaRef = draft.imageRef?.let { ImageRefs.decode(it, screen.pluginId) }
        if (mediaRef != null) {
            AssetImage(ref = mediaRef, contentDescription = draft.word, modifier = Modifier.size(160.dp))
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = {
                act {
                    val picked = context.mediaStore.pickAndImportImage()
                    if (picked != null) {
                        draft = draft.copy(imageRef = ImageRefs.encode(picked))
                        "已选择图片（${Format.kb(picked.sizeBytes.toInt())}），保存后生效"
                    } else {
                        null
                    }
                }
            }, enabled = !busy) { Text(if (mediaRef == null) "选择图片" else "更换图片") }
            if (mediaRef != null) OutlinedButton(onClick = { draft = draft.copy(imageRef = null) }, enabled = !busy) { Text("移除图片") }
        }
        SectionTitle("发音")
        val current = note
        if (noteId == null || current == null) {
            Hint("保存词条后可以添加发音文件。")
        } else {
            val hasAudio = service.hasAudio(current)
            Hint(
                if (hasAudio) "已有发音文件（${current.audioRef?.substringAfterLast('.')?.uppercase() ?: ""}）。"
                else if (current.audioRef != null) "只有 Anki 文本里的文件名「${current.audioRef}」，没有声音；可从文件添加。"
                else "没有发音文件。支持 mp3 / ogg / m4a / wav / flac 等，上限 ${VocabService.MAX_AUDIO_BYTES / 1024 / 1024} MB。",
            )
            Row(modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = { act { pickAudioForNote(noteId).also { if (it != null) reloadKey++ } } }, enabled = !busy && service.context.documents.available) {
                    Text(if (hasAudio) "更换发音文件" else "从文件添加发音")
                }
                if (hasAudio && service.pronunciationAvailable()) {
                    OutlinedButton(onClick = { scope.launch { service.requestAudio(current, "edit:${current.id}", PlayPriority.INTERRUPT) } }, enabled = !busy) { Text("播放发音") }
                }
                if (current.audioRef != null) {
                    OutlinedButton(onClick = { act { detachAudio(noteId); reloadKey++; "已移除发音" } }, enabled = !busy) { Text("移除发音") }
                }
            }
            if (!service.context.documents.available) Hint("当前宿主未开放文件选择能力，暂不能从文件添加发音。")
        }

        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Button(onClick = {
                act {
                    if (noteId == null) {
                        val id = targetDeckId ?: throw dev.planetarium.sky.plugin.vocab.core.VocabException("请选择词书")
                        createNote(id, draft)
                        screen.navigateBack()
                        null
                    } else {
                        updateNote(noteId, draft)
                        screen.navigateBack()
                        null
                    }
                }
            }, enabled = !busy && draft.word.isNotBlank()) { Text("保存") }
            if (noteId != null) TextButton(onClick = { confirmDelete = true }, enabled = !busy) { Text("删除词条") }
        }

        if (noteId != null && cards.isNotEmpty()) {
            SectionTitle("卡片")
            val nowMs = service.nowMs()
            cards.forEach { card ->
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text("${Format.direction(card.direction)} · ${Format.queue(card.queue)}", style = MaterialTheme.typography.bodyMedium)
                    Hint(
                        if (card.fsrs.isNew) "尚未学习" else "到期：${Format.due(card.fsrs.dueEpochMs, nowMs)} · 复习 ${card.reps} 次 · 遗忘 ${card.lapses} 次" +
                            if (card.leech) " · 难词" else "",
                    )
                    Row(modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (card.queue == CardQueue.SUSPENDED) {
                            OutlinedButton(onClick = { act { setCardSuspended(card.id, false); reloadKey++; "已恢复" } }, enabled = !busy) { Text("恢复") }
                        } else {
                            OutlinedButton(onClick = { act { setCardSuspended(card.id, true); reloadKey++; "已暂停" } }, enabled = !busy) { Text("暂停") }
                        }
                        OutlinedButton(onClick = { screen.go(VocabPlugin.ROUTE_CARD_INFO, mapOf("id" to card.id.toString())) }) { Text("卡片信息") }
                    }
                }
            }
        }
    }

    if (confirmDelete && noteId != null) {
        ConfirmDialog("删除词条「${draft.word}」？", "对应卡片与复习记录一起删除，无法恢复。", "删除", onConfirm = {
            confirmDelete = false
            act {
                deleteNotes(listOf(noteId))
                screen.navigateBack()
                null
            }
        }, onDismiss = { confirmDelete = false })
    }
}
