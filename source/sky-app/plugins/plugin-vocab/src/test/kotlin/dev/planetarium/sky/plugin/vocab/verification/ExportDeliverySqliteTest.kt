package dev.planetarium.sky.plugin.vocab.verification

import dev.planetarium.sky.plugin.vocab.core.BACKUP_ZIP_JSON_ENTRY
import dev.planetarium.sky.plugin.vocab.core.ExportDelivery
import dev.planetarium.sky.plugin.vocab.core.VocabException
import dev.planetarium.sky.plugin.vocab.core.VocabService
import dev.planetarium.sky.plugin.vocab.core.exportAnkiBasic
import dev.planetarium.sky.plugin.vocab.core.exportBackupZip
import dev.planetarium.sky.plugin.vocab.core.exportMime
import dev.planetarium.sky.plugin.vocab.core.importBackupZip
import dev.planetarium.sky.plugin.vocab.core.saveExportAs
import dev.planetarium.sky.plugin.vocab.core.shareExport
import dev.planetarium.sky.plugin.vocab.data.AudioRefs
import dev.planetarium.sky.plugin.vocab.data.NoteDraft
import dev.planetarium.sky.pluginapi.testing.FakeDocumentPicker
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.ByteArrayInputStream
import java.util.zip.ZipInputStream

/** 【真实 SQLite 测试】导出交给用户（另存为 / 分享）与含发音的 zip 完整备份往返。 */
@OptIn(ExperimentalCoroutinesApi::class)
class ExportDeliverySqliteTest {

    private val now = 1_700_000_000_000L

    @Test
    fun `exports can be saved and shared through the host contract`() = runTest {
        val context = SqlitePluginContext.create(UnconfinedTestDispatcher(testScheduler))
        val service = VocabService(context, clock = { now })
        service.ensureSchema()
        val deck = service.createDeck("导出")
        service.createNote(deck.id, NoteDraft(word = "apple", meaning = "苹果"))
        val export = service.exportAnkiBasic(deck.id)

        val saved = service.saveExportAs(export.fileName) as ExportDelivery.Saved
        assertEquals(export.fileName, saved.displayName)
        assertEquals(export.bytes.toLong(), saved.sizeBytes)
        context.documents.savedDocuments.single().let {
            assertEquals("exports/${export.fileName}", it.sourceRelativePath)
            assertEquals("text/plain", it.mimeType)
            assertEquals(export.text, String(it.bytes, Charsets.UTF_8))
        }
        assertEquals(ExportDelivery.Shared, service.shareExport(export.fileName))
        assertEquals("text/plain", context.documents.sharedDocuments.single().mimeType)

        context.documents.cancelNextSave = true
        assertEquals(ExportDelivery.Cancelled, service.saveExportAs(export.fileName))
        assertTrue((service.saveExportAs("nope.txt") as ExportDelivery.Failed).message.contains("不存在"))
        assertTrue((service.saveExportAs("../x.txt") as ExportDelivery.Failed).message.contains("非法"))
        context.documents.available = false
        assertTrue((service.saveExportAs(export.fileName) as ExportDelivery.Failed).message.contains("尚未开放"))
        assertTrue((service.shareExport(export.fileName) as ExportDelivery.Failed).message.contains("尚未开放"))
        assertEquals("application/json", exportMime("vocab-backup-1.json"))
        assertEquals("application/zip", exportMime("vocab-backup-1.zip"))
        assertEquals("text/csv", exportMime("revlog.csv"))
    }

    @Test
    fun `zip backup round-trips notes and audio files`() = runTest {
        val source = SqlitePluginContext.create(UnconfinedTestDispatcher(testScheduler))
        val from = VocabService(source, clock = { now })
        from.ensureSchema()
        val deck = from.createDeck("备份源")
        val spoken = from.createNote(deck.id, NoteDraft(word = "勉強", reading = "べんきょう", meaning = "学习"))
        from.createNote(deck.id, NoteDraft(word = "先生", meaning = "老师"))
        val mp3 = ByteArray(3000) { (it * 3 % 251).toByte() }
        val ref = from.attachAudio(spoken.id, mp3, "mp3")

        val zip = from.exportBackupZip()
        assertTrue(zip.isBinary)
        assertEquals(1, zip.audioFiles)
        assertEquals(0, zip.audioSkipped)
        val bytes = source.fake.storage.readBytes("exports/${zip.fileName}")!!
        assertEquals(zip.bytes, bytes.size)
        val names = mutableListOf<String>()
        ZipInputStream(ByteArrayInputStream(bytes)).use { z ->
            while (true) {
                val e = z.nextEntry ?: break
                names += e.name
                z.closeEntry()
            }
        }
        assertEquals(listOf(BACKUP_ZIP_JSON_ENTRY, AudioRefs.storagePath(ref)!!), names)

        val target = SqlitePluginContext.create(UnconfinedTestDispatcher(testScheduler))
        val to = VocabService(target, clock = { now })
        to.ensureSchema()
        target.documents.enqueueImport(zip.fileName, bytes, "application/zip")
        val report = to.importBackupZip()!!
        assertEquals(2, report.imported)
        assertEquals(1, report.audioRestored)
        assertTrue(report.summary().contains("恢复发音文件 1 个"))
        val restored = to.repo.findNoteByGuid(spoken.guid)!!
        assertEquals(ref, restored.audioRef)
        assertTrue(to.hasAudio(restored))
        assertArrayEquals(mp3, target.fake.storage.readBytes(AudioRefs.storagePath(ref)!!))
        assertTrue(target.fake.storage.listFiles("imports", inCache = true).isEmpty())

        // 再导一次：按 guid 更新，发音文件已存在不重写
        target.documents.enqueueImport(zip.fileName, bytes, "application/zip")
        val again = to.importBackupZip()!!
        assertEquals(2, again.updated)
        assertEquals(0, again.audioRestored)
        assertEquals(1, target.fake.storage.listFiles(AudioRefs.DIR).size)

        // 取消 → null；不是 zip → 明确报错
        assertNull(to.importBackupZip())
        target.documents.enqueueImport("junk.zip", ByteArray(100) { 1 }, "application/zip")
        try {
            to.importBackupZip()
            fail()
        } catch (e: VocabException) {
            assertTrue(e.message, e.message!!.contains("zip") || e.message!!.contains("备份"))
        }
    }
}
