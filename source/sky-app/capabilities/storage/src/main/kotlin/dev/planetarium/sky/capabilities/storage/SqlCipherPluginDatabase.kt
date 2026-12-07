package dev.planetarium.sky.capabilities.storage

import android.content.Context
import android.database.Cursor
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import dev.planetarium.sky.capabilities.security.AtomicFileIo
import dev.planetarium.sky.pluginapi.PluginDatabase
import dev.planetarium.sky.pluginapi.PluginSqlTransaction
import dev.planetarium.sky.pluginapi.SqlRow
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import net.zetetic.database.sqlcipher.SupportOpenHelperFactory
import java.io.Closeable
import java.io.File

/**
 * Extension contract for per-plugin databases supporting online consistent encrypted snapshots
 * while concurrent plugin reads/writes remain safe (`PLAN.md` Section 6.5).
 */
interface OnlineBackupCapableDatabase : PluginDatabase, Closeable {
    val databaseFile: File
    suspend fun exportConsistentEncryptedSnapshot(destFile: File): Boolean
}

/**
 * PLAN.md Section 5.2, 6.2, 6.5, & 9.2 — Per-plugin independent SQLCipher WAL database:
 * - Stored at `filesDir/plugins/<id>/db/<id>.db`.
 * - Encrypted with a unique 256-bit passphrase derived & protected by [dev.planetarium.sky.capabilities.security.EnvelopeKeyManager].
 * - Uses 16 KB page-aligned `net.zetetic:sqlcipher-android` with WAL mode enabled (`setWriteAheadLoggingEnabled(true)`).
 * - Exports online encrypted snapshots via `ATTACH DATABASE ... KEY ...` + `sqlcipher_export` into `.tmp` + atomic rename.
 */
class SqlCipherPluginDatabase(
    private val appContext: Context,
    private val pluginId: String,
    private val schemaVersion: Int,
    private val dbFile: File,
    private val passphraseProvider: () -> ByteArray,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val quiesceRegistry: SnapshotQuiesceRegistry? = null,
) : OnlineBackupCapableDatabase {

    private suspend fun <T> withMutationGuard(block: suspend () -> T): T {
        val registry = quiesceRegistry ?: return block()
        return registry.withMutationLease(pluginId, block)
    }

    override val databaseFile: File
        get() = dbFile

    companion object {
        @Volatile
        private var nativeLoaded = false

        fun ensureNativeSqlCipherLoaded() {
            if (nativeLoaded) return
            synchronized(this) {
                if (!nativeLoaded) {
                    System.loadLibrary("sqlcipher")
                    nativeLoaded = true
                }
            }
        }
    }

    private val initMutex = Mutex()

    @Volatile
    private var openHelper: SupportSQLiteOpenHelper? = null

    @Volatile
    private var activePassphraseBuffer: ByteArray? = null

    private suspend fun getWritableDb(): SupportSQLiteDatabase {
        openHelper?.let { return it.writableDatabase }
        return initMutex.withLock {
            openHelper?.let { return@withLock it.writableDatabase }
            ensureNativeSqlCipherLoaded()
            dbFile.parentFile?.mkdirs()

            val passBytes = passphraseProvider().copyOf()
            activePassphraseBuffer?.fill(0)
            activePassphraseBuffer = passBytes

            // Retain passphrase buffer across WAL pool re-opens (`clearPassphrase = false`),
            // and explicitly zero `activePassphraseBuffer` in `close()`.
            val factory = SupportOpenHelperFactory(passBytes, null, false)
            val callback = object : SupportSQLiteOpenHelper.Callback(schemaVersion.coerceAtLeast(1)) {
                override fun onCreate(db: SupportSQLiteDatabase) {
                    db.execSQL(
                        """
                        CREATE TABLE IF NOT EXISTS _sky_plugin_meta (
                            meta_key TEXT PRIMARY KEY NOT NULL,
                            meta_value TEXT NOT NULL
                        )
                        """.trimIndent()
                    )
                    db.execSQL(
                        "INSERT OR REPLACE INTO _sky_plugin_meta(meta_key, meta_value) VALUES (?, ?)",
                        arrayOf<Any>("plugin_id", pluginId),
                    )
                }

                override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) {
                    db.execSQL(
                        "INSERT OR REPLACE INTO _sky_plugin_meta(meta_key, meta_value) VALUES (?, ?)",
                        arrayOf<Any>("schema_upgraded_to", newVersion.toString()),
                    )
                }
            }

            val config = SupportSQLiteOpenHelper.Configuration.builder(appContext)
                .name(dbFile.absolutePath)
                .callback(callback)
                .build()

            val helper = factory.create(config).apply {
                // PLAN.md Section 6.2: Enable WAL mode on encrypted SQLite databases
                setWriteAheadLoggingEnabled(true)
            }
            val db = helper.writableDatabase
            openHelper = helper
            db
        }
    }

    override suspend fun <T> inTransaction(block: PluginSqlTransaction.() -> T): T = withMutationGuard {
        withContext(ioDispatcher) {
            val db = getWritableDb()
            db.beginTransaction()
            try {
                val txScope = object : PluginSqlTransaction {
                    override fun exec(sql: String, bindArgs: List<Any?>) {
                        if (bindArgs.isEmpty()) {
                            db.execSQL(sql)
                        } else {
                            db.execSQL(sql, bindArgs.toTypedArray())
                        }
                    }

                    override fun query(sql: String, bindArgs: List<Any?>): List<SqlRow> {
                        val cursor = if (bindArgs.isEmpty()) {
                            db.query(sql)
                        } else {
                            db.query(sql, bindArgs.toTypedArray())
                        }
                        return cursor.use { readCursorRows(it) }
                    }
                }
                val result = txScope.block()
                db.setTransactionSuccessful()
                result
            } finally {
                db.endTransaction()
            }
        }
    }

    override suspend fun query(
        sql: String,
        bindArgs: List<Any?>,
    ): List<SqlRow> = withContext(ioDispatcher) {
        val db = getWritableDb()
        val cursor = if (bindArgs.isEmpty()) {
            db.query(sql)
        } else {
            db.query(sql, bindArgs.toTypedArray())
        }
        cursor.use { readCursorRows(it) }
    }

    override suspend fun integrityCheck(): String = withContext(ioDispatcher) {
        val rows = query("PRAGMA integrity_check")
        rows.firstOrNull()?.columns?.values?.firstOrNull()?.toString() ?: "unknown"
    }

    /**
     * PLAN.md Section 6.5 — Online consistent encrypted SQLCipher backup:
     * Uses `ATTACH DATABASE <tmp> AS _sky_online_bak KEY <hexPass>` + `SELECT sqlcipher_export('_sky_online_bak')`
     * so the exported snapshot is transactionally consistent even if the plugin writes concurrently,
     * and remains 100% encrypted under the plugin's SQLCipher key on disk.
     */
    override suspend fun exportConsistentEncryptedSnapshot(destFile: File): Boolean = withContext(ioDispatcher) {
        val db = getWritableDb()
        if (!dbFile.isFile) return@withContext false

        destFile.parentFile?.mkdirs()
        val tmpDest = File(destFile.parentFile, "${destFile.name}.${System.nanoTime()}.tmp")
        if (tmpDest.exists()) tmpDest.delete()

        val rawPass = passphraseProvider()
        val passString = try {
            String(rawPass, Charsets.US_ASCII)
        } finally {
            rawPass.fill(0)
        }
        require(passString.matches(Regex("^[0-9a-fA-F]{64}$"))) {
            "Unexpected SQLCipher passphrase format."
        }

        try {
            // Checkpoint WAL frames first (FULL when mutations are quiesced, falling back to PASSIVE),
            // then run sqlcipher_export inside a read-consistent snapshot.
            if (runCatching { db.query("PRAGMA wal_checkpoint(FULL)").close() }.isFailure) {
                runCatching { db.query("PRAGMA wal_checkpoint(PASSIVE)").close() }
            }
            db.execSQL(
                "ATTACH DATABASE ? AS _sky_online_bak KEY ?",
                arrayOf<Any>(tmpDest.absolutePath, passString),
            )
            try {
                db.query("SELECT sqlcipher_export('_sky_online_bak')").use { cursor ->
                    cursor.moveToFirst()
                }
            } finally {
                runCatching { db.execSQL("DETACH DATABASE _sky_online_bak") }
            }

            // Verify exported snapshot does NOT start with plaintext SQLite header
            val headerBytes = tmpDest.inputStream().use { ins ->
                val buf = ByteArray(16)
                val n = ins.read(buf)
                if (n > 0) buf.copyOf(n) else ByteArray(0)
            }
            val plainSqliteMagic = "SQLite format 3".encodeToByteArray()
            if (headerBytes.size >= plainSqliteMagic.size &&
                headerBytes.copyOfRange(0, plainSqliteMagic.size).contentEquals(plainSqliteMagic)
            ) {
                tmpDest.delete()
                throw IllegalStateException("Exported SQLCipher snapshot unexpectedly contained plaintext SQLite header!")
            }

            java.io.RandomAccessFile(tmpDest, "rw").use { it.fd.sync() }
            AtomicFileIo.moveAtomically(tmpDest, destFile)
            true
        } catch (t: Throwable) {
            if (tmpDest.exists()) tmpDest.delete()
            throw t
        }
    }

    /**
     * Empirical probe for PLAN.md Section 6.5 (`VACUUM INTO` vs `sqlcipher_export` under SQLCipher 4).
     */
    suspend fun probeOnlineBackupEncryptionModes(scratchDir: File): String = withContext(ioDispatcher) {
        scratchDir.mkdirs()
        val plainMagic = "SQLite format 3".encodeToByteArray()
        val exportFile = File(scratchDir, "probe_sqlcipher_export.db")
        val vacuumFile = File(scratchDir, "probe_vacuum_into.db")
        exportFile.delete()
        vacuumFile.delete()

        val exportOk = runCatching {
            exportConsistentEncryptedSnapshot(exportFile)
            val bytes = exportFile.readBytes()
            bytes.isNotEmpty() && !(bytes.size >= 15 && bytes.copyOfRange(0, 15).contentEquals(plainMagic))
        }.getOrDefault(false)

        val vacuumResult = runCatching {
            val db = getWritableDb()
            db.execSQL("VACUUM INTO ?", arrayOf<Any>(vacuumFile.absolutePath))
            val bytes = vacuumFile.readBytes()
            val isPlain = bytes.size >= 15 && bytes.copyOfRange(0, 15).contentEquals(plainMagic)
            if (isPlain) "UNENCRYPTED_PLAINTEXT" else "ENCRYPTED_OK"
        }.getOrElse { err -> "UNSUPPORTED_OR_ERR(${err.javaClass.simpleName})" }

        exportFile.delete()
        vacuumFile.delete()
        "sqlcipher_export=${if (exportOk) "ENCRYPTED_OK(采用)" else "FAIL"}, VACUUM_INTO=$vacuumResult"
    }

    override fun close() {
        runCatching { openHelper?.close() }
        openHelper = null
        activePassphraseBuffer?.fill(0)
        activePassphraseBuffer = null
    }

    private fun readCursorRows(cursor: Cursor): List<SqlRow> {
        val rows = mutableListOf<SqlRow>()
        val colCount = cursor.columnCount
        val names = Array(colCount) { idx -> cursor.getColumnName(idx) }
        while (cursor.moveToNext()) {
            val map = linkedMapOf<String, Any?>()
            for (i in 0 until colCount) {
                val v: Any? = when (cursor.getType(i)) {
                    Cursor.FIELD_TYPE_NULL -> null
                    Cursor.FIELD_TYPE_INTEGER -> cursor.getLong(i)
                    Cursor.FIELD_TYPE_FLOAT -> cursor.getDouble(i)
                    Cursor.FIELD_TYPE_STRING -> cursor.getString(i)
                    Cursor.FIELD_TYPE_BLOB -> cursor.getBlob(i)
                    else -> cursor.getString(i)
                }
                map[names[i]] = v
            }
            rows += SqlRow(map)
        }
        return rows
    }
}
