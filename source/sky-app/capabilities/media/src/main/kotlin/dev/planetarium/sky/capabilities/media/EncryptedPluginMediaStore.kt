package dev.planetarium.sky.capabilities.media

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import com.google.crypto.tink.StreamingAead
import dev.planetarium.sky.capabilities.security.AtomicFileIo
import dev.planetarium.sky.pluginapi.MediaRef
import dev.planetarium.sky.pluginapi.MediaStore
import dev.planetarium.sky.pluginapi.PluginDatabase
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okio.Source
import okio.buffer
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.StandardCharsets
import java.security.MessageDigest

/**
 * PLAN.md Section 7.4, 9.1, & 11-M4 — Deterministic Photo Picker vs SAF OpenDocument selector.
 *
 * 在不带 Google Play 服务或缺乏原生 Photo Picker 的设备/模拟器上，
 * 自动无感回退至系统级 `Intent.ACTION_OPEN_DOCUMENT`（图片 MIME 过滤 + `CATEGORY_OPENABLE`）。
 */
enum class MediaPickerStrategy {
    NATIVE_PHOTO_PICKER,
    SAF_OPEN_DOCUMENT_FALLBACK,
}

object MediaPickerContractSelector {

    fun chooseStrategy(isPhotoPickerAvailable: Boolean): MediaPickerStrategy =
        if (isPhotoPickerAvailable) {
            MediaPickerStrategy.NATIVE_PHOTO_PICKER
        } else {
            MediaPickerStrategy.SAF_OPEN_DOCUMENT_FALLBACK
        }

    fun isNativePhotoPickerSupported(context: Context): Boolean =
        runCatching {
            ActivityResultContracts.PickVisualMedia.isPhotoPickerAvailable(context)
        }.getOrDefault(false)

    fun createPickerIntent(
        context: Context,
        isPhotoPickerAvailable: Boolean = isNativePhotoPickerSupported(context),
    ): Intent {
        return when (chooseStrategy(isPhotoPickerAvailable)) {
            MediaPickerStrategy.NATIVE_PHOTO_PICKER -> {
                ActivityResultContracts.PickVisualMedia().createIntent(
                    context,
                    PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly),
                )
            }
            MediaPickerStrategy.SAF_OPEN_DOCUMENT_FALLBACK -> {
                buildSafFallbackIntent()
            }
        }
    }

    fun buildSafFallbackIntent(): Intent =
        Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "image/*"
            putExtra(Intent.EXTRA_LOCAL_ONLY, true)
        }
}

/**
 * Foreground Activity bridge allowing [MediaStore.pickAndImportImage] to invoke either Photo Picker
 * or SAF fallback without exposing `Activity` to plugins.
 */
class ForegroundMediaPickerBus {
    private val mutex = Mutex()
    private var pendingDeferred: CompletableDeferred<Uri?>? = null

    @Volatile
    var launcherInvoker: (() -> Unit)? = null

    suspend fun requestPickImageUri(): Uri? = mutex.withLock {
        val invoker = launcherInvoker ?: return@withLock null
        val deferred = CompletableDeferred<Uri?>()
        pendingDeferred = deferred
        withContext(Dispatchers.Main) {
            invoker()
        }
        return try {
            deferred.await()
        } finally {
            if (pendingDeferred === deferred) {
                pendingDeferred = null
            }
        }
    }

    fun onActivityResult(uri: Uri?) {
        pendingDeferred?.complete(uri)
    }
}

/**
 * Lightweight header sniffer for runtime imported media (`PNG`, `JPEG`, `WebP`, `GIF`).
 * Extracts `(ext, normalizedMime, widthPx, heightPx)` from magic bytes without decoding full bitmaps.
 */
internal object RuntimeMediaSniffer {

    data class SniffedMedia(
        val ext: String,
        val mime: String,
        val widthPx: Int,
        val heightPx: Int,
    )

    fun sniff(bytes: ByteArray): SniffedMedia {
        require(bytes.size >= 16) { "导入的图片文件过小或已损坏 (< 16 bytes)" }

        // PNG
        if (bytes[0] == 0x89.toByte() && bytes[1] == 0x50.toByte() &&
            bytes[2] == 0x4E.toByte() && bytes[3] == 0x47.toByte()
        ) {
            require(bytes.size >= 24) { "PNG 头部不完整" }
            val buf = ByteBuffer.wrap(bytes, 16, 8).order(ByteOrder.BIG_ENDIAN)
            val w = buf.int.coerceAtLeast(1)
            val h = buf.int.coerceAtLeast(1)
            return SniffedMedia("png", "image/png", w, h)
        }

        // JPEG
        if ((bytes[0].toInt() and 0xFF) == 0xFF &&
            (bytes[1].toInt() and 0xFF) == 0xD8 &&
            (bytes[2].toInt() and 0xFF) == 0xFF
        ) {
            val (w, h) = extractJpegSize(bytes)
            return SniffedMedia("jpg", "image/jpeg", w, h)
        }

        // GIF
        val gifSig = String(bytes, 0, 6, StandardCharsets.US_ASCII)
        if (gifSig == "GIF87a" || gifSig == "GIF89a") {
            val w = ((bytes[6].toInt() and 0xFF) or ((bytes[7].toInt() and 0xFF) shl 8)).coerceAtLeast(1)
            val h = ((bytes[8].toInt() and 0xFF) or ((bytes[9].toInt() and 0xFF) shl 8)).coerceAtLeast(1)
            return SniffedMedia("gif", "image/gif", w, h)
        }

        // WebP
        if (bytes.size >= 30 &&
            String(bytes, 0, 4, StandardCharsets.US_ASCII) == "RIFF" &&
            String(bytes, 8, 4, StandardCharsets.US_ASCII) == "WEBP"
        ) {
            val (w, h) = extractWebpSize(bytes)
            return SniffedMedia("webp", "image/webp", w, h)
        }

        throw IllegalArgumentException("不支持或伪造的媒体文件头（仅支持真实 PNG / JPEG / WebP / GIF）")
    }

    private fun extractJpegSize(bytes: ByteArray): Pair<Int, Int> {
        var offset = 2
        while (offset + 8 < bytes.size) {
            if ((bytes[offset].toInt() and 0xFF) != 0xFF) {
                offset++
                continue
            }
            var marker = bytes[offset + 1].toInt() and 0xFF
            while (marker == 0xFF && offset + 2 < bytes.size) {
                offset++
                marker = bytes[offset + 1].toInt() and 0xFF
            }
            if (marker == 0xD9 || marker == 0xDA) break
            if (marker == 0x00 || marker in 0xD0..0xD8) {
                offset += 2
                continue
            }
            if (offset + 3 >= bytes.size) break
            val segLen = ((bytes[offset + 2].toInt() and 0xFF) shl 8) or (bytes[offset + 3].toInt() and 0xFF)
            if (segLen < 2 || offset + 2 + segLen > bytes.size) break
            if (marker in 0xC0..0xCF && marker != 0xC4 && marker != 0xC8 && marker != 0xCC && offset + 8 < bytes.size) {
                val h = ((bytes[offset + 5].toInt() and 0xFF) shl 8) or (bytes[offset + 6].toInt() and 0xFF)
                val w = ((bytes[offset + 7].toInt() and 0xFF) shl 8) or (bytes[offset + 8].toInt() and 0xFF)
                return w.coerceAtLeast(1) to h.coerceAtLeast(1)
            }
            offset += 2 + segLen
        }
        return 1 to 1
    }

    private fun extractWebpSize(bytes: ByteArray): Pair<Int, Int> {
        return when (String(bytes, 12, 4, StandardCharsets.US_ASCII)) {
            "VP8X" -> {
                val w = 1 + ((bytes[24].toInt() and 0xFF) or
                    ((bytes[25].toInt() and 0xFF) shl 8) or
                    ((bytes[26].toInt() and 0xFF) shl 16))
                val h = 1 + ((bytes[27].toInt() and 0xFF) or
                    ((bytes[28].toInt() and 0xFF) shl 8) or
                    ((bytes[29].toInt() and 0xFF) shl 16))
                w to h
            }
            "VP8L" -> {
                val bits = (bytes[21].toInt() and 0xFF) or
                    ((bytes[22].toInt() and 0xFF) shl 8) or
                    ((bytes[23].toInt() and 0xFF) shl 16) or
                    ((bytes[24].toInt() and 0xFF) shl 24)
                ((bits and 0x3FFF) + 1) to (((bits ushr 14) and 0x3FFF) + 1)
            }
            "VP8 " -> {
                val w = ((bytes[26].toInt() and 0xFF) or ((bytes[27].toInt() and 0xFF) shl 8)) and 0x3FFF
                val h = ((bytes[28].toInt() and 0xFF) or ((bytes[29].toInt() and 0xFF) shl 8)) and 0x3FFF
                w.coerceAtLeast(1) to h.coerceAtLeast(1)
            }
            else -> 1 to 1
        }
    }
}

/**
 * PLAN.md Section 7.2, 7.4, & 7.6 — Content-addressed Tink `StreamingAead` encrypted `MediaStore`
 * storing ciphertext blobs at `filesDir/plugins/<id>/media/<sha256>.<ext>` and metadata inside
 * the plugin's SQLCipher database (`_kernel_media_items`).
 */
class EncryptedPluginMediaStore(
    private val pluginId: String,
    private val mediaRootDir: File,
    private val database: PluginDatabase,
    private val streamingAeadProvider: () -> StreamingAead,
    private val maxImportBytesProvider: () -> Long,
    private val uriStreamOpener: (Uri) -> InputStream?,
    private val pickerBus: ForegroundMediaPickerBus? = null,
    private val scope: CoroutineScope = CoroutineScope(Dispatchers.IO),
    private val clock: () -> Long = { System.currentTimeMillis() },
) : MediaStore {

    private val writeMutex = Mutex()
    private val itemsFlow = MutableStateFlow<List<MediaRef>>(emptyList())
    @Volatile
    private var schemaInitialized = false

    init {
        // 初始化时在后台协程中加载 SQLCipher 媒体索引，并在空闲时自动清理中断残留的孤儿密文文件（PLAN.md 7.4）
        scope.launch {
            runCatching {
                reloadFromDb()
                reconcileOrphanBlobs()
            }
        }
    }

    private suspend fun ensureTable() {
        if (schemaInitialized) return
        database.inTransaction {
            exec(
                """
                CREATE TABLE IF NOT EXISTS _kernel_media_items (
                    sha256 TEXT PRIMARY KEY NOT NULL,
                    ext TEXT NOT NULL,
                    mime TEXT NOT NULL,
                    size_bytes INTEGER NOT NULL,
                    width_px INTEGER NOT NULL,
                    height_px INTEGER NOT NULL,
                    created_at_ms INTEGER NOT NULL
                )
                """.trimIndent()
            )
        }
        schemaInitialized = true
    }

    override suspend fun pickAndImportImage(): MediaRef? {
        val pickedUri = pickerBus?.requestPickImageUri() ?: return null
        return import(pickedUri)
    }

    override suspend fun import(uri: Uri): MediaRef = withContext(Dispatchers.IO) {
        val maxBytes = maxImportBytesProvider()
        val rawStream = uriStreamOpener(uri)
            ?: throw IllegalArgumentException("无法打开所选媒体 URI: $uri")
        val bytes = rawStream.use { readBoundedBytes(it, maxBytes) }
        val sniffed = RuntimeMediaSniffer.sniff(bytes)
        persistPlainBytes(bytes, sniffed)
    }

    override suspend fun put(source: Source, mime: String): MediaRef = withContext(Dispatchers.IO) {
        val maxBytes = maxImportBytesProvider()
        val bytes = source.buffer().inputStream().use { readBoundedBytes(it, maxBytes) }
        val sniffed = RuntimeMediaSniffer.sniff(bytes)
        persistPlainBytes(bytes, sniffed)
    }

    override suspend fun delete(ref: MediaRef): Unit = withContext(Dispatchers.IO) {
        require(ref.pluginId == pluginId) {
            "[M4 Media Isolation Violation] Plugin '$pluginId' cannot delete media belonging to '${ref.pluginId}'."
        }
        writeMutex.withLock {
            ensureTable()
            database.inTransaction {
                exec("DELETE FROM _kernel_media_items WHERE sha256 = ?", listOf(ref.sha256))
            }
            val blob = resolveSafeBlobFile(ref.fileName)
            if (blob.exists()) {
                blob.delete()
            }
            reloadFromDb()
        }
    }

    override fun observe(): Flow<List<MediaRef>> = itemsFlow.asStateFlow()

    /**
     * Opens a streaming Tink `StreamingAead` decrypting [InputStream] for `media://<pluginId>/<fileName>`
     * (`PLAN.md` 7.6: `media:// 读取时用流式方式解密`).
     */
    fun openDecryptedStream(fileName: String): InputStream? {
        val blobFile = resolveSafeBlobFile(fileName)
        if (!blobFile.isFile) return null
        val aad = aadFor(fileName)
        return streamingAeadProvider().newDecryptingStream(FileInputStream(blobFile), aad)
    }

    suspend fun reloadFromDb(): List<MediaRef> {
        ensureTable()
        val rows = database.query(
            "SELECT sha256, ext, mime, size_bytes, width_px, height_px, created_at_ms " +
                "FROM _kernel_media_items ORDER BY created_at_ms DESC"
        )
        val list = rows.map { row ->
            MediaRef(
                pluginId = pluginId,
                sha256 = row.string("sha256") ?: "",
                extension = row.string("ext") ?: "bin",
                mime = row.string("mime") ?: "application/octet-stream",
                sizeBytes = row.long("size_bytes") ?: 0L,
                widthPx = (row.long("width_px") ?: 0L).toInt(),
                heightPx = (row.long("height_px") ?: 0L).toInt(),
                createdAtEpochMs = row.long("created_at_ms") ?: 0L,
            )
        }
        itemsFlow.value = list
        return list
    }

    /**
     * 空闲孤儿文件对账清理（PLAN.md 7.4）：
     * 若上次导入写完密文文件但未提交 SQLCipher 事务（或删除了数据库记录后进程被杀），
     * 此方法会对比磁盘 `filesDir/plugins/<id>/media/` 目录与 `_kernel_media_items` 表记录，
     * 安全清理无索引记录的残留密文块及临时 `.tmp` 文件，返回本次清理的文件数量。
     */
    suspend fun reconcileOrphanBlobs(): Int = withContext(Dispatchers.IO) {
        writeMutex.withLock {
            val activeRecords = reloadFromDb()
            val validFileNames = activeRecords.map { it.fileName }.toSet()
            if (!mediaRootDir.isDirectory) return@withLock 0

            var deletedCount = 0
            mediaRootDir.listFiles()?.forEach { file ->
                if (file.isFile && file.name !in validFileNames) {
                    if (file.delete()) {
                        deletedCount++
                    }
                }
            }
            deletedCount
        }
    }

    private suspend fun persistPlainBytes(
        plainBytes: ByteArray,
        sniffed: RuntimeMediaSniffer.SniffedMedia,
    ): MediaRef = writeMutex.withLock {
        ensureTable()
        val sha256 = sha256Hex(plainBytes)
        val fileName = "$sha256.${sniffed.ext}"
        val targetFile = resolveSafeBlobFile(fileName)
        val now = clock()

        // Content-addressed deduplication: only encrypt & write if blob does not already exist
        if (!targetFile.isFile) {
            val aad = aadFor(fileName)
            val sAead = streamingAeadProvider()
            AtomicFileIo.writeStreamAtomic(targetFile) { rawOut ->
                sAead.newEncryptingStream(rawOut, aad).use { encOut ->
                    encOut.write(plainBytes)
                }
            }
        }

        database.inTransaction {
            exec(
                """
                INSERT OR REPLACE INTO _kernel_media_items(
                    sha256, ext, mime, size_bytes, width_px, height_px, created_at_ms
                ) VALUES (?, ?, ?, ?, ?, ?, ?)
                """.trimIndent(),
                listOf(
                    sha256,
                    sniffed.ext,
                    sniffed.mime,
                    plainBytes.size.toLong(),
                    sniffed.widthPx,
                    sniffed.heightPx,
                    now,
                ),
            )
        }

        val ref = MediaRef(
            pluginId = pluginId,
            sha256 = sha256,
            extension = sniffed.ext,
            mime = sniffed.mime,
            sizeBytes = plainBytes.size.toLong(),
            widthPx = sniffed.widthPx,
            heightPx = sniffed.heightPx,
            createdAtEpochMs = now,
        )
        reloadFromDb()
        ref
    }

    private fun readBoundedBytes(ins: InputStream, maxBytes: Long): ByteArray {
        val out = ByteArrayOutputStream()
        val buf = ByteArray(16 * 1024)
        var total = 0L
        while (true) {
            val n = ins.read(buf)
            if (n < 0) break
            total += n
            if (total > maxBytes) {
                throw IllegalArgumentException(
                    "导入媒体大小超过上限 (${maxBytes} bytes，配置自 build-logic/asset-spec.toml)"
                )
            }
            out.write(buf, 0, n)
        }
        return out.toByteArray()
    }

    private fun resolveSafeBlobFile(fileName: String): File {
        require(SAFE_MEDIA_FILE_REGEX.matches(fileName)) {
            "[M4 Media Path Violation] Illegal media filename '$fileName'"
        }
        mediaRootDir.mkdirs()
        return File(mediaRootDir, fileName)
    }

    private fun aadFor(fileName: String): ByteArray =
        "plugin:$pluginId:media:$fileName".toByteArray(StandardCharsets.UTF_8)

    private fun sha256Hex(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256")
            .digest(bytes)
            .joinToString("") { "%02x".format(it) }

    private companion object {
        val SAFE_MEDIA_FILE_REGEX = Regex("^[a-f0-9]{64}\\.(png|jpg|webp|gif)$")
    }
}
