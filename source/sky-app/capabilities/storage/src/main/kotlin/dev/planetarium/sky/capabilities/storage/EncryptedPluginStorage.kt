package dev.planetarium.sky.capabilities.storage

import com.google.crypto.tink.StreamingAead
import dev.planetarium.sky.capabilities.security.AtomicFileIo
import dev.planetarium.sky.pluginapi.PluginStorage
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.InputStream
import java.io.OutputStream
import java.nio.charset.StandardCharsets

/**
 * Enforces strict per-plugin directory confinement (`PLAN.md` 5.2 & M2 Acceptance #2).
 * Rejects `..`, `.`, leading `/`, backslashes, null bytes, `.tmp` suffix, or symlink escapes.
 */
object PluginPathConfinement {

    private val SEGMENT_REGEX = Regex("^[A-Za-z0-9_.-]{1,96}$")

    fun normalizeRelativePath(rawPath: String): String {
        val trimmed = rawPath.trim()
        require(trimmed.isNotEmpty()) { "Storage relativePath must not be blank." }
        require(!trimmed.startsWith("/") && !trimmed.endsWith("/")) {
            "Storage relativePath must be relative without leading/trailing '/': '$rawPath'"
        }
        require('\\' !in trimmed && '\u0000' !in trimmed) {
            "Storage relativePath contains illegal characters: '$rawPath'"
        }
        require(!AtomicFileIo.isTransientStagingFile(trimmed)) {
            "Storage relativePath cannot end with reserved staging suffix (.tmp/.rollback): '$rawPath'"
        }

        val segments = trimmed.split('/')
        for (seg in segments) {
            require(seg != "." && seg != "..") {
                "Path traversal segment '$seg' is forbidden in '$rawPath'."
            }
            require(SEGMENT_REGEX.matches(seg)) {
                "Illegal path segment '$seg' in '$rawPath'."
            }
        }
        return segments.joinToString("/")
    }

    fun resolveConfinedFile(baseDir: File, rawPath: String): Pair<String, File> {
        val normalized = normalizeRelativePath(rawPath)
        baseDir.mkdirs()
        val baseCanonical = baseDir.canonicalFile
        val target = File(baseCanonical, normalized).canonicalFile
        val prefix = baseCanonical.path + File.separator
        if (!target.path.startsWith(prefix)) {
            throw SecurityException("Plugin storage escape blocked: '$rawPath' resolved outside plugin root.")
        }
        return normalized to target
    }
}

/**
 * PLAN.md Section 5.2 & 6.2 — Encrypted Atomic Plugin File & Cache Storage:
 * - Every file in both `filesDir/plugins/<id>/files/` and `cacheDir/plugins/<id>/` is encrypted
 *   using Tink `StreamingAead` (`AES256_GCM_HKDF_4KB`) with plugin+scope+path bound AAD.
 * - Writes go through `AtomicFileIo` (`*.tmp` -> `fsync` -> atomic rename).
 */
class EncryptedPluginStorage(
    private val pluginId: String,
    private val filesRootDir: File,
    private val cacheRootDir: File,
    private val streamingAeadProvider: () -> StreamingAead,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val quiesceRegistry: SnapshotQuiesceRegistry? = null,
) : PluginStorage {

    private suspend fun <T> withMutationGuard(inCache: Boolean, block: suspend () -> T): T {
        val registry = quiesceRegistry
        if (registry == null || inCache) return block()
        return registry.withMutationLease(pluginId, block)
    }

    private fun rootFor(inCache: Boolean): File = if (inCache) cacheRootDir else filesRootDir

    private fun aadFor(normalizedPath: String, inCache: Boolean): ByteArray {
        val scope = if (inCache) "cache" else "files"
        return "sky:storage:v1:$pluginId:$scope:$normalizedPath".toByteArray(StandardCharsets.UTF_8)
    }

    override suspend fun writeAtomic(
        relativePath: String,
        bytes: ByteArray,
        inCache: Boolean,
    ) = withMutationGuard(inCache) {
        withContext(ioDispatcher) {
            val (norm, target) = PluginPathConfinement.resolveConfinedFile(rootFor(inCache), relativePath)
            val aad = aadFor(norm, inCache)
            val streamingAead = streamingAeadProvider()
            AtomicFileIo.writeStreamAtomic(target) { rawFileOut ->
                streamingAead.newEncryptingStream(rawFileOut, aad).use { encOut ->
                    encOut.write(bytes)
                }
            }
        }
    }

    override suspend fun writeStreamAtomic(
        relativePath: String,
        inCache: Boolean,
        writer: (OutputStream) -> Unit,
    ) = withMutationGuard(inCache) {
        withContext(ioDispatcher) {
            val (norm, target) = PluginPathConfinement.resolveConfinedFile(rootFor(inCache), relativePath)
            val aad = aadFor(norm, inCache)
            val streamingAead = streamingAeadProvider()
            AtomicFileIo.writeStreamAtomic(target) { rawFileOut ->
                streamingAead.newEncryptingStream(rawFileOut, aad).use { encOut ->
                    writer(encOut)
                }
            }
        }
    }

    override suspend fun readBytes(
        relativePath: String,
        inCache: Boolean,
    ): ByteArray? = withContext(ioDispatcher) {
        val (norm, target) = PluginPathConfinement.resolveConfinedFile(rootFor(inCache), relativePath)
        if (!target.isFile) return@withContext null
        val aad = aadFor(norm, inCache)
        val streamingAead = streamingAeadProvider()
        FileInputStream(target).use { fis ->
            streamingAead.newDecryptingStream(fis, aad).use { decIn ->
                val out = ByteArrayOutputStream()
                val buf = ByteArray(8192)
                while (true) {
                    val read = decIn.read(buf)
                    if (read < 0) break
                    out.write(buf, 0, read)
                }
                out.toByteArray()
            }
        }
    }

    override suspend fun openReadStream(
        relativePath: String,
        inCache: Boolean,
    ): InputStream? = withContext(ioDispatcher) {
        val (norm, target) = PluginPathConfinement.resolveConfinedFile(rootFor(inCache), relativePath)
        if (!target.isFile) return@withContext null
        val aad = aadFor(norm, inCache)
        val fis = FileInputStream(target)
        try {
            streamingAeadProvider().newDecryptingStream(fis, aad)
        } catch (t: Throwable) {
            runCatching { fis.close() }
            throw t
        }
    }

    override suspend fun delete(
        relativePath: String,
        inCache: Boolean,
    ): Boolean = withMutationGuard(inCache) {
        withContext(ioDispatcher) {
            val (_, target) = PluginPathConfinement.resolveConfinedFile(rootFor(inCache), relativePath)
            target.isFile && target.delete()
        }
    }

    override suspend fun listFiles(
        prefix: String,
        inCache: Boolean,
    ): List<String> = withContext(ioDispatcher) {
        val root = rootFor(inCache)
        if (!root.isDirectory) return@withContext emptyList()
        val cleanPrefix = prefix.trim().trimStart('/')
        if (cleanPrefix.isNotEmpty()) {
            PluginPathConfinement.normalizeRelativePath(cleanPrefix)
        }
        val rootCanonical = root.canonicalFile
        rootCanonical.walkTopDown()
            .filter { it.isFile && !AtomicFileIo.isTransientStagingFile(it.name) }
            .map { it.relativeTo(rootCanonical).invariantSeparatorsPath }
            .filter { cleanPrefix.isEmpty() || it == cleanPrefix || it.startsWith("$cleanPrefix/") || it.startsWith(cleanPrefix) }
            .sorted()
            .toList()
    }
}
