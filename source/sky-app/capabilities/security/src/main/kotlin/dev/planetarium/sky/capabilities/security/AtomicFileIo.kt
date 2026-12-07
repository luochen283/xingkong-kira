package dev.planetarium.sky.capabilities.security

import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.FilterInputStream
import java.io.FilterOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.Arrays

/**
 * Thrown when a stream exceeds its configured memory/storage safety ceiling before OOM or disk exhaustion.
 */
class StreamQuotaExceededException(
    val limitBytes: Long,
    message: String = "Stream exceeded configured quota ($limitBytes bytes)",
) : IOException(message)

/**
 * Memory-safety utilities for zeroing sensitive buffers (`CharArray`, `ByteArray`) in `finally` blocks
 * and bounding untrusted or large streams (`BoundedInputStream`).
 */
object BoundedIo {
    const val DEFAULT_STREAM_BUFFER_BYTES: Int = 16 * 1024
    const val MAX_INLINE_HEAP_BYTES: Int = 256 * 1024

    fun zeroize(bytes: ByteArray?) {
        if (bytes != null) Arrays.fill(bytes, 0.toByte())
    }

    fun zeroize(chars: CharArray?) {
        if (chars != null) Arrays.fill(chars, '\u0000')
    }

    /**
     * Wraps [source] so reading more than [maxBytes] immediately throws [StreamQuotaExceededException].
     */
    fun boundedInputStream(source: InputStream, maxBytes: Long): InputStream {
        require(maxBytes >= 0L) { "maxBytes must be non-negative: $maxBytes" }
        return object : FilterInputStream(source) {
            private var totalRead: Long = 0L

            override fun read(): Int {
                val b = super.read()
                if (b >= 0) accountBytes(1L)
                return b
            }

            override fun read(b: ByteArray, off: Int, len: Int): Int {
                val n = super.read(b, off, len)
                if (n > 0) accountBytes(n.toLong())
                return n
            }

            override fun skip(n: Long): Long {
                val skipped = super.skip(n)
                if (skipped > 0) accountBytes(skipped)
                return skipped
            }

            private fun accountBytes(delta: Long) {
                totalRead += delta
                if (totalRead > maxBytes) {
                    throw StreamQuotaExceededException(maxBytes)
                }
            }
        }
    }

    /**
     * Copies at most [maxBytes] from [input] to [output] using a fixed [bufferSize] chunk buffer.
     * Returns exact total bytes copied.
     */
    fun copyBounded(
        input: InputStream,
        output: OutputStream,
        maxBytes: Long = Long.MAX_VALUE,
        bufferSize: Int = DEFAULT_STREAM_BUFFER_BYTES,
    ): Long {
        require(maxBytes >= 0L) { "maxBytes must be non-negative: $maxBytes" }
        val buf = ByteArray(bufferSize.coerceIn(1024, 64 * 1024))
        var total = 0L
        while (true) {
            val n = input.read(buf)
            if (n < 0) break
            if (n == 0) continue
            if (total > maxBytes - n) {
                throw StreamQuotaExceededException(maxBytes)
            }
            total += n
            output.write(buf, 0, n)
        }
        return total
    }
}

/**
 * PLAN.md Section 6.2 — Crash-safe atomic file writer (`*.tmp` -> `fsync` -> atomic rename
 * with `.rollback` 3-step fallback) and startup residual cleaner.
 */
object AtomicFileIo {

    const val TMP_SUFFIX: String = ".tmp"
    const val ROLLBACK_SUFFIX: String = ".rollback"

    @Volatile
    var lastRestoredCount: Int = 0
        private set

    fun isTransientStagingFile(fileName: String): Boolean =
        fileName.endsWith(TMP_SUFFIX, ignoreCase = true) ||
            fileName.endsWith(ROLLBACK_SUFFIX, ignoreCase = true)

    fun writeBytesAtomic(target: File, bytes: ByteArray) {
        writeStreamAtomic(target) { out ->
            out.write(bytes)
        }
    }

    /**
     * Copies [source] to [target] atomically in fixed-size chunks without allocating `source.length()` on the heap.
     */
    fun copyFileAtomic(
        source: File,
        target: File,
        maxBytes: Long = Long.MAX_VALUE,
    ): Long {
        var copied = 0L
        FileInputStream(source).use { fis ->
            writeStreamAtomic(target) { out ->
                copied = BoundedIo.copyBounded(fis, out, maxBytes = maxBytes)
            }
        }
        return copied
    }

    fun writeStreamAtomic(target: File, writer: (OutputStream) -> Unit) {
        val parent = target.parentFile
            ?: throw IOException("Target file has no parent directory: ${target.path}")
        if (!parent.exists() && !parent.mkdirs() && !parent.isDirectory) {
            throw IOException("Failed to create parent directory: ${parent.path}")
        }

        val tmpFile = File(parent, "${target.name}$TMP_SUFFIX")
        try {
            FileOutputStream(tmpFile).use { fos ->
                // Shield `fos` from premature close by wrapping streams (e.g. Tink StreamingAead)
                // so final authentication tags are flushed while `fos.fd` stays open for `fsync()`.
                val nonClosingOut = object : FilterOutputStream(fos) {
                    override fun write(b: ByteArray, off: Int, len: Int) {
                        out.write(b, off, len)
                    }

                    override fun close() {
                        out.flush()
                    }
                }
                writer(nonClosingOut)
                fos.flush()
                fos.fd.sync()
            }
            moveAtomically(tmpFile, target)
        } catch (t: Throwable) {
            runCatching { tmpFile.delete() }
            throw t
        }
    }

    fun moveAtomically(tmpFile: File, target: File) {
        try {
            Files.move(
                tmpFile.toPath(),
                target.toPath(),
                StandardCopyOption.ATOMIC_MOVE,
                StandardCopyOption.REPLACE_EXISTING,
            )
        } catch (_: Exception) {
            try {
                Files.move(
                    tmpFile.toPath(),
                    target.toPath(),
                    StandardCopyOption.REPLACE_EXISTING,
                )
            } catch (_: Exception) {
                // Non-atomic filesystem fallback: stage committed file as `.rollback` BEFORE moving `.tmp`,
                // eliminating the window where neither old nor new committed file exists at `target`.
                val rollbackFile = File(target.parentFile, "${target.name}$ROLLBACK_SUFFIX")
                runCatching { rollbackFile.delete() }

                val hadTarget = target.exists()
                if (hadTarget && !target.renameTo(rollbackFile)) {
                    throw IOException("Failed to stage rollback copy for: ${target.path}")
                }
                if (!tmpFile.renameTo(target)) {
                    if (hadTarget) {
                        runCatching { rollbackFile.renameTo(target) }
                    }
                    throw IOException("Failed to rename ${tmpFile.path} -> ${target.path}")
                }
                runCatching { rollbackFile.delete() }
            }
        }
    }

    /**
     * Cleans interrupted `*.tmp` files on startup (`PLAN.md` 6.2) and settles any
     * `*.rollback` staging copy left behind by [moveAtomically]:
     * - `X.tmp`: always deleted (could be half-written).
     * - `X.rollback` when `X` is missing: restored back to `X` (known complete committed version).
     * - `X.rollback` when `X` exists: deleted (new commit succeeded before cleanup).
     */
    fun cleanResidualTmpFiles(vararg roots: File): Int {
        var removed = 0
        var restored = 0
        for (root in roots) {
            if (!root.exists()) continue
            val residuals = root.walkTopDown()
                .filter { it.isFile && isTransientStagingFile(it.name) }
                .sortedBy { it.invariantSeparatorsPath }
                .toList()

            for (file in residuals) {
                if (file.name.endsWith(ROLLBACK_SUFFIX)) {
                    val committed = File(file.parentFile, file.name.removeSuffix(ROLLBACK_SUFFIX))
                    if (!committed.exists()) {
                        if (runCatching { file.renameTo(committed) }.getOrDefault(false)) {
                            restored += 1
                            continue
                        }
                    }
                }
                if (runCatching { file.delete() }.getOrDefault(false)) {
                    removed += 1
                }
            }
        }
        lastRestoredCount = restored
        return removed
    }
}
