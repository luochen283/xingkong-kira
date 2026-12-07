package dev.planetarium.sky.plugin.vocab.compat

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.ByteArrayInputStream

/**
 * .apkg 读取：夹具 legacy-sample.apkg（606 条笔记 / 609 张卡 / 7 条复习记录 / 5 个媒体文件）与 new-format.apkg 由
 * tools/make_fixture_apkg.py 生成。
 */
class ApkgReaderTest {

    private fun fixture(name: String): ByteArray =
        checkNotNull(javaClass.getResourceAsStream("/fixtures/$name")) { "缺少夹具 $name（运行 tools/make_fixture_apkg.py）" }.use { it.readBytes() }

    @Test
    fun `reads legacy package metadata notes cards and revlog`() {
        val pkg = ApkgReader.readPackage(ByteArrayInputStream(fixture("legacy-sample.apkg")))
        assertTrue(pkg.supported)
        assertEquals(ApkgFormat.LEGACY_ANKI21, pkg.format)
        assertEquals(ApkgReader.ENTRY_ANKI21, pkg.collectionEntry)
        assertEquals(11L, pkg.schemaVersion)
        assertEquals(1_600_000_000L, pkg.creationEpochSec)
        assertEquals(2, pkg.packageVersion)
        assertFalse(pkg.mediaCompressed)
        assertTrue(pkg.warnings.isEmpty())

        assertEquals(3, pkg.noteTypes.size)
        val jp = pkg.noteTypes.getValue(1600000000002L)
        assertEquals("日本語 単語", jp.name)
        assertEquals(listOf("単語", "読み", "意味", "例文", "備考", "音声"), jp.fields)
        assertEquals(2, jp.templateCount)
        assertFalse(jp.isCloze)
        assertTrue(pkg.noteTypes.getValue(1600000000003L).isCloze)

        assertEquals(mapOf(1L to "Default", 1600000000101L to "日本語::N2 単語", 1600000000102L to "English Basic"), pkg.decks)
        assertEquals(5, pkg.mediaIndex.size)
        assertEquals("oto1.mp3", pkg.mediaIndex["0"])
        assertEquals("pic1.png", pkg.mediaIndex["1"])

        assertEquals(606, pkg.countNotes())
        assertEquals(609, pkg.countCards())
        assertEquals(7, pkg.countRevlog())

        val first = pkg.notes().first()
        assertEquals(1600000001001L, first.id)
        assertEquals("jpGuid0001", first.guid)
        assertEquals(listOf("n2", "jlpt"), first.tags)
        assertEquals(6, first.fields.size)
        assertEquals("[sound:oto1.mp3]", first.fields[5])
        // 备考字段 > 4 KB，走溢出页
        val gakkou = pkg.notes().first { it.guid == "jpGuid0003" }
        assertTrue(gakkou.fields[4].length > 6000)
        assertTrue(gakkou.fields[4].endsWith("【END】"))

        val reviewCard = pkg.cards().first { it.id == 1600000001101L }
        assertEquals(2, reviewCard.type)
        assertEquals(2, reviewCard.queue)
        assertEquals(7L, reviewCard.ivl)
        assertTrue(reviewCard.hasProgress)
        assertFalse(reviewCard.suspended)
        val filtered = pkg.cards().first { it.id == 1600000002101L }
        assertEquals(1600000000102L, filtered.homeDeckId)
        assertTrue(pkg.cards().first { it.id == 1600000001301L }.suspended)

        val revlog = pkg.revlog().toList()
        assertEquals(7, revlog.size)
        assertEquals(6, revlog.count { it.isRating })
        assertEquals(4, revlog.count { it.cardId == 1600000001101L })
    }

    @Test
    fun `streams only wanted media and skips oversized entries`() = runTest {
        val pkg = ApkgReader.readPackage(ByteArrayInputStream(fixture("legacy-sample.apkg")))
        val seen = LinkedHashMap<String, Int>()
        ApkgReader.streamMedia(
            ByteArrayInputStream(fixture("legacy-sample.apkg")),
            pkg.mediaIndex,
            wanted = setOf("oto1.mp3", "pic1.png", "huge.mp3", "not-in-package.mp3"),
            maxBytes = 10_000L,
        ) { name, bytes -> seen[name] = bytes?.size ?: -1 }
        assertEquals(setOf("oto1.mp3", "pic1.png", "huge.mp3"), seen.keys)
        assertEquals(3000, seen["oto1.mp3"])
        assertTrue(seen.getValue("pic1.png") > 30)
        assertEquals(-1, seen["huge.mp3"])

        var png: ByteArray? = null
        ApkgReader.streamMedia(ByteArrayInputStream(fixture("legacy-sample.apkg")), pkg.mediaIndex, setOf("pic1.png"), 1L shl 20) { _, bytes -> png = bytes }
        val header = png!!.copyOfRange(0, 4)
        assertEquals(0x89, header[0].toInt() and 0xFF)
        assertEquals('P'.code, header[1].toInt())
        assertEquals('N'.code, header[2].toInt())
        assertEquals('G'.code, header[3].toInt())
    }

    @Test
    fun `reads the latest zstd package with schema 18 tables and protobuf media index`() {
        val pkg = ApkgReader.readPackage(ByteArrayInputStream(fixture("latest-sample.apkg")))
        assertTrue(pkg.supported)
        assertEquals(ApkgFormat.NEW_ANKI21B, pkg.format)
        assertEquals(ApkgReader.ENTRY_ANKI21B, pkg.collectionEntry)
        assertEquals(18L, pkg.schemaVersion)
        assertEquals(1_600_000_000L, pkg.creationEpochSec)
        assertEquals(3, pkg.packageVersion)
        assertTrue(pkg.mediaCompressed)
        assertTrue(pkg.warnings.toString(), pkg.warnings.isEmpty())

        // 笔记类型来自 notetypes / fields（WITHOUT ROWID）/ templates 表；种类来自 config 的 protobuf
        assertEquals(listOf("Basic", "日本語 単語", "Cloze"), pkg.noteTypes.values.map { it.name })
        val jp = pkg.noteTypes.getValue(1600000000002L)
        assertEquals(listOf("単語", "読み", "意味", "例文", "備考", "音声"), jp.fields)
        assertEquals(2, jp.templateCount)
        assertFalse(jp.isCloze)
        assertTrue(pkg.noteTypes.getValue(1600000000003L).isCloze)
        assertEquals(listOf("Text", "Back Extra"), pkg.noteTypes.getValue(1600000000003L).fields)
        assertEquals(1, pkg.noteTypes.getValue(1600000000001L).templateCount)

        // 牌组来自 decks 表（\u001f 分隔层级）
        assertEquals("日本語::N2 単語", pkg.decks[1600000000101L])
        assertEquals("English Basic", pkg.decks[1600000000102L])
        assertEquals("筛选::到期", pkg.decks[1600000000999L])

        // 媒体索引来自 zstd 压缩的 protobuf MediaEntries，条目按序号命名
        assertEquals(mapOf("0" to "oto1.mp3", "1" to "pic1.png", "2" to "oto2.mp3", "3" to "huge.mp3"), pkg.mediaIndex)

        assertEquals(46, pkg.countNotes())
        assertEquals(49, pkg.countCards())
        assertEquals(7, pkg.countRevlog())
        val first = pkg.notes().first()
        assertEquals("jpGuid0001", first.guid)
        assertEquals("[sound:oto1.mp3]", first.fields[5])
        assertTrue(pkg.notes().first { it.guid == "jpGuid0003" }.fields[4].endsWith("【END】"))
        assertEquals(1600000000102L, pkg.cards().first { it.id == 1600000002101L }.homeDeckId)
    }

    @Test
    fun `latest package media files are zstd compressed and decoded per entry`() = runTest {
        val pkg = ApkgReader.readPackage(ByteArrayInputStream(fixture("latest-sample.apkg")))
        val seen = LinkedHashMap<String, ByteArray?>()
        ApkgReader.streamMedia(
            ByteArrayInputStream(fixture("latest-sample.apkg")),
            pkg.mediaIndex,
            wanted = setOf("oto1.mp3", "pic1.png", "huge.mp3"),
            maxBytes = 10_000L,
            compressed = true,
        ) { name, bytes -> seen[name] = bytes }
        assertEquals(setOf("oto1.mp3", "pic1.png", "huge.mp3"), seen.keys)
        assertEquals(3000, seen.getValue("oto1.mp3")!!.size)
        assertEquals("ID3", String(seen.getValue("oto1.mp3")!!, 0, 3, Charsets.US_ASCII))
        val png = seen.getValue("pic1.png")!!
        assertEquals(0x89, png[0].toInt() and 0xFF)
        assertEquals('P'.code, png[1].toInt())
        assertNull(seen["huge.mp3"]) // 解压后 200 KB > 10 KB 上限 → 跳过，且不影响后续条目
    }

    @Test
    fun `a corrupted zstd collection is reported as unreadable`() {
        try {
            ApkgReader.readPackage(ByteArrayInputStream(fixture("new-format.apkg")))
            fail()
        } catch (e: IllegalArgumentException) {
            assertTrue(e.message, e.message!!.contains("anki21b") && e.message!!.contains("无法解压"))
        }
    }

    @Test
    fun `rejects non zip and zip without collection`() {
        try {
            ApkgReader.readPackage(ByteArrayInputStream(ByteArray(2048) { 3 }))
            fail()
        } catch (e: IllegalArgumentException) {
            assertTrue(e.message!!.contains("apkg"))
        }
        val emptyZip = java.io.ByteArrayOutputStream().also { out ->
            java.util.zip.ZipOutputStream(out).use { zip ->
                zip.putNextEntry(java.util.zip.ZipEntry("readme.txt"))
                zip.write("hi".toByteArray())
                zip.closeEntry()
            }
        }.toByteArray()
        try {
            ApkgReader.readPackage(ByteArrayInputStream(emptyZip))
            fail()
        } catch (e: IllegalArgumentException) {
            assertTrue(e.message!!.contains("collection"))
        }
    }

    @Test
    fun `rejects zip bomb entry with extreme compression ratio`() {
        // 8 MiB 全零数据经 DEFLATE 压缩后约 8 KB（膨胀比 ~1000x > 100x），即使使用流式 ZipOutputStream（compressedSize = -1）也必须被拦截
        val bombZip = java.io.ByteArrayOutputStream().also { out ->
            java.util.zip.ZipOutputStream(out).use { zip ->
                zip.setLevel(9)
                zip.putNextEntry(java.util.zip.ZipEntry(ApkgReader.ENTRY_ANKI21))
                val chunk = ByteArray(64 * 1024)
                repeat(128) { zip.write(chunk) } // 8 MiB of zeros -> ~8 KiB deflated
                zip.closeEntry()
            }
        }.toByteArray()
        try {
            ApkgReader.readPackage(ByteArrayInputStream(bombZip))
            fail()
        } catch (e: IllegalArgumentException) {
            assertTrue(e.message, e.message!!.contains("压缩炸弹"))
        }
    }
}
