package dev.planetarium.sky.plugin.vocab.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import dev.planetarium.sky.plugin.vocab.VocabPlugin
import dev.planetarium.sky.plugin.vocab.core.CardInfo
import dev.planetarium.sky.plugin.vocab.core.StatsSnapshot
import dev.planetarium.sky.plugin.vocab.core.StudyCalendar
import dev.planetarium.sky.plugin.vocab.core.VocabService
import dev.planetarium.sky.plugin.vocab.core.cardInfo
import dev.planetarium.sky.plugin.vocab.core.exportRevlogCsv
import dev.planetarium.sky.plugin.vocab.core.stats
import dev.planetarium.sky.plugin.vocab.fsrs.FsrsRating
import dev.planetarium.sky.plugin.vocab.session.CardQueue
import dev.planetarium.sky.pluginapi.PluginScreenContext
import kotlinx.coroutines.launch

/** 统计页（附录 A）：今日 / 预测 / 保留率 / 各词书进度 / 难词清单 / 导出复习日志。 */
@Composable
internal fun StatsScreen(screen: PluginScreenContext, service: VocabService) {
    val scope = rememberCoroutineScope()
    var data by remember { mutableStateOf<StatsSnapshot?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var message by remember { mutableStateOf<String?>(null) }
    var reloadKey by remember { mutableStateOf(0) }

    LaunchedEffect(service, reloadKey) {
        service.ensureSchema()
        data = service.guarded({ error = it }) { stats() }
    }

    VocabPage("统计", screen) {
        Message(error, isError = true)
        Message(message)
        val s = data
        if (s == null) {
            if (error == null) Loading()
            return@VocabPage
        }
        SectionTitle("今日")
        KeyValueRow("学会新词", "${s.today.learnedToday} 张（剩余额度 ${s.today.quotaRemaining}）")
        KeyValueRow("复习", "${s.today.reviewedToday} 张")
        KeyValueRow("重来比例", Format.percent(s.todayAgainRate))
        KeyValueRow("用时", Format.duration(s.todayDurationMs))
        KeyValueRow("连续学习", "${s.today.streakDays} 天")
        KeyValueRow("现在可复习", "${s.today.dueNow} 张")

        SectionTitle("学习日历（近 ${StudyCalendar.WEEKS} 周）")
        StudyHeatmap(s.calendar, s.today.dayIndex)
        Hint(
            "学习 ${s.calendarActiveDays} 天 · 学习 + 复习共 ${s.calendarTotal} 次 · 最多一天 ${s.calendar.values.maxOrNull() ?: 0} 次" +
                "（按日界切分；每列一周，从上到下是周一到周日；带框的是今天）",
        )

        SectionTitle("未来 7 天到期")
        val max7 = (s.forecast7.maxOrNull() ?: 0).coerceAtLeast(1)
        s.forecast7.forEachIndexed { i, n ->
            Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(if (i == 0) "明天" else "+${i + 1} 天", modifier = Modifier.width(56.dp), style = MaterialTheme.typography.bodySmall)
                LinearProgressIndicator(progress = { n.toFloat() / max7 }, modifier = Modifier.weight(1f))
                Text(n.toString(), modifier = Modifier.width(36.dp), style = MaterialTheme.typography.bodySmall)
            }
        }

        SectionTitle("未来 30 天到期")
        DueCurve(s.forecast30)
        val total30 = s.forecast30.sum()
        Hint(
            "30 天内合计 $total30 张，日均 ${Format.oneDecimal(total30 / 30.0)} 张，最多一天 ${s.forecast30.maxOrNull() ?: 0} 张；" +
                "第 8–14 天 ${s.forecast30.drop(7).take(7).sum()} 张 · 第 15–30 天 ${s.forecast30.drop(14).sum()} 张（明天的数字含已过期卡）",
        )

        SectionTitle("近 30 天")
        KeyValueRow("复习次数", "${s.reviews30}")
        KeyValueRow("回忆率", Format.percent(s.retention30))

        SectionTitle("各词书进度")
        if (s.decks.isEmpty()) Text("还没有词书。")
        s.decks.forEach { d ->
            val c = d.counts
            val totalCards = c.newCards + c.learning + c.review + c.suspended + c.buried
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(d.deck.name, style = MaterialTheme.typography.bodyLarge)
                LinearProgressIndicator(progress = { if (totalCards == 0) 0f else (c.review + c.learning).toFloat() / totalCards }, modifier = Modifier.fillMaxWidth())
                Hint("新卡 ${c.newCards} · 学习中 ${c.learning} · 复习 ${c.review} · 暂停 ${c.suspended} · 待复习 ${c.dueNow}")
                val r = s.deckRetention30[d.deck.id]
                Hint(
                    if (r == null || r.reviews == 0) "近 30 天没有复习 · 目标保留率 ${Format.percent(r?.target)}"
                    else "近 30 天回忆率 ${Format.percent(r.ratio)}（${r.reviews} 次）· 目标保留率 ${Format.percent(r.target)}",
                )
            }
        }
        KeyValueRow("合计", "词条 ${s.totals.notes} · 卡片 ${s.totals.newCards + s.totals.learning + s.totals.review + s.totals.suspended + s.totals.buried}")

        if (s.leeches.isNotEmpty()) {
            SectionTitle("难词（${s.leeches.size}）")
            s.leeches.forEach { v ->
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    Text("${v.note.word}  遗忘 ${v.card.lapses} 次" + if (v.card.queue == CardQueue.SUSPENDED) "（已暂停）" else "")
                    TextButton(onClick = { screen.go(VocabPlugin.ROUTE_CARD_INFO, mapOf("id" to v.card.id.toString())) }) { Text("详情") }
                }
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = {
                scope.launch {
                    val r = service.guarded({ error = it }) { exportRevlogCsv() }
                    if (r != null) message = if (r.copiedToClipboard) "复习日志已复制到剪贴板（${Format.kb(r.bytes)}），可用 fsrs-optimizer 优化参数。" else "日志超过 1 MB，已留档 exports/${r.fileName}，未复制。"
                }
            }) { Text("导出复习日志（优化器格式）") }
            OutlinedButton(onClick = { reloadKey++ }) { Text("刷新") }
        }
    }
}

/** 热力图一格的底色：空 = 透明（未来）、0 = 表面变体色、1–4 档 = 主色由浅到深。不假设具体颜色，只用主题色与透明度。 */
@Composable
private fun heatColor(level: Int): Color = when {
    level < 0 -> Color.Transparent
    level == 0 -> MaterialTheme.colorScheme.surfaceVariant
    else -> MaterialTheme.colorScheme.primary.copy(alpha = 0.25f + 0.25f * (level - 1))
}

/** 学习日历热力图：列 = 周（最后一列是本周），行 = 周一到周日；今天带框；下方图例。窄屏放不下时可横向滚动。 */
@Composable
private fun StudyHeatmap(counts: Map<Long, Int>, todayDay: Long) {
    val grid = StudyCalendar.grid(counts, todayDay)
    val max = counts.values.maxOrNull() ?: 0
    val cell = 14.dp
    val shape = RoundedCornerShape(2.dp)
    val outline = MaterialTheme.colorScheme.onSurface
    Row(modifier = Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(3.dp)) {
        Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
            listOf("一", "", "三", "", "五", "", "日").forEach { label ->
                Box(modifier = Modifier.size(cell), contentAlignment = Alignment.Center) { Text(label, style = MaterialTheme.typography.labelSmall) }
            }
        }
        grid.forEach { week ->
            Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                week.forEach { day ->
                    val level = if (day == null) -1 else StudyCalendar.level(day.count, max)
                    var modifier = Modifier.size(cell).background(heatColor(level), shape)
                    if (day != null && day.dayIndex == todayDay) modifier = modifier.border(1.dp, outline, shape)
                    Box(modifier = modifier)
                }
            }
        }
    }
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(3.dp)) {
        Text("少", style = MaterialTheme.typography.labelSmall)
        (0..4).forEach { level -> Box(modifier = Modifier.size(cell).background(heatColor(level), shape)) }
        Text("多", style = MaterialTheme.typography.labelSmall)
    }
}

/** 未来 30 天到期柱状图：每天一根柱，高度按当期最大值归一；0 张用表面变体色占位，便于数日子。 */
@Composable
private fun DueCurve(values: List<Int>) {
    val max = (values.maxOrNull() ?: 0).coerceAtLeast(1)
    val bar = MaterialTheme.colorScheme.primary
    val track = MaterialTheme.colorScheme.surfaceVariant
    val shape = RoundedCornerShape(topStart = 2.dp, topEnd = 2.dp)
    Row(modifier = Modifier.fillMaxWidth().height(72.dp), verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(2.dp)) {
        values.forEach { n ->
            val height = 4.dp + 68.dp * (n.toFloat() / max)
            Box(modifier = Modifier.weight(1f).height(height).background(if (n == 0) track else bar, shape))
        }
    }
    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        listOf("明天", "+10 天", "+20 天", "+30 天").forEach { Text(it, style = MaterialTheme.typography.labelSmall) }
    }
}

/** 单卡信息（route `card_info`，params id）：S / D / R、到期、历史。 */
@Composable
internal fun CardInfoScreen(screen: PluginScreenContext, service: VocabService) {
    val cardId = screen.params["id"]?.toLongOrNull()
    val scope = rememberCoroutineScope()
    var info by remember { mutableStateOf<CardInfo?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var reloadKey by remember { mutableStateOf(0) }

    LaunchedEffect(service, cardId, reloadKey) {
        if (cardId == null) {
            error = "缺少卡片参数"
            return@LaunchedEffect
        }
        service.ensureSchema()
        info = service.guarded({ error = it }) { cardInfo(cardId) }
        if (info == null && error == null) error = "卡片不存在或已删除"
    }

    VocabPage("卡片信息", screen) {
        Message(error, isError = true)
        val i = info
        if (i == null) {
            if (error == null) Loading()
            return@VocabPage
        }
        val card = i.view.card
        val nowMs = service.nowMs()
        Text(i.view.note.word, style = MaterialTheme.typography.headlineSmall)
        if (i.view.note.reading.isNotBlank()) Text(i.view.note.reading)
        Text(i.view.note.meaning)
        Hint("词书：${i.view.deckName} · ${Format.direction(card.direction)}")
        SectionTitle("记忆状态")
        KeyValueRow("队列", Format.queue(card.queue) + if (card.leech) " · 难词" else "")
        KeyValueRow("算法状态", Format.state(card.fsrs.state) + (card.fsrs.step?.let { " · 阶梯第 ${it + 1} 步" } ?: ""))
        KeyValueRow("稳定性 S", if (card.fsrs.stability == null) "—" else "${Format.twoDecimal(card.fsrs.stability)} 天")
        KeyValueRow("难度 D", Format.twoDecimal(card.fsrs.difficulty))
        KeyValueRow("可提取性 R", Format.percent(i.retrievability))
        KeyValueRow("到期", if (card.fsrs.isNew) "尚未学习" else Format.due(card.fsrs.dueEpochMs, nowMs))
        KeyValueRow("上次复习", card.fsrs.lastReviewEpochMs?.let { Format.dateTime(it) } ?: "—")
        KeyValueRow("复习 / 遗忘次数", "${card.reps} / ${card.lapses}")
        SectionTitle("下次间隔预览")
        Text(FsrsRating.entries.joinToString("  ") { r -> "${Format.rating(r)} ${i.preview[r]?.let(Format::interval) ?: "—"}" })
        SectionTitle("历史（最近 ${i.logs.size} 条）")
        if (i.logs.isEmpty()) Text("还没有记录。")
        i.logs.forEach { l ->
            Text("${Format.shortDateTime(l.reviewMs)} · ${Format.logKind(l.kind)} · ${Format.ratingValue(l.rating)}" +
                (l.stabilityAfter?.let { " · S ${Format.twoDecimal(it)}" } ?: "") +
                (l.durationMs?.let { " · ${it / 1000} 秒" } ?: ""), style = MaterialTheme.typography.bodySmall)
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (card.queue == CardQueue.SUSPENDED) {
                OutlinedButton(onClick = { scope.launch { service.guarded({ error = it }) { setCardSuspended(card.id, false) }; reloadKey++ } }) { Text("恢复") }
            } else {
                OutlinedButton(onClick = { scope.launch { service.guarded({ error = it }) { setCardSuspended(card.id, true) }; reloadKey++ } }) { Text("暂停") }
            }
            OutlinedButton(onClick = { screen.go(VocabPlugin.ROUTE_NOTE, mapOf("id" to i.view.note.id.toString())) }) { Text("编辑词条") }
        }
    }
}
