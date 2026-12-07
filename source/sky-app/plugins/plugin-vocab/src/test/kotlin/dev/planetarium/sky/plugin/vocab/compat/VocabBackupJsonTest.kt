package dev.planetarium.sky.plugin.vocab.compat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class VocabBackupJsonTest {

    private val bundle = VocabBackupJson.Bundle(
        exportedAtMs = 1_764_300_000_000L,
        settings = mapOf("settings.new_per_day" to "20", "settings.fsrs_params" to "0.212, 1.2931"),
        decks = listOf(VocabBackupJson.BackupDeck(name = "日语N2", description = "核心词", cardDirections = "forward,reverse", desiredRetention = 0.85)),
        notes = listOf(
            VocabBackupJson.BackupNote(deckName = "日语N2", guid = "kira_1", word = "勉強", reading = "べんきょう", meaning = "学习\n用功", tags = "n2 verb", starred = true),
            VocabBackupJson.BackupNote(deckName = "日语N2", guid = "kira_2", word = "\"quoted\"\t tab", meaning = "含特殊字符 \\ / 😀"),
        ),
        cards = listOf(
            VocabBackupJson.BackupCard("kira_1", "forward", "review", "REVIEW", null, 12.5, 5.25, 1_764_400_000_000L, 1_764_300_000_000L, reps = 3, lapses = 1, leech = false, learnedDay = 20420L),
            VocabBackupJson.BackupCard("kira_2", "forward", "new", "LEARNING", 0, null, null, 1_764_300_000_000L, null),
        ),
        reviewLog = listOf(
            VocabBackupJson.BackupLog("kira_1", "forward", 1_764_300_000_000L, 3, "review", "REVIEW", 2, 86_400_000L, 90_000_000L, 4200L, 12.5, 5.25, "{\"queue\":\"review\"}"),
        ),
    )

    @Test
    fun `roundtrip preserves bundle`() {
        val json = VocabBackupJson.encode(bundle)
        assertTrue(json.startsWith("{\"format\":\"kira-vocab-backup\",\"formatVersion\":1"))
        val back = VocabBackupJson.decode(json)
        assertEquals(bundle, back)
    }

    @Test
    fun `rejects foreign or newer files`() {
        try {
            VocabBackupJson.decode("{\"format\":\"other\"}")
            fail()
        } catch (e: IllegalArgumentException) {
            assertTrue(e.message!!.contains("不是词卡学习"))
        }
        try {
            VocabBackupJson.decode("{\"format\":\"kira-vocab-backup\",\"formatVersion\":99}")
            fail()
        } catch (e: IllegalArgumentException) {
            assertTrue(e.message!!.contains("高于"))
        }
    }

    @Test
    fun `tolerates missing optional fields and drops invalid rows`() {
        val json = """{"format":"kira-vocab-backup","formatVersion":1,"notes":[{"deck":"a","guid":"g","word":"w"},{"guid":"","word":"x"}],
            "cards":[{"noteGuid":"g"}],"reviewLog":[{"noteGuid":"g","rating":9}]}"""
        val b = VocabBackupJson.decode(json)
        assertEquals(1, b.notes.size)
        assertEquals("forward", b.cards.single().direction)
        assertEquals("new", b.cards.single().queue)
        assertTrue(b.reviewLog.isEmpty())
    }
}
