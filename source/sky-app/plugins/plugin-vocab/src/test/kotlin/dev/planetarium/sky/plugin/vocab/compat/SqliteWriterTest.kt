package dev.planetarium.sky.plugin.vocab.compat

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import kotlin.random.Random

/** 自家写入器 → 自家读取器：多页 B 树、溢出页、各种序列类型、无 rowid 别名的表、空表。 */
class SqliteWriterTest {

    companion object {
        const val GENERATED = 3000
        const val LONG_TEXT_LEN = 10_000

        fun sampleTables(): List<SqliteWriter.TableSpec> {
            val rows = ArrayList<List<Any?>>()
            for (i in 1..GENERATED) {
                rows += listOf(i.toLong(), "row $i", i / 10.0, byteArrayOf(i.toByte(), (i shr 8).toByte()), if (i % 2 == 0) null else -i.toLong())
            }
            rows += listOf(100_000L, "x".repeat(LONG_TEXT_LEN), 0.0, ByteArray(0), 0L)
            rows += listOf(100_001L, "", 1.5, null, 1L)
            rows += listOf(100_002L, "负数 ünïcödé", -2.5, null, Long.MIN_VALUE)
            rows += listOf(100_003L, "大数", 1e300, null, Long.MAX_VALUE)
            rows += listOf(100_004L, "边界", -0.0, byteArrayOf(0), 2_147_483_648L)
            val t = SqliteWriter.TableSpec(
                "t",
                "CREATE TABLE t (id integer primary key, a text not null, b real, c blob, d integer)",
                rowidColumn = 0,
                rows = rows.shuffled(Random(1)),
            )
            val graves = SqliteWriter.TableSpec(
                "graves",
                "CREATE TABLE graves (usn integer not null, oid integer not null, type integer not null)",
                null,
                listOf(listOf(-1L, 5L, 0L), listOf(-1L, 6L, 1L)),
            )
            val empty = SqliteWriter.TableSpec("empty", "CREATE TABLE empty (x text)", null, emptyList())
            return listOf(t, graves, empty)
        }

        fun sampleDatabase(): ByteArray = SqliteWriter().build(sampleTables())
    }

    @Test
    fun `varints round trip through the reader's rules`() {
        fun enc(v: Long): ByteArray = ByteArrayOutputStream().also { SqliteWriter.putVarint(it, v) }.toByteArray()
        assertArrayEquals(byteArrayOf(0), enc(0))
        assertArrayEquals(byteArrayOf(0x7f), enc(127))
        assertArrayEquals(byteArrayOf(0x81.toByte(), 0x00), enc(128))
        assertArrayEquals(byteArrayOf(0xff.toByte(), 0x7f), enc(16383))
        assertArrayEquals(byteArrayOf(0x81.toByte(), 0x80.toByte(), 0x00), enc(16384))
        assertEquals(9, enc(-1L).size)
        assertEquals(9, enc(Long.MIN_VALUE).size)
        assertEquals(8, enc(1L shl 55).size)
        for (v in listOf(0L, 1L, 127L, 128L, 300L, 16383L, 16384L, 1L shl 21, (1L shl 28) - 1, 1L shl 28, 1L shl 42, 1L shl 49, 1L shl 55, Long.MAX_VALUE, -1L, Long.MIN_VALUE)) {
            assertEquals("长度 $v", SqliteWriter.varintLength(v), enc(v).size)
        }
    }

    @Test
    fun `reader sees every row and value back`() {
        val bytes = sampleDatabase()
        assertEquals(0, bytes.size % 4096)
        val reader = SqliteReader.open(bytes)
        assertEquals(4096, reader.pageSize)
        val rows = reader.rows("t").toList()
        assertEquals(GENERATED + 5, rows.size)
        assertEquals(rows.map { it.rowid }, rows.map { it.rowid }.sorted())
        assertEquals("row 1", rows[0].text("a"))
        assertEquals(1L, rows[0].long("id"))
        assertEquals(0.1, rows[0].double("b")!!, 1e-12)
        assertEquals(-1L, rows[0].long("d"))
        assertNull(rows[1].long("d"))
        val r3000 = rows[GENERATED - 1]
        assertEquals(3000L, r3000.long("id"))
        assertEquals("row 3000", r3000.text("a"))
        assertArrayEquals(byteArrayOf(3000.toByte(), (3000 shr 8).toByte()), r3000["c"] as ByteArray)
        val long = rows[GENERATED]
        assertEquals(100_000L, long.rowid)
        assertEquals(LONG_TEXT_LEN, long.text("a")!!.length)
        assertEquals(0L, long.long("d"))
        assertEquals(1L, rows[GENERATED + 1].long("d"))
        assertEquals("负数 ünïcödé", rows[GENERATED + 2].text("a"))
        assertEquals(Long.MIN_VALUE, rows[GENERATED + 2].long("d"))
        assertEquals(-2.5, rows[GENERATED + 2].double("b")!!, 0.0)
        assertEquals(Long.MAX_VALUE, rows[GENERATED + 3].long("d"))
        assertEquals(1e300, rows[GENERATED + 3].double("b")!!, 0.0)
        assertEquals(2_147_483_648L, rows[GENERATED + 4].long("d"))
        val graves = reader.rows("graves").toList()
        assertEquals(listOf(1L, 2L), graves.map { it.rowid })
        assertEquals(listOf(5L, 6L), graves.map { it.long("oid") })
        assertTrue(reader.rows("empty").toList().isEmpty())
    }

    @Test
    fun `duplicate rowids and non-integer rowids are rejected`() {
        val dup = SqliteWriter.TableSpec("d", "CREATE TABLE d (id integer primary key, v text)", 0, listOf(listOf(1L, "a"), listOf(1L, "b")))
        assertTrue(runCatching { SqliteWriter().build(listOf(dup)) }.exceptionOrNull() is IllegalArgumentException)
        val bad = SqliteWriter.TableSpec("d", "CREATE TABLE d (id integer primary key, v text)", 0, listOf(listOf("x", "a")))
        assertTrue(runCatching { SqliteWriter().build(listOf(bad)) }.exceptionOrNull() is IllegalArgumentException)
    }
}
