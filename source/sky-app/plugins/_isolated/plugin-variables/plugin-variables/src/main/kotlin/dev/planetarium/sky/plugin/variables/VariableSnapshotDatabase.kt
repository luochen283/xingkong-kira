package dev.planetarium.sky.plugin.variables

import dev.planetarium.sky.pluginapi.PluginDatabase
import dev.planetarium.sky.pluginapi.SqlRow

/**
 * Experimental database adapter; it is not connected to the active plugin yet.
 * The caller must serialize writers. Loading and replacement use one database transaction each.
 */
internal class VariableSnapshotDatabase(private val database: PluginDatabase) {
    suspend fun initialize() {
        database.inTransaction {
            exec("CREATE TABLE IF NOT EXISTS state_store_meta (id INTEGER PRIMARY KEY, revision INTEGER NOT NULL)")
            exec("""
                CREATE TABLE IF NOT EXISTS state_store_entries (
                    key TEXT PRIMARY KEY NOT NULL,
                    owner TEXT NOT NULL,
                    type_version INTEGER NOT NULL,
                    kind TEXT NOT NULL,
                    value TEXT NOT NULL,
                    revision INTEGER NOT NULL
                )
            """.trimIndent())
            exec("INSERT OR IGNORE INTO state_store_meta(id, revision) VALUES(1, 0)")
        }
    }

    suspend fun load(): StateSnapshot = database.inTransaction {
        val meta = query("SELECT revision FROM state_store_meta WHERE id = 1").singleOrNull()
            ?: error("Variable state metadata is missing")
        val revision = meta.long("revision") ?: error("Variable state revision is missing")
        check(revision >= 0) { "Invalid variable state revision" }
        val entries = linkedMapOf<String, StateRecord>()
        query("SELECT key, owner, type_version, kind, value, revision FROM state_store_entries ORDER BY key")
            .forEach { row ->
                val key = row.string("key") ?: error("Variable key is missing")
                val owner = row.string("owner") ?: error("Variable owner is missing")
                val typeVersion = row.long("type_version") ?: error("Variable type version is missing")
                val entryRevision = row.long("revision") ?: error("Variable entry revision is missing")
                check(typeVersion in 1..Int.MAX_VALUE.toLong() && entryRevision in 1..revision) {
                    "Invalid variable entry version"
                }
                check(entries.put(key, StateRecord(owner, typeVersion.toInt(), decode(row), entryRevision)) == null) {
                    "Duplicate variable key"
                }
            }
        StateSnapshot(revision, entries.toMap())
    }

    /** Replaces a complete snapshot atomically. Cost is O(number of entries), to benchmark before adoption. */
    suspend fun replace(snapshot: StateSnapshot) {
        database.inTransaction {
            exec("DELETE FROM state_store_entries")
            for ((key, record) in snapshot.entries) {
                val (kind, value) = encode(record.value)
                exec(
                    "INSERT INTO state_store_entries(key, owner, type_version, kind, value, revision) VALUES(?, ?, ?, ?, ?, ?)",
                    listOf(key, record.owner, record.typeVersion.toLong(), kind, value, record.revision),
                )
            }
            exec("UPDATE state_store_meta SET revision = ? WHERE id = 1", listOf(snapshot.revision))
        }
    }

    private fun encode(value: StateValue): Pair<String, String> = when (value) {
        is StateValue.Whole -> "whole" to value.value.toString()
        is StateValue.Decimal -> "decimal" to value.value.toString()
        is StateValue.Flag -> "flag" to if (value.value) "true" else "false"
        is StateValue.Text -> "text" to value.value
    }

    private fun decode(row: SqlRow): StateValue {
        val kind = row.string("kind") ?: error("Variable type is missing")
        val value = row.string("value") ?: error("Variable value is missing")
        return when (kind) {
            "whole" -> StateValue.Whole(value.toLong())
            "decimal" -> StateValue.Decimal(value.toDouble().also { check(it.isFinite()) })
            "flag" -> StateValue.Flag(value.toBooleanStrict())
            "text" -> StateValue.Text(value)
            else -> error("Unknown variable type")
        }
    }
}
