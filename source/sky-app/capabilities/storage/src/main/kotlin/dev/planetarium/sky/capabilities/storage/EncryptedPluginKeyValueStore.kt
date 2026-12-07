package dev.planetarium.sky.capabilities.storage

import androidx.datastore.core.CorruptionException
import androidx.datastore.core.DataStore
import androidx.datastore.core.DataStoreFactory
import androidx.datastore.core.Serializer
import com.google.crypto.tink.Aead
import dev.planetarium.sky.pluginapi.PluginKeyValueStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.nio.charset.StandardCharsets
import java.security.GeneralSecurityException

/**
 * PLAN.md Section 5.2 & 6.2 — Encrypted DataStore (`DataStore` + Tink `Aead`) per plugin.
 *
 * Every byte written to `filesDir/plugins/<id>/datastore/kv.pb.enc` is AES-256-GCM ciphertext
 * bound to `sky:datastore:kv:<pluginId>` associated data — zero plaintext keys or values on disk.
 */
class EncryptedPluginKeyValueStore(
    private val pluginId: String,
    private val datastoreFile: File,
    private val aeadProvider: () -> Aead,
    scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
    private val quiesceRegistry: SnapshotQuiesceRegistry? = null,
) : PluginKeyValueStore {

    private companion object {
        val mapSerializer = MapSerializer(String.serializer(), String.serializer())
        val json = Json {
            ignoreUnknownKeys = true
            encodeDefaults = true
        }
    }

    private val aadBytes = "sky:datastore:kv:v1:$pluginId".toByteArray(StandardCharsets.UTF_8)

    private val dataStore: DataStore<Map<String, String>> = DataStoreFactory.create(
        serializer = object : Serializer<Map<String, String>> {
            override val defaultValue: Map<String, String> = emptyMap()

            override suspend fun readFrom(input: InputStream): Map<String, String> {
                val cipherBytes = input.readBytes()
                if (cipherBytes.isEmpty()) return emptyMap()
                return try {
                    val plain = aeadProvider().decrypt(cipherBytes, aadBytes)
                    json.decodeFromString(mapSerializer, String(plain, StandardCharsets.UTF_8))
                } catch (e: GeneralSecurityException) {
                    throw CorruptionException("Failed to decrypt DataStore for plugin '$pluginId'", e)
                } catch (e: Exception) {
                    throw CorruptionException("Corrupt encrypted DataStore payload for plugin '$pluginId'", e)
                }
            }

            override suspend fun writeTo(t: Map<String, String>, output: OutputStream) {
                val plain = json.encodeToString(mapSerializer, t).toByteArray(StandardCharsets.UTF_8)
                val cipherBytes = aeadProvider().encrypt(plain, aadBytes)
                output.write(cipherBytes)
                output.flush()
            }
        },
        scope = scope,
        produceFile = {
            datastoreFile.parentFile?.mkdirs()
            datastoreFile
        },
    )

    private suspend fun <T> withMutationGuard(block: suspend () -> T): T {
        val registry = quiesceRegistry ?: return block()
        return registry.withMutationLease(pluginId, block)
    }

    override suspend fun getString(key: String): String? = dataStore.data.first()[key]

    override suspend fun putString(key: String, value: String) = withMutationGuard {
        dataStore.updateData { current ->
            current.toMutableMap().apply { put(key, value) }
        }
        Unit
    }

    override suspend fun getLong(key: String): Long? = getString(key)?.toLongOrNull()

    override suspend fun putLong(key: String, value: Long) = putString(key, value.toString())

    override suspend fun getBoolean(key: String): Boolean? = getString(key)?.toBooleanStrictOrNull()

    override suspend fun putBoolean(key: String, value: Boolean) = putString(key, value.toString())

    override suspend fun remove(key: String) = withMutationGuard {
        dataStore.updateData { current ->
            current.toMutableMap().apply { remove(key) }
        }
        Unit
    }

    override suspend fun clear() = withMutationGuard {
        dataStore.updateData { emptyMap() }
        Unit
    }

    override fun observeEntries(): Flow<Map<String, String>> = dataStore.data
}
