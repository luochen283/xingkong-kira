package dev.planetarium.sky.capabilities.media

import android.content.Context
import dev.planetarium.sky.defaultassets.generated.DefaultAssetsCatalog
import dev.planetarium.sky.pluginapi.AssetRef
import dev.planetarium.sky.pluginapi.AssetService
import dev.planetarium.sky.pluginapi.BundledAsset
import dev.planetarium.sky.pluginapi.Deferred
import dev.planetarium.sky.pluginapi.RawAssetReader
import dev.planetarium.sky.pluginapi.SysAsset
import java.io.InputStream

/**
 * 运行时配置项读取器（`PLAN.md` D-05 单一事实来源原则）：
 * 从 `:default-assets` 打包进 APK 的 `assets/sys/asset-spec.toml` 中读取 `import_single_max_bytes`，
 * 确保构建期资源校验与运行时 `MediaStore` 导入上限完全同源，避免代码内硬编码魔法常量。
 */
object RuntimeAssetSpecReader {
    @Volatile
    private var cachedImportMaxBytes: Long? = null

    @Volatile
    private var cachedImportDocumentMaxBytes: Long? = null

    private fun readLongKey(context: Context, key: String): Long? = runCatching {
        context.assets.open("sys/asset-spec.toml").bufferedReader().useLines { lines ->
            lines.map { it.substringBefore('#').trim() }
                .firstOrNull { it.startsWith(key) }
                ?.substringAfter('=')
                ?.trim()
                ?.toLongOrNull()
        }
    }.getOrNull()

    fun readImportSingleMaxBytes(context: Context): Long {
        cachedImportMaxBytes?.let { return it }
        val parsed = readLongKey(context, "import_single_max_bytes")
            ?: error("Missing import_single_max_bytes in assets/sys/asset-spec.toml")
        cachedImportMaxBytes = parsed
        return parsed
    }

    fun readImportDocumentMaxBytes(context: Context): Long {
        cachedImportDocumentMaxBytes?.let { return it }
        val parsed = readLongKey(context, "import_document_max_bytes")
            ?: error("Missing import_document_max_bytes in assets/sys/asset-spec.toml")
        cachedImportDocumentMaxBytes = parsed
        return parsed
    }
}

/**
 * 按插件严格隔离的资源解析与原始文件读取实现（`PLAN.md` 第 7.2、7.4 节）：
 *
 * 安全边界保证：
 * 1. 任意插件均可读取 `:default-assets` 公共目录（`sys(...)`）；
 * 2. 插件仅允许解析归属于自身 `ownerPluginId` 的 `BundledAsset` 与 `raw/` 流，跨插件引用立即抛出 `IllegalArgumentException`；
 * 3. `openRaw(...)` 强制校验路径无 `..` 穿越且必须位于 `plugins/<ownerPluginId>/raw/` 命名空间内。
 */
class KernelAssetService internal constructor(
    private val ownerPluginId: String,
    private val assetStreamOpener: (String) -> InputStream,
) : AssetService, RawAssetReader {

    constructor(appContext: Context, ownerPluginId: String) : this(
        ownerPluginId = ownerPluginId,
        assetStreamOpener = { assetPath -> appContext.assets.open(assetPath) },
    )

    override fun sys(key: SysAsset): AssetRef {
        val resId = DefaultAssetsCatalog.drawableResByKey[key.key] ?: 0
        val assetPath = DefaultAssetsCatalog.assetPathByKey[key.key]
        return AssetRef.Sys(
            asset = key,
            drawableResId = resId,
            fallbackAssetPath = assetPath,
        )
    }

    override fun bundled(key: BundledAsset): AssetRef {
        require(key.pluginId == ownerPluginId) {
            "[M4 Asset Isolation Violation] Plugin '$ownerPluginId' attempted to access bundled asset owned by '${key.pluginId}'."
        }
        return when (key) {
            is BundledAsset.Vector -> AssetRef.BundledVector(
                ownerPluginId = ownerPluginId,
                name = key.name,
                drawableResId = key.drawableResId,
                fallbackSvgPath = key.fallbackSvgRelativePath?.let { "plugins/$ownerPluginId/$it" },
            )
            is BundledAsset.Image -> AssetRef.BundledBitmap(
                ownerPluginId = ownerPluginId,
                relativePath = key.relativePath,
            )
            is BundledAsset.Animated -> AssetRef.BundledAnimated(
                ownerPluginId = ownerPluginId,
                relativePath = key.relativePath,
            )
            is BundledAsset.Lottie -> AssetRef.BundledLottie(
                ownerPluginId = ownerPluginId,
                relativePath = key.relativePath,
            )
            is BundledAsset.Sprite -> AssetRef.BundledSprite(
                ownerPluginId = ownerPluginId,
                name = key.name,
                imageRelativePath = key.imageRelativePath,
                descriptorRelativePath = key.descriptorRelativePath,
            )
            is BundledAsset.Html -> AssetRef.BundledHtml(
                ownerPluginId = ownerPluginId,
                name = key.name,
                entryRelativePath = key.entryRelativePath,
            )
            is BundledAsset.Script -> AssetRef.BundledScript(
                ownerPluginId = ownerPluginId,
                name = key.name,
                entryRelativePath = key.entryRelativePath,
            )
            is BundledAsset.Audio -> AssetRef.BundledAudio(
                ownerPluginId = ownerPluginId,
                relativePath = key.relativePath,
            )
            is BundledAsset.Raw -> throw IllegalArgumentException(
                "BundledAsset.Raw ('${key.name}') must be read as a stream via ctx.rawAssets.openRaw(...) (PLAN.md 7.4)."
            )
        }
    }

    @Deferred("D-05")
    override fun openRaw(key: BundledAsset.Raw): InputStream {
        require(key.pluginId == ownerPluginId) {
            "[M4 Asset Isolation Violation] Plugin '$ownerPluginId' cannot open raw asset of '${key.pluginId}'."
        }
        return openRawByRelativePath(key.relativePath)
    }

    @Deferred("D-05")
    override fun openRaw(key: String): InputStream {
        val clean = key.trim().removePrefix("/")
        val rel = if (clean.startsWith("raw/")) clean else "raw/$clean"
        return openRawByRelativePath(rel)
    }

    private fun openRawByRelativePath(relPath: String): InputStream {
        require(!relPath.contains("..") && relPath.startsWith("raw/")) {
            "[M4 Raw Path Violation] Invalid raw asset path '$relPath'."
        }
        return assetStreamOpener("plugins/$ownerPluginId/$relPath")
    }
}
