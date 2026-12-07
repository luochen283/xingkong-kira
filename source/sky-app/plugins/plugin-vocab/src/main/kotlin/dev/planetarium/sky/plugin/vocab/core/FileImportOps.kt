package dev.planetarium.sky.plugin.vocab.core

import dev.planetarium.sky.pluginapi.DocumentPickResult
import dev.planetarium.sky.pluginapi.PickedDocument
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction

/*
 * 从文件导入文本（计划第 7.2 节 V2 收尾）：Anki 导出的 .txt、TSV / CSV、本插件的 JSON 备份。
 * 走宿主的文件选择契约（PluginContext.documents）：宿主把文件复制进本插件缓存区，这里读出、识别编码、
 * 解码成文本后立刻删除缓存文件；文本交给既有的解析器（AnkiTextCodec / VocabBackupJson）。本体只用宿主能力。
 */

sealed interface TextFileResult {
    data class Loaded(val fileName: String, val text: String, val charset: String, val sizeBytes: Long) : TextFileResult
    data object Cancelled : TextFileResult
    data class Failed(val message: String) : TextFileResult
}

/** 文本文件（词条 / CSV / TSV）上限。 */
const val MAX_TEXT_FILE_BYTES: Long = 16L * 1024L * 1024L

/** JSON 备份文件上限。 */
const val MAX_BACKUP_FILE_BYTES: Long = 64L * 1024L * 1024L

/** 弹出宿主文件选择器读取一个文本文件。宿主未开放 / 取消 / 超限 / 不是文本都以结果对象返回，不抛异常。 */
suspend fun VocabService.pickTextFile(maxBytes: Long = MAX_TEXT_FILE_BYTES): TextFileResult {
    val picker = context.documents
    if (!picker.available) return TextFileResult.Failed("当前宿主未开放文件选择能力（PluginContext.documents），请改用粘贴")
    val result = try {
        picker.pickAndImport(
            mimeTypes = listOf("text/*", "application/json", "*/*"),
            targetPrefix = APKG_IMPORT_DIR,
            inCache = true,
        )
    } catch (e: CancellationException) {
        throw e
    } catch (e: IllegalArgumentException) {
        return TextFileResult.Failed("文件选择失败：${e.message ?: "参数错误"}")
    } catch (e: IllegalStateException) {
        return TextFileResult.Failed("文件选择失败：${e.message ?: "宿主状态异常"}")
    }
    val document = when (result) {
        is DocumentPickResult.Imported -> result.document
        DocumentPickResult.Cancelled -> return TextFileResult.Cancelled
        DocumentPickResult.Busy -> return TextFileResult.Failed("已有另一个文件选择操作正在进行，请稍后再试")
        DocumentPickResult.Unavailable -> return TextFileResult.Failed("当前宿主未开放文件选择能力（PluginContext.documents），请改用粘贴")
        is DocumentPickResult.TooLarge -> return TextFileResult.Failed("文件太大，超过 ${result.limitBytes / 1024 / 1024} MB 上限")
        is DocumentPickResult.Failed -> return TextFileResult.Failed(result.reason)
    }
    if (document.sizeBytes > maxBytes) {
        discardApkgDocument(document)
        return TextFileResult.Failed("文件太大（${document.sizeBytes / 1024 / 1024} MB），上限 ${maxBytes / 1024 / 1024} MB")
    }
    return readTextDocument(document)
}

/** 读出已复制进插件存储的文件并解码；无论成败都删除缓存文件。 */
internal suspend fun VocabService.readTextDocument(document: PickedDocument): TextFileResult {
    try {
        val bytes = withContext(Dispatchers.IO) { context.storage.readBytes(document.relativePath, document.inCache) }
            ?: return TextFileResult.Failed("导入的文件已不存在，请重新选择")
        val decoded = TextDecoding.decode(bytes)
            ?: return TextFileResult.Failed("「${document.displayName}」不是文本文件（含有大量不可解码的字节）")
        return TextFileResult.Loaded(document.displayName, decoded.text, decoded.charset, bytes.size.toLong())
    } catch (e: CancellationException) {
        withContext(NonCancellable) { discardApkgDocument(document) }
        throw e
    } catch (e: IllegalArgumentException) {
        return TextFileResult.Failed(e.message ?: "读取文件失败")
    } catch (e: IllegalStateException) {
        return TextFileResult.Failed(e.message ?: "读取文件失败")
    } finally {
        discardApkgDocument(document)
    }
}

sealed interface BinaryFileResult {
    data class Loaded(val fileName: String, val bytes: ByteArray, val mime: String) : BinaryFileResult
    data object Cancelled : BinaryFileResult
    data class Failed(val message: String) : BinaryFileResult
}

/** 弹出宿主文件选择器读取一个二进制文件（发音文件等），读后即删缓存。 */
suspend fun VocabService.pickBinaryFile(maxBytes: Long, mimeTypes: List<String> = emptyList()): BinaryFileResult {
    val picker = context.documents
    if (!picker.available) return BinaryFileResult.Failed("当前宿主未开放文件选择能力（PluginContext.documents）")
    val effectiveMimes = mimeTypes.ifEmpty { listOf("*/*") }
    val result = try {
        picker.pickAndImport(
            mimeTypes = effectiveMimes,
            targetPrefix = APKG_IMPORT_DIR,
            inCache = true,
        )
    } catch (e: CancellationException) {
        throw e
    } catch (e: IllegalArgumentException) {
        return BinaryFileResult.Failed("文件选择失败：${e.message ?: "参数错误"}")
    } catch (e: IllegalStateException) {
        return BinaryFileResult.Failed("文件选择失败：${e.message ?: "宿主状态异常"}")
    }
    val document = when (result) {
        is DocumentPickResult.Imported -> result.document
        DocumentPickResult.Cancelled -> return BinaryFileResult.Cancelled
        DocumentPickResult.Busy -> return BinaryFileResult.Failed("已有另一个文件选择操作正在进行，请稍后再试")
        DocumentPickResult.Unavailable -> return BinaryFileResult.Failed("当前宿主未开放文件选择能力（PluginContext.documents）")
        is DocumentPickResult.TooLarge -> return BinaryFileResult.Failed("文件太大，超过 ${result.limitBytes / 1024} KB 上限")
        is DocumentPickResult.Failed -> return BinaryFileResult.Failed(result.reason)
    }
    if (document.sizeBytes > maxBytes) {
        discardApkgDocument(document)
        return BinaryFileResult.Failed("文件太大（${document.sizeBytes / 1024} KB），上限 ${maxBytes / 1024} KB")
    }
    try {
        val bytes = withContext(Dispatchers.IO) { context.storage.readBytes(document.relativePath, document.inCache) }
            ?: return BinaryFileResult.Failed("导入的文件已不存在，请重新选择")
        return BinaryFileResult.Loaded(document.displayName, bytes, document.mimeType ?: "application/octet-stream")
    } catch (e: CancellationException) {
        withContext(NonCancellable) { discardApkgDocument(document) }
        throw e
    } finally {
        discardApkgDocument(document)
    }
}

/**
 * 给词条手动添加发音文件（第 13.2 节）：从文件选择器取 mp3 / ogg / m4a / wav 等，存入 `audio/<sha256>.<ext>` 并写回 audio_ref。
 * 返回提示文案；取消返回 null。
 */
suspend fun VocabService.pickAudioForNote(noteId: Long): String? {
    return when (val r = pickBinaryFile(VocabService.MAX_AUDIO_BYTES.toLong())) {
        BinaryFileResult.Cancelled -> null
        is BinaryFileResult.Failed -> throw VocabException(r.message)
        is BinaryFileResult.Loaded -> {
            val ext = r.fileName.substringAfterLast('.', "")
            if (ext.isBlank()) throw VocabException("文件没有扩展名，无法判断音频格式")
            attachAudio(noteId, r.bytes, ext)
            "已添加发音「${r.fileName}」（${r.bytes.size / 1024} KB）"
        }
    }
}

/** 文本编码识别：BOM → 严格 UTF-8 → GB18030（覆盖 GBK，常见于中文 Excel 导出的 CSV）→ ISO-8859-1。 */
object TextDecoding {
    class Decoded(val text: String, val charset: String)

    fun decode(bytes: ByteArray): Decoded? {
        if (bytes.isEmpty()) return Decoded("", "UTF-8")
        if (bytes.size >= 3 && bytes[0] == 0xEF.toByte() && bytes[1] == 0xBB.toByte() && bytes[2] == 0xBF.toByte()) {
            return Decoded(String(bytes, 3, bytes.size - 3, Charsets.UTF_8), "UTF-8")
        }
        if (bytes.size >= 2 && bytes[0] == 0xFF.toByte() && bytes[1] == 0xFE.toByte()) {
            return Decoded(String(bytes, 2, bytes.size - 2, Charsets.UTF_16LE), "UTF-16LE")
        }
        if (bytes.size >= 2 && bytes[0] == 0xFE.toByte() && bytes[1] == 0xFF.toByte()) {
            return Decoded(String(bytes, 2, bytes.size - 2, Charsets.UTF_16BE), "UTF-16BE")
        }
        if (looksBinary(bytes)) return null
        strict(bytes, Charsets.UTF_8)?.let { return Decoded(it, "UTF-8") }
        gb18030()?.let { cs -> strict(bytes, cs)?.let { return Decoded(it, "GB18030") } }
        return Decoded(String(bytes, Charsets.ISO_8859_1), "ISO-8859-1")
    }

    private fun strict(bytes: ByteArray, charset: Charset): String? = try {
        charset.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
            .decode(ByteBuffer.wrap(bytes))
            .toString()
    } catch (e: CharacterCodingException) {
        null
    }

    private fun gb18030(): Charset? = try {
        Charset.forName("GB18030")
    } catch (e: IllegalArgumentException) {
        null
    }

    /** 前 8 KB 里出现 NUL 字节即视为二进制（UTF-16 已由 BOM 分支处理）。 */
    private fun looksBinary(bytes: ByteArray): Boolean {
        val n = minOf(bytes.size, 8192)
        for (i in 0 until n) if (bytes[i] == 0.toByte()) return true
        return false
    }
}
