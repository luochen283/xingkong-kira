package dev.planetarium.sky.plugin.vocab.verification

import dev.planetarium.sky.plugin.vocab.core.CustomStudy
import dev.planetarium.sky.plugin.vocab.core.CustomStudyDefaults
import dev.planetarium.sky.plugin.vocab.core.VocabException
import dev.planetarium.sky.plugin.vocab.core.VocabService
import dev.planetarium.sky.plugin.vocab.core.customStudyCounts
import dev.planetarium.sky.plugin.vocab.core.customStudyDefaults
import dev.planetarium.sky.plugin.vocab.core.finishReview
import dev.planetarium.sky.plugin.vocab.core.saveCustomStudyDefaults
import dev.planetarium.sky.plugin.vocab.core.startReview
import dev.planetarium.sky.plugin.vocab.data.NoteDraft
import dev.planetarium.sky.plugin.vocab.data.NoteSort
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/** 【真实 SQLite 测试】标签管理（筛选 / 重命名 / 去除 / 按标签抽查）与跨词书搜索、重复词清理（真实 SQLite）。 */
@OptIn(ExperimentalCoroutinesApi::class)
class TagsAndSearchSqliteTest {

    private var now = 1_700_000_000_000L

    private fun newService(context: SqlitePluginContext): VocabService = VocabService(context, clock = { now }, zoneOffset = { 0L })

    @Test
    fun `tag counts filter rename remove and practice by tag`() = runTest {
        val context = SqlitePluginContext.create(UnconfinedTestDispatcher(testScheduler))
        val service = newService(context)
        service.ensureSchema()
        val a = service.createDeck("A")
        val b = service.createDeck("B")
        val apple = service.createNote(a.id, NoteDraft(word = "apple", meaning = "苹果", tags = "fruit red"))
        service.createNote(a.id, NoteDraft(word = "banana", meaning = "香蕉", tags = "fruit"))
        val carrot = service.createNote(a.id, NoteDraft(word = "carrot", meaning = "胡萝卜", tags = "veg"))
        val cherry = service.createNote(b.id, NoteDraft(word = "cherry", meaning = "樱桃", tags = "fruit red"))

        assertEquals(listOf("fruit" to 2, "red" to 1, "veg" to 1), service.tagCounts(a.id).toList())
        assertEquals(3, service.tagCounts(null)["fruit"])
        assertEquals(2, service.countNotes(a.id, tag = "fruit"))
        assertEquals(listOf("apple"), service.listNotes(a.id, tag = "red").map { it.word })
        assertEquals(listOf("banana"), service.listNotes(a.id, query = "an", tag = "fruit").map { it.word })
        assertEquals(1, service.countNotes(a.id, query = "an", tag = "fruit"))
        assertEquals(listOf("apple", "banana"), service.listNotes(a.id, sort = NoteSort.ALPHABETICAL, tag = "fruit").map { it.word })
        // 标签精确匹配：fru 不算
        assertEquals(0, service.countNotes(a.id, tag = "fru"))

        assertEquals(2, service.renameTag(a.id, "fruit", "水果"))
        assertEquals(listOf("水果", "red", "veg"), service.tagCounts(a.id).keys.toList())
        assertEquals(1, service.tagCounts(b.id)["fruit"]) // 只改本词书
        assertEquals(2, service.renameTag(null, "red", "红")) // 全部词书
        assertEquals("水果 红", service.getNote(apple.id)!!.tags)
        assertEquals("fruit 红", service.getNote(cherry.id)!!.tags)
        assertEquals(0, service.renameTag(a.id, "水果", "水果"))

        assertEquals(1, service.removeTag(a.id, "veg"))
        assertEquals("", service.getNote(carrot.id)!!.tags)
        assertEquals(1, service.removeTagsFromNotes(listOf(apple.id, carrot.id), listOf("红", "none")))
        assertEquals("水果", service.getNote(apple.id)!!.tags)
        try {
            service.renameTag(a.id, "水果", "two words")
            fail()
        } catch (e: VocabException) {
            assertTrue(e.message!!.contains("空格"))
        }
        try {
            service.removeTag(a.id, "  ")
            fail()
        } catch (e: VocabException) {
            assertTrue(e.message!!.contains("标签"))
        }

        // 按标签抽查
        assertEquals(2, service.customStudyCounts(a.id, CustomStudyDefaults(practiceTag = "水果")).practicePool)
        val practice = service.startReview(a.id, CustomStudy.Practice(count = 10, tag = "水果"))
        assertEquals(2, practice.state.remaining)
        service.finishReview(practice)
        try {
            service.startReview(a.id, CustomStudy.Practice(count = 10, tag = "nothing"))
            fail()
        } catch (e: VocabException) {
            assertTrue(e.message!!.contains("标签"))
        }
        service.saveCustomStudyDefaults(CustomStudyDefaults(practiceTag = "水果"))
        assertEquals("水果", newService(context).customStudyDefaults().practiceTag)
        service.saveCustomStudyDefaults(CustomStudyDefaults(practiceTag = " "))
        assertNull(newService(context).customStudyDefaults().practiceTag)
    }

    @Test
    fun `global search and duplicate word cleanup`() = runTest {
        val context = SqlitePluginContext.create(UnconfinedTestDispatcher(testScheduler))
        val service = newService(context)
        service.ensureSchema()
        val a = service.createDeck("A")
        val b = service.createDeck("B")
        val oldest = service.createNote(a.id, NoteDraft(word = "Apple", meaning = "苹果（最早）"))
        now += 1000
        val newer = service.createNote(b.id, NoteDraft(word = "apple ", meaning = "苹果（后来）"))
        now += 1000
        service.createNote(a.id, NoteDraft(word = "Pear", meaning = "梨"))
        now += 1000
        service.createNote(b.id, NoteDraft(word = "pear", meaning = "梨 2"))
        service.createNote(b.id, NoteDraft(word = "banana", meaning = "香蕉", tags = "yellow"))

        assertEquals(listOf("Apple", "apple"), service.searchAllNotes("app").map { it.word }) // 入库时已去首尾空白
        assertEquals(listOf("banana"), service.searchAllNotes("yellow").map { it.word })
        assertTrue(service.searchAllNotes("   ").isEmpty())
        assertEquals(1, service.searchAllNotes("a", limit = 1).size)

        val groups = service.duplicateWordGroups()
        assertEquals(listOf("apple", "pear"), groups.map { it.first().word.trim().lowercase() })
        assertEquals(listOf(oldest.id, newer.id), groups[0].map { it.id })

        assertEquals(1, service.dedupeKeepOldest(groups[0].map { it.id }))
        assertNull(service.getNote(newer.id))
        assertEquals("Apple", service.getNote(oldest.id)!!.word)
        assertEquals(2, service.countNotes(b.id))
        assertEquals(listOf("pear"), service.duplicateWordGroups().map { it.first().word.trim().lowercase() })
        assertEquals(0, service.dedupeKeepOldest(listOf(oldest.id)))
    }
}
