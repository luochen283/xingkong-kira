package dev.planetarium.sky.plugin.vocab.verification

import dev.planetarium.sky.plugin.vocab.compat.SqliteWriterTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.sql.DriverManager

/**
 * 【真实 SQLite 测试】自家写入器生成的文件交给真正的 SQLite（sqlite-jdbc）：`integrity_check` 通过、查询结果正确、还能继续写入。
 */
class SqliteWriterJdbcTest {

    @Test
    fun `generated file passes integrity_check and is queryable and writable by real sqlite`() {
        val bytes = SqliteWriterTest.sampleDatabase()
        val file = File.createTempFile("kira-sqlite-writer", ".db")
        try {
            file.writeBytes(bytes)
            DriverManager.getConnection("jdbc:sqlite:${file.absolutePath}").use { c ->
                c.createStatement().use { st ->
                    st.executeQuery("PRAGMA integrity_check").use { rs ->
                        assertTrue(rs.next())
                        assertEquals("ok", rs.getString(1))
                    }
                    st.executeQuery("PRAGMA page_count").use { rs -> rs.next(); assertEquals(bytes.size / 4096, rs.getInt(1)) }
                    st.executeQuery("PRAGMA page_size").use { rs -> rs.next(); assertEquals(4096, rs.getInt(1)) }
                    st.executeQuery("SELECT COUNT(*) FROM t").use { rs -> rs.next(); assertEquals(SqliteWriterTest.GENERATED + 5, rs.getInt(1)) }
                    st.executeQuery("SELECT a, b, d, typeof(c) FROM t WHERE id = 2999").use { rs ->
                        rs.next()
                        assertEquals("row 2999", rs.getString(1))
                        assertEquals(299.9, rs.getDouble(2), 1e-9)
                        assertEquals(-2999L, rs.getLong(3))
                        assertEquals("blob", rs.getString(4))
                    }
                    st.executeQuery("SELECT length(a), typeof(d), d FROM t WHERE id = 100000").use { rs ->
                        rs.next()
                        assertEquals(SqliteWriterTest.LONG_TEXT_LEN, rs.getInt(1))
                        assertEquals("integer", rs.getString(2))
                        assertEquals(0L, rs.getLong(3))
                    }
                    st.executeQuery("SELECT typeof(d) FROM t WHERE id = 2").use { rs -> rs.next(); assertEquals("null", rs.getString(1)) }
                    st.executeQuery("SELECT d, b FROM t WHERE id = 100002").use { rs -> rs.next(); assertEquals(Long.MIN_VALUE, rs.getLong(1)); assertEquals(-2.5, rs.getDouble(2), 0.0) }
                    st.executeQuery("SELECT d FROM t WHERE id = 100003").use { rs -> rs.next(); assertEquals(Long.MAX_VALUE, rs.getLong(1)) }
                    st.executeQuery("SELECT d FROM t WHERE id = 100004").use { rs -> rs.next(); assertEquals(2_147_483_648L, rs.getLong(1)) }
                    st.executeQuery("SELECT SUM(id) FROM t WHERE id <= 3000").use { rs -> rs.next(); assertEquals(3000L * 3001L / 2L, rs.getLong(1)) }
                    st.executeQuery("SELECT rowid, oid FROM graves ORDER BY rowid").use { rs ->
                        rs.next(); assertEquals(1L, rs.getLong(1)); assertEquals(5L, rs.getLong(2))
                        rs.next(); assertEquals(2L, rs.getLong(1)); assertEquals(6L, rs.getLong(2))
                    }
                    st.executeQuery("SELECT COUNT(*) FROM empty").use { rs -> rs.next(); assertEquals(0, rs.getInt(1)) }
                    st.executeQuery("SELECT sql FROM sqlite_master WHERE name = 't'").use { rs ->
                        rs.next()
                        assertEquals("CREATE TABLE t (id integer primary key, a text not null, b real, c blob, d integer)", rs.getString(1))
                    }
                    // 真正的 SQLite 还能在这个文件上继续写：说明页结构、自由页、模式 cookie 都正常
                    st.executeUpdate("INSERT INTO t (id, a, b, c, d) VALUES (200000, 'new', 1.0, x'00', 7)")
                    st.executeUpdate("CREATE INDEX ix_t_a ON t(a)")
                    st.executeUpdate("DELETE FROM t WHERE id BETWEEN 10 AND 20")
                    st.executeQuery("PRAGMA integrity_check").use { rs -> rs.next(); assertEquals("ok", rs.getString(1)) }
                    st.executeQuery("SELECT COUNT(*) FROM t").use { rs -> rs.next(); assertEquals(SqliteWriterTest.GENERATED + 5 + 1 - 11, rs.getInt(1)) }
                    st.executeQuery("SELECT id FROM t WHERE a = 'row 2500'").use { rs -> rs.next(); assertEquals(2500L, rs.getLong(1)) }
                }
            }
        } finally {
            file.delete()
        }
    }
}
