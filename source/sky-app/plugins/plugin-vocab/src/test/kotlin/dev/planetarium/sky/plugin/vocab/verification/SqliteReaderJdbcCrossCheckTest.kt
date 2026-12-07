package dev.planetarium.sky.plugin.vocab.verification

import dev.planetarium.sky.plugin.vocab.compat.SqliteReader
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.io.File
import java.sql.DriverManager
import kotlin.random.Random

/**
 * 【真实 SQLite 测试】用 sqlite-jdbc 随机生成数据库文件，再用纯 Kotlin 解析器逐行比对：
 * 不同页大小、随机类型（含负数 / 浮点 / NULL / 大文本 / 大 BLOB 触发溢出页）、几万行触发多级 B 树。
 */
class SqliteReaderJdbcCrossCheckTest {

    private fun withTempDb(pageSize: Int, block: (java.sql.Connection) -> Unit): ByteArray {
        val file = File.createTempFile("sqlite-crosscheck-", ".db")
        try {
            file.delete()
            DriverManager.getConnection("jdbc:sqlite:${file.absolutePath}").use { conn ->
                conn.createStatement().use { st ->
                    st.execute("PRAGMA page_size = $pageSize")
                    st.execute("PRAGMA journal_mode = DELETE")
                }
                block(conn)
                conn.createStatement().use { it.execute("VACUUM") }
            }
            return file.readBytes()
        } finally {
            file.delete()
        }
    }

    @Test
    fun `random rows match jdbc for several page sizes`() {
        for (pageSize in listOf(512, 1024, 4096, 65536)) {
            val rnd = Random(pageSize)
            val expected = ArrayList<List<Any?>>()
            val bytes = withTempDb(pageSize) { conn ->
                conn.createStatement().use { it.execute("CREATE TABLE r (id INTEGER PRIMARY KEY, n INTEGER, f REAL, t TEXT, b BLOB)") }
                conn.autoCommit = false
                conn.prepareStatement("INSERT INTO r VALUES (?, ?, ?, ?, ?)").use { ps ->
                    var id = 1L
                    // 仓库的单元测试 JVM 只有 192 MB 堆（build-logic 为 2 GiB 容器设定）：大页尺寸时行数与溢出值长度按比例收敛，
                    // 仍然覆盖多级 B 树与溢出页，但整库控制在几 MB 内
                    val rowCount = if (pageSize >= 16384) 300 else 2500
                    val overflowCap = pageSize + 40_000
                    repeat(rowCount) {
                        id += rnd.nextLong(1, 5)
                        val n: Long? = when (rnd.nextInt(6)) {
                            0 -> null
                            1 -> rnd.nextLong(-128, 128)
                            2 -> rnd.nextLong(-32768, 32768)
                            3 -> rnd.nextLong(-8_388_608, 8_388_608)
                            4 -> rnd.nextLong()
                            else -> rnd.nextLong(-2_147_483_648L, 2_147_483_648L)
                        }
                        val f: Double? = if (rnd.nextInt(4) == 0) null else rnd.nextDouble(-1e6, 1e6)
                        val t: String? = when (rnd.nextInt(5)) {
                            0 -> null
                            1 -> ""
                            2 -> "文本-$id-" + "é".repeat(rnd.nextInt(0, 50))
                            3 -> "big-" + "z".repeat(rnd.nextInt(pageSize, minOf(pageSize * 3, overflowCap)))
                            else -> "s$id"
                        }
                        val b: ByteArray? = when (rnd.nextInt(4)) {
                            0 -> null
                            1 -> ByteArray(rnd.nextInt(0, 40)) { rnd.nextInt().toByte() }
                            2 -> ByteArray(rnd.nextInt(pageSize, minOf(pageSize * 2 + 7, overflowCap))) { rnd.nextInt().toByte() }
                            else -> ByteArray(0)
                        }
                        ps.setLong(1, id)
                        if (n == null) ps.setNull(2, java.sql.Types.INTEGER) else ps.setLong(2, n)
                        if (f == null) ps.setNull(3, java.sql.Types.REAL) else ps.setDouble(3, f)
                        if (t == null) ps.setNull(4, java.sql.Types.VARCHAR) else ps.setString(4, t)
                        if (b == null) ps.setNull(5, java.sql.Types.BLOB) else ps.setBytes(5, b)
                        ps.addBatch()
                        expected += listOf(id, n, f, t, b)
                    }
                    ps.executeBatch()
                }
                conn.commit()
                conn.autoCommit = true
            }
            val reader = SqliteReader.open(bytes)
            assertEquals("page $pageSize", pageSize, reader.pageSize)
            val rows = reader.rows("r").toList()
            assertEquals("page $pageSize row count", expected.size, rows.size)
            for ((i, exp) in expected.withIndex()) {
                val row = rows[i]
                val label = "page $pageSize row $i"
                assertEquals(label, exp[0], row.rowid)
                assertEquals(label, exp[0], row.long("id"))
                assertEquals(label, exp[1], row.long("n"))
                val f = exp[2] as Double?
                if (f == null) assertNull(label, row["f"]) else assertEquals(label, f, row.double("f")!!, 0.0)
                assertEquals(label, exp[3], row.text("t"))
                val b = exp[4] as ByteArray?
                if (b == null) assertNull(label, row["b"]) else assertArrayEquals(label, b, row.blob("b"))
            }
        }
    }

    @Test
    fun `tens of thousands of small rows traverse a multi level tree in order`() {
        val bytes = withTempDb(512) { conn ->
            conn.createStatement().use { it.execute("CREATE TABLE m (k INTEGER PRIMARY KEY, v TEXT)") }
            conn.autoCommit = false
            conn.prepareStatement("INSERT INTO m VALUES (?, ?)").use { ps ->
                for (k in 1..40_000) {
                    ps.setLong(1, k.toLong())
                    ps.setString(2, "v$k")
                    ps.addBatch()
                    if (k % 5000 == 0) ps.executeBatch()
                }
                ps.executeBatch()
            }
            conn.commit()
            conn.autoCommit = true
        }
        val reader = SqliteReader.open(bytes)
        var expected = 1L
        for (row in reader.rows("m")) {
            assertEquals(expected, row.rowid)
            assertEquals("v$expected", row.text("v"))
            expected++
        }
        assertEquals(40_001L, expected)
    }
}
