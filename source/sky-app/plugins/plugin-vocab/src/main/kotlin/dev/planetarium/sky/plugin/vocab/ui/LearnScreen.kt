package dev.planetarium.sky.plugin.vocab.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.horizontalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import dev.planetarium.sky.plugin.vocab.VocabPlugin
import dev.planetarium.sky.plugin.vocab.core.LearnPrep
import dev.planetarium.sky.plugin.vocab.core.LearnSessionHandle
import dev.planetarium.sky.plugin.vocab.core.LearnSummary
import dev.planetarium.sky.plugin.vocab.core.VocabService
import dev.planetarium.sky.plugin.vocab.core.abandonLearn
import dev.planetarium.sky.plugin.vocab.core.finishLearn
import dev.planetarium.sky.plugin.vocab.core.learnAnswer
import dev.planetarium.sky.plugin.vocab.core.learnFinishCards
import dev.planetarium.sky.plugin.vocab.core.learnFinishList
import dev.planetarium.sky.plugin.vocab.core.learnMarkAllKnown
import dev.planetarium.sky.plugin.vocab.core.learnNext
import dev.planetarium.sky.plugin.vocab.core.learnPrep
import dev.planetarium.sky.plugin.vocab.core.learnPrevious
import dev.planetarium.sky.plugin.vocab.core.learnRemoveCard
import dev.planetarium.sky.plugin.vocab.core.learnSetListColumns
import dev.planetarium.sky.plugin.vocab.core.learnSetMask
import dev.planetarium.sky.plugin.vocab.core.learnSetShuffle
import dev.planetarium.sky.plugin.vocab.core.learnToggleEasy
import dev.planetarium.sky.plugin.vocab.core.refreshLearn
import dev.planetarium.sky.plugin.vocab.core.startLearn
import dev.planetarium.sky.plugin.vocab.data.CardView
import dev.planetarium.sky.plugin.vocab.data.Deck
import dev.planetarium.sky.plugin.vocab.data.Note
import dev.planetarium.sky.plugin.vocab.session.CardField
import dev.planetarium.sky.plugin.vocab.session.LearnOrder
import dev.planetarium.sky.plugin.vocab.session.LearnPhase
import dev.planetarium.sky.plugin.vocab.session.ListColumn
import dev.planetarium.sky.plugin.vocab.session.MaskMode
import dev.planetarium.sky.pluginapi.PluginScreenContext
import kotlinx.coroutines.launch

/**
 * 学习页（计划第 4 节）：准备 → 词卡阶段（自动核对 + 自触发遮盖）→ 列式二次自测 → 结束页。
 * 同一路由内部切换状态，便于进程被杀后从检查点恢复。
 */
@Composable
internal fun LearnScreen(screen: PluginScreenContext, service: VocabService) {
    val scope = rememberCoroutineScope()
    var prep by remember { mutableStateOf<LearnPrep?>(null) }
    var handle by remember { mutableStateOf<LearnSessionHandle?>(null) }
    var summary by remember { mutableStateOf<LearnSummary?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var reloadKey by remember { mutableStateOf(0) }
    var autoPlay by remember { mutableStateOf(false) }
    val preferredDeck = screen.params["deck"]?.toLongOrNull()

    LaunchedEffect(service, reloadKey) {
        service.ensureSchema()
        autoPlay = service.guarded({ error = it }) { settings().autoPlayAudio } ?: false
        val p = service.guarded({ error = it }) { learnPrep(preferredDeck) }
        prep = p
        if (handle == null && p?.active != null && summary == null) handle = p.active
    }

    fun act(block: suspend VocabService.() -> Unit) {
        if (busy) return
        busy = true
        scope.launch {
            try {
                service.guarded({ error = it }) { block() }
            } finally {
                busy = false
            }
        }
    }

    val h = handle
    val s = summary
    when {
        s != null -> LearnSummaryView(screen, s, busy, onMore = {
            act {
                val t = today(settings())
                addTodayExtraQuota(t.dayIndex, 5)
                summary = null
                handle = null
                reloadKey++
            }
        })
        h == null -> LearnPrepView(
            screen = screen,
            prep = prep,
            error = error,
            busy = busy,
            onReload = { reloadKey++ },
            onStart = { deck, count, order, batch, mask, columns ->
                act {
                    error = null
                    handle = startLearn(deck.id, count, order, batch, mask, columns)
                }
            },
            onExtra = { delta -> act { addTodayExtraQuota(today(settings()).dayIndex, delta); reloadKey++ } },
        )
        h.state.isFinished -> {
            LaunchedEffect(h.sessionId) {
                summary = service.guarded({ error = it }) { finishLearn(h) }
                handle = null
            }
            VocabPage("学习", screen) { Loading("正在结算…") }
        }
        else -> LearnSessionView(
            screen = screen,
            handle = h,
            error = error,
            busy = busy,
            audio = AudioHooks(
                autoPlay = autoPlay,
                wired = { service.pronunciationAvailable() },
                hasAudio = { service.hasAudio(it) },
                play = { note, tag -> scope.launch { service.requestAudio(note, tag) } },
            ),
            onAction = { block -> act { handle = block() } },
            onAbandon = { act { abandonLearn(h); handle = null; reloadKey++ } },
        )
    }
}

/** 页面与「请求播放发音」输出端口之间的薄胶水：是否自动播放、是否有连线、词条有没有发音、如何发请求。 */
internal class AudioHooks(
    val autoPlay: Boolean,
    val wired: () -> Boolean,
    val hasAudio: (Note) -> Boolean,
    val play: (note: Note, tag: String) -> Unit,
)

@Composable
private fun LearnPrepView(
    screen: PluginScreenContext,
    prep: LearnPrep?,
    error: String?,
    busy: Boolean,
    onReload: () -> Unit,
    onStart: (Deck, Int, LearnOrder, Int, MaskMode, Set<ListColumn>) -> Unit,
    onExtra: (Int) -> Unit,
) {
    VocabPage("学习新词", screen, subtitle = "按每日额度分批学习，先核对词卡，再做列式自测。") {
        Message(error, isError = true)
        if (prep == null) {
            Loading()
            return@VocabPage
        }
        if (prep.decks.isEmpty()) {
            Text("还没有词书。")
            Button(onClick = { screen.go(VocabPlugin.ROUTE_DECKS) }) { Text("去创建词书") }
            return@VocabPage
        }
        var deck by remember(prep) { mutableStateOf(prep.deck ?: prep.decks.first()) }
        var order by remember(prep) { mutableStateOf(prep.order) }
        var batch by remember(prep) { mutableStateOf(prep.batchSize) }
        var mask by remember(prep) { mutableStateOf(prep.mask) }
        var columns by remember(prep) { mutableStateOf(prep.listColumns) }
        val active = prep.active
        if (active != null) {
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("有未完成的学习会话：「${active.deck.name}」还剩 ${active.state.remainingCount} 张", fontWeight = FontWeight.SemiBold)
                    Text("进入本页会自动继续；也可以放弃后重新开始。")
                }
            }
        }
        OptionPicker("词书", prep.decks, deck, { it.name }) {
            deck = it
            screen.go(VocabPlugin.ROUTE_LEARN, mapOf("deck" to it.id.toString()))
        }
        val count = minOf(prep.quotaRemaining, prep.newAvailable)
        Text("今日剩余额度 ${prep.quotaRemaining} 张 · 可学新词 ${prep.newAvailable} 张 · 今日已学 ${prep.learnedToday} 张")
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = { onExtra(5) }, enabled = !busy) { Text("+5") }
            OutlinedButton(onClick = { onExtra(10) }, enabled = !busy) { Text("+10") }
            Hint("临时追加只对今天生效")
        }
        OptionPicker("学习排序", LearnOrder.entries, order, Format::learnOrder) { order = it }
        NumberStepper("批大小", batch, 3, 20) { batch = it }
        OptionPicker("词卡默认遮盖", MaskMode.entries, mask, Format::mask) { mask = it }
        Text("列式自测默认可见列", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            ListColumn.entries.forEach { c ->
                FilterChip(
                    selected = c in columns,
                    onClick = { columns = if (c in columns) (columns - c).ifEmpty { setOf(c) } else columns + c },
                    label = { Text(Format.column(c)) },
                )
            }
        }
        Button(onClick = { onStart(deck, count, order, batch, mask, columns) }, enabled = !busy && count > 0) {
            Text(if (count > 0) "开始学习 $count 张" else "今日额度已用完或没有新词")
        }
        OutlinedButton(onClick = onReload, enabled = !busy) { Text("刷新") }
    }
}

@Composable
private fun LearnSessionView(
    screen: PluginScreenContext,
    handle: LearnSessionHandle,
    error: String?,
    busy: Boolean,
    audio: AudioHooks,
    onAction: (suspend VocabService.() -> LearnSessionHandle) -> Unit,
    onAbandon: () -> Unit,
) {
    var confirmAbandon by remember { mutableStateOf(false) }
    val state = handle.state
    VocabPage("学习 · ${handle.deck.name}", screen, scrollable = true) {
        Message(error, isError = true)
        Text("第 ${state.batchNumber}/${state.batchCount} 批 · 已学会 ${state.graduatedCount}/${state.totalCards}", style = MaterialTheme.typography.bodyMedium)
        when (state.phase) {
            LearnPhase.CARDS -> CardsPhase(screen, handle, busy, audio, onAction)
            LearnPhase.LIST -> ListPhase(handle, busy, audio, onAction)
            LearnPhase.FINISHED -> Loading("正在结算…")
        }
        HorizontalDivider()
        TextButton(onClick = { confirmAbandon = true }, enabled = !busy) { Text("放弃本次会话") }
    }
    if (confirmAbandon) {
        ConfirmDialog(
            title = "放弃学习会话？",
            text = "已学会的 ${state.graduatedCount} 张卡会保留进度，剩余 ${state.remainingCount} 张下次重新开始。",
            confirmLabel = "放弃",
            onConfirm = { confirmAbandon = false; onAbandon() },
            onDismiss = { confirmAbandon = false },
        )
    }
}

@Composable
private fun CardsPhase(
    screen: PluginScreenContext,
    handle: LearnSessionHandle,
    busy: Boolean,
    audio: AudioHooks,
    onAction: (suspend VocabService.() -> LearnSessionHandle) -> Unit,
) {
    val state = handle.state
    val view = handle.currentCard
    val batch = state.currentBatch
    val canPlay = remember(view?.card?.id) { view != null && audio.wired() && audio.hasAudio(view.note) }
    // 自动播放只在单词可见时触发：遮盖单词时播放会泄露自测答案，此时由用户自己点「播放发音」（听音辨词）。
    LaunchedEffect(view?.card?.id, state.maskMode, audio.autoPlay, canPlay) {
        if (audio.autoPlay && canPlay && view != null && !state.maskMode.hides(CardField.WORD)) {
            audio.play(view.note, "learn:${view.card.id}")
        }
    }
    Text("词卡阶段 · ${state.cardIndex + 1}/${batch.size}", style = MaterialTheme.typography.titleMedium)
    Row(modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        MaskMode.entries.forEach { mode ->
            FilterChip(selected = state.maskMode == mode, onClick = { onAction { learnSetMask(handle, mode) } }, label = { Text(Format.mask(mode)) })
        }
    }
    if (view == null) {
        Text("本批没有可展示的卡片。")
        Button(onClick = { onAction { learnFinishCards(handle) } }, enabled = !busy) { Text("继续") }
        return
    }
    val cardId = view.card.id
    var revealed by remember(cardId, state.maskMode) { mutableStateOf(emptySet<CardField>()) }
    val issues = handle.issues[cardId].orEmpty()
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            if (issues.isNotEmpty()) {
                Text("条目待检查：${issues.joinToString("；")}", color = MaterialTheme.colorScheme.tertiary, style = MaterialTheme.typography.bodySmall)
            }
            MaskableField("单词", view.note.word, CardField.WORD, state.maskMode, revealed, large = true) { revealed = revealed + it }
            if (view.note.reading.isNotBlank()) MaskableField("读音", view.note.reading, CardField.READING, state.maskMode, revealed) { revealed = revealed + it }
            MaskableField("释义", view.note.meaning.ifBlank { "（无释义）" }, CardField.MEANING, state.maskMode, revealed) { revealed = revealed + it }
            // 图片与释义同进退：遮盖释义时图片也不显示（图片会泄露释义）
            if (!(state.maskMode.hides(CardField.MEANING) && CardField.MEANING !in revealed)) NoteImage(view.note, screen.pluginId)
            if (view.note.example.isNotBlank()) MaskableField("例句", view.note.example, CardField.EXAMPLE, state.maskMode, revealed) { revealed = revealed + it }
            if (view.note.note.isNotBlank()) Text("备注：${view.note.note}", style = MaterialTheme.typography.bodySmall)
            if (view.note.tagList.isNotEmpty()) Hint("标签：${view.note.tagList.joinToString(" ")}")
        }
    }
    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        OutlinedButton(onClick = { onAction { learnPrevious(handle) } }, enabled = !busy && state.cardIndex > 0) { Text("上一张") }
        Button(onClick = { onAction { learnNext(handle) } }, enabled = !busy) { Text(if (state.isLastCardOfBatch) "本批看完，去自测" else "下一张") }
    }
    Row(modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        if (canPlay) OutlinedButton(onClick = { audio.play(view.note, "learn:$cardId") }) { Text("播放发音") }
        val easy = cardId in state.easyMarked
        FilterChip(selected = easy, onClick = { onAction { learnToggleEasy(handle, cardId) } }, label = { Text(if (easy) "太简单 ✓" else "太简单") })
        FilterChip(selected = view.note.starred, onClick = { onAction { setStarred(view.note.id, !view.note.starred); refreshLearn(handle) } }, label = { Text(if (view.note.starred) "★ 已收藏" else "☆ 收藏") })
        OutlinedButton(onClick = { screen.go(VocabPlugin.ROUTE_NOTE, mapOf("id" to view.note.id.toString())) }, enabled = !busy) { Text("有问题，去编辑") }
        OutlinedButton(onClick = { onAction { learnRemoveCard(handle, cardId, suspendCard = true) } }, enabled = !busy) { Text("暂停此卡") }
    }
    if (issues.isNotEmpty()) Hint("提示：有问题的条目可先编辑再继续；编辑后返回本页会自动刷新内容。")
}

@Composable
private fun MaskableField(
    label: String,
    value: String,
    field: CardField,
    mode: MaskMode,
    revealed: Set<CardField>,
    large: Boolean = false,
    onReveal: (CardField) -> Unit,
) {
    val hidden = mode.hides(field) && field !in revealed
    Column {
        Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (hidden) {
            Text(
                "点按显示",
                modifier = Modifier.fillMaxWidth().clickable { onReveal(field) }.padding(vertical = 8.dp),
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.primary,
            )
        } else {
            Text(value, style = if (large) MaterialTheme.typography.headlineMedium else MaterialTheme.typography.bodyLarge)
        }
    }
}

@Composable
private fun ListPhase(
    handle: LearnSessionHandle,
    busy: Boolean,
    audio: AudioHooks,
    onAction: (suspend VocabService.() -> LearnSessionHandle) -> Unit,
) {
    val state = handle.state
    var revealedRows by remember(state.batchIndex, state.listColumns) { mutableStateOf(emptySet<Long>()) }
    val wired = remember(state.batchIndex) { audio.wired() }
    Text("列式自测 · 本批 ${state.listItems.size} 张", style = MaterialTheme.typography.titleMedium)
    Hint("只看可见列，先想答案再点按揭示；选「认识 / 不认识」。不认识的卡会在本批后再学一轮。")
    if (wired && ListColumn.WORD !in state.listColumns) Hint("听音辨词：单词列已隐藏，点带发音词条的「播放发音」，再判断认不认识。")
    Row(modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        ListColumn.entries.forEach { c ->
            val on = c in state.listColumns
            FilterChip(
                selected = on,
                onClick = { onAction { learnSetListColumns(handle, if (on) (state.listColumns - c).ifEmpty { setOf(c) } else state.listColumns + c) } },
                label = { Text(Format.column(c)) },
            )
        }
        FilterChip(selected = state.shuffleList, onClick = { onAction { learnSetShuffle(handle, !state.shuffleList) } }, label = { Text(if (state.shuffleList) "已打乱" else "原序") })
    }
    state.listItems.forEach { cardId ->
        val view = handle.cards[cardId] ?: return@forEach
        val answered = state.listAnswers[cardId]
        val revealed = cardId in revealedRows
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                ListCell(view, ListColumn.WORD, ListColumn.WORD in state.listColumns || revealed)
                if (view.note.reading.isNotBlank()) ListCell(view, ListColumn.READING, ListColumn.READING in state.listColumns || revealed)
                ListCell(view, ListColumn.MEANING, ListColumn.MEANING in state.listColumns || revealed)
                Row(modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (wired && audio.hasAudio(view.note)) OutlinedButton(onClick = { audio.play(view.note, "learn:$cardId") }) { Text("播放发音") }
                    if (!revealed) OutlinedButton(onClick = { revealedRows = revealedRows + cardId }) { Text("揭示") }
                    FilledTonalButton(onClick = { onAction { learnAnswer(handle, cardId, true) } }, enabled = !busy) { Text(if (answered == true) "认识 ✓" else "认识") }
                    OutlinedButton(onClick = { onAction { learnAnswer(handle, cardId, false) } }, enabled = !busy) { Text(if (answered == false) "不认识 ✓" else "不认识") }
                }
            }
        }
    }
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        OutlinedButton(onClick = { onAction { learnMarkAllKnown(handle) } }, enabled = !busy) { Text("全部认识") }
        Button(onClick = { onAction { learnFinishList(handle) } }, enabled = !busy && state.allListAnswered) { Text("完成本批") }
    }
    if (!state.allListAnswered) Hint("还有 ${state.listItems.count { it !in state.listAnswers }} 行未作答")
}

@Composable
private fun ListCell(view: CardView, column: ListColumn, visible: Boolean) {
    val text = when (column) {
        ListColumn.WORD -> view.note.word
        ListColumn.READING -> view.note.reading
        ListColumn.MEANING -> view.note.meaning
    }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(Format.column(column), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(if (visible) text else "••••••", style = MaterialTheme.typography.bodyLarge)
    }
}

@Composable
private fun LearnSummaryView(screen: PluginScreenContext, summary: LearnSummary, busy: Boolean, onMore: () -> Unit) {
    VocabPage("本次学习完成", screen) {
        KeyValueRow("词书", summary.deck.name)
        KeyValueRow("学会", "${summary.learned} 张")
        KeyValueRow("标记太简单", "${summary.easyCount} 张")
        KeyValueRow("今日难词", "${summary.hardWords.size} 张")
        KeyValueRow("用时", Format.duration(summary.durationMs))
        KeyValueRow("今日剩余额度", "${summary.quotaRemaining} 张")
        if (summary.hardWords.isNotEmpty()) {
            SectionTitle("今日难词")
            summary.hardWords.forEach { v -> Text("• ${v.note.word}  ${v.note.meaning}") }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Button(onClick = onMore, enabled = !busy) { Text("继续学 +5") }
            FilledTonalButton(onClick = { screen.go(VocabPlugin.ROUTE_REVIEW) }) { Text("去复习") }
        }
    }
}
