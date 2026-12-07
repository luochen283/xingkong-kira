package dev.planetarium.sky.pluginapi

/**
 * Metadata for an encrypted document imported into a plugin's confined [PluginStorage] via SAF.
 * Never exposes raw Android `Uri` or filesystem `File` paths (`PLAN.md` Section 5.4).
 */
data class PickedDocument(
    val relativePath: String,
    val displayName: String,
    val mimeType: String?,
    val sizeBytes: Long,
    val inCache: Boolean = true,
)

sealed interface DocumentPickResult {
    data class Imported(val document: PickedDocument) : DocumentPickResult
    data object Cancelled : DocumentPickResult
    data object Busy : DocumentPickResult
    data object Unavailable : DocumentPickResult
    data class TooLarge(val limitBytes: Long) : DocumentPickResult
    data class Failed(val reason: String) : DocumentPickResult
}

sealed interface DocumentSaveResult {
    data class Saved(val sizeBytes: Long) : DocumentSaveResult
    data object Cancelled : DocumentSaveResult
    data object Busy : DocumentSaveResult
    data object Unavailable : DocumentSaveResult
    data object MissingSource : DocumentSaveResult
    data class Failed(val reason: String) : DocumentSaveResult
}

sealed interface DocumentShareResult {
    data object Launched : DocumentShareResult
    data object Unavailable : DocumentShareResult
    data object MissingSource : DocumentShareResult
    data class Failed(val reason: String) : DocumentShareResult
}

/**
 * Host-mediated Storage Access Framework (SAF) document bridge (`PLAN.md` Section 5.4).
 *
 * Streams user-chosen external documents (`OpenDocument` / `CreateDocument`) directly into or out of
 * the caller plugin's confined encrypted [PluginStorage] using fixed-size chunks and strict quota
 * enforcement (`import_document_max_bytes` from `build-logic/asset-spec.toml`).
 */
interface DocumentPicker {
    val available: Boolean get() = true

    suspend fun pickAndImport(
        mimeTypes: List<String> = listOf("*/*"),
        targetPrefix: String = "imports",
        inCache: Boolean = true,
    ): DocumentPickResult

    suspend fun saveAs(
        sourceRelativePath: String,
        suggestedFileName: String,
        mimeType: String = "application/octet-stream",
        inCache: Boolean = false,
    ): DocumentSaveResult

    suspend fun share(
        sourceRelativePath: String,
        displayFileName: String,
        mimeType: String = "application/octet-stream",
        chooserTitle: String? = null,
    ): DocumentShareResult = DocumentShareResult.Unavailable

    object None : DocumentPicker {
        override val available: Boolean = false

        override suspend fun pickAndImport(
            mimeTypes: List<String>,
            targetPrefix: String,
            inCache: Boolean,
        ): DocumentPickResult = DocumentPickResult.Unavailable

        override suspend fun saveAs(
            sourceRelativePath: String,
            suggestedFileName: String,
            mimeType: String,
            inCache: Boolean,
        ): DocumentSaveResult = DocumentSaveResult.Unavailable
    }
}
