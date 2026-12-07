package dev.planetarium.sky

import dev.planetarium.sky.pluginapi.PluginDatabase
import dev.planetarium.sky.pluginapi.PluginSqlTransaction
import dev.planetarium.sky.pluginapi.SqlRow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertTrue
import org.junit.Test

/** Simulation verifies the diagnostic itself, not Android/SQLCipher or the navigation UI. */
internal class DiagnosticMemoryDatabase : PluginDatabase {
    private val mutex = Mutex()
    private var revision = 0L
    private var rows: MutableMap<String, SqlRow> = linkedMapOf()
    private var rollbackCount = 0L
    var fail = false
    override suspend fun <T> inTransaction(block: PluginSqlTransaction.() -> T): T = mutex.withLock {
        check(!fail)
        var revisionCopy = revision
        val rowsCopy = rows.toMutableMap()
        var countCopy = rollbackCount
        val tx = object : PluginSqlTransaction {
            override fun exec(sql: String, bindArgs: List<Any?>) {
                when {
                    sql.startsWith("CREATE TABLE") || sql.startsWith("INSERT OR IGNORE") -> Unit
                    sql.startsWith("DELETE FROM state_store_entries") -> rowsCopy.clear()
                    sql.startsWith("INSERT INTO state_store_entries") -> {
                        val names = listOf("key", "owner", "type_version", "kind", "value", "revision")
                        rowsCopy[bindArgs[0] as String] = SqlRow(names.zip(bindArgs).toMap())
                    }
                    sql.startsWith("UPDATE state_store_meta") -> revisionCopy = bindArgs[0] as Long
                    sql.startsWith("DELETE FROM m1_diag_rollback") -> countCopy = 0
                    sql.startsWith("INSERT INTO m1_diag_rollback") -> countCopy++
                    else -> error("Unexpected statement")
                }
            }
            override fun query(sql: String, bindArgs: List<Any?>): List<SqlRow> = when {
                sql.startsWith("SELECT revision FROM state_store_meta") -> listOf(SqlRow(mapOf("revision" to revisionCopy)))
                sql.startsWith("SELECT key, owner") -> rowsCopy.toSortedMap().values.toList()
                sql.startsWith("SELECT COUNT(*)") -> listOf(SqlRow(mapOf("n" to countCopy)))
                else -> error("Unexpected query")
            }
        }
        val result = tx.block()
        revision = revisionCopy
        rows = rowsCopy
        rollbackCount = countCopy
        result
    }
    override suspend fun query(sql: String, bindArgs: List<Any?>): List<SqlRow> = inTransaction { query(sql, bindArgs) }
    override suspend fun integrityCheck(): String = "ok"
}

class M1DiagnosticRunnerTest {
    @Test fun firstAndRepeatRunProduceHonestResults() = runTest {
        val database = DiagnosticMemoryDatabase()
        val first = M1DiagnosticRunner.run(database)
        assertTrue(first, first.contains("上次保存数值：首次运行（未注册）"))
        assertTrue(first, first.contains("结果：全部通过"))
        val second = M1DiagnosticRunner.run(database)
        assertTrue(second, second.contains("上次保存数值：16"))
        assertTrue(second, second.contains("结果：全部通过"))
    }
    @Test fun databaseFailureIsReportedWithoutClaimingSuccess() = runTest {
        val database = DiagnosticMemoryDatabase().apply { fail = true }
        val report = M1DiagnosticRunner.run(database)
        assertTrue(report, report.contains("未通过：初始化数据库"))
        assertTrue(report, !report.contains("结果：全部通过"))
    }
}
