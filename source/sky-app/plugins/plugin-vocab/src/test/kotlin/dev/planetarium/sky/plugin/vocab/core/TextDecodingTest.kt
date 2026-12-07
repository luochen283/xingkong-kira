package dev.planetarium.sky.plugin.vocab.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.nio.charset.Charset

class TextDecodingTest {

    @Test
    fun `detects bom utf8 utf16 and gb18030`() {
        val utf8Bom = byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()) + "单词\t释义\n".toByteArray(Charsets.UTF_8)
        TextDecoding.decode(utf8Bom)!!.let {
            assertEquals("UTF-8", it.charset)
            assertEquals("单词\t释义\n", it.text)
        }
        TextDecoding.decode("plain ascii\n".toByteArray(Charsets.UTF_8))!!.let {
            assertEquals("UTF-8", it.charset)
            assertEquals("plain ascii\n", it.text)
        }
        val gb = Charset.forName("GB18030")
        TextDecoding.decode("单词,释义\r\n学校,school\r\n".toByteArray(gb))!!.let {
            assertEquals("GB18030", it.charset)
            assertEquals("单词,释义\r\n学校,school\r\n", it.text)
        }
        val utf16le = byteArrayOf(0xFF.toByte(), 0xFE.toByte()) + "alpha\tA\n".toByteArray(Charsets.UTF_16LE)
        TextDecoding.decode(utf16le)!!.let {
            assertEquals("UTF-16LE", it.charset)
            assertEquals("alpha\tA\n", it.text)
        }
        val utf16be = byteArrayOf(0xFE.toByte(), 0xFF.toByte()) + "beta".toByteArray(Charsets.UTF_16BE)
        assertEquals("UTF-16BE", TextDecoding.decode(utf16be)!!.charset)
        assertEquals("", TextDecoding.decode(ByteArray(0))!!.text)
    }

    @Test
    fun `binary content is rejected and latin1 is the last resort`() {
        assertNull(TextDecoding.decode(byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0, 0, 0, 0x0D)))
        // 0xFF 0xFE 以外的孤立高位字节：既不是 UTF-8 也不是合法 GB18030（单个 0x80）
        val latin = byteArrayOf(0x80.toByte(), 0x41)
        assertEquals("ISO-8859-1", TextDecoding.decode(latin)!!.charset)
    }
}
