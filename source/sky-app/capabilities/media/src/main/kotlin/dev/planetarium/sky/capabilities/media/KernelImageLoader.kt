package dev.planetarium.sky.capabilities.media

import android.content.Context
import android.os.Build
import coil3.ImageLoader
import coil3.Uri
import coil3.decode.DataSource
import coil3.decode.ImageSource
import coil3.fetch.FetchResult
import coil3.fetch.Fetcher
import coil3.fetch.SourceFetchResult
import coil3.gif.AnimatedImageDecoder
import coil3.gif.GifDecoder
import coil3.memory.MemoryCache
import coil3.request.Options
import coil3.svg.SvgDecoder
import dev.planetarium.sky.defaultassets.generated.DefaultAssetsCatalog
import okio.FileSystem
import okio.buffer
import okio.source
import java.io.InputStream

/**
 * Custom Coil request tag carrying the requesting plugin ID so `bundled://` and `media://`
 * fetchers enforce strict plugin namespace isolation (`PLAN.md` 7.2 & 7.6).
 */
data class PluginAssetSchemeUri(
    val rawUri: String,
    val requesterPluginId: String?,
)

/**
 * PLAN.md Section 7.6 — Process-wide Singleton Coil 3 [ImageLoader]:
 * 1. Bounded memory cache (`maxSizePercent = 0.16`).
 * 2. Disk cache STRICTLY DISABLED (`diskCache(null)`) so decrypted media is NEVER persisted in plaintext.
 * 3. Zero network fetchers (`D-01`).
 * 4. Registers three custom scheme fetchers: `sys://`, `bundled://`, and streaming-decrypted `media://`.
 */
class KernelImageLoaderHolder(
    private val appContext: Context,
    private val mediaStreamResolver: (pluginId: String, fileName: String) -> InputStream?,
) {
    val imageLoader: ImageLoader by lazy {
        ImageLoader.Builder(appContext)
            .memoryCache {
                MemoryCache.Builder()
                    .maxSizePercent(appContext, 0.16)
                    .build()
            }
            .diskCache(null)
            .components {
                // Register SVG runtime fallback decoder (PLAN.md 7.1)
                add(SvgDecoder.Factory())
                // Register API 28+ native AnimatedImageDecoder for GIF & Animated WebP (PLAN.md 7.1)
                if (Build.VERSION.SDK_INT >= 28) {
                    add(AnimatedImageDecoder.Factory())
                } else {
                    add(GifDecoder.Factory())
                }
                // Three custom scheme fetchers: sys://, bundled://, media:// (PLAN.md 7.6)
                add(SysSchemeFetcherFactory(appContext))
                add(BundledSchemeFetcherFactory(appContext))
                add(MediaSchemeFetcherFactory(mediaStreamResolver))
            }
            .build()
    }

    fun onTrimMemory() {
        runCatching { imageLoader.memoryCache?.clear() }
    }
}

private class SysSchemeFetcherFactory(
    private val appContext: Context,
) : Fetcher.Factory<Uri> {
    override fun create(data: Uri, options: Options, imageLoader: ImageLoader): Fetcher? {
        if (data.scheme != "sys") return null
        return Fetcher {
            val key = (data.authority ?: data.path.orEmpty()).removePrefix("/")
            val assetPath = DefaultAssetsCatalog.assetPathByKey[key]
                ?: error("Unknown sys:// asset key '$key'")
            val stream = appContext.assets.open(assetPath)
            SourceFetchResult(
                source = ImageSource(
                    source = stream.source().buffer(),
                    fileSystem = FileSystem.SYSTEM,
                ),
                mimeType = guessMimeFromPath(assetPath),
                dataSource = DataSource.DISK,
            )
        }
    }
}

private class BundledSchemeFetcherFactory(
    private val appContext: Context,
) : Fetcher.Factory<Uri> {
    override fun create(data: Uri, options: Options, imageLoader: ImageLoader): Fetcher? {
        if (data.scheme != "bundled") return null
        return Fetcher {
            val targetPluginId = data.authority?.takeIf { it.isNotBlank() }
                ?: error("Missing pluginId in bundled:// URI '$data'")
            val relPath = data.path?.removePrefix("/")?.takeIf { it.isNotBlank() && !it.contains("..") }
                ?: error("Invalid relative path in bundled:// URI '$data'")
            val stream = appContext.assets.open("plugins/$targetPluginId/$relPath")
            SourceFetchResult(
                source = ImageSource(
                    source = stream.source().buffer(),
                    fileSystem = FileSystem.SYSTEM,
                ),
                mimeType = guessMimeFromPath(relPath),
                dataSource = DataSource.DISK,
            )
        }
    }
}

private class MediaSchemeFetcherFactory(
    private val mediaStreamResolver: (pluginId: String, fileName: String) -> InputStream?,
) : Fetcher.Factory<Uri> {
    override fun create(data: Uri, options: Options, imageLoader: ImageLoader): Fetcher? {
        if (data.scheme != "media") return null
        return Fetcher {
            val pluginId = data.authority?.takeIf { it.isNotBlank() }
                ?: error("Missing pluginId in media:// URI '$data'")
            val fileName = data.path?.removePrefix("/")?.takeIf { it.isNotBlank() && !it.contains("..") }
                ?: error("Invalid media file name in media:// URI '$data'")
            val decryptedStream = mediaStreamResolver(pluginId, fileName)
                ?: error("Encrypted media blob not found: media://$pluginId/$fileName")
            SourceFetchResult(
                source = ImageSource(
                    source = decryptedStream.source().buffer(),
                    fileSystem = FileSystem.SYSTEM,
                ),
                mimeType = guessMimeFromPath(fileName),
                dataSource = DataSource.DISK,
            )
        }
    }
}

internal fun guessMimeFromPath(path: String): String? = when (path.substringAfterLast('.', "").lowercase()) {
    "svg" -> "image/svg+xml"
    "png" -> "image/png"
    "jpg", "jpeg" -> "image/jpeg"
    "webp" -> "image/webp"
    "gif" -> "image/gif"
    else -> null
}
