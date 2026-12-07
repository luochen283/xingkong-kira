package dev.planetarium.sky.plugin.vocab.compat

import dev.planetarium.sky.plugin.vocab.util.MiniJson
import dev.planetarium.sky.plugin.vocab.util.asJsonList
import dev.planetarium.sky.plugin.vocab.util.asJsonObject
import dev.planetarium.sky.plugin.vocab.util.int
import dev.planetarium.sky.plugin.vocab.util.string
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.InputStream
import java.security.MessageDigest

/**
 * zstd 解码器对照参考实现：`fixtures/zstd/` 下的 `.zst` 文件由 libzstd（python zstandard）压缩，原文由 [ZstdFixtureData]
 * 与 tools/make_fixture_apkg.py 里完全相同的确定性生成器产生（manifest 里的 sha256 先验证两边一致）。
 * 覆盖：空帧、单字节、单路 / 四路 Huffman、无内容长度、原始块（随机数据）、RLE 块（全零）、低熵、
 * 远距离重复（2 MB，多块、重复表）、结构化记录（重复偏移）、混合内容 1 / 19 / 22 级、流式多块、可跳过帧 + 多帧拼接、校验和。
 */
class ZstdDecoderTest {

    private fun resource(path: String): ByteArray =
        checkNotNull(javaClass.getResourceAsStream(path)) { "缺少夹具 $path（运行 tools/make_fixture_apkg.py）" }.use { it.readBytes() }

    private val manifest: List<Map<String, Any?>> by lazy {
        MiniJson.parse(String(resource("/fixtures/zstd/manifest.json"), Charsets.UTF_8)).asJsonList().map { it.asJsonObject() }
    }

    private fun sha256(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    @Test
    fun `deterministic generator matches the python reference`() {
        assertTrue(manifest.size >= 18)
        for (entry in manifest) {
            val data = ZstdFixtureData.gen(entry.string("kind")!!, entry.int("seed")!!, entry.int("size")!!)
            assertEquals(entry.string("name"), entry.int("size"), data.size)
            assertEquals(entry.string("name"), entry.string("sha256"), sha256(data))
        }
    }

    @Test
    fun `every reference vector decompresses to the original bytes`() {
        for (entry in manifest) {
            val name = entry.string("name")!!
            val expected = ZstdFixtureData.gen(entry.string("kind")!!, entry.int("seed")!!, entry.int("size")!!)
            val compressed = resource("/fixtures/zstd/$name.zst")
            val actual = ZstdDecoder.decompress(compressed, expected.size.toLong())
            assertEquals(name, expected.size, actual.size)
            assertArrayEquals(name, expected, actual)
        }
    }

    @Test
    fun `stream input delivered one byte at a time decodes identically`() {
        val entry = manifest.first { it.string("name") == "mixed-600k-l19" }
        val expected = ZstdFixtureData.gen(entry.string("kind")!!, entry.int("seed")!!, entry.int("size")!!)
        val trickle = object : InputStream() {
            val inner = ByteArrayInputStream(resource("/fixtures/zstd/mixed-600k-l19.zst"))
            override fun read(): Int = inner.read()
            override fun read(b: ByteArray, off: Int, len: Int): Int = if (len == 0) 0 else inner.read(b, off, 1)
        }
        assertArrayEquals(expected, ZstdDecoder.decompress(trickle, expected.size.toLong()))
    }

    @Test
    fun `output limit truncation corruption and garbage are rejected`() {
        val small = resource("/fixtures/zstd/text-5000-nosize.zst")
        try {
            ZstdDecoder.decompress(small, 1000L)
            fail()
        } catch (e: ZstdLimitExceededException) {
            assertEquals(1000L, e.limit)
        }
        val withSize = resource("/fixtures/zstd/text-1023.zst")
        try {
            ZstdDecoder.decompress(withSize, 100L)
            fail()
        } catch (e: ZstdLimitExceededException) {
            assertEquals(100L, e.limit)
        }
        try {
            ZstdDecoder.decompress(small.copyOf(small.size / 2), 1L shl 20)
            fail()
        } catch (e: ZstdException) {
            assertTrue(e.message!!.isNotBlank())
        }
        val badMagic = small.copyOf().also { it[0] = 0x11 }
        try {
            ZstdDecoder.decompress(badMagic, 1L shl 20)
            fail()
        } catch (e: ZstdException) {
            assertTrue(e.message!!.contains("zstd"))
        }
        // text-1023 带内容校验和：改最后一个字节（校验和字段）必须被发现
        val badChecksum = withSize.copyOf().also { it[it.size - 1] = (it[it.size - 1].toInt() xor 0x5A).toByte() }
        try {
            ZstdDecoder.decompress(badChecksum, 1L shl 20)
            fail()
        } catch (e: ZstdException) {
            assertTrue(e.message!!.contains("校验"))
        }
        val trailing = resource("/fixtures/zstd/tiny-text.zst") + byteArrayOf(1, 2, 3, 4)
        try {
            ZstdDecoder.decompress(trailing, 1L shl 20)
            fail()
        } catch (e: ZstdException) {
            assertTrue(e.message!!.contains("多余"))
        }
        try {
            ZstdDecoder.decompress(ByteArray(0), 1L shl 20)
            fail()
        } catch (e: ZstdException) {
            assertTrue(e.message!!.contains("空"))
        }
        assertTrue(ZstdDecoder.isZstdFrame(small))
        assertFalse(ZstdDecoder.isZstdFrame(byteArrayOf(0x50, 0x4B, 0x03, 0x04)))
        assertTrue(ZstdDecoder.isZstdFrame(byteArrayOf(0x53, 0x2A, 0x4D, 0x18)))
    }

    @Test
    fun `xxh64 known answers`() {
        fun h(s: String): String = "%016x".format(XxHash64.hash(s.toByteArray(Charsets.US_ASCII), 0, s.length, 0L))
        assertEquals("ef46db3751d8e999", h(""))
        assertEquals("d24ec4f1a98c6e5b", h("a"))
        assertEquals("44bc2cf5ad770999", h("abc"))
        // 32 字节以上走四路累加器
        assertEquals("0b242d361fda71bc", h("The quick brown fox jumps over the lazy dog"))
    }
}

/** 与 tools/make_fixture_apkg.py 的 `gen` 逐比特一致的确定性数据生成器。 */
object ZstdFixtureData {
    private val WORDS = listOf(
        "the", "of", "and", "to", "in", "a", "is", "that", "for", "it", "as", "was", "with", "be", "by", "on",
        "not", "he", "i", "this", "are", "or", "his", "from", "at", "which", "but", "have", "an", "had", "they", "you",
        "were", "their", "one", "all", "we", "can", "her", "has", "there", "been", "if", "more", "when", "will", "would", "who",
        "so", "no", "she", "other", "its", "may", "these", "than", "time", "learn", "word", "card", "review", "deck", "study", "memory",
    )

    private class XorShift(seed: Int) {
        private var x: Int = if (seed == 0) 0x9E3779B9.toInt() else seed
        fun next(): Int {
            var v = x
            v = v xor (v shl 13)
            v = v xor (v ushr 17)
            v = v xor (v shl 5)
            x = v
            return v
        }
    }

    fun gen(kind: String, seed: Int, size: Int): ByteArray {
        val r = XorShift(seed)
        return when (kind) {
            "random" -> ByteArray(size) { (r.next() and 0xFF).toByte() }
            "zeros" -> ByteArray(size)
            "lowentropy" -> ByteArray(size) { ('a'.code + ((r.next() ushr 1) % 4)).toByte() }
            "text" -> {
                val out = java.io.ByteArrayOutputStream()
                var count = 0
                while (out.size() < size) {
                    out.write(WORDS[(r.next() ushr 1) % 64].toByteArray(Charsets.US_ASCII))
                    out.write(if (count % 11 == 10) '\n'.code else ' '.code)
                    count++
                }
                out.toByteArray().copyOf(size)
            }
            "repeat" -> {
                val chunk = ByteArray(1000) { (r.next() and 0xFF).toByte() }
                ByteArray(size) { i -> if (i % 777 == 776) (r.next() and 0xFF).toByte() else chunk[i % 1000] }
            }
            "structured" -> {
                val out = java.io.ByteArrayOutputStream()
                var i = 0L
                while (out.size() < size) {
                    writeLe(out, i, 8)
                    writeLe(out, r.next().toLong() and 0xFFFFFFFFL, 4)
                    writeLe(out, (i * 2654435761L) and 0xFFFFFFFFL, 4)
                    i++
                }
                out.toByteArray().copyOf(size)
            }
            "mixed" -> {
                val kinds = listOf("random", "zeros", "lowentropy", "text", "repeat", "structured")
                val out = java.io.ByteArrayOutputStream()
                while (out.size() < size) {
                    val k = kinds[(r.next() ushr 1) % 6]
                    val s = r.next()
                    out.write(gen(k, s, minOf(4096, size - out.size())))
                }
                out.toByteArray()
            }
            else -> throw IllegalArgumentException(kind)
        }
    }

    private fun writeLe(out: java.io.ByteArrayOutputStream, v: Long, bytes: Int) {
        for (b in 0 until bytes) out.write(((v ushr (8 * b)) and 0xFF).toInt())
    }
}
