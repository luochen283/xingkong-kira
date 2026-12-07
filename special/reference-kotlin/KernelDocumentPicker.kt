package dev.planetarium.sky.capabilities.media

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import dev.planetarium.sky.capabilities.security.BoundedIo
import dev.planetarium.sky.capabilities.security.StreamQuotaExceededException
import dev.planetarium.sky.pluginapi.DocumentPickResult
import dev.planetarium.sky.pluginapi.DocumentPicker
import dev.planetarium.sky.pluginapi.DocumentSaveResult
import dev.planetarium.sky.pluginapi.DocumentShareResult
import dev.planetarium.sky.pluginapi.PickedDocument
import dev.planetarium.sky.pluginapi.PluginFileShare
import dev.planetarium.sky.pluginapi.PluginStorage
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Foreground Activity bridge for Storage Access Framework (`OpenDocument` & `CreateDocument`)
 * and system share sheets without leaking `Activity` or `Uri` into plugin modules.
 */
class ForegroundDocumentPickerBus {
    data class CreateDocumentRequest(
        val suggestedFileName: String,
        val mimeType: String,
    )

    private val mutex = Mutex()
    private var pendingOpenDeferred: CompletableDeferred<Uri?>? = null
    private var pendingCreateDeferred: CompletableDeferred<Uri?>? = null

    @Volatile
    var openDocumentLauncher: ((Array<String>) -> Unit)? = null

    @Volatile
    var createDocumentLauncher: ((CreateDocumentRequest) -> Unit)? = null

    @Volatile
    var shareChooserLauncher: ((Intent) -> Boolean)? = null

    val isForegroundAttached: Boolean
        get() = openDocumentLauncher != null && createDocumentLauncher != null

    val isOperationInFlight: Boolean
        get() = pendingOpenDeferred?.isActive == true || pendingCreateDeferred?.isActive == true

    suspend fun requestOpenDocument(mimeTypes: Array<String>): Result<Uri?> {
        if (!mutex.tryLock()) {
            return Result.failure(IllegalStateException("DOCUMENT_PICKER_BUSY"))
        }
        return try {
            val invoker = openDocumentLauncher ?: return Result.failure(IllegalStateException("UNAVAILABLE"))
            val deferred = CompletableDeferred<Uri?>()
            pendingOpenDeferred = deferred
            try {
                withContext(Dispatchers.Main) {
                    invoker(mimeTypes)
                }
                Result.success(deferred.await())
            } finally {
                if (pendingOpenDeferred === deferred) {
                    pendingOpenDeferred = null
                }
            }
        } finally {
            mutex.unlock()
        }
    }

    suspend fun requestCreateDocument(suggestedFileName: String, mimeType: String): Result<Uri?> {
        if (!mutex.tryLock()) {
            return Result.failure(IllegalStateException("DOCUMENT_PICKER_BUSY"))
        }
        return try {
            val invoker = createDocumentLauncher ?: return Result.failure(IllegalStateException("UNAVAILABLE"))
            val deferred = CompletableDeferred<Uri?>()
            pendingCreateDeferred = deferred
            try {
                withContext(Dispatchers.Main) {
                    invoker(CreateDocumentRequest(suggestedFileName, mimeType))
                }
                Result.success(deferred.await())
            } finally {
                if (pendingCreateDeferred === deferred) {
                    pendingCreateDeferred = null
                }
            }
        } finally {
            mutex.unlock()
        }
    }

    fun onOpenDocumentResult(uri: Uri?) {
        pendingOpenDeferred?.complete(uri)
    }

    fun onCreateDocumentResult(uri: Uri?) {
        pendingCreateDeferred?.complete(uri)
    }

    suspend fun launchShareIntent(intent: Intent): Boolean = withContext(Dispatchers.Main) {
        val launcher = shareChooserLauncher ?: return@withContext false
        runCatching { launcher(intent) }.getOrDefault(false)
    }
}

/**
 * Host-mediated SAF [DocumentPicker] implementation:
 * - Imports external files via `BoundedIo.copyBounded` directly into `PluginStorage.writeStreamAtomic`
 *   using fixed `16 KiB` chunks (zero plaintext temp file, zero unbounded heap allocation).
 * - Exports plugin files via `PluginStorage.openReadStream` directly into the SAF `ContentResolver`
 *   output stream.
 */
class KernelDocumentPicker(
    private val appContext: Context,
    private val pluginId: String,
    private val storage: PluginStorage,
    private val fileShare: PluginFileShare,
    private val pickerBus: ForegroundDocumentPickerBus,
    private val maxImportBytesProvider: () -> Long = {
        RuntimeAssetSpecReader.readImportDocumentMaxBytes(appContext)
    },
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) : DocumentPicker {

    override val available: Boolean
        get() = pickerBus.isForegroundAttached

    override suspend fun pickAndImport(
        mimeTypes: List<String>,
        targetPrefix: String,
        inCache: Boolean,
    ): DocumentPickResult {
        val normalizedMimes = mimeTypes.filter { it.isNotBlank() }.ifEmpty { listOf("*/*") }.toTypedArray()
        val pickedResult = pickerBus.requestOpenDocument(normalizedMimes)
        if (pickedResult.isFailure) {
            return when (pickedResult.exceptionOrNull()?.message) {
                "DOCUMENT_PICKER_BUSY" -> DocumentPickResult.Busy
                "UNAVAILABLE" -> DocumentPickResult.Unavailable
                else -> DocumentPickResult.Failed("无法唤起系统文件选择器")
            }
        }
        val uri = pickedResult.getOrNull() ?: return DocumentPickResult.Cancelled
        val maxBytes = maxImportBytesProvider()

        return withContext(ioDispatcher) {
            val meta = queryUriMetadata(uri)
            if (meta.declaredSizeBytes != null && meta.declaredSizeBytes > maxBytes) {
                return@withContext DocumentPickResult.TooLarge(maxBytes)
            }
            val safePrefix = sanitizeRelativePrefix(targetPrefix)
            val safeFileName = sanitizeSegment(meta.displayName ?: "document.bin")
            val targetRelativePath = "$safePrefix/${System.currentTimeMillis()}_${(System.nanoTime() and 0xFFFF)}_$safeFileName"

            var totalCopied = 0L
            try {
                val input = appContext.contentResolver.openInputStream(uri)
                    ?: return@withContext DocumentPickResult.Failed("无法读取所选文档流")
                input.use { rawIn ->
                    storage.writeStreamAtomic(targetRelativePath, inCache = inCache) { encOut ->
                        totalCopied = BoundedIo.copyBounded(
                            input = rawIn,
                            output = encOut,
                            maxBytes = maxBytes,
                        )
                    }
                }
                DocumentPickResult.Imported(
                    PickedDocument(
                        relativePath = targetRelativePath,
                        displayName = meta.displayName ?: safeFileName,
                        mimeType = meta.mimeType,
                        sizeBytes = totalCopied,
                        inCache = inCache,
                    )
                )
            } catch (_: StreamQuotaExceededException) {
                runCatching { storage.delete(targetRelativePath, inCache = inCache) }
                DocumentPickResult.TooLarge(maxBytes)
            } catch (t: Throwable) {
                runCatching { storage.delete(targetRelativePath, inCache = inCache) }
                DocumentPickResult.Failed(t.message ?: "导入文档失败")
            }
        }
    }

    override suspend fun saveAs(
        sourceRelativePath: String,
        suggestedFileName: String,
        mimeType: String,
        inCache: Boolean,
    ): DocumentSaveResult {
        val checkStream = withContext(ioDispatcher) {
            storage.openReadStream(sourceRelativePath, inCache = inCache)
        } ?: return DocumentSaveResult.MissingSource
        runCatching { checkStream.close() }

        val cleanSuggested = suggestedFileName.trim().ifBlank { "export.bin" }
        val cleanMime = mimeType.trim().ifBlank { "application/octet-stream" }
        val createResult = pickerBus.requestCreateDocument(cleanSuggested, cleanMime)
        if (createResult.isFailure) {
            return when (createResult.exceptionOrNull()?.message) {
                "DOCUMENT_PICKER_BUSY" -> DocumentSaveResult.Busy
                "UNAVAILABLE" -> DocumentSaveResult.Unavailable
                else -> DocumentSaveResult.Failed("无法唤起系统保存对话框")
            }
        }
        val destUri = createResult.getOrNull() ?: return DocumentSaveResult.Cancelled

        return withContext(ioDispatcher) {
            try {
                val srcStream = storage.openReadStream(sourceRelativePath, inCache = inCache)
                    ?: return@withContext DocumentSaveResult.MissingSource
                srcStream.use { decIn ->
                    val outStream = appContext.contentResolver.openOutputStream(destUri, "wt")
                        ?: appContext.contentResolver.openOutputStream(destUri)
                        ?: return@withContext DocumentSaveResult.Failed("无法打开目标保存位置")
                    outStream.use { out ->
                        val written = BoundedIo.copyBounded(decIn, out)
                        out.flush()
                        DocumentSaveResult.Saved(written)
                    }
                }
            } catch (t: Throwable) {
                DocumentSaveResult.Failed(t.message ?: "写出文档失败")
            }
        }
    }

    override suspend fun share(
        sourceRelativePath: String,
        displayFileName: String,
        mimeType: String,
        chooserTitle: String?,
    ): DocumentShareResult {
        if (!pickerBus.isForegroundAttached) return DocumentShareResult.Unavailable
        val shareUriString = fileShare.createReadOnlyShareUri(sourceRelativePath, displayFileName)
            ?: return DocumentShareResult.MissingSource
        val shareUri = Uri.parse(shareUriString)
        val cleanMime = mimeType.trim().ifBlank { "application/octet-stream" }
        val sendIntent = Intent(Intent.ACTION_SEND).apply {
            type = cleanMime
            putExtra(Intent.EXTRA_STREAM, shareUri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        val chooser = Intent.createChooser(sendIntent, chooserTitle ?: displayFileName)
        return if (pickerBus.launchShareIntent(chooser)) {
            DocumentShareResult.Launched
        } else {
            DocumentShareResult.Failed("无法唤起系统分享面板")
        }
    }

    private data class UriMetadata(
        val displayName: String?,
        val mimeType: String?,
        val declaredSizeBytes: Long?,
    )

    private fun queryUriMetadata(uri: Uri): UriMetadata {
        val mime = runCatching { appContext.contentResolver.getType(uri) }.getOrNull()
        var name: String? = null
        var size: Long? = null
        runCatching {
            appContext.contentResolver.query(
                uri,
                arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE),
                null,
                null,
                null,
            )?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val nameIdx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (nameIdx >= 0 && !cursor.isNull(nameIdx)) {
                        name = cursor.getString(nameIdx)
                    }
                    val sizeIdx = cursor.getColumnIndex(OpenableColumns.SIZE)
                    if (sizeIdx >= 0 && !cursor.isNull(sizeIdx)) {
                        size = cursor.getLong(sizeIdx).takeIf { it >= 0L }
                    }
                }
            }
        }
        return UriMetadata(displayName = name, mimeType = mime, declaredSizeBytes = size)
    }

    private fun sanitizeRelativePrefix(rawPrefix: String): String {
        val parts = rawPrefix.trim().trim('/')
            .split('/')
            .map { sanitizeSegment(it) }
            .filter { it.isNotBlank() && it != "." && it != ".." }
        return if (parts.isEmpty()) "imports" else parts.joinToString("/")
    }

    private fun sanitizeSegment(raw: String): String {
        val clean = raw.replace(Regex("[^A-Za-z0-9_.-]"), "_")
            .trim('.')
            .take(64)
        return clean.ifBlank { "doc_${pluginId}.bin" }
    }
}
