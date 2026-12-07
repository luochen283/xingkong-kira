package dev.planetarium.sky.plugin.vocab.data

import dev.planetarium.sky.plugin.vocab.fsrs.FsrsCard
import dev.planetarium.sky.plugin.vocab.fsrs.FsrsParameters
import dev.planetarium.sky.plugin.vocab.fsrs.FsrsState
import dev.planetarium.sky.plugin.vocab.session.CardQueue
import dev.planetarium.sky.plugin.vocab.session.LearnOrder
import dev.planetarium.sky.plugin.vocab.session.ListColumn
import dev.planetarium.sky.plugin.vocab.session.MaskMode
import dev.planetarium.sky.plugin.vocab.session.ReviewOrder
import dev.planetarium.sky.pluginapi.testing.FakeKeyValueStore
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 设置读写、卡片快照 JSON、词书方向解析（纯逻辑 + FakeKeyValueStore）。 */
class VocabDataTest {

    @Test
    fun `settings defaults then save and load roundtrip`() = runTest {
        val store = VocabSettings(FakeKeyValueStore())
        val defaults = store.load()
        assertEquals(VocabSettingsSnapshot(), defaults)
        assertTrue(defaults.effectiveLearningSteps.isEmpty())
        assertEquals(listOf(60L, 600L), defaults.copy(learnMode = LearnMode.ANKI_STEPS).effectiveLearningSteps)

        val custom = VocabSettingsSnapshot(
            newPerDay = 35,
            reviewLimit = 0,
            desiredRetention = 0.85,
            learnMode = LearnMode.ANKI_STEPS,
            learningStepsSeconds = listOf(120L, 900L),
            relearningStepsSeconds = listOf(300L),
            maxIntervalDays = 365,
            fuzz = false,
            fsrsParams = FsrsParameters.parse("0.3, 1.3, 2.3, 8.3, 6.4, 0.83, 3.0, 0.001, 1.87, 0.17, 0.8, 1.48, 0.06, 0.26, 1.65, 0.6, 1.87, 0.54, 0.09, 0.07, 0.15")!!,
            dayCutoffHour = 3,
            batchSize = 10,
            defaultMask = MaskMode.ALL,
            listColumns = setOf(ListColumn.WORD, ListColumn.READING),
            learnOrder = LearnOrder.STARRED_FIRST,
            reviewOrder = ReviewOrder.DIFFICULTY_DESC,
            leechThreshold = 5,
            leechAction = LeechAction.TAG_ONLY,
            reminderEnabled = true,
            reminderHour = 21,
            lastDeckId = 42L,
            autoPlayAudio = true,
            gestureGrading = true,
            volumeKeyGrading = true,
            typingMode = true,
            typingDictation = true,
        )
        store.save(custom)
        assertEquals(custom, store.load())
        // 出厂值：手势 / 音量键 / 拼写 / 提醒都关着
        val d = VocabSettingsSnapshot()
        assertTrue(!d.gestureGrading && !d.volumeKeyGrading && !d.typingMode && !d.typingDictation && !d.reminderEnabled && !d.autoPlayAudio)
        assertNull(custom.reviewLimitFor(null))
        assertEquals(35, custom.newQuotaFor(null))

        val deck = Deck(id = 1, name = "d", newPerDay = 10, desiredRetention = 0.8, fsrsParams = "bad params", createdAtMs = 0, updatedAtMs = 0)
        assertEquals(10, custom.newQuotaFor(deck))
        val cfg = custom.fsrsConfig(deck)
        assertEquals(0.8, cfg.desiredRetention, 1e-9)
        assertEquals(custom.fsrsParams, cfg.parameters) // 非法词书参数回退全局
        assertEquals(listOf(120L, 900L), cfg.learningStepsSeconds)
    }

    @Test
    fun `corrupted kv values fall back to defaults`() = runTest {
        val kv = FakeKeyValueStore()
        kv.putString(VocabSettings.KEY_DESIRED_RETENTION, "abc")
        kv.putLong(VocabSettings.KEY_BATCH_SIZE, 999)
        kv.putString(VocabSettings.KEY_LEARN_ORDER, "NOPE")
        kv.putString(VocabSettings.KEY_FSRS_PARAMS, "1, 2, 3")
        kv.putLong(VocabSettings.KEY_DAY_CUTOFF, 25)
        val s = VocabSettings(kv).load()
        assertEquals(0.9, s.desiredRetention, 1e-9)
        assertEquals(20, s.batchSize)
        assertEquals(LearnOrder.DECK_ORDER, s.learnOrder)
        assertEquals(FsrsParameters.DEFAULT, s.fsrsParams)
        assertEquals(4, s.dayCutoffHour)
    }

    @Test
    fun `steps parsing and description`() {
        assertEquals(listOf(60L, 600L), VocabSettings.parseSteps("60,600"))
        assertEquals(listOf(60L, 600L, 3600L, 86400L), VocabSettings.parseSteps("1m 10m 1h 1d"))
        assertEquals(emptyList<Long>(), VocabSettings.parseSteps("  "))
        assertNull(VocabSettings.parseSteps("1x"))
        assertNull(VocabSettings.parseSteps("0"))
        assertEquals("1m 10m", VocabSettings.describeSteps(listOf(60L, 600L)))
        assertEquals("（无）", VocabSettings.describeSteps(emptyList()))
        assertEquals("90s", VocabSettings.describeSteps(listOf(90L)))
    }

    @Test
    fun `card json roundtrip`() {
        val card = Card(
            id = 5, noteId = 9, direction = "reverse", queue = CardQueue.RELEARNING,
            fsrs = FsrsCard(FsrsState.RELEARNING, 0, 3.75, 6.5, 1_764_300_000_000L, 1_764_200_000_000L),
            reps = 7, lapses = 2, leech = true, learnedDay = 20400L, buriedUntilDay = null,
        )
        val json = CardJson.encode(card)
        assertEquals(card, CardJson.decode(json, 5, 9, "reverse"))
        val fresh = Card(1, 2, "forward", CardQueue.NEW, FsrsCard.newCard(100L))
        assertEquals(fresh, CardJson.decode(CardJson.encode(fresh), 1, 2, "forward"))
    }

    @Test
    fun `deck directions parse and format`() {
        assertEquals(listOf("forward"), Deck.parseDirections(""))
        assertEquals(listOf("forward", "reading"), Deck.parseDirections("reading, forward, bogus"))
        assertEquals("forward,reverse,reading", Deck.formatDirections(setOf("reading", "reverse", "forward")))
        assertEquals("forward", Deck.formatDirections(emptyList()))
    }

    @Test
    fun `tags normalize and note tag list`() {
        assertEquals("a b c", normalizeTags("a, b，c c"))
        val note = Note(id = 1, deckId = 1, guid = "g", word = "w", tags = "x  y\tz", createdAtMs = 0, updatedAtMs = 0)
        assertEquals(listOf("x", "y", "z"), note.tagList)
    }
}
