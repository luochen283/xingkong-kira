package dev.planetarium.sky.plugin.vocab.verification

import dev.planetarium.sky.plugin.vocab.compat.ApkgFormat
import dev.planetarium.sky.plugin.vocab.core.ApkgDeckMode
import dev.planetarium.sky.plugin.vocab.core.ApkgFieldMapping
import dev.planetarium.sky.plugin.vocab.core.ApkgImportOptions
import dev.planetarium.sky.plugin.vocab.core.ApkgJobState
import dev.planetarium.sky.plugin.vocab.core.VocabService
import dev.planetarium.sky.plugin.vocab.core.discardApkg
import dev.planetarium.sky.plugin.vocab.core.easeToDifficulty
import dev.planetarium.sky.plugin.vocab.core.importApkg
import dev.planetarium.sky.plugin.vocab.core.pickAndInspectApkg
import dev.planetarium.sky.plugin.vocab.core.startApkgImport
import dev.planetarium.sky.plugin.vocab.data.VocabSchema
import dev.planetarium.sky.plugin.vocab.fsrs.FsrsState
import dev.planetarium.sky.plugin.vocab.session.CardQueue
import dev.planetarium.sky.pluginapi.testing.FakeDocumentPicker
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 【真实 SQLite 测试】.apkg 导入端到端（真实 SQLite + FakeDocumentPicker + FakePluginStorage + FakeMediaStore）：
 * 词条 / 词书 / 字段对应 / 学习进度（重放与合成）/ 媒体 / 幂等重导 / 单词书模式 / 不支持的新格式 / 后台任务与缓存清理。
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ApkgImportSqliteTest {

    private val now = 1_700_000_000_000L

    private fun fixture(name: String): ByteArray =
        checkNotNull(javaClass.getResourceAsStream("/fixtures/$name")) { "缺少夹具 $name" }.use { it.readBytes() }

    private fun pick(context: SqlitePluginContext, name: String = "legacy-sample.apkg") {
        context.documents.enqueueImport("Legacy Sample.apkg", fixture(name), "application/zip")
    }

    @Test
    fun `legacy apkg imports notes progress media and re-import is idempotent`() = runTest {
        val context = SqlitePluginContext.create(UnconfinedTestDispatcher(testScheduler))
        val service = VocabService(context, clock = { now })
        service.ensureSchema()

        pick(context)
        assertNull(service.pickAndInspectApkg())
        val inspection = (service.apkgState.value as ApkgJobState.Ready).inspection
        assertEquals(ApkgFormat.LEGACY_ANKI21, inspection.format)
        assertEquals("Legacy Sample.apkg", inspection.fileName)
        assertEquals(606, inspection.totalNotes)
        assertEquals(609, inspection.totalCards)
        assertEquals(4, inspection.cardsWithProgress)
        assertEquals(7, inspection.revlogEntries)
        assertEquals(5, inspection.mediaFiles)
        assertEquals(3, inspection.notesWithAudio)
        assertEquals(1, inspection.notesWithImages)
        assertEquals(listOf("Basic", "日本語 単語", "Cloze"), inspection.noteTypes.map { it.name })
        assertEquals(listOf(602, 3, 1), inspection.noteTypes.map { it.noteCount })
        val jp = inspection.noteTypes[1]
        assertEquals(ApkgFieldMapping(word = 0, meaning = 2, reading = 1, example = 3, note = 4), jp.suggested)
        assertEquals("勉強", jp.sample[0])
        assertEquals(ApkgFieldMapping(word = 0, meaning = 1), inspection.noteTypes[0].suggested)
        assertEquals(ApkgFieldMapping(word = 0, meaning = 1), inspection.noteTypes[2].suggested)
        assertEquals(listOf("English Basic", "日本語 / N2 単語", "Default"), inspection.decks.map { it.localName })
        assertEquals(listOf(602, 3, 1), inspection.decks.map { it.noteCount })
        assertEquals(listOf("imports"), context.documents.pickCalls.map { it.targetPrefix })
        assertEquals(1, context.fake.storage.listFiles("imports", inCache = true).size)

        val handle = service.apkgHandle!!
        val report = service.importApkg(handle, ApkgImportOptions.defaults(inspection))
        assertEquals(606, report.notesImported)
        assertEquals(0, report.notesUpdated)
        assertEquals(0, report.notesFailed)
        assertEquals(3, report.decksCreated)
        assertEquals(3, report.cardsWithProgress)
        assertEquals(1, report.cardsReset)
        assertEquals(6, report.logsImported)
        assertEquals(2, report.audioAttached)
        assertEquals(1, report.imagesAttached)
        assertEquals(1, report.mediaMissing)
        assertEquals(0, report.mediaSkipped)
        assertTrue(report.errors.isEmpty())

        // 词书与词条
        val jpDeck = service.repo.findDeckByName("日本語 / N2 単語")!!
        val enDeck = service.repo.findDeckByName("English Basic")!!
        val defaultDeck = service.repo.findDeckByName("Default")!!
        assertEquals(3, service.countNotes(jpDeck.id))
        assertEquals(602, service.countNotes(enDeck.id))
        assertEquals(1, service.countNotes(defaultDeck.id))

        val benkyou = service.repo.findNoteByGuid("jpGuid0001")!!
        assertEquals(jpDeck.id, benkyou.deckId)
        assertEquals("勉強", benkyou.word)
        assertEquals("べんきょう", benkyou.reading)
        assertEquals("学习；用功\n& study", benkyou.meaning)
        assertEquals("毎日勉強します。", benkyou.example)
        assertEquals("", benkyou.note)
        assertEquals(setOf("n2", "jlpt"), benkyou.tagList.toSet())
        assertEquals("import:apkg", benkyou.source)
        assertTrue(service.hasAudio(benkyou))
        assertNotNull(benkyou.imageRef)

        val gakkou = service.repo.findNoteByGuid("jpGuid0003")!!
        assertTrue(gakkou.note.length > 6000)
        assertTrue(gakkou.note.endsWith("【END】"))
        assertEquals("学校 school", gakkou.meaning)
        assertTrue(service.hasAudio(gakkou))

        val sensei = service.repo.findNoteByGuid("jpGuid0002")!!
        assertFalse(service.hasAudio(sensei)) // missing.mp3 不在包里

        val cloze = service.repo.findNoteByGuid("clzGuid001")!!
        assertEquals("The capital of France is Paris.", cloze.word)
        assertEquals("geography", cloze.meaning)
        assertEquals(defaultDeck.id, cloze.deckId)

        val serendipity = service.repo.findNoteByGuid("enGuid0001")!!
        assertEquals(enDeck.id, serendipity.deckId) // 筛选牌组 → 原牌组
        assertEquals("机缘巧合\nthe occurrence of events by chance", serendipity.meaning)

        // 学习进度：重放
        val benkyouCard = service.cardsForNote(benkyou.id).single { it.direction == VocabSchema.Direction.FORWARD }
        assertFalse(benkyouCard.fsrs.isNew)
        assertEquals(4, benkyouCard.reps)
        assertEquals(1, benkyouCard.lapses)
        assertEquals(CardQueue.forState(benkyouCard.fsrs.state), benkyouCard.queue)
        val benkyouLogs = service.repo.logsForCard(benkyouCard.id, 10)
        assertEquals(4, benkyouLogs.size)
        assertEquals(listOf(3, 1, 3, 3), benkyouLogs.sortedBy { it.reviewMs }.map { it.rating })
        assertEquals(VocabSchema.LogKind.LEARN, benkyouLogs.minByOrNull { it.reviewMs }!!.kind)

        // 合成（暂停的复习卡，无记录、无 FSRS 数据）
        val gakkouCard = service.cardsForNote(gakkou.id).single { it.direction == VocabSchema.Direction.FORWARD }
        assertEquals(CardQueue.SUSPENDED, gakkouCard.queue)
        assertEquals(FsrsState.REVIEW, gakkouCard.fsrs.state)
        assertEquals(20.0, gakkouCard.fsrs.stability!!, 1e-9)
        assertEquals(easeToDifficulty(2100), gakkouCard.fsrs.difficulty!!, 1e-9)
        assertEquals((1_600_000_000L + 30L * 86_400L) * 1000L, gakkouCard.fsrs.dueEpochMs)
        assertEquals(6, gakkouCard.reps)
        assertEquals(2, gakkouCard.lapses)
        assertTrue(service.repo.logsForCard(gakkouCard.id, 10).isEmpty())

        // 在学无记录 → 新卡
        val senseiCard = service.cardsForNote(sensei.id).single { it.direction == VocabSchema.Direction.FORWARD }
        assertTrue(senseiCard.fsrs.isNew)
        assertEquals(CardQueue.NEW, senseiCard.queue)

        // 手动调整的记录被忽略
        val serendipityCard = service.cardsForNote(serendipity.id).single()
        assertEquals(2, serendipityCard.reps)
        assertEquals(2, service.repo.logsForCard(serendipityCard.id, 10).size)

        // 再导一次：按 guid 全部更新、不重复、不覆盖进度、不重复日志
        service.discardApkg() // 直接调用 importApkg 时状态机仍停在 Ready，这里手动收尾（页面流程由 startApkgImport 收尾）
        assertEquals(ApkgJobState.Idle, service.apkgState.value)
        assertTrue(context.fake.storage.listFiles("imports", inCache = true).isEmpty())
        pick(context)
        assertNull(service.pickAndInspectApkg())
        val again = service.importApkg(service.apkgHandle!!, ApkgImportOptions.defaults(inspection))
        assertEquals(0, again.notesImported)
        assertEquals(606, again.notesUpdated)
        assertEquals(0, again.decksCreated)
        assertEquals(0, again.cardsWithProgress)
        assertEquals(0, again.logsImported)
        assertEquals(0, again.audioAttached)
        assertEquals(0, again.imagesAttached)
        assertEquals(606, service.repo.allNotes().size)
        assertEquals(4, service.repo.logsForCard(benkyouCard.id, 10).size)
        assertEquals(4, service.cardsForNote(benkyou.id).single { it.direction == VocabSchema.Direction.FORWARD }.reps)
    }

    @Test
    fun `single deck mode with notetype filter and progress disabled`() = runTest {
        val context = SqlitePluginContext.create(UnconfinedTestDispatcher(testScheduler))
        val service = VocabService(context, clock = { now })
        service.ensureSchema()
        val target = service.createDeck("合并词书")
        pick(context)
        assertNull(service.pickAndInspectApkg())
        val inspection = (service.apkgState.value as ApkgJobState.Ready).inspection
        val options = ApkgImportOptions.defaults(inspection).copy(
            deckMode = ApkgDeckMode.SINGLE_DECK,
            targetDeckId = target.id,
            includedNoteTypes = setOf(1600000000002L),
            importProgress = false,
            importMedia = false,
            mappings = mapOf(1600000000002L to ApkgFieldMapping(word = 0, meaning = 2, reading = 1, example = null, note = null)),
        )
        val report = service.importApkg(service.apkgHandle!!, options)
        assertEquals(3, report.notesImported)
        assertEquals(0, report.decksCreated)
        assertEquals(0, report.cardsWithProgress)
        assertEquals(0, report.audioAttached)
        assertEquals(1, service.listDecks().size)
        assertEquals(3, service.countNotes(target.id))
        val benkyou = service.repo.findNoteByGuid("jpGuid0001")!!
        // 未对应的例文 / 備考 / 音声 附加到备注（音声字段去掉 [sound:] 后为空，不附加）
        assertEquals("例文：毎日勉強します。", benkyou.note)
        assertFalse(service.hasAudio(benkyou))
        assertNull(benkyou.imageRef)
        assertTrue(service.cardsForNote(benkyou.id).all { it.fsrs.isNew })
    }

    @Test
    fun `corrupted package is rejected and cache file removed`() = runTest {
        val context = SqlitePluginContext.create(UnconfinedTestDispatcher(testScheduler))
        val service = VocabService(context, clock = { now })
        service.ensureSchema()
        pick(context, "new-format.apkg")
        val message = service.pickAndInspectApkg()
        assertNotNull(message)
        assertTrue(message, message!!.contains("无法解压"))
        assertEquals(ApkgJobState.Idle, service.apkgState.value)
        assertNull(service.apkgHandle)
        assertTrue(context.fake.storage.listFiles("imports", inCache = true).isEmpty())

        // 用户取消 → 无提示、状态不变
        assertNull(service.pickAndInspectApkg())
        assertEquals(ApkgJobState.Idle, service.apkgState.value)

        // 宿主未开放 → 文案
        context.documents.available = false
        assertTrue(service.pickAndInspectApkg()!!.contains("未开放"))
    }

    @Test
    fun `latest zstd apkg imports notes progress and media end to end`() = runTest {
        val context = SqlitePluginContext.create(UnconfinedTestDispatcher(testScheduler))
        val service = VocabService(context, clock = { now })
        service.ensureSchema()
        context.documents.enqueueImport("Latest Sample.apkg", fixture("latest-sample.apkg"), "application/octet-stream")
        assertNull(service.pickAndInspectApkg())
        val inspection = (service.apkgState.value as ApkgJobState.Ready).inspection
        assertEquals(ApkgFormat.NEW_ANKI21B, inspection.format)
        assertEquals(46, inspection.totalNotes)
        assertEquals(49, inspection.totalCards)
        assertEquals(4, inspection.cardsWithProgress)
        assertEquals(7, inspection.revlogEntries)
        assertEquals(4, inspection.mediaFiles)
        assertEquals(3, inspection.notesWithAudio)
        assertEquals(1, inspection.notesWithImages)
        assertEquals(listOf("Basic", "日本語 単語", "Cloze"), inspection.noteTypes.map { it.name })
        assertEquals(listOf(42, 3, 1), inspection.noteTypes.map { it.noteCount })
        assertEquals(ApkgFieldMapping(word = 0, meaning = 2, reading = 1, example = 3, note = 4), inspection.noteTypes[1].suggested)
        assertTrue(inspection.noteTypes[2].isCloze)
        assertEquals(listOf("English Basic", "日本語 / N2 単語", "Default"), inspection.decks.map { it.localName })
        assertTrue(inspection.warnings.toString(), inspection.warnings.isEmpty())

        val report = service.importApkg(service.apkgHandle!!, ApkgImportOptions.defaults(inspection))
        assertEquals(46, report.notesImported)
        assertEquals(3, report.decksCreated)
        assertEquals(3, report.cardsWithProgress)
        assertEquals(1, report.cardsReset)
        assertEquals(6, report.logsImported)
        assertEquals(2, report.audioAttached)
        assertEquals(1, report.imagesAttached)
        assertEquals(1, report.mediaMissing)
        assertEquals(0, report.mediaSkipped)
        assertTrue(report.errors.toString(), report.errors.isEmpty())

        val benkyou = service.repo.findNoteByGuid("jpGuid0001")!!
        assertEquals("勉強", benkyou.word)
        assertEquals("学习；用功\n& study", benkyou.meaning)
        assertTrue(service.hasAudio(benkyou))
        assertNotNull(benkyou.imageRef)
        val audioFile = context.fake.storage.listFiles("audio").single { it.endsWith(".mp3") && service.repo.findNoteByGuid("jpGuid0001")!!.audioRef!!.endsWith(it.substringAfterLast('/')) }
        assertEquals(3000, context.fake.storage.readBytes(audioFile)!!.size)
        val gakkou = service.repo.findNoteByGuid("jpGuid0003")!!
        assertTrue(service.hasAudio(gakkou))
        assertTrue(gakkou.note.endsWith("【END】"))
        assertEquals("The capital of France is Paris.", service.repo.findNoteByGuid("clzGuid001")!!.word)
        val enDeck = service.repo.findDeckByName("English Basic")!!
        assertEquals(enDeck.id, service.repo.findNoteByGuid("enGuid0001")!!.deckId)
        val benkyouCard = service.cardsForNote(benkyou.id).single { it.direction == VocabSchema.Direction.FORWARD }
        assertEquals(4, benkyouCard.reps)
        assertEquals(4, service.repo.logsForCard(benkyouCard.id, 10).size)
        val gakkouCard = service.cardsForNote(gakkou.id).single { it.direction == VocabSchema.Direction.FORWARD }
        assertEquals(CardQueue.SUSPENDED, gakkouCard.queue)
        assertEquals(FsrsState.REVIEW, gakkouCard.fsrs.state)
        service.discardApkg()
        assertTrue(context.fake.storage.listFiles("imports", inCache = true).isEmpty())
    }

    @Test
    fun `background job reports progress finishes and cleans the cache file`() = runTest {
        val context = SqlitePluginContext.create(UnconfinedTestDispatcher(testScheduler))
        val service = VocabService(context, clock = { now })
        service.ensureSchema()
        pick(context)
        assertNull(service.pickAndInspectApkg())
        val inspection = (service.apkgState.value as ApkgJobState.Ready).inspection
        service.startApkgImport(ApkgImportOptions.defaults(inspection))
        service.apkgJob!!.join()
        val done = service.apkgState.value as ApkgJobState.Done
        assertEquals(606, done.report.notesImported)
        assertNull(service.apkgHandle)
        assertTrue(context.fake.storage.listFiles("imports", inCache = true).isEmpty())
        assertEquals(606, service.repo.allNotes().size)
    }
}
