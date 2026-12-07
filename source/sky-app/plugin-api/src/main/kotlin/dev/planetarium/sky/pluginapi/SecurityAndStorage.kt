package dev.planetarium.sky.pluginapi

import kotlinx.coroutines.flow.Flow
import java.io.InputStream
import java.io.OutputStream

/**
 * PLAN.md Section 5.2 & 6.2 — Tink-encrypted atomic Key-Value store (`DataStore` + Tink `Aead`)
 * isolated per plugin (`filesDir/plugins/<id>/datastore/`).
 */
interface PluginKeyValueStore {
    suspend fun getString(key: String): String?
    suspend fun putString(key: String, value: String)
    suspend fun getLong(key: String): Long?
    suspend fun putLong(key: String, value: Long)
    suspend fun getBoolean(key: String): Boolean?
    suspend fun putBoolean(key: String, value: Boolean)
    suspend fun remove(key: String)
    suspend fun clear()
    fun observeEntries(): Flow<Map<String, String>>
}

/**
 * Row snapshot returned by [PluginDatabase] queries.
 */
data class SqlRow(val columns: Map<String, Any?>) {
    fun string(column: String): String? = columns[column]?.toString()
    fun long(column: String): Long? = (columns[column] as? Number)?.toLong()
    fun double(column: String): Double? = (columns[column] as? Number)?.toDouble()
    fun bytes(column: String): ByteArray? = columns[column] as? ByteArray
}

/**
 * Transactional SQL scope for per-plugin SQLCipher WAL database (`PLAN.md` 5.2 & 6.2).
 */
interface PluginSqlTransaction {
    fun exec(sql: String, bindArgs: List<Any?> = emptyList())
    fun query(sql: String, bindArgs: List<Any?> = emptyList()): List<SqlRow>
}

/**
 * PLAN.md Section 5.2 & 6.2 — Per-plugin independent SQLCipher encrypted database
 * (`filesDir/plugins/<id>/db/<id>.db`, WAL mode, passphrase derived from plugin Tink keyset).
 */
interface PluginDatabase {
    suspend fun <T> inTransaction(block: PluginSqlTransaction.() -> T): T
    suspend fun query(sql: String, bindArgs: List<Any?> = emptyList()): List<SqlRow>
    suspend fun integrityCheck(): String
}

/**
 * PLAN.md Section 5.2 & 6.2 — Encrypted, path-confined atomic file storage (`Tink StreamingAead` + `fsync` + rename).
 *
 * Plugins are strictly forbidden from importing `java.io.File*`. Every path is confined to
 * `filesDir/plugins/<id>/files/` (when `inCache == false`) or `cacheDir/plugins/<id>/` (when `inCache == true`).
 */
interface PluginStorage {
    suspend fun writeAtomic(relativePath: String, bytes: ByteArray, inCache: Boolean = false)
    suspend fun readBytes(relativePath: String, inCache: Boolean = false): ByteArray?
    suspend fun writeStreamAtomic(
        relativePath: String,
        inCache: Boolean = false,
        writer: (OutputStream) -> Unit,
    )
    suspend fun openReadStream(relativePath: String, inCache: Boolean = false): InputStream?
    suspend fun delete(relativePath: String, inCache: Boolean = false): Boolean
    suspend fun listFiles(prefix: String = "", inCache: Boolean = false): List<String>
}

/**
 * PLAN.md Section 5.5 — Sensitive clipboard gateway (`EXTRA_IS_SENSITIVE` on API 33+ and 60-second auto-clear).
 */
interface PluginClipboard {
    fun copyText(label: String, text: String, sensitive: Boolean = true)
}

/**
 * PLAN.md Section 5.4 — Per-plugin read-only `FileProvider` temporary URI exporter.
 */
interface PluginFileShare {
    suspend fun createReadOnlyShareUri(
        relativePath: String,
        displayFileName: String,
    ): String?
}
