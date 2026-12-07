package dev.planetarium.sky.plugin.vocab.compat

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * 纯 Kotlin SQLite 解析器：夹具由 tools/make_fixture_apkg.py 用 Python sqlite3 生成（页大小 1024，含溢出页与多级 B 树）。
 */
class SqliteReaderTest {

    private fun fixture(name: String): ByteArray =
        checkNotNull(javaClass.getResourceAsStream("/fixtures/sqlite/$name")) { "缺少夹具 $name（运行 tools/make_fixture_apkg.py）" }.use { it.readBytes() }

    @Test
    fun `parses schema rowid alias and every serial type`() {
        val db = SqliteReader.open(fixture("types-1024.db"))
        assertEquals(1024, db.pageSize)
        assertEquals("UTF-8", db.encodingName)
        assertEquals(setOf("t", "quoted name", "many", "wr", "wr_many", "wr_big", "kv"), db.tables.keys)
        val t = db.table("t")
        assertFalse(t.withoutRowid)
        assertEquals(listOf("id", "i8", "i16", "i24", "i32", "i48", "i64", "f", "zero", "one", "txt", "blob", "nul"), t.columns)
        assertEquals(0, t.rowidAlias)
        assertEquals(-1, db.table("quoted name").rowidAlias)
        assertEquals(listOf("col a", "col b", "col c"), db.table("quoted name").columns)

        val rows = db.rows("t").toList()
        assertEquals(listOf(7L, 8L, 9L), rows.map { it.rowid })
        val r7 = rows[0]
        assertEquals(7L, r7.long("id"))
        assertEquals(-5L, r7.long("i8"))
        assertEquals(300L, r7.long("i16"))
        assertEquals(-70000L, r7.long("i24"))
        assertEquals(2_000_000_000L, r7.long("i32"))
        assertEquals(140_000_000_000L, r7.long("i48"))
        assertEquals(-9_007_199_254_740_993L, r7.long("i64"))
        assertEquals(3.25, r7.double("f")!!, 0.0)
        assertEquals(0L, r7.long("zero"))
        assertEquals(1L, r7.long("one"))
        assertEquals("中文 text", r7.text("txt"))
        assertArrayEquals(byteArrayOf(0x00, 0xFF.toByte(), 0x10), r7.blob("blob"))
        assertNull(r7["nul"])
        assertNull(r7["no_such_column"])

        val r8 = rows[1]
        assertEquals(127L, r8.long("i8"))
        assertEquals(-32768L, r8.long("i16"))
        assertEquals(8_388_607L, r8.long("i24"))
        assertEquals(-2_147_483_648L, r8.long("i32"))
        assertEquals(-140_737_488_355_328L, r8.long("i48"))
        assertEquals(Long.MAX_VALUE, r8.long("i64"))
        assertEquals(-1.5e300, r8.double("f")!!, 0.0)
        assertEquals("", r8.text("txt"))
        assertEquals(0, r8.blob("blob")!!.size)

        // 溢出页：5000 个 x 跨多页
        val overflow = rows[2].text("txt")!!
        assertTrue(overflow.startsWith("overflow-"))
        assertTrue(overflow.endsWith("-end"))
        assertEquals("overflow-".length + 5000 + "-end".length, overflow.length)
        assertTrue(overflow.substring(9, 9 + 5000).all { it == 'x' })

        val quoted = db.rows("quoted name").single()
        assertEquals("a", quoted.text("col a"))
        assertEquals(1L, quoted.long("col b"))
        assertEquals(0.5, quoted.double("col c")!!, 0.0)
    }

    @Test
    fun `walks interior pages in rowid order`() {
        val db = SqliteReader.open(fixture("types-1024.db"))
        assertEquals(3000, db.count("many"))
        var expected = 1L
        for (row in db.rows("many")) {
            assertEquals(expected, row.rowid)
            assertEquals(expected, row.long("id"))
            assertTrue(row.text("payload")!!.startsWith("row-$expected-"))
            expected++
        }
        assertEquals(3001L, expected)
    }

    @Test
    fun `without rowid tables decode in primary key order with reordered columns`() {
        val db = SqliteReader.open(fixture("types-1024.db"))
        val wr = db.table("wr")
        assertTrue(wr.withoutRowid)
        assertEquals(listOf("a", "b", "c"), wr.columns)
        assertEquals(-1, wr.rowidAlias)
        // 记录按主键 (b, a) 存放，读出来仍按声明列名取值；顺序 = 主键顺序
        val rows = db.rows("wr").toList()
        assertEquals(listOf(1L to "y", 1L to "z", 2L to "x"), rows.map { it.long("b") to it.text("a") })
        assertEquals(listOf(1.5, 2.5, 0.5), rows.map { it.double("c") })
        assertTrue(rows.all { it.rowid == -1L })

        // 3000 行 → 索引 B 树出现内部页（页大小 1024）
        var expected = 1L
        for (row in db.rows("wr_many")) {
            assertEquals(expected, row.long("k"))
            assertEquals("v$expected", row.text("v"))
            expected++
        }
        assertEquals(3001L, expected)

        // 索引页的溢出链用的是索引版 X 公式
        val big = db.rows("wr_big").toList()
        assertEquals(listOf(1L, 2L), big.map { it.long("id") })
        assertEquals("big-".length + 6000 + "-end".length, big[0].text("payload")!!.length)
        assertEquals("small", big[1].text("payload"))

        val kv = db.rows("kv").associate { it.text("key") to it.blob("val") }
        assertEquals(setOf("alpha", "beta"), kv.keys)
        assertArrayEquals(byteArrayOf(1, 2), kv["alpha"])
        assertNull(kv["beta"])
    }

    @Test
    fun `table definition parser extracts primary key order`() {
        val def = SqliteReader.parseTableDef("CREATE TABLE f (ntid integer NOT NULL, ord integer NOT NULL, name text COLLATE unicase, usn integer, config blob, PRIMARY KEY (ntid, ord)) without rowid")
        assertTrue(def.withoutRowid)
        assertEquals(listOf("ntid", "ord", "name", "usn", "config"), def.columns)
        assertEquals(listOf(0, 1, 2, 3, 4), def.recordOrder.toList())
        val reordered = SqliteReader.parseTableDef("CREATE TABLE w (a TEXT, b INTEGER, c REAL, PRIMARY KEY (b, a)) WITHOUT ROWID")
        assertEquals(listOf(1, 0, 2), reordered.recordOrder.toList())
        val columnPk = SqliteReader.parseTableDef("CREATE TABLE k (x INTEGER, \"key\" TEXT NOT NULL PRIMARY KEY, val BLOB) WITHOUT ROWID")
        assertEquals(listOf(1, 0, 2), columnPk.recordOrder.toList())
        assertEquals(-1, columnPk.rowidAlias)
        // rowid 别名：类型恰为 INTEGER 的 PRIMARY KEY，约束可以夹在中间，也可以写成表级约束（Anki 的 notetypes 表就是前者）
        assertEquals(0, SqliteReader.parseTableDef("CREATE TABLE notetypes (id integer NOT NULL PRIMARY KEY, name text NOT NULL COLLATE unicase)").rowidAlias)
        assertEquals(1, SqliteReader.parseTableDef("CREATE TABLE m (v TEXT, k INTEGER, PRIMARY KEY (k))").rowidAlias)
        assertEquals(-1, SqliteReader.parseTableDef("CREATE TABLE m2 (k INT PRIMARY KEY, v TEXT)").rowidAlias)
        assertEquals(-1, SqliteReader.parseTableDef("CREATE TABLE m3 (k INTEGER PRIMARY KEY DESC, v TEXT)").rowidAlias)
        assertEquals(-1, SqliteReader.parseTableDef("CREATE TABLE m4 (a INTEGER, b INTEGER, PRIMARY KEY (a, b))").rowidAlias)
    }

    @Test
    fun `decodes utf16le text`() {
        val db = SqliteReader.open(fixture("utf16le.db"))
        assertEquals("UTF-16LE", db.encodingName)
        val rows = db.rows("u").toList()
        assertEquals("héllo 世界", rows[0].text("s"))
        assertEquals("", rows[1].text("s"))
    }

    @Test
    fun `rejects non sqlite bytes and missing tables`() {
        assertFalse(SqliteReader.isSqlite(ByteArray(200) { 7 }))
        try {
            SqliteReader.open(ByteArray(4096) { 1 })
            fail()
        } catch (e: IllegalArgumentException) {
            assertTrue(e.message!!.contains("SQLite"))
        }
        val db = SqliteReader.open(fixture("utf16le.db"))
        try {
            db.rows("nope").toList()
            fail()
        } catch (e: IllegalArgumentException) {
            assertTrue(e.message!!.contains("nope"))
        }
    }

    @Test
    fun `column parser handles constraints quotes and aliases`() {
        val cols = SqliteReader.parseColumns(
            "CREATE TABLE x (a INTEGER PRIMARY KEY, \"b c\" TEXT NOT NULL DEFAULT 'x,y', [d] REAL, e BLOB CHECK (length(e) < 10), PRIMARY KEY (e), FOREIGN KEY (a) REFERENCES y(z))",
        )
        assertEquals(listOf("a" to true, "b c" to false, "d" to false, "e" to false), cols)
        assertEquals(listOf("id" to false), SqliteReader.parseColumns("CREATE TABLE w (id INTEGER PRIMARY KEY DESC)"))
        assertEquals(listOf("id" to false), SqliteReader.parseColumns("CREATE TABLE w (id INTEGER PRIMARY KEY) WITHOUT ROWID"))
        assertEquals(emptyList<Pair<String, Boolean>>(), SqliteReader.parseColumns("CREATE TABLE broken"))
    }
}
