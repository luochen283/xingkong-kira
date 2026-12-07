package dev.planetarium.sky.plugin.vocab.verification

import dev.planetarium.sky.plugin.vocab.compat.OptimizerRevlogCsv
import dev.planetarium.sky.plugin.vocab.core.DuplicatePolicy
import dev.planetarium.sky.plugin.vocab.core.ImportMapping
import dev.planetarium.sky.plugin.vocab.core.LearnSessionHandle
import dev.planetarium.sky.plugin.vocab.core.VocabException
import dev.planetarium.sky.plugin.vocab.core.VocabService
import dev.planetarium.sky.plugin.vocab.core.abandonLearn
import dev.planetarium.sky.plugin.vocab.core.cardInfo
import dev.planetarium.sky.plugin.vocab.core.exportAnkiBasic
import dev.planetarium.sky.plugin.vocab.core.exportBackupJson
import dev.planetarium.sky.plugin.vocab.core.exportRevlogCsv
import dev.planetarium.sky.plugin.vocab.core.finishLearn
import dev.planetarium.sky.plugin.vocab.core.finishReview
import dev.planetarium.sky.plugin.vocab.core.importBackupJson
import dev.planetarium.sky.plugin.vocab.core.importParsed
import dev.planetarium.sky.plugin.vocab.core.importText
import dev.planetarium.sky.plugin.vocab.core.learnAnswer
import dev.planetarium.sky.plugin.vocab.core.learnFinishCards
import dev.planetarium.sky.plugin.vocab.core.learnFinishList
import dev.planetarium.sky.plugin.vocab.core.learnMarkAllKnown
import dev.planetarium.sky.plugin.vocab.core.learnNext
import dev.planetarium.sky.plugin.vocab.core.learnPrep
import dev.planetarium.sky.plugin.vocab.core.learnToggleEasy
import dev.planetarium.sky.plugin.vocab.core.parseImport
import dev.planetarium.sky.plugin.vocab.core.rescheduleAllCards
import dev.planetarium.sky.plugin.vocab.core.resumeLearn
import dev.planetarium.sky.plugin.vocab.core.resumeReview
import dev.planetarium.sky.plugin.vocab.core.reviewBury
import dev.planetarium.sky.plugin.vocab.core.reviewGrade
import dev.planetarium.sky.plugin.vocab.core.reviewPrep
import dev.planetarium.sky.plugin.vocab.core.reviewShowAnswer
import dev.planetarium.sky.plugin.vocab.core.reviewSuspend
import dev.planetarium.sky.plugin.vocab.core.reviewUndo
import dev.planetarium.sky.plugin.vocab.core.startLearn
import dev.planetarium.sky.plugin.vocab.core.startReview
import dev.planetarium.sky.plugin.vocab.core.stats
import dev.planetarium.sky.plugin.vocab.core.todayOverview
import dev.planetarium.sky.plugin.vocab.data.NoteDraft
import dev.planetarium.sky.plugin.vocab.data.NoteSort
import dev.planetarium.sky.plugin.vocab.data.VocabKeys
import dev.planetarium.sky.plugin.vocab.data.VocabSchema
import dev.planetarium.sky.plugin.vocab.ext.VocabExtension
import dev.planetarium.sky.plugin.vocab.ext.VocabPorts
import dev.planetarium.sky.plugin.vocab.fsrs.FsrsRating
import dev.planetarium.sky.plugin.vocab.fsrs.FsrsState
import dev.planetarium.sky.plugin.vocab.session.CardQueue
import dev.planetarium.sky.plugin.vocab.session.LearnOrder
import dev.planetarium.sky.plugin.vocab.session.LearnPhase
import dev.planetarium.sky.plugin.vocab.session.ListColumn
import dev.planetarium.sky.plugin.vocab.session.MaskMode
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * 【真实 SQLite 测试】在真实 SQLite 上跑通 V1 的全部业务用例（计划第 11 节 V1 验收项的 JVM 等价物）。
 */
@OptIn(ExperimentalCoroutinesApi::class)
class VocabServiceSqliteTest {

    private val day = 86_400_000L
    private val base = 1_764_300_000_000L // 2025-11-28 03:20 UTC；东八区 11:20，日界 04:00
    private var now = base
    private val zone = 8 * 3_600_000L

    /** 本体 + 拓展区出口（与 VocabPlugin 的装配一致），用于断言端口 / 变量回传。 */
    private fun newService(context: SqlitePluginContext): VocabService = VocabService(
        context,
        clock = { now },
        zoneOffset = { zone },
        events = VocabExtension.events(context),
        pronunciation = VocabExtension.pronunciation(context),
    )

    private suspend fun setup(dispatcher: kotlinx.coroutines.CoroutineDispatcher): Pair<SqlitePluginContext, VocabService> {
        now = base
        val context = SqlitePluginContext.create(dispatcher)
        val service = newService(context)
        service.ensureSchema()
        // 测试用确定性：关闭模糊
        service.saveSettings(service.settings().copy(fuzz = false, batchSize = 4))
        return context to service
    }

    private suspend fun VocabService.seedDeck(name: String, count: Int): Long {
        val deck = createDeck(name)
        repeat(count) { i ->
            createNote(deck.id, NoteDraft(word = "word$i", meaning = "释义$i", reading = "读音$i", example = "例句 $i"))
        }
        return deck.id
    }

    // ------------------------------------------------------------------

    @Test
    fun `deck and note crud keeps cards in sync`() = runTest {
        val (_, service) = setup(UnconfinedTestDispatcher(testScheduler))
        val deck = service.createDeck("日语N2")
        try {
            service.createDeck(" 日语N2 ")
            fail("同名词书应被拒绝")
        } catch (e: VocabException) {
            assertTrue(e.message!!.contains("同名"))
        }
        val note = service.createNote(deck.id, NoteDraft(word = "勉強", reading = "べんきょう", meaning = "学习", tags = "n2, verb"))
        assertTrue(note.guid.startsWith("kira_"))
        assertEquals("n2 verb", note.tags)
        assertEquals(1, service.cardsForNote(note.id).size)
        assertEquals(CardQueue.NEW, service.cardsForNote(note.id).single().queue)

        // 开启反向卡 → 补卡不删卡
        service.updateDeck(deck.copy(cardDirections = listOf("forward", "reverse")))
        assertEquals(listOf("forward", "reverse"), service.cardsForNote(note.id).map { it.direction })
        service.updateDeck(deck.copy(cardDirections = listOf("forward")))
        assertEquals(2, service.cardsForNote(note.id).size)

        val edited = service.updateNote(note.id, NoteDraft(word = "勉強", reading = "べんきょう", meaning = "学习；用功", starred = true))
        assertEquals("学习；用功", edited.meaning)
        assertTrue(edited.starred)
        assertEquals(1, service.countNotes(deck.id, "用功"))
        assertEquals(0, service.countNotes(deck.id, "不存在"))
        assertEquals(listOf("勉強"), service.listNotes(deck.id, null, NoteSort.ALPHABETICAL).map { it.word })

        service.setNoteSuspended(note.id, true)
        assertTrue(service.cardsForNote(note.id).all { it.queue == CardQueue.SUSPENDED })
        service.setNoteSuspended(note.id, false)
        assertTrue(service.cardsForNote(note.id).all { it.queue == CardQueue.NEW })

        val overview = service.deckOverviews().single()
        assertEquals(1, overview.counts.notes)
        assertEquals(2, overview.counts.newCards)

        service.deleteNotes(listOf(note.id))
        assertEquals(0, service.cardsForNote(note.id).size)
        service.deleteDeck(deck.id)
        assertTrue(service.listDecks().isEmpty())
    }

    @Test
    fun `import 1000 tsv rows fast and idempotent`() = runTest {
        val (_, service) = setup(UnconfinedTestDispatcher(testScheduler))
        val deck = service.createDeck("导入测试")
        val text = buildString {
            repeat(1000) { i -> append("word$i\tmeaning $i\treading$i\texample sentence $i\n") }
        }
        val parsed = service.parseImport(text)
        assertEquals(1000, parsed.rows.size)
        assertEquals('\t', parsed.separator)
        val started = System.nanoTime()
        val report = service.importParsed(deck.id, parsed, ImportMapping.forColumns(parsed.regularColumnCount), DuplicatePolicy.SKIP)
        val elapsedMs = (System.nanoTime() - started) / 1_000_000
        assertEquals(1000, report.imported)
        assertEquals(0, report.failed)
        assertTrue("导入 1000 行用时 ${elapsedMs}ms 应 < 3000ms", elapsedMs < 3000)
        assertEquals(1000, service.countNotes(deck.id))

        val again = service.importParsed(deck.id, parsed, ImportMapping.forColumns(4), DuplicatePolicy.SKIP)
        assertEquals(0, again.imported)
        assertEquals(1000, again.skipped)
        assertEquals(1000, service.countNotes(deck.id))

        val update = service.importParsed(deck.id, service.parseImport("word1\t新释义\n"), ImportMapping.forColumns(2), DuplicatePolicy.UPDATE)
        assertEquals(1, update.updated)
        assertEquals("新释义", service.listNotes(deck.id, "word1", NoteSort.MANUAL).first { it.word == "word1" }.meaning)

        // 带 guid 的 Anki 文本：按 guid 更新而不是重复
        val note = service.listNotes(deck.id, "word2", NoteSort.MANUAL).first { it.word == "word2" }
        val ankiText = "#separator:tab\n#html:true\n#guid column:1\n#tags column:4\n${note.guid}\tword2\t释义二<br>例句二\tjlpt\n"
        val byGuid = service.importParsed(deck.id, service.parseImport(ankiText), ImportMapping.forColumns(2), DuplicatePolicy.SKIP)
        assertEquals(1, byGuid.updated)
        val updated = service.getNote(note.id)!!
        assertEquals("释义二\n例句二", updated.meaning)
        assertTrue(updated.tagList.contains("jlpt"))
        assertEquals(1000, service.countNotes(deck.id))
    }

    @Test
    fun `learn session produces first ratings per plan table`() = runTest {
        val (context, service) = setup(UnconfinedTestDispatcher(testScheduler))
        context.fake.pipes.activeWiredPorts.add(VocabPorts.CARD_LEARNED.portId)
        val deckId = service.seedDeck("学习", 10)
        val prep = service.learnPrep(deckId)
        assertEquals(10, prep.newAvailable)
        assertEquals(20, prep.quotaRemaining)

        var h: LearnSessionHandle = service.startLearn(deckId, 10, LearnOrder.DECK_ORDER, 4, MaskMode.NONE, setOf(ListColumn.MEANING))
        assertEquals(3, h.state.batchCount)
        assertEquals(LearnPhase.CARDS, h.state.phase)
        val batch1 = h.state.currentBatch
        assertEquals(4, batch1.size)
        val easyCard = batch1[0]
        val failOnce = batch1[2]
        val failForever = batch1[3]

        h = service.learnToggleEasy(h, easyCard)
        repeat(3) { h = service.learnNext(h) }
        h = service.learnNext(h) // 最后一张 → finishCards
        assertEquals(LearnPhase.LIST, h.state.phase)
        assertEquals(1, h.state.graduatedCount)
        assertEquals(1, context.fake.pipes.emittedPackets.size)

        // 列式自测：第 2 张认识，第 3、4 张不认识
        h = service.learnAnswer(h, batch1[1], true)
        h = service.learnAnswer(h, failOnce, false)
        h = service.learnAnswer(h, failForever, false)
        h = service.learnFinishList(h)
        assertEquals(4, h.state.batchCount) // 补学批插在当前批之后
        assertEquals(listOf(failOnce, failForever), h.state.currentBatch)

        // 补学批：第 3 张通过（Hard），第 4 张继续失败到强制毕业（Again）
        h = service.learnFinishCards(h)
        h = service.learnAnswer(h, failOnce, true)
        h = service.learnAnswer(h, failForever, false)
        h = service.learnFinishList(h)
        var guard = 0
        while (!h.state.isFinished && guard++ < 20) {
            if (h.state.phase == LearnPhase.CARDS) h = service.learnFinishCards(h)
            if (h.state.phase == LearnPhase.LIST) {
                h = if (failForever in h.state.listItems) {
                    service.learnAnswer(h, failForever, false).let { s -> service.learnMarkAllKnownExcept(s, failForever) }
                } else {
                    service.learnMarkAllKnown(h)
                }
                h = service.learnFinishList(h)
            }
        }
        assertTrue(h.state.isFinished)
        assertEquals(10, h.state.graduatedCount)

        val summary = service.finishLearn(h)
        assertEquals(10, summary.learned)
        assertEquals(1, summary.easyCount)
        assertTrue(summary.hardWords.any { it.card.id == failForever })
        assertNull(service.resumeLearn())

        suspend fun lastRating(cardId: Long) = service.repo.logsForCard(cardId, 1).single()
        val sEasy = lastRating(easyCard)
        assertEquals(FsrsRating.EASY.value, sEasy.rating)
        assertEquals(VocabSchema.LogKind.LEARN_SESSION, sEasy.kind)
        assertEquals(8.2956, sEasy.stabilityAfter!!, 1e-9)
        assertEquals(2.3065, lastRating(batch1[1]).stabilityAfter!!, 1e-9)
        val hard = lastRating(failOnce)
        assertEquals(FsrsRating.HARD.value, hard.rating)
        assertEquals(1.2931, hard.stabilityAfter!!, 1e-9)
        val forced = lastRating(failForever)
        assertEquals(FsrsRating.AGAIN.value, forced.rating)
        assertEquals(0.212, forced.stabilityAfter!!, 1e-9)

        val card = service.repo.getCard(easyCard)!!
        assertEquals(CardQueue.REVIEW, card.queue)
        assertEquals(FsrsState.REVIEW, card.fsrs.state)
        assertEquals(now + 8 * day, card.fsrs.dueEpochMs) // I = round(S) = 8 天，fuzz 已关闭
        assertEquals(service.today(service.settings()).dayIndex, card.learnedDay)
        assertEquals(10, service.todayOverview().learnedToday)
        assertEquals(10, service.todayOverview().quotaRemaining)
        assertEquals(1, service.streakDays())
    }

    private suspend fun VocabService.learnMarkAllKnownExcept(h: LearnSessionHandle, except: Long): LearnSessionHandle {
        var s = h
        for (id in h.state.listItems) if (id != except) s = learnAnswer(s, id, true)
        return s
    }

    @Test
    fun `learn session survives process restart`() = runTest {
        val (context, service) = setup(UnconfinedTestDispatcher(testScheduler))
        val deckId = service.seedDeck("恢复", 6)
        var h = service.startLearn(deckId, 6, LearnOrder.RANDOM, 4, MaskMode.MEANING_ONLY, setOf(ListColumn.WORD, ListColumn.MEANING))
        h = service.learnNext(h)
        h = service.learnToggleEasy(h, h.state.currentCardId!!)

        // “杀进程”：新的 Service 实例，只共享数据库与 kv
        val restarted = newService(context)
        val resumed = restarted.resumeLearn()
        assertNotNull(resumed)
        assertEquals(h.state, resumed!!.state)
        assertEquals(h.sessionId, resumed.sessionId)
        assertEquals(6, resumed.cards.size)
        assertEquals(MaskMode.MEANING_ONLY, resumed.state.maskMode)

        restarted.abandonLearn(resumed)
        assertNull(restarted.resumeLearn())
        assertNull(context.fake.kv.getLong(VocabKeys.ACTIVE_LEARN_SESSION))
    }

    @Test
    fun `review flow grade undo again bury suspend and leech`() = runTest {
        val (context, service) = setup(UnconfinedTestDispatcher(testScheduler))
        context.fake.pipes.activeWiredPorts.addAll(listOf(VocabPorts.LEECH_DETECTED.portId, VocabPorts.SESSION_FINISHED.portId, VocabPorts.STREAK_UPDATED.portId))
        val deckId = service.seedDeck("复习", 5)
        var lh = service.startLearn(deckId, 5, LearnOrder.DECK_ORDER, 5, MaskMode.NONE, setOf(ListColumn.MEANING))
        lh = service.learnFinishCards(lh)
        lh = service.learnMarkAllKnown(lh)
        lh = service.learnFinishList(lh)
        service.finishLearn(lh)
        assertEquals(0, service.reviewPrep(deckId).dueNow)

        now += 3 * day
        assertEquals(5, service.reviewPrep(deckId).dueNow)
        var h = service.startReview(deckId)
        assertNotNull(h.current)
        assertEquals(4, h.preview.size)
        assertTrue(h.preview[FsrsRating.EASY]!! > h.preview[FsrsRating.GOOD]!!)
        assertTrue(h.retrievability!! in 0.0..1.0)
        h = service.reviewShowAnswer(h)
        assertTrue(h.state.answerShown)

        val firstId = h.current!!.card.id
        val before = service.repo.getCard(firstId)!!
        h = service.reviewGrade(h, FsrsRating.GOOD, durationMs = 4200)
        val afterGood = service.repo.getCard(firstId)!!
        assertEquals(2, afterGood.reps)
        assertTrue(afterGood.fsrs.stability!! > before.fsrs.stability!!)
        assertEquals(VocabSchema.LogKind.REVIEW, service.repo.logsForCard(firstId, 1).single().kind)
        assertEquals(4200L, service.repo.logsForCard(firstId, 1).single().durationMs)
        assertEquals(1, h.state.gradedCount)

        // 撤销：卡片与日志数回到之前
        h = service.reviewUndo(h)
        assertEquals(before, service.repo.getCard(firstId))
        assertEquals(1, service.repo.logsForCard(firstId, 10).size) // 只剩学习会话那条
        assertEquals(firstId, h.current!!.card.id)
        assertEquals(0, h.state.gradedCount)

        // Again → 重学阶梯 10 分钟后重现；主队列耗尽后提前展示
        h = service.reviewGrade(h, FsrsRating.AGAIN)
        val afterAgain = service.repo.getCard(firstId)!!
        assertEquals(CardQueue.RELEARNING, afterAgain.queue)
        assertEquals(FsrsState.RELEARNING, afterAgain.fsrs.state)
        assertEquals(1, afterAgain.lapses)
        assertEquals(now + 600_000L, afterAgain.fsrs.dueEpochMs)
        assertEquals(1, h.state.pending.size)

        // 搁置第二张、暂停第三张
        val buriedId = h.current!!.card.id
        h = service.reviewBury(h)
        assertEquals(CardQueue.BURIED, service.repo.getCard(buriedId)!!.queue)
        val suspendedId = h.current!!.card.id
        h = service.reviewSuspend(h)
        assertEquals(CardQueue.SUSPENDED, service.repo.getCard(suspendedId)!!.queue)

        // 剩余两张 Good；然后 pending 的 Again 卡提前出现
        h = service.reviewGrade(h, FsrsRating.GOOD)
        h = service.reviewGrade(h, FsrsRating.GOOD)
        assertEquals(firstId, h.current!!.card.id)
        h = service.reviewGrade(h, FsrsRating.GOOD)
        assertEquals(CardQueue.REVIEW, service.repo.getCard(firstId)!!.queue)
        assertTrue(h.isFinished)

        val summary = service.finishReview(h)
        assertEquals(4, summary.reviewed)
        assertEquals(1, summary.againCount)
        assertNull(service.resumeReview())
        assertTrue(context.fake.pipes.emittedPackets.any { it.portId == VocabPorts.SESSION_FINISHED.portId })
        assertTrue(context.fake.pipes.emittedPackets.any { it.portId == VocabPorts.STREAK_UPDATED.portId })

        // 搁置的卡第二天回来（Again 后同日毕业的卡间隔 1 天，次日也到期，所以到期数 ≥ 1）
        now += day
        assertTrue(service.reviewPrep(deckId).dueNow >= 1)
        assertEquals(CardQueue.REVIEW, service.repo.getCard(buriedId)!!.queue)
        assertTrue(service.reviewPrep(deckId).dueNow <= 2)

        // 难词：阈值 2，REVIEW 状态下连续两次 Again → 暂停 + 标签 + 端口
        service.saveSettings(service.settings().copy(leechThreshold = 2, fuzz = false))
        now += 10 * day
        var r = service.startReview(deckId)
        while (r.current?.card?.id != firstId) r = service.reviewGrade(r, FsrsRating.GOOD)
        r = service.reviewGrade(r, FsrsRating.AGAIN) // lapses 2 → leech
        val leech = service.repo.getCard(firstId)!!
        assertEquals(2, leech.lapses)
        assertTrue(leech.leech)
        assertEquals(CardQueue.SUSPENDED, leech.queue)
        assertTrue(service.getNote(leech.noteId)!!.tagList.contains("leech"))
        assertTrue(context.fake.pipes.emittedPackets.any { it.portId == VocabPorts.LEECH_DETECTED.portId })
        service.finishReview(r)
        assertEquals(1, service.streakDays()) // day0 学习、day3 复习、day14 复习互不相邻 → 连续天数回到 1
    }

    @Test
    fun `streak counts consecutive days only`() = runTest {
        val (_, service) = setup(UnconfinedTestDispatcher(testScheduler))
        val d0 = service.today(service.settings()).dayIndex
        service.touchStreak(d0)
        assertEquals(1, service.streakDays())
        service.touchStreak(d0)
        assertEquals(1, service.streakDays())
        service.touchStreak(d0 + 1)
        assertEquals(2, service.streakDays())
        service.touchStreak(d0 + 3)
        assertEquals(1, service.streakDays())
    }

    @Test
    fun `review session survives restart and skips deleted cards`() = runTest {
        val (context, service) = setup(UnconfinedTestDispatcher(testScheduler))
        val deckId = service.seedDeck("复习恢复", 3)
        var lh = service.startLearn(deckId, 3, LearnOrder.DECK_ORDER, 5, MaskMode.NONE, setOf(ListColumn.MEANING))
        lh = service.learnFinishCards(lh)
        lh = service.learnMarkAllKnown(lh)
        lh = service.learnFinishList(lh)
        service.finishLearn(lh)
        now += 5 * day
        var h = service.startReview(null)
        h = service.reviewShowAnswer(h)
        val deleted = h.current!!.note.id
        service.deleteNotes(listOf(deleted))

        val restarted = newService(context)
        val resumed = restarted.resumeReview()
        assertNotNull(resumed)
        assertTrue(resumed!!.current!!.note.id != deleted)
        assertEquals(2, resumed.state.remaining)
        assertFalse(resumed.state.answerShown)
    }

    @Test
    fun `exports and backup roundtrip`() = runTest {
        val (context, service) = setup(UnconfinedTestDispatcher(testScheduler))
        val deckId = service.seedDeck("导出", 3)
        var lh = service.startLearn(deckId, 3, LearnOrder.DECK_ORDER, 5, MaskMode.NONE, setOf(ListColumn.MEANING))
        lh = service.learnFinishCards(lh)
        lh = service.learnMarkAllKnown(lh)
        lh = service.learnFinishList(lh)
        service.finishLearn(lh)

        val basic = service.exportAnkiBasic(deckId)
        assertTrue(basic.copiedToClipboard)
        assertTrue(basic.text.startsWith("#separator:tab\n#html:true\n#notetype:Basic\n#deck:导出\n"))
        assertEquals(3, basic.text.lines().count { it.startsWith("kira_") })
        assertEquals(1, context.fake.clipboard.copiedClips.size)
        assertFalse(context.fake.clipboard.copiedClips.single().sensitive)
        assertTrue(context.fake.storage.listFiles("exports/").single().endsWith(basic.fileName))

        val revlog = service.exportRevlogCsv()
        assertEquals(3, OptimizerRevlogCsv.parse(revlog.text).size)
        assertTrue(OptimizerRevlogCsv.parse(revlog.text).all { it.optimizerState == 0 })

        val backup = service.exportBackupJson()
        val fresh = SqlitePluginContext.create(UnconfinedTestDispatcher(testScheduler))
        val target = newService(fresh)
        target.ensureSchema()
        val report = target.importBackupJson(backup.text)
        assertEquals(3, report.imported)
        assertEquals(0, report.errors.size)
        val deck = target.listDecks().single()
        assertEquals("导出", deck.name)
        val notes = target.listNotes(deck.id)
        assertEquals(3, notes.size)
        val srcNotes = service.listNotes(deckId)
        assertEquals(srcNotes.map { it.guid }, notes.map { it.guid })
        notes.forEach { n ->
            val src = srcNotes.first { it.guid == n.guid }
            val a = service.cardsForNote(src.id).single()
            val b = target.cardsForNote(n.id).single()
            assertEquals(a.fsrs, b.fsrs)
            assertEquals(a.queue, b.queue)
            assertEquals(1, target.repo.logsForCard(b.id, 10).size)
        }
        // 再导一次：按 guid 更新、不重复、不覆盖进度
        val second = target.importBackupJson(backup.text)
        assertEquals(0, second.imported)
        assertEquals(3, second.updated)
        assertEquals(3, target.countNotes(deck.id))
    }

    @Test
    fun `stats card info and reschedule`() = runTest {
        val (_, service) = setup(UnconfinedTestDispatcher(testScheduler))
        val deckId = service.seedDeck("统计", 4)
        var lh = service.startLearn(deckId, 4, LearnOrder.DECK_ORDER, 5, MaskMode.NONE, setOf(ListColumn.MEANING))
        lh = service.learnFinishCards(lh)
        lh = service.learnMarkAllKnown(lh)
        lh = service.learnFinishList(lh)
        service.finishLearn(lh)
        now += 2 * day
        var h = service.startReview(deckId)
        h = service.reviewGrade(h, FsrsRating.GOOD)
        h = service.reviewGrade(h, FsrsRating.AGAIN)
        service.finishReview(h)

        val stats = service.stats()
        assertEquals(7, stats.forecast7.size)
        assertEquals(30, stats.forecast30.size)
        assertEquals(4, stats.totals.notes)
        assertEquals(2, stats.reviews30)
        assertEquals(0.5, stats.retention30!!, 1e-9)
        assertEquals(0.5, stats.todayAgainRate!!, 1e-9)
        assertEquals(1, stats.decks.size)

        // 学习日历：两天前学会 4 张（4 条学习记录），今天复习 2 次；其他天没有记录
        val todayDay = service.today(service.settings()).dayIndex
        assertEquals(mapOf((todayDay - 2) to 4, todayDay to 2), stats.calendar)
        assertEquals(2, stats.calendarActiveDays)
        assertEquals(6, stats.calendarTotal)
        // 各词书回忆率：2 次复习里 1 次回忆成功；目标保留率取词书覆盖，否则全局 0.90
        val retention = stats.deckRetention30.getValue(deckId)
        assertEquals(2, retention.reviews)
        assertEquals(1, retention.recalled)
        assertEquals(0.5, retention.ratio!!, 1e-9)
        assertEquals(0.90, retention.target, 1e-9)
        assertEquals(stats.forecast30.sum(), service.repo.dueTimesBetween(0L, service.today(service.settings()).nextCutoffMs + 30 * day).size)

        val cardId = service.cardsForNote(service.listNotes(deckId).first().id).single().id
        val info = service.cardInfo(cardId)!!
        assertEquals(2, info.logs.size)
        assertNotNull(info.retrievability)
        assertEquals(4, info.preview.size)

        val before = service.repo.allCards().associate { it.id to it.fsrs }
        val count = service.rescheduleAllCards()
        assertEquals(4, count)
        val after = service.repo.allCards().associate { it.id to it.fsrs }
        before.forEach { (id, fsrs) ->
            assertEquals(fsrs.stability!!, after[id]!!.stability!!, 1e-9)
            assertEquals(fsrs.difficulty!!, after[id]!!.difficulty!!, 1e-9)
        }
        assertEquals(4, service.rescheduleAllCards())
        assertEquals(after, service.repo.allCards().associate { it.id to it.fsrs })
    }

    @Test
    fun `pipe inputs are idempotent and quota adjusts`() = runTest {
        val (_, service) = setup(UnconfinedTestDispatcher(testScheduler))
        // 本体不设默认词书：空名称拒绝；「收件箱」是拓展区（管道输入）的约定
        try {
            service.addCardIdempotent("  ", NoteDraft(word = "x", source = "pipe:test"))
            fail()
        } catch (e: VocabException) {
            assertTrue(e.message!!.contains("词书"))
        }
        val first = service.addCardIdempotent(VocabPorts.INBOX_DECK_NAME, NoteDraft(word = "serendipity", meaning = "机缘巧合", source = "pipe:test"))
        assertFalse(first.duplicated)
        assertEquals(VocabPorts.INBOX_DECK_NAME, service.getDeck(first.note.deckId)!!.name)
        val second = service.addCardIdempotent("收件箱", NoteDraft(word = " serendipity ", source = "pipe:test"))
        assertTrue(second.duplicated)
        assertEquals(first.note.id, second.note.id)

        val report = service.importText("收件箱", "alpha,甲\nbeta,乙\nserendipity,重复\n", source = "pipe:test")
        assertEquals(2, report.imported)
        assertEquals(1, report.skipped)
        assertEquals(3, service.countNotes(first.note.deckId))

        val t = service.today(service.settings())
        assertEquals(0, service.todayExtraQuota(t.dayIndex))
        assertEquals(5, service.addTodayExtraQuota(t.dayIndex, 5))
        assertEquals(25, service.learnPrep(first.note.deckId).quotaRemaining)
        assertEquals(0, service.todayExtraQuota(t.dayIndex + 1))
    }
}
