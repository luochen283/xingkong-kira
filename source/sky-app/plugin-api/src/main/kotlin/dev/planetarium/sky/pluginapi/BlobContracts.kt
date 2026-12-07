package dev.planetarium.sky.pluginapi

import java.io.InputStream

/**
 * Ephemeral, epoch-revoked capability broker for streaming encrypted plugin blobs across
 * Event-Pipe v2 (`PipeValue.BlobRef`) without copying media bytes onto the JVM heap or leaking
 * `java.io.File` / `android.content.Context` across plugin sandboxes.
 *
 * Security & Memory Invariants:
 * 1. [mintStorageBlob] validates that [relativePath] stays strictly confined within the caller's
 *    own encrypted [PluginStorage] and mints a random capability token bound to the caller's
 *    current activation epoch and [ttlMs] expiry.
 * 2. [openBlobStream] opens a streaming decrypting `InputStream` directly from the owner's
 *    [PluginStorage] (zero plaintext temporary files on disk).
 * 3. When the owner plugin deactivates, stops, or is uninstalled/quarantined, all tokens minted
 *    during its epoch are revoked immediately in O(1).
 */
interface PluginBlobBroker {
    companion object {
        const val DEFAULT_BLOB_TTL_MS: Long = 60_000L
        const val MAX_BLOB_TTL_MS: Long = 10 * 60_000L

        val NoOp: PluginBlobBroker = object : PluginBlobBroker {
            override suspend fun mintStorageBlob(
                relativePath: String,
                mimeType: String,
                byteSize: Long,
                inCache: Boolean,
                ttlMs: Long,
            ): PipeValue.BlobRef = PipeValue.BlobRef(
                token = "",
                mimeType = mimeType,
                byteSize = byteSize,
            )

            override suspend fun openBlobStream(token: String): InputStream? = null

            override fun revokeBlob(token: String): Boolean = false
        }
    }

    suspend fun mintStorageBlob(
        relativePath: String,
        mimeType: String = "application/octet-stream",
        byteSize: Long = -1L,
        inCache: Boolean = false,
        ttlMs: Long = DEFAULT_BLOB_TTL_MS,
    ): PipeValue.BlobRef

    suspend fun openBlobStream(token: String): InputStream?

    fun revokeBlob(token: String): Boolean
}
