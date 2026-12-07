package dev.planetarium.sky.plugin.vocab.verification

import dev.planetarium.sky.pluginapi.PluginDatabase
import dev.planetarium.sky.pluginapi.PluginSqlTransaction
import dev.planetarium.sky.pluginapi.SqlRow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.sql.Connection
import java.sql.DriverManager
import java.sql.PreparedStatement
import java.sql.Types

/**
 * 【真实 SQLite 测试】用 sqlite-jdbc 实现 [PluginDatabase]，让仓储层 SQL 在真实 SQLite 上执行。
 *
 * 依赖测试专用的 sqlite-jdbc（`testImplementation`，不进 APK；约定插件的依赖检查只覆盖生产配置）。
 */
class JdbcPluginDatabase(url: String = "jdbc:sqlite::memory:") : PluginDatabase {

    private val connection: Connection = DriverManager.getConnection(url).apply { autoCommit = true }
    private val mutex = Mutex()

    var transactionCount: Int = 0
        private set
    var rollbackCount: Int = 0
        private set

    override suspend fun <T> inTransaction(block: PluginSqlTransaction.() -> T): T = mutex.withLock {
        connection.autoCommit = false
        val tx = object : PluginSqlTransaction {
            override fun exec(sql: String, bindArgs: List<Any?>) {
                connection.prepareStatement(sql).use { ps ->
                    bind(ps, bindArgs)
                    ps.executeUpdate()
                }
            }

            override fun query(sql: String, bindArgs: List<Any?>): List<SqlRow> = runQuery(sql, bindArgs)
        }
        try {
            val result = tx.block()
            connection.commit()
            transactionCount++
            result
        } catch (t: Throwable) {
            connection.rollback()
            rollbackCount++
            throw t
        } finally {
            connection.autoCommit = true
        }
    }

    override suspend fun query(sql: String, bindArgs: List<Any?>): List<SqlRow> = mutex.withLock { runQuery(sql, bindArgs) }

    override suspend fun integrityCheck(): String =
        runQuery("PRAGMA integrity_check", emptyList()).firstOrNull()?.columns?.values?.firstOrNull()?.toString() ?: "unknown"

    fun close() = connection.close()

    private fun runQuery(sql: String, bindArgs: List<Any?>): List<SqlRow> =
        connection.prepareStatement(sql).use { ps ->
            bind(ps, bindArgs)
            ps.executeQuery().use { rs ->
                val meta = rs.metaData
                val labels = (1..meta.columnCount).map { meta.getColumnLabel(it) }
                val out = ArrayList<SqlRow>()
                while (rs.next()) {
                    val columns = LinkedHashMap<String, Any?>()
                    labels.forEachIndexed { i, label -> columns[label] = rs.getObject(i + 1) }
                    out += SqlRow(columns)
                }
                out
            }
        }

    private fun bind(ps: PreparedStatement, args: List<Any?>) {
        args.forEachIndexed { index, arg ->
            val i = index + 1
            when (arg) {
                null -> ps.setNull(i, Types.NULL)
                is Long -> ps.setLong(i, arg)
                is Int -> ps.setLong(i, arg.toLong())
                is Short -> ps.setLong(i, arg.toLong())
                is Double -> ps.setDouble(i, arg)
                is Float -> ps.setDouble(i, arg.toDouble())
                is Boolean -> ps.setLong(i, if (arg) 1L else 0L)
                is String -> ps.setString(i, arg)
                is ByteArray -> ps.setBytes(i, arg)
                else -> ps.setString(i, arg.toString())
            }
        }
    }
}
