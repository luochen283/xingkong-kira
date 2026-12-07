package dev.planetarium.sky.capabilities.media

import android.content.Context
import android.graphics.BitmapFactory
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import coil3.compose.SubcomposeAsyncImage
import coil3.request.ImageRequest
import coil3.request.crossfade
import com.airbnb.lottie.compose.LottieAnimation
import com.airbnb.lottie.compose.LottieCompositionSpec
import com.airbnb.lottie.compose.LottieConstants
import com.airbnb.lottie.compose.rememberLottieComposition
import com.google.crypto.tink.Aead
import com.google.crypto.tink.StreamingAead
import dev.planetarium.sky.defaultassets.generated.DefaultAssetsCatalog
import dev.planetarium.sky.pluginapi.AssetRef
import dev.planetarium.sky.pluginapi.AssetService
import dev.planetarium.sky.pluginapi.AudioPlayer
import dev.planetarium.sky.pluginapi.DocumentPicker
import dev.planetarium.sky.pluginapi.HtmlMode
import dev.planetarium.sky.pluginapi.KernelAssetRenderer
import dev.planetarium.sky.pluginapi.MediaStore
import dev.planetarium.sky.pluginapi.PluginDatabase
import dev.planetarium.sky.pluginapi.PluginFileShare
import dev.planetarium.sky.pluginapi.PluginStorage
import dev.planetarium.sky.pluginapi.RawAssetReader
import dev.planetarium.sky.pluginapi.SysAsset
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.util.concurrent.ConcurrentHashMap

@Serializable
internal data class SpriteDescriptorDto(
    val frameWidth: Int,
    val frameHeight: Int,
    val fps: Int = 12,
    val animations: Map<String, List<Int>> = emptyMap(),
)

/**
 * Process-wide M4 Media & Asset Coordinator (`:capabilities:media`).
 * Owns the singleton [KernelImageLoaderHolder], [PluginWebViewPool] (`max = 2`),
 * [ForegroundMediaPickerBus], and per-plugin [KernelAssetService] + [EncryptedPluginMediaStore].
 */
class KernelMediaRuntime(
    private val appContext: Context,
    private val filesDir: File,
    private val cacheDir: File,
    private val databaseProvider: (pluginId: String, schemaVersion: Int) -> PluginDatabase,
    private val streamingAeadProvider: (pluginId: String) -> StreamingAead,
    private val kernelAudioSettingsAeadProvider: () -> Aead? = { null },
) {
    val mediaPickerBus: ForegroundMediaPickerBus = ForegroundMediaPickerBus()
    val documentPickerBus: ForegroundDocumentPickerBus = ForegroundDocumentPickerBus()

    val audioEngineHub: WarmAudioEngineHub = WarmAudioEngineHub(
        appContext = appContext,
        settingsFile = File(filesDir, "security/audio_settings.enc"),
        aeadProvider = kernelAudioSettingsAeadProvider,
        maxClipBytesProvider = { RuntimeAssetSpecReader.readImportSingleMaxBytes(appContext) },
    )

    private val assetServices = ConcurrentHashMap<String, KernelAssetService>()
    private val mediaStores = ConcurrentHashMap<String, EncryptedPluginMediaStore>()
    private val documentPickers = ConcurrentHashMap<String, KernelDocumentPicker>()
    private val audioPlayers = ConcurrentHashMap<String, AudioPlayer>()

    val imageLoaderHolder: KernelImageLoaderHolder = KernelImageLoaderHolder(
        appContext = appContext,
        mediaStreamResolver = { pluginId, fileName ->
            mediaStores[pluginId]?.openDecryptedStream(fileName)
                ?: runCatching {
                    val tempFile = File(filesDir, "plugins/$pluginId/media/$fileName")
                    if (!tempFile.isFile) null
                    else {
                        val aad = "plugin:$pluginId:media:$fileName".toByteArray()
                        streamingAeadProvider(pluginId).newDecryptingStream(tempFile.inputStream(), aad)
                    }
                }.getOrNull()
        },
    )

    val webViewPool: PluginWebViewPool = PluginWebViewPool(
        appContext = appContext,
        renderCache = EncryptedRenderSnapshotCache(
            cacheRootDir = cacheDir,
            streamingAeadProvider = streamingAeadProvider,
        ),
    )

    val composeRenderer: KernelAssetRenderer = ComposeKernelAssetRenderer(
        appContext = appContext,
        imageLoaderHolder = imageLoaderHolder,
        webViewPool = webViewPool,
    )

    fun assetServiceFor(pluginId: String): AssetService =
        assetServices.computeIfAbsent(pluginId) { KernelAssetService(appContext, it) }

    fun rawAssetReaderFor(pluginId: String): RawAssetReader =
        assetServices.computeIfAbsent(pluginId) { KernelAssetService(appContext, it) }

    fun mediaStoreFor(pluginId: String, schemaVersion: Int): MediaStore =
        mediaStores.computeIfAbsent(pluginId) { pid ->
            EncryptedPluginMediaStore(
                pluginId = pid,
                mediaRootDir = File(filesDir, "plugins/$pid/media"),
                database = databaseProvider(pid, schemaVersion),
                streamingAeadProvider = { streamingAeadProvider(pid) },
                maxImportBytesProvider = { RuntimeAssetSpecReader.readImportSingleMaxBytes(appContext) },
                uriStreamOpener = { uri -> appContext.contentResolver.openInputStream(uri) },
                pickerBus = mediaPickerBus,
            )
        }

    fun documentPickerFor(
        pluginId: String,
        storage: PluginStorage,
        fileShare: PluginFileShare,
    ): DocumentPicker =
        documentPickers.computeIfAbsent(pluginId) { pid ->
            KernelDocumentPicker(
                appContext = appContext,
                pluginId = pid,
                storage = storage,
                fileShare = fileShare,
                pickerBus = documentPickerBus,
            )
        }

    fun audioPlayerFor(
        pluginId: String,
        storage: PluginStorage,
    ): AudioPlayer =
        audioPlayers.computeIfAbsent(pluginId) { pid ->
            audioEngineHub.playerForPlugin(pid, storage)
        }

    fun onTrimMemory() {
        imageLoaderHolder.onTrimMemory()
        webViewPool.releaseAllOnMemoryPressure()
        audioEngineHub.onTrimMemory()
    }
}

/**
 * Concrete `@Composable` renderer backing `AssetImage`, `SpriteImage`, `LottieAsset`,
 * `HtmlContent`, and `ScriptAnimation` (`PLAN.md` 7.4 & 7.6).
 */
internal class ComposeKernelAssetRenderer(
    private val appContext: Context,
    private val imageLoaderHolder: KernelImageLoaderHolder,
    private val webViewPool: PluginWebViewPool,
) : KernelAssetRenderer {

    private val spriteJson = Json { ignoreUnknownKeys = true }

    @Composable
    override fun RenderAssetImage(
        ref: AssetRef,
        contentDescription: String?,
        modifier: Modifier,
        tint: Color?,
    ) {
        val colorFilter = tint?.let { ColorFilter.tint(it) }

        // Fast-path 1: Build-time converted VectorDrawable (`sys_*` or `p_<id>_*`)
        val directResId = when (ref) {
            is AssetRef.Sys -> ref.drawableResId
            is AssetRef.BundledVector -> ref.drawableResId
            else -> 0
        }
        if (directResId != 0) {
            Image(
                painter = painterResource(id = directResId),
                contentDescription = contentDescription,
                modifier = modifier,
                colorFilter = colorFilter,
                contentScale = ContentScale.Fit,
            )
            return
        }

        // Path 2: Unified singleton Coil 3 ImageLoader (`sys://`, `bundled://`, `media://`)
        val context = LocalContext.current
        val loadingResId = DefaultAssetsCatalog.drawableResByKey[SysAsset.Placeholder.ImageLoading.key] ?: 0
        val brokenResId = DefaultAssetsCatalog.drawableResByKey[SysAsset.Placeholder.ImageBroken.key] ?: 0

        val request = remember(ref.uri, context) {
            ImageRequest.Builder(context)
                .data(ref.uri)
                .crossfade(false)
                .build()
        }

        SubcomposeAsyncImage(
            model = request,
            imageLoader = imageLoaderHolder.imageLoader,
            contentDescription = contentDescription,
            modifier = modifier,
            colorFilter = colorFilter,
            contentScale = ContentScale.Crop,
            loading = {
                if (loadingResId != 0) {
                    Image(
                        painter = painterResource(id = loadingResId),
                        contentDescription = null,
                        modifier = Modifier.fillMaxSize(),
                    )
                }
            },
            error = {
                if (brokenResId != 0) {
                    Image(
                        painter = painterResource(id = brokenResId),
                        contentDescription = null,
                        modifier = Modifier.fillMaxSize(),
                    )
                }
            },
        )
    }

    @Composable
    override fun RenderSpriteImage(
        ref: AssetRef,
        animation: String,
        modifier: Modifier,
    ) {
        val spriteRef = ref as? AssetRef.BundledSprite ?: run {
            FallbackNotice("需要 Sprite 资源引用", modifier)
            return
        }

        val loaded by produceState<Pair<ImageBitmap, SpriteDescriptorDto>?>(initialValue = null, spriteRef) {
            value = withContext(Dispatchers.IO) {
                runCatching {
                    val imgPath = "plugins/${spriteRef.ownerPluginId}/${spriteRef.imageRelativePath}"
                    val descPath = "plugins/${spriteRef.ownerPluginId}/${spriteRef.descriptorRelativePath}"
                    val bmp = appContext.assets.open(imgPath).use { BitmapFactory.decodeStream(it) }
                        ?: return@runCatching null
                    val descRaw = appContext.assets.open(descPath).bufferedReader().use { it.readText() }
                    val dto = spriteJson.decodeFromString(SpriteDescriptorDto.serializer(), descRaw)
                    bmp.asImageBitmap() to dto
                }.getOrNull()
            }
        }

        val pair = loaded
        if (pair == null) {
            Box(modifier = modifier)
            return
        }

        val (sheetBitmap, desc) = pair
        val cols = (sheetBitmap.width / desc.frameWidth.coerceAtLeast(1)).coerceAtLeast(1)
        val totalFrames = cols * (sheetBitmap.height / desc.frameHeight.coerceAtLeast(1)).coerceAtLeast(1)
        val sequence = desc.animations[animation]
            ?: desc.animations["default"]
            ?: (0 until totalFrames).toList()

        var stepIdx by remember(spriteRef, animation) { mutableIntStateOf(0) }
        LaunchedEffect(spriteRef, animation, sequence.size, desc.fps) {
            if (sequence.size <= 1) return@LaunchedEffect
            val frameDelayMs = (1000L / desc.fps.coerceIn(1, 60)).coerceAtLeast(16L)
            while (isActive) {
                delay(frameDelayMs)
                stepIdx = (stepIdx + 1) % sequence.size
            }
        }

        val frameIndex = sequence.getOrElse(stepIdx % sequence.size.coerceAtLeast(1)) { 0 }
        val srcX = (frameIndex % cols) * desc.frameWidth
        val srcY = (frameIndex / cols) * desc.frameHeight

        Canvas(modifier = modifier) {
            drawImage(
                image = sheetBitmap,
                srcOffset = IntOffset(srcX, srcY),
                srcSize = IntSize(desc.frameWidth, desc.frameHeight),
                dstSize = IntSize(size.width.toInt().coerceAtLeast(1), size.height.toInt().coerceAtLeast(1)),
            )
        }
    }

    @Composable
    override fun RenderLottieAsset(
        ref: AssetRef,
        modifier: Modifier,
        iterations: Int,
    ) {
        val assetPath = when (ref) {
            is AssetRef.Sys -> ref.fallbackAssetPath
            is AssetRef.BundledLottie -> "plugins/${ref.ownerPluginId}/${ref.relativePath}"
            else -> null
        }
        if (assetPath == null) {
            FallbackNotice("非 Lottie 资源", modifier)
            return
        }

        val composition by rememberLottieComposition(LottieCompositionSpec.Asset(assetPath))
        val effectiveIterations = if (iterations <= 0) LottieConstants.IterateForever else iterations
        LottieAnimation(
            composition = composition,
            iterations = effectiveIterations,
            modifier = modifier,
        )
    }

    @Composable
    override fun RenderHtmlContent(
        ref: AssetRef,
        mode: HtmlMode,
        params: Map<String, String>,
        modifier: Modifier,
    ) {
        val htmlRef = ref as? AssetRef.BundledHtml ?: run {
            FallbackNotice("非 HTML 模板资源", modifier)
            return
        }
        val isDark = MaterialTheme.colorScheme.background.luminance() < 0.5f || isSystemInDarkTheme()
        val densityDpi = LocalConfiguration.current.densityDpi

        if (mode == HtmlMode.Snapshot) {
            if (!webViewPool.supportsSnapshotCapture()) {
                // PLAN.md 7.6: 快照模式不可用时显示占位图
                val brokenResId = DefaultAssetsCatalog.drawableResByKey[SysAsset.Placeholder.ImageBroken.key] ?: 0
                if (brokenResId != 0) {
                    Image(
                        painter = painterResource(id = brokenResId),
                        contentDescription = "HTML 快照不可用",
                        modifier = modifier,
                    )
                }
                return
            }

            var measuredSize by remember { mutableStateOf(IntSize(0, 0)) }
            var snapshotBitmap by remember { mutableStateOf<ImageBitmap?>(null) }

            LaunchedEffect(htmlRef, params, measuredSize, isDark, densityDpi) {
                if (measuredSize.width < 32 || measuredSize.height < 32) return@LaunchedEffect
                val rendered = webViewPool.renderOrLoadHtmlSnapshot(
                    ownerPluginId = htmlRef.ownerPluginId,
                    entryRelativePath = htmlRef.entryRelativePath,
                    params = params,
                    widthPx = measuredSize.width,
                    heightPx = measuredSize.height,
                    isDarkTheme = isDark,
                    densityDpi = densityDpi,
                )
                if (rendered != null) {
                    val decoded = withContext(Dispatchers.Default) {
                        BitmapFactory.decodeByteArray(rendered.first, 0, rendered.first.size)?.asImageBitmap()
                    }
                    snapshotBitmap = decoded
                }
            }

            Box(
                modifier = modifier.onSizeChanged { sz ->
                    if (sz.width > 0 && sz.height > 0 && sz != measuredSize) {
                        measuredSize = sz
                    }
                },
                contentAlignment = Alignment.Center,
            ) {
                val bmp = snapshotBitmap
                if (bmp != null) {
                    Image(
                        bitmap = bmp,
                        contentDescription = htmlRef.name,
                        modifier = Modifier.fillMaxSize(),
                        contentScale = ContentScale.FillBounds,
                    )
                } else {
                    val loadingResId = DefaultAssetsCatalog.drawableResByKey[SysAsset.Placeholder.ImageLoading.key] ?: 0
                    if (loadingResId != 0) {
                        Image(
                            painter = painterResource(id = loadingResId),
                            contentDescription = "正在渲染快照",
                        )
                    }
                }
            }
        } else {
            // Live HTML mode (`allowJavaScript = false`)
            if (!webViewPool.isWebViewAvailable()) {
                // PLAN.md 7.6: 实时模式不可用时显示"当前设备不支持"的提示
                FallbackNotice("当前设备不支持实时网页组件", modifier)
                return
            }
            SandboxedLiveWebBox(
                ownerPluginId = htmlRef.ownerPluginId,
                entryRelativePath = htmlRef.entryRelativePath,
                allowJavaScript = false,
                isDarkTheme = isDark,
                params = params,
                modifier = modifier,
            )
        }
    }

    @Composable
    override fun RenderScriptAnimation(
        ref: AssetRef,
        modifier: Modifier,
    ) {
        val scriptRef = ref as? AssetRef.BundledScript ?: run {
            FallbackNotice("非 JS 动效资源", modifier)
            return
        }
        if (!webViewPool.isWebViewAvailable()) {
            FallbackNotice("当前设备不支持 WebView 动效", modifier)
            return
        }
        val isDark = MaterialTheme.colorScheme.background.luminance() < 0.5f || isSystemInDarkTheme()
        SandboxedLiveWebBox(
            ownerPluginId = scriptRef.ownerPluginId,
            entryRelativePath = scriptRef.entryRelativePath,
            allowJavaScript = true,
            isDarkTheme = isDark,
            params = emptyMap(),
            modifier = modifier,
        )
    }

    @Composable
    private fun SandboxedLiveWebBox(
        ownerPluginId: String,
        entryRelativePath: String,
        allowJavaScript: Boolean,
        isDarkTheme: Boolean,
        params: Map<String, String>,
        modifier: Modifier,
    ) {
        var heldWebView by remember { mutableStateOf<android.webkit.WebView?>(null) }
        DisposableEffect(ownerPluginId, entryRelativePath, allowJavaScript, isDarkTheme, params) {
            onDispose {
                webViewPool.releaseLiveWebView(heldWebView)
                heldWebView = null
            }
        }

        AndroidView(
            modifier = modifier,
            factory = { ctx ->
                webViewPool.acquireLiveWebView(
                    uiContext = ctx,
                    ownerPluginId = ownerPluginId,
                    entryRelativePath = entryRelativePath,
                    allowJavaScript = allowJavaScript,
                    isDarkTheme = isDarkTheme,
                    params = params,
                ).also { heldWebView = it }
            },
        )
    }

    @Composable
    private fun FallbackNotice(text: String, modifier: Modifier) {
        Box(
            modifier = modifier
                .clip(RoundedCornerShape(8.dp))
                .background(MaterialTheme.colorScheme.surfaceVariant)
                .padding(8.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = text,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}
