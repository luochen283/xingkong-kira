package dev.planetarium.sky.plugin.vocab.data

import dev.planetarium.sky.plugin.vocab.util.MiniJson
import dev.planetarium.sky.plugin.vocab.util.asJsonObject
import dev.planetarium.sky.plugin.vocab.util.int
import dev.planetarium.sky.plugin.vocab.util.long
import dev.planetarium.sky.plugin.vocab.util.string
import dev.planetarium.sky.pluginapi.MediaRef

/** `image_ref` 列保存 [MediaRef] 的 JSON（宿主加密媒体库里的图片），便于用 AssetImage 直接渲染。 */
object ImageRefs {
    fun encode(ref: MediaRef): String = MiniJson.encode(
        linkedMapOf(
            "sha256" to ref.sha256, "ext" to ref.extension, "mime" to ref.mime, "size" to ref.sizeBytes,
            "w" to ref.widthPx, "h" to ref.heightPx, "created" to ref.createdAtEpochMs,
        ),
    )

    fun decode(json: String?, pluginId: String): MediaRef? {
        if (json.isNullOrBlank()) return null
        return runCatching {
            val o = MiniJson.parse(json).asJsonObject()
            MediaRef(
                pluginId = pluginId,
                sha256 = o.string("sha256") ?: return null,
                extension = o.string("ext") ?: "bin",
                mime = o.string("mime") ?: "image/*",
                sizeBytes = o.long("size") ?: 0L,
                widthPx = o.int("w") ?: 0,
                heightPx = o.int("h") ?: 0,
                createdAtEpochMs = o.long("created") ?: 0L,
            )
        }.getOrNull()
    }

    private val IMAGE_EXTENSIONS = setOf("png", "jpg", "jpeg", "webp", "gif")

    fun isImageFileName(name: String): Boolean = name.substringAfterLast('.', "").lowercase() in IMAGE_EXTENSIONS

    fun mimeOf(name: String): String = when (name.substringAfterLast('.', "").lowercase()) {
        "png" -> "image/png"
        "jpg", "jpeg" -> "image/jpeg"
        "webp" -> "image/webp"
        "gif" -> "image/gif"
        else -> "application/octet-stream"
    }
}
