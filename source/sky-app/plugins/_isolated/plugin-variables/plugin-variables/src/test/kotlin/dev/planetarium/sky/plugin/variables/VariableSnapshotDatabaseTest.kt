package dev.planetarium.sky.plugin.variables

import dev.planetarium.sky.pluginapi.PluginDatabase
import dev.planetarium.sky.pluginapi.PluginSqlTransaction
import dev.planetarium.sky.pluginapi.SqlRow
import dev.planetarium.sky.pluginapi.VariableAction
import dev.planetarium.sky.pluginapi.VariableResult
import dev.planetarium.sky.pluginapi.VariableValue
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** In-memory transaction simulator, not a SQLCipher or Android database integration test. */
private class SnapshotDbFake : PluginDatabase {
    private val mutex = Mutex()
    private var revision: Long = 0
    private var rows: MutableMap<String, SqlRow> = linkedMapOf()
    var failNextInsert = false

    override suspend fun <T> inTransaction(block: PluginSqlTransaction.() -> T): T = mutex.withLock {
        var candidateRevision = revision
        val candidateRows = rows.toMutableMap()
        val tx = object : PluginSqlTransaction {
            override fun exec(sql: String, bindArgs: List<Any?>) {
                when {
                    sql.startsWith("CREATE TABLE") || sql.startsWith("INSERT OR IGNORE") -> Unit
                    sql.startsWith("DELETE FROM state_store_entries") -> candidateRows.clear()
                    sql.startsWith("INSERT INTO state_store_entries") -> {
                        if (failNextInsert) { failNextInsert = false; error("injected write failure") }
                        val columns = listOf("key", "owner", "type_version", "kind", "value", "revision")
                        candidateRows[bindArgs[0] as String] = SqlRow(columns.zip(bindArgs).toMap())
                    }
                    sql.startsWith("UPDATE state_store_meta") -> candidateRevision = bindArgs[0] as Long
                    else -> error("Unexpected SQL: $sql")
                }
            }
            override fun query(sql: String, bindArgs: List<Any?>): List<SqlRow> = when {
                sql.startsWith("SELECT revision FROM state_store_meta") -> listOf(SqlRow(mapOf("revision" to candidateRevision)))
                sql.startsWith("SELECT key, owner") -> candidateRows.toSortedMap().values.toList()
                else -> error("Unexpected SQL: $sql")
            }
        }
        val result = tx.block()
        revision = candidateRevision
        rows = candidateRows
        result
    }

    override suspend fun query(sql: String, bindArgs: List<Any?>): List<SqlRow> =
        inTransaction { query(sql, bindArgs) }
    override suspend fun integrityCheck(): String = "ok"
}

class VariableSnapshotDatabaseTest {
    @Test fun `snapshot types and revisions roundtrip`() = runTest {
        val db = VariableSnapshotDatabase(SnapshotDbFake())
        db.initialize()
        val snapshot = StateSnapshot(4, mapOf(
            "focus.a" to StateRecord("focus", 1, StateValue.Whole(-1), 1),
            "focus.b" to StateRecord("focus", 1, StateValue.Decimal(1.25), 2),
            "focus.c" to StateRecord("focus", 2, StateValue.Flag(true), 3),
            "focus.d" to StateRecord("focus", 1, StateValue.Text("星"), 4),
        ))
        db.replace(snapshot)
        assertEquals(snapshot, db.load())
    }

    @Test fun `adapter coordinator and simulated database recover after failed transaction`() = runTest {
        val fake = SnapshotDbFake()
        val db = VariableSnapshotDatabase(fake)
        db.initialize()
        val first = VariableServiceAdapter(VariableCommitCoordinator(db.load(), db::replace))
        assertTrue(first.dispatchFor("focus", VariableAction.Register("focus.count", VariableValue.Whole(5))) is VariableResult.Success)
        val restored = VariableServiceAdapter(VariableCommitCoordinator(db.load(), db::replace))
        assertEquals(VariableValue.Whole(5), (restored.readFor("focus", "focus.count") as VariableResult.Success).record.value)
        fake.failNextInsert = true
        assertEquals(VariableResult.Unavailable, restored.dispatchFor("focus", VariableAction.Add("focus.count", VariableValue.Whole(1))))
        assertEquals(VariableResult.Unavailable, restored.readFor("focus", "focus.count"))
        val afterFailure = VariableServiceAdapter(VariableCommitCoordinator(db.load(), db::replace))
        assertEquals(VariableValue.Whole(5), (afterFailure.readFor("focus", "focus.count") as VariableResult.Success).record.value)
    }

    @Test fun `failure inside fake transaction retains prior snapshot`() = runTest {
        val fake = SnapshotDbFake()
        val db = VariableSnapshotDatabase(fake)
        db.initialize()
        val original = StateSnapshot(1, mapOf("focus.a" to StateRecord("focus", 1, StateValue.Whole(1), 1)))
        db.replace(original)
        fake.failNextInsert = true
        var failed = false
        try {
            db.replace(StateSnapshot(2, mapOf("focus.a" to StateRecord("focus", 1, StateValue.Whole(2), 2))))
        } catch (_: IllegalStateException) {
            failed = true
        }
        assertTrue(failed)
        assertEquals(original, db.load())
    }
}
