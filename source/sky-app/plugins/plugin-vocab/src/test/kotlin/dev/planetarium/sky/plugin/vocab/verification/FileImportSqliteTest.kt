package dev.planetarium.sky.plugin.vocab.verification

import dev.planetarium.sky.plugin.vocab.core.MAX_BACKUP_FILE_BYTES
import dev.planetarium.sky.plugin.vocab.core.MAX_TEXT_FILE_BYTES
import dev.planetarium.sky.plugin.vocab.core.TextFileResult
import dev.planetarium.sky.plugin.vocab.core.VocabService
import dev.planetarium.sky.plugin.vocab.core.exportBackupJson
import dev.planetarium.sky.plugin.vocab.core.importBackupJson
import dev.planetarium.sky.plugin.vocab.core.importText
import dev.planetarium.sky.plugin.vocab.core.pickTextFile
import dev.planetarium.sky.plugin.vocab.data.NoteDraft
import dev.planetarium.sky.pluginapi.testing.FakeDocumentPicker
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.charset.Charset

/**
 * 【真实 SQLite 测试】从文件导入文本 / 恢复备份（FakeDocumentPicker + FakePluginStorage + 真实 SQLite）：
 * 编码识别（UTF-8 BOM / GB18030 / UTF-16LE）、二进制拒绝、取消、宿主未开放、缓存文件清理、JSON 备份文件恢复。
 */
@OptIn(ExperimentalCoroutinesApi::class)
class FileImportSqliteTest {

    private val now = 1_700_000_000_000L

    @Test
    fun `text files are decoded by charset and fed to the existing importer`() = runTest {
        val context = SqlitePluginContext.create(UnconfinedTestDispatcher(testScheduler))
        val service = VocabService(context, clock = { now })
        service.ensureSchema()
        val deck = service.createDeck("文件导入")

        // UTF-8 带 BOM 的 TSV（Anki 导出的典型形态）
        val bom = byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte())
        context.documents.enqueueImport("words.txt", bom + "serendipity\t机缘巧合\nephemeral\t短暂的\n".toByteArray(Charsets.UTF_8), "text/plain")
        val loaded = service.pickTextFile() as TextFileResult.Loaded
        assertEquals("words.txt", loaded.fileName)
        assertEquals("UTF-8", loaded.charset)
        assertTrue(loaded.text.startsWith("serendipity"))
        assertEquals("imports", context.documents.pickCalls.single().targetPrefix)
        assertTrue(context.fake.storage.listFiles("imports", inCache = true).isEmpty())
        val report = service.importText(deck.name, loaded.text, source = "import:file")
        assertEquals(2, report.imported)
        assertEquals(2, service.countNotes(deck.id))

        // 中文 Excel 导出的 GB18030（GBK）CSV
        val gb = Charset.forName("GB18030")
        context.documents.enqueueImport("词表.csv", "学校,school\r\n先生,teacher\r\n".toByteArray(gb), "text/csv")
        val gbLoaded = service.pickTextFile() as TextFileResult.Loaded
        assertEquals("GB18030", gbLoaded.charset)
        assertEquals("学校,school\r\n先生,teacher\r\n", gbLoaded.text)
        assertEquals(2, service.importText(deck.name, gbLoaded.text, source = "import:file").imported)
        assertEquals(4, service.countNotes(deck.id))

        // UTF-16LE 带 BOM
        context.documents.enqueueImport("u16.txt", byteArrayOf(0xFF.toByte(), 0xFE.toByte()) + "alpha\tA\n".toByteArray(Charsets.UTF_16LE), "text/plain")
        assertEquals("UTF-16LE", (service.pickTextFile() as TextFileResult.Loaded).charset)

        // 二进制 → 拒绝；取消 → Cancelled；宿主未开放 → Failed
        context.documents.enqueueImport("photo.png", byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0, 0, 0, 0x0D, 0x49), "image/png")
        val binary = service.pickTextFile() as TextFileResult.Failed
        assertTrue(binary.message, binary.message.contains("不是文本文件"))
        assertTrue(context.fake.storage.listFiles("imports", inCache = true).isEmpty())
        assertEquals(TextFileResult.Cancelled, service.pickTextFile())
        context.documents.available = false
        assertTrue((service.pickTextFile() as TextFileResult.Failed).message.contains("未开放"))
    }

    @Test
    fun `backup json file restores into a fresh library`() = runTest {
        val source = SqlitePluginContext.create(UnconfinedTestDispatcher(testScheduler))
        val from = VocabService(source, clock = { now })
        from.ensureSchema()
        val deck = from.createDeck("备份源")
        from.createNote(deck.id, NoteDraft(word = "勉強", reading = "べんきょう", meaning = "学习"))
        from.createNote(deck.id, NoteDraft(word = "先生", meaning = "老师", tags = "n2"))
        val backup = from.exportBackupJson()

        val target = SqlitePluginContext.create(UnconfinedTestDispatcher(testScheduler))
        val to = VocabService(target, clock = { now })
        to.ensureSchema()
        target.documents.enqueueImport(backup.fileName, backup.text.toByteArray(Charsets.UTF_8), "application/json")
        val loaded = to.pickTextFile(MAX_BACKUP_FILE_BYTES) as TextFileResult.Loaded
        assertEquals("imports", target.documents.pickCalls.single().targetPrefix)
        val report = to.importBackupJson(loaded.text)
        assertEquals(2, report.imported)
        val restored = to.repo.findDeckByName("备份源")!!
        assertEquals(2, to.countNotes(restored.id))
        assertEquals("べんきょう", to.listNotes(restored.id).first { it.word == "勉強" }.reading)
        assertTrue(target.fake.storage.listFiles("imports", inCache = true).isEmpty())
    }
}
