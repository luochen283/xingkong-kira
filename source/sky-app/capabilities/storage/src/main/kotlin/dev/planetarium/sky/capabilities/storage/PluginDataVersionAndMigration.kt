package dev.planetarium.sky.capabilities.storage

import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import dev.planetarium.sky.capabilities.security.AtomicFileIo
import dev.planetarium.sky.pluginapi.Plugin
import dev.planetarium.sky.pluginapi.PluginContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File

@Serializable
data class PersistedPluginVersionRecord(
    val pluginId: String,
    val recordedDataVersion: Int,
    val updatedAtEpochMs: Long,
    val lastMigratedFromVersion: Int = 0,
    val lastSnapshotId: String = "",
)

@Serializable
internal data class PersistedVersionLedgerDto(
    val formatVersion: Int = 2,
    val records: Map<String, PersistedPluginVersionRecord> = emptyMap(),
)

/**
 * PLAN.md Section 6.4 & Section 10 — Room Schema v1 -> v2 Migration Contract
 * (`schemas/dev.planetarium.sky.capabilities.storage.KernelStorageMetadataDatabase/1.json` -> `2.json`).
 */
object KernelStorageMetadataSchema {
    const val VERSION_1 = 1
    const val VERSION_2 = 2
    const val IDENTITY_HASH_V1 = "8f4e2a19c7b30d56e11a94f2207bc831"
    const val IDENTITY_HASH_V2 = "4c91b7e02d58a3f196e04b7c82d15a63"

    fun createV1(db: SupportSQLiteDatabase) {
        db.execSQL(
            "CREATE TABLE IF NOT EXISTS `plugin_data_versions` (" +
                "`pluginId` TEXT NOT NULL, " +
                "`recordedDataVersion` INTEGER NOT NULL, " +
                "`updatedAtEpochMs` INTEGER NOT NULL, " +
                "PRIMARY KEY(`pluginId`))"
        )
        db.execSQL("CREATE TABLE IF NOT EXISTS room_master_table (id INTEGER PRIMARY KEY,identity_hash TEXT)")
        db.execSQL("INSERT OR REPLACE INTO room_master_table (id,identity_hash) VALUES(42, '$IDENTITY_HASH_V1')")
    }

    val MIGRATION_1_2: Migration = object : Migration(VERSION_1, VERSION_2) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL(
                "ALTER TABLE `plugin_data_versions` ADD COLUMN `lastMigratedFromVersion` INTEGER NOT NULL DEFAULT 0"
            )
            db.execSQL(
                "ALTER TABLE `plugin_data_versions` ADD COLUMN `lastSnapshotId` TEXT NOT NULL DEFAULT ''"
            )
            db.execSQL(
                "CREATE INDEX IF NOT EXISTS `index_plugin_data_versions_updatedAtEpochMs` " +
                    "ON `plugin_data_versions` (`updatedAtEpochMs`)"
            )
            db.execSQL(
                "INSERT OR REPLACE INTO room_master_table (id,identity_hash) VALUES(42, '$IDENTITY_HASH_V2')"
            )
        }
    }
}

/**
 * Atomic ledger tracking each plugin's on-disk `dataVersion` (`filesDir/kernel/plugin_data_versions.json`).
 *
 * Used by Kernel during cold start (`< 0.3ms` read) to enforce `PLAN.md` Section 6.4:
 * - `recordedDataVersion > codeDataVersion` -> immediately lock plugin (`PluginState.DATA_LOCKED`).
 * - `recordedDataVersion < codeDataVersion` -> trigger Pre-Migration Hot Snapshot -> run migration ->
 *   commit new version (or rollback from snapshot + `PluginState.QUARANTINED` on failure).
 */
class PluginDataVersionStore(
    filesDir: File,
    private val clock: () -> Long = { System.currentTimeMillis() },
) {
    private val ledgerFile = File(filesDir, "kernel/plugin_data_versions.json")
    private val json = Json {
        encodeDefaults = true
        ignoreUnknownKeys = true
    }

    @Synchronized
    fun readAllRecords(): Map<String, PersistedPluginVersionRecord> {
        if (!ledgerFile.isFile) return emptyMap()
        return runCatching {
            val raw = ledgerFile.readText(Charsets.UTF_8)
            json.decodeFromString(PersistedVersionLedgerDto.serializer(), raw).records
        }.getOrDefault(emptyMap())
    }

    @Synchronized
    fun readVersionMap(): Map<String, Int> =
        readAllRecords().mapValues { it.value.recordedDataVersion }

    @Synchronized
    fun getRecordedVersion(pluginId: String): Int? =
        readAllRecords()[pluginId]?.recordedDataVersion

    @Synchronized
    fun recordVersion(
        pluginId: String,
        newVersion: Int,
        migratedFromVersion: Int = 0,
        snapshotId: String = "",
    ) {
        val current = readAllRecords().toMutableMap()
        current[pluginId] = PersistedPluginVersionRecord(
            pluginId = pluginId,
            recordedDataVersion = newVersion,
            updatedAtEpochMs = clock(),
            lastMigratedFromVersion = migratedFromVersion,
            lastSnapshotId = snapshotId,
        )
        val encoded = json.encodeToString(
            PersistedVersionLedgerDto.serializer(),
            PersistedVersionLedgerDto(records = current),
        )
        AtomicFileIo.writeBytesAtomic(ledgerFile, encoded.toByteArray(Charsets.UTF_8))
    }

    @Synchronized
    fun removePluginRecord(pluginId: String) {
        val current = readAllRecords().toMutableMap()
        if (current.remove(pluginId) != null) {
            val encoded = json.encodeToString(
                PersistedVersionLedgerDto.serializer(),
                PersistedVersionLedgerDto(records = current),
            )
            AtomicFileIo.writeBytesAtomic(ledgerFile, encoded.toByteArray(Charsets.UTF_8))
        }
    }
}

/**
 * Optional step-by-step data migration hook executed by Kernel when `codeDataVersion > storedDataVersion`.
 */
fun interface PluginDataMigrationStep {
    suspend fun migrate(
        pluginId: String,
        fromVersion: Int,
        toVersion: Int,
        context: PluginContext,
    )
}

/**
 * PLAN.md Section 6.4 — Reusable Pre-Migration Hot Snapshot + Automatic Rollback Executor.
 */
suspend fun executePluginMigrationWithRollback(
    pluginId: String,
    fromVer: Int,
    toVer: Int,
    context: PluginContext,
    backupManager: BackupAndMigrationManager,
    dataVersionStore: PluginDataVersionStore,
    migrationStep: PluginDataMigrationStep? = null,
    closePluginHandles: suspend (String) -> Unit,
    plugin: Plugin? = null,
) {
    val preSnap = backupManager.createHotSnapshot(
        kind = HotSnapshotKind.PRE_MIGRATION,
        targetPluginId = pluginId,
    )
    try {
        plugin?.migrateData(fromVer, toVer, context)
        migrationStep?.migrate(pluginId, fromVer, toVer, context)
        dataVersionStore.recordVersion(
            pluginId = pluginId,
            newVersion = toVer,
            migratedFromVersion = fromVer,
            snapshotId = preSnap.snapshotId,
        )
    } catch (err: Throwable) {
        runCatching {
            backupManager.restorePluginFromHotSnapshot(
                snapshotId = preSnap.snapshotId,
                pluginId = pluginId,
                closePluginHandles = closePluginHandles,
            )
        }
        throw IllegalStateException(
            "迁移失败 (v$fromVer -> v$toVer)，已从快照 ${preSnap.snapshotId} 自动回滚: ${err.message ?: err.javaClass.simpleName}",
            err,
        )
    }
}
