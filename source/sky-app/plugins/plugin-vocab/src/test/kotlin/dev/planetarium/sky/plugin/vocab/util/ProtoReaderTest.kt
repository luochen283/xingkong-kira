package dev.planetarium.sky.plugin.vocab.util

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.fail
import org.junit.Test

class ProtoReaderTest {

    @Test
    fun `reads varint length fixed and nested fields`() {
        val nested = byteArrayOf(0x08, 0x01) // field 1 varint 1
        val bytes = byteArrayOf(
            0x08, 0xAC.toByte(), 0x02, // field 1 varint 300
            0x12, 0x03, 0x61, 0x62, 0x63, // field 2 "abc"
            0x19, 1, 0, 0, 0, 0, 0, 0, 0, // field 3 fixed64 = 1
            0x25, 0xFF.toByte(), 0xFF.toByte(), 0xFF.toByte(), 0xFF.toByte(), // field 4 fixed32 = 0xFFFFFFFF
            0x2A, 0x02, 0x08, 0x01, // field 5 nested
        )
        val fields = ProtoReader(bytes).fields().toList()
        assertEquals(listOf(1, 2, 3, 4, 5), fields.map { it.number })
        assertEquals(300L, fields[0].varint)
        assertEquals("abc", fields[1].text)
        assertEquals(1L, fields[2].varint)
        assertEquals(0xFFFFFFFFL, fields[3].varint)
        assertArrayEquals(nested, fields[4].bytes)
        assertEquals(1L, ProtoReader(fields[4].bytes!!).fields().single().varint)
        assertEquals(300L, ProtoReader.firstVarint(bytes, 1))
        assertNull(ProtoReader.firstVarint(bytes, 2))
        assertNull(ProtoReader.firstVarint(bytes, 9))
    }

    @Test
    fun `rejects truncated and group encoded data`() {
        try {
            ProtoReader(byteArrayOf(0x12, 0x05, 0x61)).fields().toList()
            fail()
        } catch (e: IllegalArgumentException) {
            assertEquals(true, e.message!!.contains("protobuf"))
        }
        try {
            ProtoReader(byteArrayOf(0x0B)).fields().toList()
            fail()
        } catch (e: IllegalArgumentException) {
            assertEquals(true, e.message!!.contains("线类型"))
        }
        assertNull(ProtoReader.firstVarint(byteArrayOf(0x08), 1))
    }
}
