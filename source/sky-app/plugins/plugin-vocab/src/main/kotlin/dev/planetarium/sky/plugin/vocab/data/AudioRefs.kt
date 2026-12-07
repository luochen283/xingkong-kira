package dev.planetarium.sky.plugin.vocab.data

import java.security.MessageDigest

/**
 * 词条发音文件的引用约定（计划第 13 节）。
 *
 * - 文件本体放在本插件的 `context.storage`（加密、路径受限）下的 `audio/<sha256>.<ext>`，相同内容只存一份；
 * - `vocab_notes.audio_ref` 存 `storage:audio/<sha256>.<ext>`；
 * - 其他形式的 `audio_ref`（例如文本导入保留下来的 Anki `[sound:xxx.mp3]` 文件名占位）**没有可播放的内容**，
 *   `storagePath` 返回 null，页面不会显示播放按钮。
 */
object AudioRefs {
    const val PREFIX: String = "storage:"
    const val DIR: String = "audio"

    private val ALLOWED_EXTENSIONS = setOf("mp3", "ogg", "oga", "opus", "m4a", "mp4", "aac", "wav", "flac", "3gp", "amr")
    private val SAFE_PATH = Regex("^audio/[a-f0-9]{64}\\.(mp3|ogg|oga|opus|m4a|mp4|aac|wav|flac|3gp|amr)$")

    /** 按内容哈希生成引用；[extension] 不在支持列表内时抛 IllegalArgumentException。 */
    fun refFor(bytes: ByteArray, extension: String): String {
        val ext = normalizeExtension(extension)
        return "$PREFIX$DIR/${sha256Hex(bytes)}.$ext"
    }

    /** 引用对应的存储相对路径；不是本插件存储引用或路径非法时返回 null。 */
    fun storagePath(ref: String?): String? {
        if (ref == null || !ref.startsWith(PREFIX)) return null
        val path = ref.removePrefix(PREFIX)
        return path.takeIf { SAFE_PATH.matches(it) }
    }

    fun mimeOf(path: String): String = when (path.substringAfterLast('.', "").lowercase()) {
        "mp3" -> "audio/mpeg"
        "ogg", "oga", "opus" -> "audio/ogg"
        "m4a", "mp4", "aac" -> "audio/mp4"
        "wav" -> "audio/wav"
        "flac" -> "audio/flac"
        "3gp" -> "audio/3gpp"
        "amr" -> "audio/amr"
        else -> "application/octet-stream"
    }

    fun normalizeExtension(raw: String): String {
        val ext = raw.trim().lowercase().removePrefix(".")
        require(ext in ALLOWED_EXTENSIONS) { "不支持的音频格式「$raw」，支持：${ALLOWED_EXTENSIONS.joinToString(" / ")}" }
        return ext
    }

    fun sha256Hex(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
}
