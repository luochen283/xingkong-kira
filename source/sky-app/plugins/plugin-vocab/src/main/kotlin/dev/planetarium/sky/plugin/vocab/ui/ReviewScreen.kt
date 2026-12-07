package dev.planetarium.sky.plugin.vocab.ui

import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.FilledTonalButton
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
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import dev.planetarium.sky.plugin.vocab.VocabPlugin
import dev.planetarium.sky.plugin.vocab.core.CUSTOM_STUDY_MAX_DAYS
import dev.planetarium.sky.plugin.vocab.core.CUSTOM_STUDY_MAX_PRACTICE
import dev.planetarium.sky.plugin.vocab.core.CustomStudy
import dev.planetarium.sky.plugin.vocab.core.CustomStudyCounts
import dev.planetarium.sky.plugin.vocab.core.CustomStudyDefaults
import dev.planetarium.sky.plugin.vocab.core.PlayPriority
import dev.planetarium.sky.plugin.vocab.core.ReviewPrep
import dev.planetarium.sky.plugin.vocab.core.ReviewSessionHandle
import dev.planetarium.sky.plugin.vocab.core.ReviewSummary
import dev.planetarium.sky.plugin.vocab.core.VocabService
import dev.planetarium.sky.plugin.vocab.core.customStudyCounts
import dev.planetarium.sky.plugin.vocab.core.customStudyDefaults
import dev.planetarium.sky.plugin.vocab.core.finishReview
import dev.planetarium.sky.plugin.vocab.core.refreshReview
import dev.planetarium.sky.plugin.vocab.core.reviewBury
import dev.planetarium.sky.plugin.vocab.core.reviewGrade
import dev.planetarium.sky.plugin.vocab.core.reviewPrep
import dev.planetarium.sky.plugin.vocab.core.reviewShowAnswer
import dev.planetarium.sky.plugin.vocab.core.reviewSuspend
import dev.planetarium.sky.plugin.vocab.core.reviewToggleStar
import dev.planetarium.sky.plugin.vocab.core.reviewUndo
import dev.planetarium.sky.plugin.vocab.core.saveCustomStudyDefaults
import dev.planetarium.sky.plugin.vocab.core.startReview
import dev.planetarium.sky.plugin.vocab.data.Deck
import dev.planetarium.sky.plugin.vocab.data.Note
import dev.planetarium.sky.plugin.vocab.data.VocabSchema
import dev.planetarium.sky.plugin.vocab.fsrs.FsrsRating
import dev.planetarium.sky.plugin.vocab.session.ReviewGestures
import dev.planetarium.sky.plugin.vocab.session.ReviewMode
import dev.planetarium.sky.plugin.vocab.session.SpellingCheck
import dev.planetarium.sky.pluginapi.PluginScreenContext
import kotlinx.coroutines.launch

/** 滑动评分的最小位移（dp）；短于它的拖动当作没有发生，避免滚动页面时误评分。 */
private val SWIPE_THRESHOLD = 72.dp

/**
 * 复习页（计划第 5 节）：准备 → 正面 → 显示答案 → 四按钮评分（标注预计间隔）→ 结束页。
 * 准备页下方是「自定义学习」（第 5.6 节）：提前复习 / 遗忘回顾（真实复习）、随机抽查（只练不记）。
 */
@Composable
internal fun ReviewScreen(screen: PluginScreenContext, service: VocabService) {
    val scope = rememberCoroutineScope()
    var prep by remember { mutableStateOf<ReviewPrep?>(null) }
    var handle by remember { mutableStateOf<ReviewSessionHandle?>(null) }
    var summary by remember { mutableStateOf<ReviewSummary?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var reloadKey by remember { mutableStateOf(0) }
    var selectedDeckId by remember { mutableStateOf(screen.params["deck"]?.toLongOrNull()) }
    var autoPlay by remember { mutableStateOf(false) }
    var gestures by remember { mutableStateOf(false) }
    var volumeKeys by remember { mutableStateOf(false) }
    var typing by remember { mutableStateOf(false) }
    var dictation by remember { mutableStateOf(false) }
    var defaults by remember { mutableStateOf<CustomStudyDefaults?>(null) }
    var counts by remember { mutableStateOf<CustomStudyCounts?>(null) }
    var tags by remember { mutableStateOf<List<String>>(emptyList()) }

    LaunchedEffect(service, reloadKey, selectedDeckId) {
        service.ensureSchema()
        val cfg = service.guarded({ error = it }) { settings() }
        autoPlay = cfg?.autoPlayAudio ?: false
        gestures = cfg?.gestureGrading ?: false
        volumeKeys = cfg?.volumeKeyGrading ?: false
        typing = cfg?.typingMode ?: false
        dictation = cfg?.typingDictation ?: false
        if (defaults == null) defaults = service.guarded({ error = it }) { customStudyDefaults() } ?: CustomStudyDefaults()
        tags = service.guarded({ error = it }) { tagCounts(selectedDeckId).keys.take(40) } ?: emptyList()
        val p = service.guarded({ error = it }) { reviewPrep(selectedDeckId) }
        prep = p
        if (handle == null && p?.active != null && summary == null) handle = p.active
    }
    val d = defaults
    LaunchedEffect(service, reloadKey, selectedDeckId, d) {
        if (d != null) counts = service.guarded({ error = it }) { customStudyCounts(selectedDeckId, d) }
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
        s != null -> ReviewSummaryView(screen, s)
        h == null -> ReviewPrepView(
            screen = screen,
            prep = prep,
            selectedDeckId = selectedDeckId,
            error = error,
            busy = busy,
            defaults = d ?: CustomStudyDefaults(),
            counts = counts,
            tags = tags,
            onDefaults = { defaults = it },
            onSelectDeck = { selectedDeckId = it },
            typing = typing,
            dictation = dictation,
            onTyping = { on -> act { saveSettings(settings().copy(typingMode = on)); typing = on } },
            onDictation = { on -> act { saveSettings(settings().copy(typingDictation = on)); dictation = on } },
            onStart = { act { error = null; handle = startReview(selectedDeckId) } },
            onStartCustom = { custom -> act { error = null; d?.let { saveCustomStudyDefaults(it) }; handle = startReview(selectedDeckId, custom) } },
            onReload = { reloadKey++ },
        )
        h.isFinished -> {
            LaunchedEffect(h.sessionId) {
                summary = service.guarded({ error = it }) { finishReview(h) }
                handle = null
            }
            VocabPage("复习", screen) { Loading("正在结算…") }
        }
        else -> ReviewSessionView(
            screen = screen,
            handle = h,
            error = error,
            busy = busy,
            autoPlay = autoPlay,
            gestures = gestures,
            volumeKeys = volumeKeys,
            typing = typing,
            dictation = dictation,
            audioWired = { service.pronunciationAvailable() },
            hasAudio = { service.hasAudio(it) },
            onPlay = { note, tag, priority -> scope.launch { service.requestAudio(note, tag, priority) } },
            onAction = { block -> act { handle = block() } },
            onFinish = { act { summary = finishReview(h); handle = null } },
        )
    }
}

@Composable
private fun ReviewPrepView(
    screen: PluginScreenContext,
    prep: ReviewPrep?,
    selectedDeckId: Long?,
    error: String?,
    busy: Boolean,
    defaults: CustomStudyDefaults,
    counts: CustomStudyCounts?,
    tags: List<String>,
    onDefaults: (CustomStudyDefaults) -> Unit,
    onSelectDeck: (Long?) -> Unit,
    typing: Boolean,
    dictation: Boolean,
    onTyping: (Boolean) -> Unit,
    onDictation: (Boolean) -> Unit,
    onStart: () -> Unit,
    onStartCustom: (CustomStudy) -> Unit,
    onReload: () -> Unit,
) {
    VocabPage("复习", screen, subtitle = "按 FSRS 记忆曲线复习到期词卡；重来的卡会在本次会话稍后重现。") {
        Message(error, isError = true)
        if (prep == null) {
            Loading()
            return@VocabPage
        }
        val active = prep.active
        if (active != null) {
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Text("有未完成的${modeName(active.mode)}会话，剩余 ${active.state.remaining} 张，进入本页会自动继续。")
                }
            }
        }
        val options: List<Deck?> = listOf<Deck?>(null) + prep.decks
        val selected = prep.decks.firstOrNull { it.id == selectedDeckId }
        OptionPicker("范围", options, selected, { it?.name ?: "全部词书" }) { onSelectDeck(it?.id) }
        Text("现在到期 ${prep.dueNow} 张" + if (prep.truncatedByLimit > 0) "（另有 ${prep.truncatedByLimit} 张因每日上限推迟到明天）" else "")
        Button(onClick = onStart, enabled = !busy && prep.dueNow > 0) { Text(if (prep.dueNow > 0) "开始复习" else "没有到期的卡片") }
        OutlinedButton(onClick = onReload, enabled = !busy) { Text("刷新") }

        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                LabeledSwitch("拼写模式：看释义写单词", typing, hint = "本次与自定义学习都生效；核对拼写后再评分，评分仍记在原卡片上。大小写与首尾空格不计", enabled = !busy) { onTyping(it) }
                LabeledSwitch("听写：有发音时只听不看释义", dictation, hint = "需要词条带发音文件并连到语音播放插件；没有发音的词条仍显示释义", enabled = !busy && typing) { onDictation(it) }
            }
        }

        HorizontalDivider()
        SectionTitle("自定义学习")
        Hint("提前复习与遗忘回顾是真实复习（会更新排程，不受每日上限约束）；随机抽查只练不记，不影响排程。")
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                NumberStepper("提前复习：未来几天内到期", defaults.aheadDays, 1, CUSTOM_STUDY_MAX_DAYS) { onDefaults(defaults.copy(aheadDays = it)) }
                val ahead = counts?.aheadDue
                Button(
                    onClick = { onStartCustom(CustomStudy.Ahead(defaults.aheadDays)) },
                    enabled = !busy && (ahead ?: 0) > 0,
                    modifier = Modifier.fillMaxWidth(),
                ) { Text(if (ahead == null) "提前复习" else "提前复习（$ahead 张）") }
            }
        }
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                NumberStepper("遗忘回顾：最近几天评过「重来」", defaults.forgottenDays, 1, CUSTOM_STUDY_MAX_DAYS) { onDefaults(defaults.copy(forgottenDays = it)) }
                val forgotten = counts?.forgotten
                Button(
                    onClick = { onStartCustom(CustomStudy.Forgotten(defaults.forgottenDays)) },
                    enabled = !busy && (forgotten ?: 0) > 0,
                    modifier = Modifier.fillMaxWidth(),
                ) { Text(if (forgotten == null) "遗忘回顾" else "遗忘回顾（$forgotten 张）") }
            }
        }
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                NumberStepper("随机抽查：张数", defaults.practiceCount, 5, CUSTOM_STUDY_MAX_PRACTICE, step = 5) { onDefaults(defaults.copy(practiceCount = it)) }
                LabeledSwitch("只抽收藏的词条", defaults.starredOnly) { onDefaults(defaults.copy(starredOnly = it)) }
                if (tags.isNotEmpty() || defaults.practiceTag != null) {
                    val tagOptions: List<String?> = listOf<String?>(null) + (tags + listOfNotNull(defaults.practiceTag)).distinct()
                    OptionPicker("只抽某个标签", tagOptions, defaults.practiceTag, { it ?: "全部标签" }) { onDefaults(defaults.copy(practiceTag = it)) }
                }
                val pool = counts?.practicePool
                Button(
                    onClick = { onStartCustom(CustomStudy.Practice(defaults.practiceCount, defaults.starredOnly, defaults.practiceTag)) },
                    enabled = !busy && (pool ?: 0) > 0,
                    modifier = Modifier.fillMaxWidth(),
                ) { Text(if (pool == null) "随机抽查" else "随机抽查（从 $pool 张中抽 ${minOf(pool, defaults.practiceCount)} 张）") }
                Hint("答错的卡会在本轮稍后再出现，直到答对；不记录评分。")
            }
        }
    }
}

@Composable
private fun ReviewSessionView(
    screen: PluginScreenContext,
    handle: ReviewSessionHandle,
    error: String?,
    busy: Boolean,
    autoPlay: Boolean,
    gestures: Boolean,
    volumeKeys: Boolean,
    typing: Boolean,
    dictation: Boolean,
    audioWired: () -> Boolean,
    hasAudio: (Note) -> Boolean,
    onPlay: (note: Note, tag: String, priority: PlayPriority) -> Unit,
    onAction: (suspend VocabService.() -> ReviewSessionHandle) -> Unit,
    onFinish: () -> Unit,
) {
    val state = handle.state
    val view = handle.current
    val practice = state.isPractice
    var shownAt by remember(view?.card?.id) { mutableStateOf(System.currentTimeMillis()) }
    var confirmFinish by remember { mutableStateOf(false) }
    val canPlay = remember(view?.card?.id) { view != null && audioWired() && hasAudio(view.note) }
    // 拼写模式：每张卡自己的输入与核对结果（翻面即核对；不落库，进程被杀只丢这一张的输入）
    var typed by remember(view?.card?.id) { mutableStateOf("") }
    var checked by remember(view?.card?.id) { mutableStateOf<SpellingCheck.Result?>(null) }
    /** 听写：拼写模式 + 开了听写 + 这张能播发音 → 正面只给声音不给释义。 */
    val listening = typing && dictation && canPlay

    /** 显示答案的唯一入口：拼写模式下先核对（空输入也算核对，结果为"全部漏掉"）。 */
    fun reveal(note: Note) {
        if (typing) checked = SpellingCheck.compare(note.word, typed)
        onAction { reviewShowAnswer(handle) }
    }

    // 手势 / 音量键 → 纯映射（ReviewGestures）→ 与按钮完全相同的用例调用
    fun perform(action: ReviewGestures.Action?) {
        if (action == null || busy || view == null) return
        when (action) {
            ReviewGestures.Action.ShowAnswer -> reveal(view.note)
            is ReviewGestures.Action.Grade -> onAction {
                reviewGrade(handle, action.rating, durationMs = (System.currentTimeMillis() - shownAt).coerceIn(0L, 10 * 60_000L))
            }
        }
    }
    val answerShown = state.answerShown
    val cardGestures = if (!gestures) Modifier else Modifier
        .pointerInput(answerShown, practice, busy) {
            detectTapGestures(onTap = { perform(ReviewGestures.onTap(answerShown)) })
        }
        .pointerInput(answerShown, practice, busy) {
            val threshold = SWIPE_THRESHOLD.toPx()
            var dx = 0f
            var dy = 0f
            detectDragGestures(
                onDragStart = { dx = 0f; dy = 0f },
                onDragEnd = { perform(ReviewGestures.onSwipe(dx, dy, threshold, answerShown, practice)) },
                onDragCancel = { dx = 0f; dy = 0f },
            ) { change, drag ->
                dx += drag.x
                dy += drag.y
                change.consume()
            }
        }
    val focusRequester = remember { FocusRequester() }
    val keyHandler = if (!volumeKeys) Modifier else Modifier
        .focusRequester(focusRequester)
        .focusable()
        .onPreviewKeyEvent { event ->
            val up = event.key == Key.VolumeUp
            if (!up && event.key != Key.VolumeDown) return@onPreviewKeyEvent false
            if (event.type == KeyEventType.KeyDown) perform(ReviewGestures.onVolumeKey(up, answerShown))
            true // 按下与抬起都吃掉，复习页内不再调节音量
        }
    // 拼写模式下输入框持有焦点；外层 onPreviewKeyEvent 仍先于输入框收到音量键，所以不抢焦点
    LaunchedEffect(volumeKeys, typing, view?.card?.id) { if (volumeKeys && !typing) focusRequester.requestFocus() }
    // 自动播放发音：正面是单词的卡在翻到这张时播；反向卡（正面是释义）在显示答案后播，避免用声音泄露答案。
    // 拼写模式：答案是单词 → 只有「听写」才在正面播，否则显示答案后播。
    LaunchedEffect(view?.card?.id, state.answerShown, autoPlay, canPlay, listening) {
        if (!autoPlay || !canPlay || view == null) return@LaunchedEffect
        val playOnFront = if (typing) listening else view.card.direction != VocabSchema.Direction.REVERSE
        if (playOnFront == !state.answerShown) onPlay(view.note, "review:${view.card.id}", PlayPriority.INTERRUPT)
    }
    Box(modifier = keyHandler) {
    VocabPage(modeTitle(handle) + (handle.deck?.let { " · ${it.name}" } ?: ""), screen) {
        Message(error, isError = true)
        if (practice) Hint("只练不记：不改变排程，答错的卡稍后再来。")
        val stepping = if (state.steppingCount > 0) "（阶梯 ${state.steppingCount}）" else ""
        Text("剩余 ${state.remaining} 张$stepping · 已${if (practice) "作答" else "复习"} ${state.gradedCount}", style = MaterialTheme.typography.bodyMedium)
        if (view == null) {
            Loading()
            return@VocabPage
        }
        val note = view.note
        Card(modifier = Modifier.fillMaxWidth().then(cardGestures)) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Hint(Format.direction(view.card.direction) + " · " + Format.queue(view.card.queue) + (handle.retrievability?.let { " · 可提取性 ${Format.percent(it)}" } ?: "") + if (typing) " · 拼写" else "")
                // 图片跟着释义走：反向卡（正面是释义）正面就显示；其余方向在显示答案后显示，避免用图片泄露答案
                val imageOnFront = view.card.direction == VocabSchema.Direction.REVERSE || (typing && !listening)
                val result = checked
                when {
                    // 拼写模式正面：释义（或只给发音）+ 挖空例句 + 输入框；不显示单词与读音
                    typing && !state.answerShown -> {
                        if (listening) Text("听发音，写出单词", style = MaterialTheme.typography.headlineSmall)
                        else Text(note.meaning.ifBlank { "（无释义）" }, style = MaterialTheme.typography.headlineSmall)
                        if (!listening && note.example.isNotBlank()) Text("例句：${SpellingCheck.blankOut(note.example, note.word)}")
                        if (imageOnFront) NoteImage(note, screen.pluginId)
                    }
                    // 拼写模式背面：完整答案 + 核对结果
                    typing -> {
                        Text(note.word, style = MaterialTheme.typography.headlineMedium)
                        if (note.reading.isNotBlank()) Text(note.reading, style = MaterialTheme.typography.bodyLarge)
                        Text(note.meaning.ifBlank { "（无释义）" }, style = MaterialTheme.typography.bodyLarge)
                        if (result != null) SpellingResultView(result, practice)
                    }
                    else -> when (view.card.direction) {
                    VocabSchema.Direction.REVERSE -> {
                        Text(note.meaning.ifBlank { "（无释义）" }, style = MaterialTheme.typography.headlineSmall)
                        if (imageOnFront) NoteImage(note, screen.pluginId)
                        if (state.answerShown) {
                            Text(note.word, style = MaterialTheme.typography.headlineMedium)
                            if (note.reading.isNotBlank()) Text(note.reading, style = MaterialTheme.typography.bodyLarge)
                        }
                    }
                    VocabSchema.Direction.READING -> {
                        Text(note.reading.ifBlank { note.word }, style = MaterialTheme.typography.headlineSmall)
                        if (state.answerShown) {
                            Text(note.word, style = MaterialTheme.typography.headlineMedium)
                            Text(note.meaning, style = MaterialTheme.typography.bodyLarge)
                        }
                    }
                    else -> {
                        Text(note.word, style = MaterialTheme.typography.headlineMedium)
                        if (note.reading.isNotBlank() && state.answerShown) Text(note.reading, style = MaterialTheme.typography.bodyLarge)
                        if (state.answerShown) Text(note.meaning.ifBlank { "（无释义）" }, style = MaterialTheme.typography.bodyLarge)
                    }
                }
                }
                if (state.answerShown && !imageOnFront) NoteImage(note, screen.pluginId)
                if (state.answerShown) {
                    if (note.example.isNotBlank()) Text("例句：${note.example}")
                    if (note.note.isNotBlank()) Text("备注：${note.note}", style = MaterialTheme.typography.bodySmall)
                }
            }
        }
        if (gestures) Hint(ReviewGestures.swipeHint(practice))
        if (volumeKeys) Hint(ReviewGestures.VOLUME_HINT)
        if (canPlay) {
            OutlinedButton(onClick = { onPlay(note, "review:${view.card.id}", PlayPriority.INTERRUPT) }) { Text("播放发音") }
        }
        if (!state.answerShown && typing) {
            OutlinedTextField(
                value = typed,
                onValueChange = { typed = it },
                label = { Text(if (listening) "听到的单词" else "拼写") },
                singleLine = true,
                enabled = !busy,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = { if (!busy) reveal(note) }),
                modifier = Modifier.fillMaxWidth(),
            )
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = { reveal(note) }, enabled = !busy, modifier = Modifier.weight(1f)) { Text("核对") }
                OutlinedButton(onClick = { typed = ""; reveal(note) }, enabled = !busy, modifier = Modifier.weight(1f)) { Text("不会，看答案") }
            }
        } else if (!state.answerShown) {
            Button(onClick = { reveal(note) }, enabled = !busy, modifier = Modifier.fillMaxWidth()) { Text("显示答案") }
        } else if (practice) {
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilledTonalButton(
                    onClick = { onAction { reviewGrade(handle, FsrsRating.AGAIN, durationMs = (System.currentTimeMillis() - shownAt).coerceIn(0L, 10 * 60_000L)) } },
                    enabled = !busy,
                    modifier = Modifier.weight(1f),
                ) { Text("不认识") }
                Button(
                    onClick = { onAction { reviewGrade(handle, FsrsRating.GOOD, durationMs = (System.currentTimeMillis() - shownAt).coerceIn(0L, 10 * 60_000L)) } },
                    enabled = !busy,
                    modifier = Modifier.weight(1f),
                ) { Text("认识") }
            }
        } else {
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FsrsRating.entries.forEach { rating ->
                    val interval = handle.preview[rating]?.let { Format.interval(it) } ?: ""
                    val label = "${Format.rating(rating)}\n$interval"
                    val click = { onAction { reviewGrade(handle, rating, durationMs = (System.currentTimeMillis() - shownAt).coerceIn(0L, 10 * 60_000L)) } }
                    if (rating == FsrsRating.GOOD) {
                        Button(onClick = click, enabled = !busy, modifier = Modifier.weight(1f)) { Text(label) }
                    } else {
                        FilledTonalButton(onClick = click, enabled = !busy, modifier = Modifier.weight(1f)) { Text(label) }
                    }
                }
            }
        }
        Row(modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = { onAction { reviewUndo(handle) } }, enabled = !busy && state.canUndo) { Text("撤销") }
            if (!practice) {
                OutlinedButton(onClick = { onAction { reviewBury(handle) } }, enabled = !busy) { Text("搁置到明天") }
                OutlinedButton(onClick = { onAction { reviewSuspend(handle) } }, enabled = !busy) { Text("暂停") }
            }
            OutlinedButton(onClick = { onAction { reviewToggleStar(handle) } }, enabled = !busy) { Text(if (note.starred) "★" else "☆") }
            OutlinedButton(onClick = { screen.go(VocabPlugin.ROUTE_NOTE, mapOf("id" to note.id.toString())) }, enabled = !busy) { Text("编辑词条") }
            OutlinedButton(onClick = { screen.go(VocabPlugin.ROUTE_CARD_INFO, mapOf("id" to view.card.id.toString())) }, enabled = !busy) { Text("卡片信息") }
            OutlinedButton(onClick = { onAction { refreshReview(handle) } }, enabled = !busy) { Text("刷新") }
        }
        HorizontalDivider()
        TextButton(onClick = { confirmFinish = true }, enabled = !busy) { Text(if (practice) "结束抽查" else "结束本次复习") }
    }
    }
    if (confirmFinish) {
        ConfirmDialog(
            title = if (practice) "结束抽查？" else "结束复习？",
            text = if (practice) "抽查不保存进度；剩余 ${state.remaining} 张下次重新抽。" else "已评分的卡片会保留；剩余 ${state.remaining} 张下次继续。",
            confirmLabel = "结束",
            onConfirm = { confirmFinish = false; onFinish() },
            onDismiss = { confirmFinish = false },
        )
    }
    LaunchedEffect(view?.card?.id, state.answerShown) { if (!state.answerShown) shownAt = System.currentTimeMillis() }
}

/** 拼写核对结果：正确 / 有误 + 带标记的正确答案（下划线 = 漏掉，删除线 = 多打）。只用主题色与文字装饰，不假设颜色。 */
@Composable
private fun SpellingResultView(result: SpellingCheck.Result, practice: Boolean) {
    val okColor = MaterialTheme.colorScheme.primary
    val errColor = MaterialTheme.colorScheme.error
    if (result.correct) {
        Text("拼写正确 ✓", color = okColor, style = MaterialTheme.typography.titleMedium)
        return
    }
    Text("拼写有误 ✗" + if (practice) "（建议「不认识」）" else "（建议「重来」）", color = errColor, style = MaterialTheme.typography.titleMedium)
    val marked = buildAnnotatedString {
        result.segments.forEach { seg ->
            when (seg.kind) {
                SpellingCheck.Kind.OK -> append(seg.text)
                SpellingCheck.Kind.MISSING -> withStyle(SpanStyle(color = errColor, fontWeight = FontWeight.Bold, textDecoration = TextDecoration.Underline)) { append(seg.text) }
                SpellingCheck.Kind.EXTRA -> withStyle(SpanStyle(color = errColor, textDecoration = TextDecoration.LineThrough)) { append(seg.text) }
            }
        }
    }
    Text(marked, style = MaterialTheme.typography.headlineSmall)
    Hint("下划线 = 漏掉的字母，删除线 = 多打的字母。你的输入：「${result.typed.ifEmpty { "（空）" }}」")
}

@Composable
private fun ReviewSummaryView(screen: PluginScreenContext, summary: ReviewSummary) {
    if (summary.mode == ReviewMode.PRACTICE) {
        VocabPage("本次抽查完成", screen) {
            KeyValueRow("抽查", "${summary.cards} 张")
            KeyValueRow("作答", "${summary.reviewed} 次")
            KeyValueRow("答错", "${summary.againCount} 次")
            KeyValueRow("平均用时", if (summary.reviewed > 0) Format.duration(summary.durationMs / summary.reviewed) else "—")
            Hint("抽查不改变排程，也不计入连续天数。")
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Button(onClick = { screen.go(VocabPlugin.ROUTE_REVIEW) }) { Text("再来一轮") }
                FilledTonalButton(onClick = { screen.go(VocabPlugin.ROUTE_STATS) }) { Text("看统计") }
            }
        }
        return
    }
    VocabPage("本次复习完成", screen) {
        if (summary.mode != ReviewMode.NORMAL) KeyValueRow("方式", modeName(summary.mode))
        KeyValueRow("复习", "${summary.reviewed} 张")
        KeyValueRow("重来比例", if (summary.reviewed > 0) Format.percent(summary.againCount.toDouble() / summary.reviewed) else "—")
        KeyValueRow("平均用时", if (summary.reviewed > 0) Format.duration(summary.durationMs / summary.reviewed) else "—")
        KeyValueRow("明日预计到期", "${summary.dueTomorrow} 张")
        if (summary.truncated > 0) KeyValueRow("因上限推迟", "${summary.truncated} 张")
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Button(onClick = { screen.go(VocabPlugin.ROUTE_LEARN) }) { Text("去学习") }
            FilledTonalButton(onClick = { screen.go(VocabPlugin.ROUTE_STATS) }) { Text("看统计") }
        }
    }
}

private fun modeName(mode: ReviewMode): String = when (mode) {
    ReviewMode.NORMAL -> "复习"
    ReviewMode.AHEAD -> "提前复习"
    ReviewMode.FORGOTTEN -> "遗忘回顾"
    ReviewMode.PRACTICE -> "随机抽查"
}

private fun modeTitle(h: ReviewSessionHandle): String = when (h.mode) {
    ReviewMode.NORMAL -> "复习"
    ReviewMode.AHEAD -> "提前复习 · ${h.state.modeParam} 天内"
    ReviewMode.FORGOTTEN -> "遗忘回顾 · 最近 ${h.state.modeParam} 天"
    ReviewMode.PRACTICE -> "随机抽查"
}
