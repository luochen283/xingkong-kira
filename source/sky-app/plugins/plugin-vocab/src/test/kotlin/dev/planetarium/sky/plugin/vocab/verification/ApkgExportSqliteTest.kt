package dev.planetarium.sky.plugin.vocab.verification

import dev.planetarium.sky.plugin.vocab.compat.ApkgFormat
import dev.planetarium.sky.plugin.vocab.compat.ApkgWriter
import dev.planetarium.sky.plugin.vocab.compat.SqliteReader
import dev.planetarium.sky.plugin.vocab.core.ApkgExport
import dev.planetarium.sky.plugin.vocab.core.ApkgFieldMapping
import dev.planetarium.sky.plugin.vocab.core.ApkgImportOptions
import dev.planetarium.sky.plugin.vocab.core.ApkgJobState
import dev.planetarium.sky.plugin.vocab.core.VocabException
import dev.planetarium.sky.plugin.vocab.core.VocabService
import dev.planetarium.sky.plugin.vocab.core.exportApkg
import dev.planetarium.sky.plugin.vocab.core.finishLearn
import dev.planetarium.sky.plugin.vocab.core.finishReview
import dev.planetarium.sky.plugin.vocab.core.importApkg
import dev.planetarium.sky.plugin.vocab.core.learnFinishCards
import dev.planetarium.sky.plugin.vocab.core.learnFinishList
import dev.planetarium.sky.plugin.vocab.core.learnMarkAllKnown
import dev.planetarium.sky.plugin.vocab.core.pickAndInspectApkg
import dev.planetarium.sky.plugin.vocab.core.reviewGrade
import dev.planetarium.sky.plugin.vocab.core.startLearn
import dev.planetarium.sky.plugin.vocab.core.startReview
import dev.planetarium.sky.plugin.vocab.data.NoteDraft
import dev.planetarium.sky.plugin.vocab.data.VocabSchema
import dev.planetarium.sky.plugin.vocab.fsrs.FsrsRating
import dev.planetarium.sky.plugin.vocab.session.CardQueue
import dev.planetarium.sky.plugin.vocab.session.LearnOrder
import dev.planetarium.sky.plugin.vocab.session.ListColumn
import dev.planetarium.sky.plugin.vocab.session.MaskMode
import dev.planetarium.sky.pluginapi.testing.FakeDocumentPicker
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.File
import java.sql.DriverManager
import java.util.zip.ZipInputStream

/**
 * 【真实 SQLite 测试】`.apkg` 导出端到端：词书（含发音、进度、暂停）→ 旧版 2 格式包 → 真正的 SQLite 校验 → 自家导入器读回。
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ApkgExportSqliteTest {

    private val day = 86_400_000L
    private val base = 1_764_300_000_000L // 2025-11-28 03:20 UTC；东八区 11:20，日界 04:00
    private var now = base
    private val zone = 8 * 3_600_000L

    private fun bytes(seed: Int, size: Int = 2048): ByteArray = ByteArray(size) { ((it * 7 + seed) % 251).toByte() }

    private suspend fun setup(dispatcher: kotlinx.coroutines.CoroutineDispatcher): Pair<SqlitePluginContext, VocabService> {
        val context = SqlitePluginContext.create(dispatcher)
        val service = VocabService(context, clock = { now }, zoneOffset = { zone })
        service.ensureSchema()
        service.saveSettings(service.settings().copy(fuzz = false, batchSize = 4))
        return context to service
    }

    private fun unzip(bytes: ByteArray): Map<String, ByteArray> {
        val out = LinkedHashMap<String, ByteArray>()
        ZipInputStream(ByteArrayInputStream(bytes)).use { zip ->
            while (true) {
                val e = zip.nextEntry ?: break
                out[e.name] = zip.readBytes()
                zip.closeEntry()
            }
        }
        return out
    }

    @Test
    fun `exported package is a valid legacy apkg that real sqlite and our own importer accept`() = runTest {
        now = base
        val (context, service) = setup(UnconfinedTestDispatcher(testScheduler))
        val deck = service.createDeck("导出测试")
        val n1 = service.createNote(deck.id, NoteDraft(word = "serendipity", reading = "/ˌserənˈdɪpəti/", meaning = "机缘巧合\n第二行 <b>", example = "A serendipity.", note = "备注", tags = "gre fun"))
        val n2 = service.createNote(deck.id, NoteDraft(word = "ephemeral", meaning = "短暂的"))
        val n3 = service.createNote(deck.id, NoteDraft(word = "新词", meaning = "还没学"))
        val mp3 = bytes(1)
        service.attachAudio(n1.id, mp3, "mp3")

        // 学会前两张（直接毕业），一周后复习：n1 良好、n2 重来；然后暂停 n2
        var lh = service.startLearn(deck.id, 2, LearnOrder.DECK_ORDER, 5, MaskMode.NONE, setOf(ListColumn.MEANING))
        lh = service.learnFinishCards(lh)
        lh = service.learnMarkAllKnown(lh)
        lh = service.learnFinishList(lh)
        service.finishLearn(lh)
        now += 7 * day
        var rh = service.startReview(deck.id)
        val firstCard = rh.current!!.card
        rh = service.reviewGrade(rh, if (firstCard.noteId == n1.id) FsrsRating.GOOD else FsrsRating.AGAIN)
        rh = service.reviewGrade(rh, if (rh.current!!.card.noteId == n1.id) FsrsRating.GOOD else FsrsRating.AGAIN)
        service.finishReview(rh)
        val c2 = service.cardsForNote(n2.id).single()
        service.setCardSuspended(c2.id, true)
        now += 3_600_000L

        val result = service.exportApkg(deck.id)
        assertTrue(result.fileName.endsWith(".apkg"))
        assertTrue(result.isBinary)
        assertEquals(3, result.notes)
        assertEquals(3, result.cards)
        assertEquals(1, result.audioFiles)
        assertEquals(0, result.imagesSkipped)
        assertTrue(result.logs >= 4) // 2 条学习 + 2 条复习（评分记录）
        val packed = context.fake.storage.readBytes("exports/${result.fileName}")!!
        assertEquals(result.bytes, packed.size)

        // 包结构：meta(版本 2) + collection.anki21 + 占位 anki2 + media 索引 + 编号媒体
        val entries = unzip(packed)
        assertEquals(listOf("meta", "collection.anki21", "collection.anki2", "media", "0"), entries.keys.toList())
        assertArrayEquals(ApkgWriter.META_V2, entries.getValue("meta"))
        assertArrayEquals(mp3, entries.getValue("0"))
        val mediaIndex = String(entries.getValue("media"), Charsets.UTF_8)
        assertTrue(mediaIndex.startsWith("{\"0\":\"") && mediaIndex.endsWith(".mp3\"}"))
        val soundName = mediaIndex.substringAfter("\"0\":\"").substringBefore("\"")

        // 自家读取器 + 真正的 SQLite
        val collection = entries.getValue("collection.anki21")
        val reader = SqliteReader.open(collection)
        assertEquals(3, reader.rows("notes").count())
        val file = File.createTempFile("kira-apkg", ".anki21")
        try {
            file.writeBytes(collection)
            DriverManager.getConnection("jdbc:sqlite:${file.absolutePath}").use { c ->
                c.createStatement().use { st ->
                    st.executeQuery("PRAGMA integrity_check").use { rs -> rs.next(); assertEquals("ok", rs.getString(1)) }
                    st.executeQuery("SELECT ver, crt, models, decks FROM col").use { rs ->
                        rs.next()
                        assertEquals(11, rs.getInt(1))
                        assertTrue(rs.getLong(2) * 1000 < base)
                        assertTrue(rs.getString(3).contains("\"name\":\"kira词卡\"") && rs.getString(3).contains("\"正向\""))
                        assertTrue(rs.getString(4).contains("\"name\":\"导出测试\""))
                    }
                    st.executeQuery("SELECT guid, flds, tags, sfld FROM notes ORDER BY id").use { rs ->
                        rs.next()
                        assertEquals(n1.guid, rs.getString(1))
                        val fields = rs.getString(2).split('\u001f')
                        assertEquals(7, fields.size)
                        assertEquals("serendipity", fields[0])
                        assertEquals("/ˌserənˈdɪpəti/", fields[1])
                        assertEquals("机缘巧合<br>第二行 &lt;b&gt;", fields[2])
                        assertEquals("[sound:$soundName]", fields[5])
                        assertEquals("", fields[6])
                        assertEquals(" gre fun ", rs.getString(3))
                        assertEquals("serendipity", rs.getString(4))
                        rs.next()
                        assertEquals(n2.guid, rs.getString(1))
                        assertEquals("", rs.getString(3))
                        rs.next()
                        assertEquals(n3.guid, rs.getString(1))
                    }
                    // n1 良好 → 复习卡（type 2）；n2 重来 → 重学中（type 3，暂停后 queue −1）；n3 新卡
                    st.executeQuery("SELECT COUNT(*) FROM cards WHERE type = 2 AND queue = 2").use { rs -> rs.next(); assertEquals(1, rs.getInt(1)) }
                    st.executeQuery("SELECT COUNT(*) FROM cards WHERE type = 3").use { rs -> rs.next(); assertEquals(1, rs.getInt(1)) }
                    st.executeQuery("SELECT COUNT(*) FROM cards WHERE type = 0 AND queue = 0").use { rs -> rs.next(); assertEquals(1, rs.getInt(1)) }
                    st.executeQuery("SELECT due, ivl, left FROM cards WHERE type = 2").use { rs ->
                        rs.next()
                        assertTrue(rs.getLong(1) in 0L..400L) // 相对集合创建日的天数
                        assertTrue(rs.getLong(2) >= 1L)
                        assertEquals(0, rs.getInt(3))
                    }
                    st.executeQuery("SELECT queue, ivl, factor, due, data FROM cards WHERE nid = (SELECT id FROM notes WHERE guid = ?)".replace("?", "'${n2.guid}'")).use { rs ->
                        rs.next()
                        assertEquals(-1, rs.getInt(1)) // 暂停
                        assertTrue(rs.getLong(2) >= 1L)
                        assertTrue(rs.getLong(3) in 1300L..5000L)
                        assertTrue(rs.getLong(4) > base / 1000L) // 重学中：到期的 epoch 秒
                        assertTrue(rs.getString(5).startsWith("{\"s\":"))
                    }
                    st.executeQuery("SELECT COUNT(*), MIN(ease), MAX(ease), SUM(CASE WHEN type = 0 THEN 1 ELSE 0 END), SUM(CASE WHEN type = 1 THEN 1 ELSE 0 END) FROM revlog").use { rs ->
                        rs.next()
                        assertEquals(result.logs, rs.getInt(1))
                        assertTrue(rs.getInt(2) >= 1 && rs.getInt(3) <= 4)
                        assertEquals(2, rs.getInt(4))
                        assertEquals(2, rs.getInt(5))
                    }
                    st.executeQuery("SELECT COUNT(*) FROM revlog r JOIN cards c ON c.id = r.cid").use { rs -> rs.next(); assertEquals(result.logs, rs.getInt(1)) }
                    st.executeQuery("SELECT COUNT(DISTINCT id) FROM revlog").use { rs -> rs.next(); assertEquals(result.logs, rs.getInt(1)) }
                }
            }
        } finally {
            file.delete()
        }

        // 占位 anki2 也是合法库
        val stubReader = SqliteReader.open(entries.getValue("collection.anki2"))
        assertEquals(1, stubReader.rows("notes").count())
        assertTrue(stubReader.rows("notes").first().text("flds")!!.startsWith("Please update"))

        // 读回：另一个空库用自家导入器导入，词条 / 发音 / 进度都在
        val (context2, service2) = setup(UnconfinedTestDispatcher(testScheduler))
        context2.documents.enqueueImport(result.fileName, packed, "application/octet-stream")
        assertNull(service2.pickAndInspectApkg())
        val inspection = (service2.apkgState.value as ApkgJobState.Ready).inspection
        assertEquals(ApkgFormat.LEGACY_ANKI21, inspection.format)
        assertEquals(3, inspection.totalNotes)
        assertEquals(3, inspection.totalCards)
        assertEquals(2, inspection.cardsWithProgress)
        assertEquals(1, inspection.mediaFiles)
        assertEquals(1, inspection.notesWithAudio)
        val type = inspection.noteTypes.single()
        assertEquals(ApkgWriter.MODEL_NAME, type.name)
        assertEquals(ApkgFieldMapping(word = 0, meaning = 2, reading = 1, example = 3, note = 4), type.suggested)
        assertEquals(listOf("导出测试"), inspection.decks.map { it.localName })
        val report = service2.importApkg(service2.apkgHandle!!, ApkgImportOptions.defaults(inspection))
        assertEquals(3, report.notesImported)
        assertEquals(2, report.cardsWithProgress)
        assertEquals(1, report.audioAttached)
        assertEquals(result.logs, report.logsImported)
        assertTrue(report.errors.isEmpty())

        val back1 = service2.repo.findNoteByGuid(n1.guid)!!
        assertEquals("serendipity", back1.word)
        assertEquals("/ˌserənˈdɪpəti/", back1.reading)
        assertEquals("机缘巧合\n第二行 <b>", back1.meaning)
        assertEquals("A serendipity.", back1.example)
        assertEquals(setOf("gre", "fun"), back1.tagList.toSet())
        assertTrue(service2.hasAudio(back1))
        val back1Card = service2.cardsForNote(back1.id).single { it.direction == VocabSchema.Direction.FORWARD }
        assertFalse(back1Card.fsrs.isNew)
        assertEquals(2, back1Card.reps)
        val back2Card = service2.cardsForNote(service2.repo.findNoteByGuid(n2.guid)!!.id).single()
        assertEquals(CardQueue.SUSPENDED, back2Card.queue)
        assertEquals(1, back2Card.lapses)
        val back3Card = service2.cardsForNote(service2.repo.findNoteByGuid(n3.guid)!!.id).single()
        assertTrue(back3Card.fsrs.isNew)
        assertNotNull(service2.repo.findDeckByName("导出测试"))

        // 空词书不能导出
        val empty = service.createDeck("空")
        assertTrue(runCatching { service.exportApkg(empty.id) }.exceptionOrNull() is VocabException)
    }

    @Test
    fun `card and revlog field mapping follows anki conventions`() {
        assertEquals(2500L, ApkgExport.factorOf(null))
        assertEquals(2500L, ApkgExport.factorOf(5.0))
        assertEquals(1300L, ApkgExport.factorOf(10.0))
        assertTrue(ApkgExport.factorOf(1.0) > ApkgExport.factorOf(5.0))
        assertEquals(0L, ApkgExport.ankiInterval(0L))
        assertEquals(-600L, ApkgExport.ankiInterval(600_000L))
        assertEquals(1L, ApkgExport.ankiInterval(day))
        assertEquals(3L, ApkgExport.ankiInterval(3 * day + 1000))
        assertEquals(0, ApkgExport.revlogType(VocabSchema.LogKind.LEARN_SESSION))
        assertEquals(1, ApkgExport.revlogType(VocabSchema.LogKind.REVIEW))
        assertEquals(2, ApkgExport.revlogType(VocabSchema.LogKind.RELEARN))
        assertEquals(4, ApkgExport.revlogType(VocabSchema.LogKind.MANUAL))
        assertEquals(ApkgWriter.ORD_FORWARD, ApkgExport.ordOf(VocabSchema.Direction.FORWARD))
        assertEquals(ApkgWriter.ORD_REVERSE, ApkgExport.ordOf(VocabSchema.Direction.REVERSE))
        assertEquals(ApkgWriter.ORD_READING, ApkgExport.ordOf(VocabSchema.Direction.READING))
        assertEquals(0xa9993e36L, ApkgWriter.fieldChecksum("<b>abc</b>")) // sha1("abc") = a9993e36… → 前 8 位
    }
}
