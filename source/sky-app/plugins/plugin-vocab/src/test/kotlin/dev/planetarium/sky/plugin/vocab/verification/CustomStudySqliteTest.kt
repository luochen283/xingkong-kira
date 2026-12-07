package dev.planetarium.sky.plugin.vocab.verification

import dev.planetarium.sky.plugin.vocab.core.CustomStudy
import dev.planetarium.sky.plugin.vocab.core.CustomStudyDefaults
import dev.planetarium.sky.plugin.vocab.core.VocabException
import dev.planetarium.sky.plugin.vocab.core.VocabService
import dev.planetarium.sky.plugin.vocab.core.customStudyCounts
import dev.planetarium.sky.plugin.vocab.core.customStudyDefaults
import dev.planetarium.sky.plugin.vocab.core.finishReview
import dev.planetarium.sky.plugin.vocab.core.resumeReview
import dev.planetarium.sky.plugin.vocab.core.reviewGrade
import dev.planetarium.sky.plugin.vocab.core.reviewPrep
import dev.planetarium.sky.plugin.vocab.core.reviewShowAnswer
import dev.planetarium.sky.plugin.vocab.core.reviewUndo
import dev.planetarium.sky.plugin.vocab.core.saveCustomStudyDefaults
import dev.planetarium.sky.plugin.vocab.core.startReview
import dev.planetarium.sky.plugin.vocab.data.NoteDraft
import dev.planetarium.sky.plugin.vocab.data.updateCard
import dev.planetarium.sky.plugin.vocab.ext.VocabExtension
import dev.planetarium.sky.plugin.vocab.ext.VocabPorts
import dev.planetarium.sky.plugin.vocab.fsrs.FsrsCard
import dev.planetarium.sky.plugin.vocab.fsrs.FsrsRating
import dev.planetarium.sky.plugin.vocab.fsrs.FsrsState
import dev.planetarium.sky.plugin.vocab.session.CardQueue
import dev.planetarium.sky.plugin.vocab.session.ReviewMode
import dev.planetarium.sky.pluginapi.PipeValue
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * 【真实 SQLite 测试】自定义学习（第 5.6 节，真实 SQLite）：提前复习的到期窗口与真实评分、遗忘回顾的候选集、
 * 随机抽查不改卡片 / 日志 / 连续天数 / 事件且可恢复、参数持久化。
 */
@OptIn(ExperimentalCoroutinesApi::class)
class CustomStudySqliteTest {

    private val base = 1_700_000_000_000L
    private val day = 86_400_000L
    private var now = base

    private fun newService(context: SqlitePluginContext): VocabService = VocabService(
        context,
        clock = { now },
        zoneOffset = { 0L },
        events = VocabExtension.events(context),
        pronunciation = VocabExtension.pronunciation(context),
    )

    private suspend fun setup(dispatcher: kotlinx.coroutines.CoroutineDispatcher): Pair<SqlitePluginContext, VocabService> {
        now = base
        val context = SqlitePluginContext.create(dispatcher)
        val service = newService(context)
        service.ensureSchema()
        service.saveSettings(service.settings().copy(fuzz = false))
        return context to service
    }

    /** 建一本词书，每个词条一张正向卡，并把卡直接置为"复习态、到期日 = 今天 + dueDays[i]"。 */
    private suspend fun VocabService.seedReviewDeck(name: String, dueDays: List<Int>): Long {
        val deck = createDeck(name)
        dueDays.forEachIndexed { i, d ->
            val note = createNote(deck.id, NoteDraft(word = "word$i", meaning = "释义$i"))
            val card = cardsForNote(note.id).single()
            repo.tx {
                updateCard(
                    card.copy(
                        queue = CardQueue.REVIEW,
                        fsrs = FsrsCard(state = FsrsState.REVIEW, step = null, stability = 10.0, difficulty = 5.0, dueEpochMs = now + d * day, lastReviewEpochMs = now - 10 * day),
                        reps = 1,
                    ),
                )
            }
        }
        return deck.id
    }

    @Test
    fun `review ahead widens the due window and grades for real`() = runTest {
        val (context, service) = setup(UnconfinedTestDispatcher(testScheduler))
        context.fake.pipes.activeWiredPorts += VocabPorts.SESSION_FINISHED.portId
        val deckId = service.seedReviewDeck("提前", listOf(0, 1, 3, 10))
        assertEquals(1, service.reviewPrepDue(deckId))
        assertEquals(2, service.customStudyCounts(deckId, CustomStudyDefaults(aheadDays = 1)).aheadDue)
        assertEquals(3, service.customStudyCounts(deckId, CustomStudyDefaults(aheadDays = 5)).aheadDue)
        assertEquals(4, service.customStudyCounts(null, CustomStudyDefaults(aheadDays = 30)).aheadDue)

        var h = service.startReview(deckId, CustomStudy.Ahead(5))
        assertEquals(ReviewMode.AHEAD, h.mode)
        assertEquals(5, h.state.modeParam)
        assertEquals(3, h.state.remaining)
        assertEquals(4, h.preview.size)
        val first = h.current!!
        h = service.reviewShowAnswer(h)
        h = service.reviewGrade(h, FsrsRating.GOOD)
        val graded = service.repo.getCard(first.card.id)!!
        assertEquals(now, graded.fsrs.lastReviewEpochMs)
        assertEquals(2, graded.reps)
        assertEquals(1, service.repo.logsForCard(first.card.id, 10).size)
        val summary = service.finishReview(h)
        assertEquals(ReviewMode.AHEAD, summary.mode)
        assertEquals(1, summary.reviewed)
        val finished = context.fake.pipes.emittedPackets.single { it.portId == VocabPorts.SESSION_FINISHED.portId }
        assertEquals(PipeValue.Text("review"), finished.payload["kind"])
        assertEquals(1, service.streakDays())

        // 窗口内没有到期卡 → 明确的文案
        val farDeck = service.seedReviewDeck("远期", listOf(20))
        try {
            service.startReview(farDeck, CustomStudy.Ahead(3))
            fail()
        } catch (e: VocabException) {
            assertTrue(e.message!!.contains("未来 3 天内"))
        }
    }

    @Test
    fun `forgotten review collects cards rated again recently`() = runTest {
        val (_, service) = setup(UnconfinedTestDispatcher(testScheduler))
        val deckId = service.seedReviewDeck("遗忘", listOf(0, 0, 0))
        var h = service.startReview(deckId)
        val forgotten = h.current!!.card.id
        h = service.reviewShowAnswer(h)
        h = service.reviewGrade(h, FsrsRating.AGAIN)
        h = service.reviewShowAnswer(h)
        h = service.reviewGrade(h, FsrsRating.GOOD)
        service.finishReview(h)

        assertEquals(1, service.customStudyCounts(deckId, CustomStudyDefaults(forgottenDays = 7)).forgotten)
        now += 2 * day
        val f = service.startReview(deckId, CustomStudy.Forgotten(7))
        assertEquals(ReviewMode.FORGOTTEN, f.mode)
        assertEquals(1, f.state.remaining)
        assertEquals(forgotten, f.current!!.card.id)
        service.finishReview(f)
        try {
            service.startReview(deckId, CustomStudy.Forgotten(1))
            fail()
        } catch (e: VocabException) {
            assertTrue(e.message!!.contains("重来"))
        }
    }

    @Test
    fun `practice never touches cards logs streak or events and can resume`() = runTest {
        val (context, service) = setup(UnconfinedTestDispatcher(testScheduler))
        context.fake.pipes.activeWiredPorts += listOf(VocabPorts.SESSION_FINISHED.portId, VocabPorts.STREAK_UPDATED.portId)
        val deckId = service.seedReviewDeck("抽查", listOf(10, 10, 10, 10))
        val extraNote = service.createNote(deckId, NoteDraft(word = "fresh", meaning = "新卡也能抽"))
        val cardsBefore = service.repo.allCards()
        val logsBefore = service.repo.allLogs().size
        assertEquals(5, service.customStudyCounts(deckId, CustomStudyDefaults()).practicePool)

        var h = service.startReview(deckId, CustomStudy.Practice(count = 3))
        assertEquals(ReviewMode.PRACTICE, h.mode)
        assertEquals(3, h.state.remaining)
        assertTrue(h.preview.isEmpty())
        val firstId = h.current!!.card.id
        h = service.reviewShowAnswer(h)
        h = service.reviewGrade(h, FsrsRating.AGAIN) // 答错 → 排到队尾
        assertEquals(3, h.state.remaining)
        assertEquals(firstId, h.state.queue.last())
        h = service.reviewShowAnswer(h)
        h = service.reviewGrade(h, FsrsRating.GOOD)
        // 撤销只回退会话
        h = service.reviewUndo(h)
        assertEquals(1, h.state.gradedCount)
        h = service.reviewShowAnswer(h)
        h = service.reviewGrade(h, FsrsRating.GOOD)

        // 新实例恢复：模式与队列都在
        val restarted = newService(context)
        val resumed = restarted.resumeReview()
        assertNotNull(resumed)
        assertEquals(ReviewMode.PRACTICE, resumed!!.mode)
        assertEquals(h.state, resumed.state)

        var r: dev.planetarium.sky.plugin.vocab.core.ReviewSessionHandle = resumed
        while (!r.isFinished) {
            r = restarted.reviewShowAnswer(r)
            r = restarted.reviewGrade(r, FsrsRating.GOOD)
        }
        val summary = restarted.finishReview(r)
        assertEquals(ReviewMode.PRACTICE, summary.mode)
        assertEquals(3, summary.cards)
        assertEquals(4, summary.reviewed)
        assertEquals(1, summary.againCount)

        assertEquals(cardsBefore, restarted.repo.allCards())
        assertEquals(logsBefore, restarted.repo.allLogs().size)
        assertTrue(context.fake.pipes.emittedPackets.isEmpty())
        assertEquals(0, restarted.streakDays())
        // 抽到的第一张（可能是新卡）与会话前逐字段相同
        assertEquals(cardsBefore.single { it.id == firstId }, restarted.repo.getCard(firstId))

        // 只抽收藏
        service.setStarred(extraNote.id, true)
        assertEquals(1, service.customStudyCounts(deckId, CustomStudyDefaults(starredOnly = true)).practicePool)
        val starred = service.startReview(deckId, CustomStudy.Practice(count = 10, starredOnly = true))
        assertEquals(1, starred.state.remaining)
        assertEquals(extraNote.id, starred.current!!.note.id)
        service.finishReview(starred)
        service.setStarred(extraNote.id, false)
        try {
            service.startReview(deckId, CustomStudy.Practice(count = 5, starredOnly = true))
            fail()
        } catch (e: VocabException) {
            assertTrue(e.message!!.contains("收藏"))
        }
    }

    @Test
    fun `custom study defaults persist in kv`() = runTest {
        val (context, service) = setup(UnconfinedTestDispatcher(testScheduler))
        assertEquals(CustomStudyDefaults(), service.customStudyDefaults())
        service.saveCustomStudyDefaults(CustomStudyDefaults(aheadDays = 3, forgottenDays = 14, practiceCount = 50, starredOnly = true))
        assertEquals(CustomStudyDefaults(3, 14, 50, true), newService(context).customStudyDefaults())
        service.saveCustomStudyDefaults(CustomStudyDefaults(aheadDays = 999, forgottenDays = 0, practiceCount = 100_000))
        assertEquals(CustomStudyDefaults(60, 1, 500, false), service.customStudyDefaults())
    }

    private suspend fun VocabService.reviewPrepDue(deckId: Long): Int = reviewPrep(deckId).dueNow
}
