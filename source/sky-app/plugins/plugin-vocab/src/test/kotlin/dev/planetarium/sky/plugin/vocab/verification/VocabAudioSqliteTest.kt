package dev.planetarium.sky.plugin.vocab.verification

import dev.planetarium.sky.plugin.vocab.core.PlayPriority
import dev.planetarium.sky.plugin.vocab.core.VocabException
import dev.planetarium.sky.plugin.vocab.core.VocabService
import dev.planetarium.sky.plugin.vocab.core.pickAudioForNote
import dev.planetarium.sky.pluginapi.testing.FakeDocumentPicker
import org.junit.Assert.assertNull
import dev.planetarium.sky.plugin.vocab.data.AudioRefs
import dev.planetarium.sky.plugin.vocab.data.NoteDraft
import dev.planetarium.sky.plugin.vocab.ext.VocabExtension
import dev.planetarium.sky.plugin.vocab.ext.VocabPorts
import dev.planetarium.sky.pluginapi.PipeValue
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.util.Base64

/**
 * 【真实 SQLite 测试】词条发音文件：存入插件存储、写回 audio_ref、去重、通过「请求播放发音」端口送出（真实 SQLite）。
 */
@OptIn(ExperimentalCoroutinesApi::class)
class VocabAudioSqliteTest {

    @Test
    fun `attachAudio stores the file once writes audio_ref and requestAudio ships it`() = runTest {
        val context = SqlitePluginContext.create(UnconfinedTestDispatcher(testScheduler))
        val service = VocabService(context, clock = { 1_700_000_000_000L }, pronunciation = VocabExtension.pronunciation(context))
        service.ensureSchema()
        val deck = service.createDeck("日语 N2")
        val a = service.createNote(deck.id, NoteDraft(word = "勉強", reading = "べんきょう", meaning = "学习", audioRef = "benkyou.mp3"))
        val b = service.createNote(deck.id, NoteDraft(word = "先生", reading = "せんせい", meaning = "老师"))
        assertFalse(service.hasAudio(a))

        val mp3 = ByteArray(5000) { (it * 7 % 251).toByte() }
        val ref = service.attachAudio(a.id, mp3, "mp3")
        assertEquals(AudioRefs.PREFIX + "audio/" + AudioRefs.sha256Hex(mp3) + ".mp3", ref)
        val stored = service.getNote(a.id)!!
        assertEquals(ref, stored.audioRef)
        assertTrue(service.hasAudio(stored))
        assertArrayEquals(mp3, context.fake.storage.readBytes(AudioRefs.storagePath(ref)!!))

        // 相同内容只存一份；不同词条可以共用同一文件
        val ref2 = service.attachAudio(b.id, mp3, ".MP3")
        assertEquals(ref, ref2)
        assertEquals(1, context.fake.storage.listFiles(AudioRefs.DIR).size)

        // 不支持的格式 / 空文件 / 不存在的词条
        try {
            service.attachAudio(b.id, mp3, "exe")
            fail()
        } catch (e: VocabException) {
            assertTrue(e.message!!.contains("不支持"))
        }
        try {
            service.attachAudio(b.id, ByteArray(0), "mp3")
            fail()
        } catch (e: VocabException) {
            assertNotNull(e.message)
        }
        try {
            service.attachAudio(9999L, mp3, "mp3")
            fail()
        } catch (e: VocabException) {
            assertTrue(e.message!!.contains("不存在"))
        }

        // 送出：未连线 → false；连线后 → BlobRef 句柄零拷贝流字节与格式正确
        assertFalse(service.requestAudio(stored, "review:${a.id}"))
        context.fake.pipes.activeWiredPorts += VocabPorts.PRONOUNCE_OUT.portId
        assertTrue(service.requestAudio(stored, "review:${a.id}", PlayPriority.NORMAL))
        val packet = context.fake.pipes.emittedPackets.single()
        val blobRef = packet.payload["clip"] as PipeValue.BlobRef
        assertEquals("audio/mpeg", blobRef.mimeType)
        assertArrayEquals(mp3, context.fake.blobs.openBlobStream(blobRef.token)!!.use { it.readBytes() })
        assertEquals(PipeValue.Text("勉強"), packet.payload["label"])
        assertEquals(PipeValue.Text("normal"), packet.payload["priority"])
    }

    @Test
    fun `audio can be attached from a picked file detached and unreferenced files pruned`() = runTest {
        val context = SqlitePluginContext.create(UnconfinedTestDispatcher(testScheduler))
        val service = VocabService(context, clock = { 1_700_000_000_000L })
        service.ensureSchema()
        val deck = service.createDeck("手动发音")
        val a = service.createNote(deck.id, NoteDraft(word = "apple"))
        val b = service.createNote(deck.id, NoteDraft(word = "banana"))
        val mp3 = ByteArray(2000) { (it % 7).toByte() }

        context.documents.enqueueImport("apple.MP3", mp3, "audio/mpeg")
        val message = service.pickAudioForNote(a.id)
        assertTrue(message!!.contains("apple.MP3"))
        assertEquals("imports", context.documents.pickCalls.single().targetPrefix)
        assertTrue(service.hasAudio(service.getNote(a.id)!!))
        assertTrue(context.fake.storage.listFiles("imports", inCache = true).isEmpty())

        // 同一文件给第二个词条：共用一份
        context.documents.enqueueImport("apple.mp3", mp3, "audio/mpeg")
        service.pickAudioForNote(b.id)
        assertEquals(1, context.fake.storage.listFiles(AudioRefs.DIR).size)
        assertEquals(service.getNote(a.id)!!.audioRef, service.getNote(b.id)!!.audioRef)

        // 取消 → null；无扩展名 / 不支持的格式 → 明确的错误
        assertNull(service.pickAudioForNote(a.id))
        context.documents.enqueueImport("noext", mp3, "application/octet-stream")
        try {
            service.pickAudioForNote(a.id)
            fail()
        } catch (e: VocabException) {
            assertTrue(e.message!!.contains("扩展名"))
        }
        context.documents.enqueueImport("virus.exe", mp3, "application/octet-stream")
        try {
            service.pickAudioForNote(a.id)
            fail()
        } catch (e: VocabException) {
            assertTrue(e.message!!.contains("不支持"))
        }

        // 移除 a 的发音：文件仍被 b 引用 → 保留；再移除 b → 文件删除
        service.detachAudio(a.id)
        assertNull(service.getNote(a.id)!!.audioRef)
        assertEquals(1, context.fake.storage.listFiles(AudioRefs.DIR).size)
        service.detachAudio(b.id)
        assertEquals(0, context.fake.storage.listFiles(AudioRefs.DIR).size)
        assertEquals(0, service.pruneUnreferencedAudio())
    }
}
