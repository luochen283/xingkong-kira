package dev.planetarium.sky.kernel

import dev.planetarium.sky.pluginapi.PipeValue
import dev.planetarium.sky.pluginapi.PluginBlobBroker
import dev.planetarium.sky.pluginapi.PluginStorage
import java.io.InputStream
import java.security.SecureRandom
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

/**
 * Kernel-managed zero-heap-copy capability token broker (`PipeValue.BlobRef` -> `PluginStorage.openReadStream`).
 *
 * Enforces three hard safety red lines:
 * 1. **Zero Heap Copy**: Never buffers media bytes in memory; `openBlobStream` delegates directly to
 *    Tink `StreamingAead` streams on the owner's encrypted storage.
 * 2. **Strict Confinement**: Rejects traversal (`..`), slashes, NULs, and staging suffixes before
 *    minting any token.
 * 3. **Instant Epoch Revocation & Bounded Table**: Deactivating, stopping, or quarantining an owner
 *    plugin increments its epoch and evicts all tokens in O(1); per-plugin active tokens are capped
 *    at [MAX_ACTIVE_TOKENS_PER_PLUGIN].
 */
class KernelScopedBlobBroker(
    private val isOwnerEligible: (pluginId: String) -> Boolean,
    private val resolveOwnerStorage: (pluginId: String) -> PluginStorage?,
    private val clockMs: () -> Long = { System.currentTimeMillis() },
) {
    companion object {
        const val MAX_ACTIVE_TOKENS_PER_PLUGIN: Int = 128
        private val SAFE_SEGMENT = Regex("^[A-Za-z0-9_.-]{1,96}$")

        internal fun validateConfinedRelativePath(rawPath: String): String {
            val trimmed = rawPath.trim()
            require(trimmed.isNotEmpty()) { "Blob relativePath must not be blank" }
            require(!trimmed.startsWith("/") && !trimmed.endsWith("/")) {
                "Blob relativePath must not start or end with '/': '$rawPath'"
            }
            require('\\' !in trimmed && '\u0000' !in trimmed) {
                "Blob relativePath contains illegal characters"
            }
            require(!trimmed.endsWith(".tmp", ignoreCase = true) && !trimmed.endsWith(".rollback", ignoreCase = true)) {
                "Blob relativePath cannot reference staging suffixes"
            }
            val segments = trimmed.split('/')
            for (seg in segments) {
                require(seg != "." && seg != ".." && SAFE_SEGMENT.matches(seg)) {
                    "Illegal path segment '$seg' in blob relativePath"
                }
            }
            return segments.joinToString("/")
        }
    }

    private data class BlobGrant(
        val token: String,
        val ownerPluginId: String,
        val ownerEpoch: Long,
        val relativePath: String,
        val inCache: Boolean,
        val mimeType: String,
        val byteSize: Long,
        val createdAtMs: Long,
        val expiresAtMs: Long,
    )

    private val secureRandom = SecureRandom()
    private val pluginEpochs = ConcurrentHashMap<String, AtomicLong>()
    private val grants = ConcurrentHashMap<String, BlobGrant>()

    private fun currentEpoch(pluginId: String): Long =
        pluginEpochs.computeIfAbsent(pluginId) { AtomicLong(1L) }.get()

    @Synchronized
    fun bumpEpochAndRevokeAllForPlugin(pluginId: String): Int {
        pluginEpochs.computeIfAbsent(pluginId) { AtomicLong(1L) }.incrementAndGet()
        var removed = 0
        val iter = grants.entries.iterator()
        while (iter.hasNext()) {
            val entry = iter.next()
            if (entry.value.ownerPluginId == pluginId) {
                iter.remove()
                removed += 1
            }
        }
        return removed
    }

    @Synchronized
    private fun mintForOwner(
        ownerPluginId: String,
        relativePath: String,
        mimeType: String,
        byteSize: Long,
        inCache: Boolean,
        ttlMs: Long,
    ): PipeValue.BlobRef {
        check(isOwnerEligible(ownerPluginId)) { "Owner plugin '$ownerPluginId' is not eligible to mint blobs" }
        val normalizedPath = validateConfinedRelativePath(relativePath)
        val clampedTtl = ttlMs.coerceIn(1_000L, PluginBlobBroker.MAX_BLOB_TTL_MS)
        val now = clockMs()
        pruneExpiredLocked(now)

        val ownerTokens = grants.values.filter { it.ownerPluginId == ownerPluginId }
        if (ownerTokens.size >= MAX_ACTIVE_TOKENS_PER_PLUGIN) {
            ownerTokens.minByOrNull { it.createdAtMs }?.let { oldest ->
                grants.remove(oldest.token)
            }
        }

        val bytes = ByteArray(16)
        secureRandom.nextBytes(bytes)
        val token = buildString(40) {
            append("sblob_")
            for (b in bytes) {
                append(((b.toInt() ushr 4) and 0xF).toString(16))
                append((b.toInt() and 0xF).toString(16))
            }
        }
        val safeMime = mimeType.trim().ifEmpty { "application/octet-stream" }
        grants[token] = BlobGrant(
            token = token,
            ownerPluginId = ownerPluginId,
            ownerEpoch = currentEpoch(ownerPluginId),
            relativePath = normalizedPath,
            inCache = inCache,
            mimeType = safeMime,
            byteSize = byteSize,
            createdAtMs = now,
            expiresAtMs = now + clampedTtl,
        )
        return PipeValue.BlobRef(
            token = token,
            mimeType = safeMime,
            byteSize = byteSize,
        )
    }

    suspend fun openStream(token: String): InputStream? {
        if (token.isBlank()) return null
        val grant = grants[token] ?: return null
        val now = clockMs()
        if (now > grant.expiresAtMs) {
            grants.remove(token)
            return null
        }
        if (currentEpoch(grant.ownerPluginId) != grant.ownerEpoch) {
            grants.remove(token)
            return null
        }
        if (!isOwnerEligible(grant.ownerPluginId)) {
            return null
        }
        val storage = resolveOwnerStorage(grant.ownerPluginId) ?: return null
        return storage.openReadStream(grant.relativePath, inCache = grant.inCache)
    }

    @Synchronized
    fun revokeToken(ownerPluginId: String, token: String): Boolean {
        val grant = grants[token] ?: return false
        if (grant.ownerPluginId != ownerPluginId) return false
        return grants.remove(token) != null
    }

    fun scopedBroker(pluginId: String): PluginBlobBroker = object : PluginBlobBroker {
        override suspend fun mintStorageBlob(
            relativePath: String,
            mimeType: String,
            byteSize: Long,
            inCache: Boolean,
            ttlMs: Long,
        ): PipeValue.BlobRef = mintForOwner(
            ownerPluginId = pluginId,
            relativePath = relativePath,
            mimeType = mimeType,
            byteSize = byteSize,
            inCache = inCache,
            ttlMs = ttlMs,
        )

        override suspend fun openBlobStream(token: String): InputStream? =
            this@KernelScopedBlobBroker.openStream(token)

        override fun revokeBlob(token: String): Boolean =
            revokeToken(ownerPluginId = pluginId, token = token)
    }

    private fun pruneExpiredLocked(now: Long) {
        val iter = grants.entries.iterator()
        while (iter.hasNext()) {
            if (now > iter.next().value.expiresAtMs) {
                iter.remove()
            }
        }
    }
}
