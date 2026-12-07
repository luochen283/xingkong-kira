package dev.planetarium.sky.capabilities.media

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.view.View
import android.view.ViewGroup
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.webkit.WebSettingsCompat
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import com.google.crypto.tink.StreamingAead
import dev.planetarium.sky.capabilities.security.AtomicFileIo
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.InputStream
import java.nio.charset.StandardCharsets
import java.security.MessageDigest

/**
 * PLAN.md Section 7.6 & 11-M4 — Pure, deterministic WebView sandbox policy & HTML snapshot cache-key
 * computer. Tested directly on JVM unit tests for cross-plugin isolation (`403 Forbidden`), CSP headers,
 * parameter escaping, and cache-key determinism.
 */
object PluginWebSandboxPolicy {

    const val ASSET_HOST: String = "appassets.androidplatform.net"
    const val BASE_ORIGIN: String = "https://$ASSET_HOST"

    fun buildEntryUrl(pluginId: String, entryRelativePath: String): String {
        val cleanRel = entryRelativePath.removePrefix("/")
        return "$BASE_ORIGIN/assets/plugins/$pluginId/$cleanRel"
    }

    /**
     * Enforces PLAN.md 7.6:
     * - `default-src 'self'; connect-src 'none'`
     * - JavaScript enabled ONLY when [allowJavaScript] is true (`script/` assets).
     */
    fun buildCspHeader(allowJavaScript: Boolean): String {
        val scriptDirective = if (allowJavaScript) "'self' 'unsafe-inline'" else "'none'"
        return "default-src 'self'; " +
            "script-src $scriptDirective; " +
            "style-src 'self' 'unsafe-inline'; " +
            "img-src 'self' data:; " +
            "font-src 'self' data:; " +
            "connect-src 'none'; " +
            "object-src 'none'; " +
            "frame-ancestors 'none'; " +
            "base-uri 'none'"
    }

    /**
     * Checks whether [scheme], [host], and [rawPath] belong strictly to [allowedPluginId]'s
     * `/assets/plugins/<allowedPluginId>/` namespace (`PLAN.md` 7.6 & 11-M4).
     *
     * Returns the APK-asset path (`plugins/<allowedPluginId>/...`) if allowed, or `null` if forbidden!
     */
    fun resolveAllowedPluginAssetPath(
        allowedPluginId: String,
        scheme: String?,
        host: String?,
        rawPath: String?,
    ): String? {
        if (!scheme.equals("https", ignoreCase = true)) return null
        if (!host.equals(ASSET_HOST, ignoreCase = true)) return null
        val path = rawPath ?: return null
        if (path.contains("..") || path.contains('\\')) return null

        val expectedPrefix = "/assets/plugins/$allowedPluginId/"
        if (!path.startsWith(expectedPrefix)) return null

        val suffix = path.removePrefix("/assets/")
        return suffix.takeIf { it.startsWith("plugins/$allowedPluginId/") && it.length > "plugins/$allowedPluginId/".length }
    }

    /**
     * PLAN.md Section 7.6:
     * `快照缓存的 key 为 sha256(模板内容 + 参数 + 尺寸 + 主题 + 屏幕密度)`
     */
    fun computeSnapshotCacheKey(
        templateBytes: ByteArray,
        params: Map<String, String>,
        widthPx: Int,
        heightPx: Int,
        isDarkTheme: Boolean,
        densityDpi: Int,
    ): String {
        val md = MessageDigest.getInstance("SHA-256")
        md.update(templateBytes)
        md.update(0)
        params.entries.sortedBy { it.key }.forEach { (k, v) ->
            md.update(k.toByteArray(StandardCharsets.UTF_8))
            md.update('='.code.toByte())
            md.update(v.toByteArray(StandardCharsets.UTF_8))
            md.update('&'.code.toByte())
        }
        md.update("|size=${widthPx}x$heightPx|dark=$isDarkTheme|dpi=$densityDpi".toByteArray(StandardCharsets.UTF_8))
        return md.digest().joinToString("") { "%02x".format(it) }
    }

    /**
     * Injects Material3 dark/light theme CSS variables (`PLAN.md` 7.6) and HTML-escaped `{{param}}`
     * placeholders into a plugin HTML template without enabling JavaScript.
     */
    fun transformHtmlWithThemeAndParams(
        rawHtml: String,
        isDarkTheme: Boolean,
        params: Map<String, String>,
    ): ByteArray {
        var rendered = rawHtml
        params.forEach { (k, v) ->
            rendered = rendered.replace("{{$k}}", escapeHtml(v))
        }
        val themeVarsCss = if (isDarkTheme) {
            ":root{color-scheme:dark;--mk-bg:#0B101C;--mk-surface:#131B2E;--mk-on-surface:#EAF2FF;--mk-muted:#9AB0CE;--mk-primary:#76CEFF;--mk-outline:rgba(148,184,230,0.28);}"
        } else {
            ":root{color-scheme:light;--mk-bg:#F5F8FC;--mk-surface:#FFFFFF;--mk-on-surface:#101A2B;--mk-muted:#4B5E7A;--mk-primary:#006590;--mk-outline:rgba(24,52,92,0.18);}"
        }
        val injectedStyle = "<style id=\"mk-theme-vars\">$themeVarsCss</style>"
        val finalHtml = if (rendered.contains("</head>", ignoreCase = true)) {
            rendered.replaceFirst(Regex("(?i)</head>"), "$injectedStyle</head>")
        } else {
            "$injectedStyle$rendered"
        }
        return finalHtml.toByteArray(StandardCharsets.UTF_8)
    }

    fun mimeTypeFor(assetPath: String): String = when (assetPath.substringAfterLast('.', "").lowercase()) {
        "html", "htm" -> "text/html"
        "css" -> "text/css"
        "js", "mjs" -> "application/javascript"
        "svg" -> "image/svg+xml"
        "png" -> "image/png"
        "jpg", "jpeg" -> "image/jpeg"
        "webp" -> "image/webp"
        "gif" -> "image/gif"
        "woff2" -> "font/woff2"
        "woff" -> "font/woff"
        "ttf" -> "font/ttf"
        "json" -> "application/json"
        else -> "application/octet-stream"
    }

    private fun escapeHtml(input: String): String = buildString(input.length) {
        for (c in input) {
            when (c) {
                '&' -> append("&amp;")
                '<' -> append("&lt;")
                '>' -> append("&gt;")
                '"' -> append("&quot;")
                '\'' -> append("&#39;")
                else -> append(c)
            }
        }
    }
}

/**
 * PLAN.md Section 7.2 & 7.6 — Encrypted HTML Snapshot Cache stored under
 * `cacheDir/plugins/<id>/render/<cacheKey>.png.enc` (encrypted via Tink `StreamingAead`,
 * excluded from `.mkbak` backups, and purgeable on `onTrimMemory`).
 */
class EncryptedRenderSnapshotCache(
    private val cacheRootDir: File,
    private val streamingAeadProvider: (pluginId: String) -> StreamingAead,
) {
    fun readCachedPngBytes(pluginId: String, cacheKey: String): ByteArray? {
        val f = snapshotFile(pluginId, cacheKey)
        if (!f.isFile) return null
        return runCatching {
            val aad = aadFor(pluginId, cacheKey)
            streamingAeadProvider(pluginId).newDecryptingStream(FileInputStream(f), aad).use { it.readBytes() }
        }.onFailure {
            f.delete()
        }.getOrNull()
    }

    fun writeCachedPngBytes(pluginId: String, cacheKey: String, pngBytes: ByteArray) {
        val f = snapshotFile(pluginId, cacheKey)
        f.parentFile?.mkdirs()
        val aad = aadFor(pluginId, cacheKey)
        val sAead = streamingAeadProvider(pluginId)
        AtomicFileIo.writeStreamAtomic(f) { rawOut ->
            sAead.newEncryptingStream(rawOut, aad).use { encOut ->
                encOut.write(pngBytes)
            }
        }
    }

    fun clearAll() {
        val pluginsDir = File(cacheRootDir, "plugins")
        pluginsDir.listFiles()?.forEach { pDir ->
            val renderDir = File(pDir, "render")
            if (renderDir.exists()) {
                renderDir.deleteRecursively()
            }
        }
    }

    private fun snapshotFile(pluginId: String, cacheKey: String): File {
        require(SAFE_KEY_RE.matches(cacheKey)) { "Invalid snapshot cache key" }
        return File(cacheRootDir, "plugins/$pluginId/render/$cacheKey.png.enc")
    }

    private fun aadFor(pluginId: String, cacheKey: String): ByteArray =
        "plugin:$pluginId:render:$cacheKey".toByteArray(StandardCharsets.UTF_8)

    private companion object {
        val SAFE_KEY_RE = Regex("^[a-f0-9]{64}$")
    }
}

data class HtmlSnapshotDiagnostic(
    val cacheKey: String,
    val fromEncryptedCache: Boolean,
    val elapsedMs: Long,
    val widthPx: Int,
    val heightPx: Int,
    val pngByteSize: Int,
)

/**
 * PLAN.md Section 7.6 — Bounded Plugin WebView Pool (`max = 2`: 1 Live display slot + 1 Offscreen
 * Snapshot slot).
 *
 * Security & Performance guarantees:
 * 1. NEVER calls `WebView.enableSlowWholeDocumentDraw()` (verified on HarmonyOS `HUAWEI OCE-AN10`).
 * 2. Destroys pooled instances immediately when leaving the plugin screen or on `onTrimMemory`.
 * 3. `allowFileAccess = false`, `allowContentAccess = false`, ZERO JS bridge, strict `/plugins/<id>/`
 *    asset isolation (`403` on any cross-plugin or external request).
 */
class PluginWebViewPool(
    private val appContext: Context,
    val renderCache: EncryptedRenderSnapshotCache,
) {
    private val snapshotMutex = Mutex()
    @Volatile
    private var activeLiveWebView: WebView? = null
    @Volatile
    private var activeSnapshotWebView: WebView? = null

    val activeInstanceCount: Int
        get() = (if (activeLiveWebView != null) 1 else 0) + (if (activeSnapshotWebView != null) 1 else 0)

    fun isWebViewAvailable(): Boolean =
        runCatching { WebViewCompat.getCurrentWebViewPackage(appContext) != null }.getOrDefault(false)

    fun supportsSnapshotCapture(): Boolean = isWebViewAvailable()

    /**
     * Acquires the single Live sandboxed [WebView] slot (evicting any prior live instance so the pool
     * never exceeds 1 live + 1 snapshot = 2 total WebViews).
     */
    fun acquireLiveWebView(
        uiContext: Context,
        ownerPluginId: String,
        entryRelativePath: String,
        allowJavaScript: Boolean,
        isDarkTheme: Boolean,
        params: Map<String, String>,
    ): WebView {
        releaseLiveWebView()
        val wv = createSandboxedWebView(
            context = uiContext,
            ownerPluginId = ownerPluginId,
            allowJavaScript = allowJavaScript,
            isDarkTheme = isDarkTheme,
            params = params,
            onFinished = null,
        )
        activeLiveWebView = wv
        wv.loadUrl(PluginWebSandboxPolicy.buildEntryUrl(ownerPluginId, entryRelativePath))
        return wv
    }

    fun releaseLiveWebView(target: WebView? = null) {
        val current = activeLiveWebView ?: return
        if (target != null && current !== target) return
        activeLiveWebView = null
        destroySafely(current)
    }

    fun releaseAllOnMemoryPressure() {
        releaseLiveWebView()
        activeSnapshotWebView?.let {
            activeSnapshotWebView = null
            destroySafely(it)
        }
    }

    /**
     * Renders an HTML template offscreen at `(widthPx × heightPx)` viewport dimensions (or returns
     * decrypted cached PNG bytes on cache hit), then immediately destroys the offscreen WebView!
     */
    suspend fun renderOrLoadHtmlSnapshot(
        ownerPluginId: String,
        entryRelativePath: String,
        params: Map<String, String>,
        widthPx: Int,
        heightPx: Int,
        isDarkTheme: Boolean,
        densityDpi: Int,
        forceBypassCache: Boolean = false,
    ): Pair<ByteArray, HtmlSnapshotDiagnostic>? = snapshotMutex.withLock {
        val safeW = widthPx.coerceIn(64, 2048)
        val safeH = heightPx.coerceIn(48, 2048)
        val t0 = System.nanoTime()

        val templateAssetPath = "plugins/$ownerPluginId/${entryRelativePath.removePrefix("/")}"
        val templateBytes = withContext(Dispatchers.IO) {
            runCatching { appContext.assets.open(templateAssetPath).use { it.readBytes() } }.getOrNull()
        } ?: return@withLock null

        val cacheKey = PluginWebSandboxPolicy.computeSnapshotCacheKey(
            templateBytes = templateBytes,
            params = params,
            widthPx = safeW,
            heightPx = safeH,
            isDarkTheme = isDarkTheme,
            densityDpi = densityDpi,
        )

        if (!forceBypassCache) {
            val cached = withContext(Dispatchers.IO) {
                renderCache.readCachedPngBytes(ownerPluginId, cacheKey)
            }
            if (cached != null && cached.isNotEmpty()) {
                val ms = ((System.nanoTime() - t0) / 1_000_000L).coerceAtLeast(0L)
                return@withLock cached to HtmlSnapshotDiagnostic(
                    cacheKey = cacheKey,
                    fromEncryptedCache = true,
                    elapsedMs = ms,
                    widthPx = safeW,
                    heightPx = safeH,
                    pngByteSize = cached.size,
                )
            }
        }

        if (!supportsSnapshotCapture()) return@withLock null

        val pngBytes = withContext(Dispatchers.Main) {
            val pageDone = CompletableDeferred<Unit>()
            val wv = createSandboxedWebView(
                context = appContext,
                ownerPluginId = ownerPluginId,
                allowJavaScript = false,
                isDarkTheme = isDarkTheme,
                params = params,
                onFinished = { view ->
                    if (WebViewFeature.isFeatureSupported(WebViewFeature.VISUAL_STATE_CALLBACK)) {
                        WebViewCompat.postVisualStateCallback(view, 1L) {
                            pageDone.complete(Unit)
                        }
                    } else {
                        pageDone.complete(Unit)
                    }
                },
            )
            activeSnapshotWebView = wv
            try {
                wv.setLayerType(View.LAYER_TYPE_SOFTWARE, null)
                val wSpec = View.MeasureSpec.makeMeasureSpec(safeW, View.MeasureSpec.EXACTLY)
                val hSpec = View.MeasureSpec.makeMeasureSpec(safeH, View.MeasureSpec.EXACTLY)
                wv.measure(wSpec, hSpec)
                wv.layout(0, 0, safeW, safeH)
                wv.loadUrl(PluginWebSandboxPolicy.buildEntryUrl(ownerPluginId, entryRelativePath))

                withTimeoutOrNull(3_500L) { pageDone.await() }
                delay(45L)
                wv.measure(wSpec, hSpec)
                wv.layout(0, 0, safeW, safeH)

                val bmp = Bitmap.createBitmap(safeW, safeH, Bitmap.Config.ARGB_8888)
                val canvas = Canvas(bmp)
                wv.draw(canvas)
                val out = ByteArrayOutputStream()
                bmp.compress(Bitmap.CompressFormat.PNG, 100, out)
                bmp.recycle()
                out.toByteArray()
            } finally {
                activeSnapshotWebView = null
                destroySafely(wv)
            }
        }

        withContext(Dispatchers.IO) {
            renderCache.writeCachedPngBytes(ownerPluginId, cacheKey, pngBytes)
        }
        val elapsedMs = ((System.nanoTime() - t0) / 1_000_000L).coerceAtLeast(1L)
        pngBytes to HtmlSnapshotDiagnostic(
            cacheKey = cacheKey,
            fromEncryptedCache = false,
            elapsedMs = elapsedMs,
            widthPx = safeW,
            heightPx = safeH,
            pngByteSize = pngBytes.size,
        )
    }

    @SuppressLint("SetJavaScriptEnabled", "RequiresFeature")
    private fun createSandboxedWebView(
        context: Context,
        ownerPluginId: String,
        allowJavaScript: Boolean,
        isDarkTheme: Boolean,
        params: Map<String, String>,
        onFinished: ((WebView) -> Unit)?,
    ): WebView {
        val csp = PluginWebSandboxPolicy.buildCspHeader(allowJavaScript = allowJavaScript)
        return WebView(context).apply {
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT,
            )
            setBackgroundColor(Color.TRANSPARENT)
            isVerticalScrollBarEnabled = false
            isHorizontalScrollBarEnabled = false
            overScrollMode = WebView.OVER_SCROLL_NEVER

            settings.apply {
                javaScriptEnabled = allowJavaScript
                allowFileAccess = false
                allowContentAccess = false
                domStorageEnabled = false
                databaseEnabled = false
                javaScriptCanOpenWindowsAutomatically = false
                setSupportMultipleWindows(false)
                mediaPlaybackRequiresUserGesture = true
                cacheMode = WebSettings.LOAD_NO_CACHE
                textZoom = 100

                if (WebViewFeature.isFeatureSupported(WebViewFeature.ALGORITHMIC_DARKENING)) {
                    WebSettingsCompat.setAlgorithmicDarkeningAllowed(this, false)
                }
            }

            webViewClient = object : WebViewClient() {
                override fun shouldInterceptRequest(
                    view: WebView,
                    request: WebResourceRequest,
                ): WebResourceResponse {
                    val url = request.url ?: return forbiddenResponse()
                    val allowedAssetPath = PluginWebSandboxPolicy.resolveAllowedPluginAssetPath(
                        allowedPluginId = ownerPluginId,
                        scheme = url.scheme,
                        host = url.host,
                        rawPath = url.path,
                    ) ?: return forbiddenResponse()

                    val rawStream: InputStream = runCatching {
                        appContext.assets.open(allowedAssetPath)
                    }.getOrNull() ?: return notFoundResponse()

                    val mime = PluginWebSandboxPolicy.mimeTypeFor(allowedAssetPath)
                    val bodyStream = if (mime == "text/html") {
                        val rawHtml = rawStream.use { it.readBytes().toString(StandardCharsets.UTF_8) }
                        ByteArrayInputStream(
                            PluginWebSandboxPolicy.transformHtmlWithThemeAndParams(
                                rawHtml = rawHtml,
                                isDarkTheme = isDarkTheme,
                                params = params,
                            )
                        )
                    } else {
                        rawStream
                    }

                    return WebResourceResponse(
                        mime,
                        "UTF-8",
                        200,
                        "OK",
                        mapOf(
                            "Content-Security-Policy" to csp,
                            "X-Content-Type-Options" to "nosniff",
                            "Cache-Control" to "no-store",
                        ),
                        bodyStream,
                    )
                }

                override fun shouldOverrideUrlLoading(
                    view: WebView,
                    request: WebResourceRequest,
                ): Boolean {
                    // PLAN.md 7.6: Block 100% of link / location navigations inside plugin WebViews!
                    return true
                }

                override fun onPageFinished(view: WebView, url: String?) {
                    super.onPageFinished(view, url)
                    onFinished?.invoke(view)
                }
            }
        }
    }

    private fun destroySafely(wv: WebView) {
        runCatching {
            (wv.parent as? ViewGroup)?.removeView(wv)
            wv.stopLoading()
            wv.loadUrl("about:blank")
            wv.clearHistory()
            wv.removeAllViews()
            wv.destroy()
        }
    }

    private fun forbiddenResponse(): WebResourceResponse =
        WebResourceResponse(
            "text/plain",
            "UTF-8",
            403,
            "Forbidden",
            mapOf("Content-Security-Policy" to "default-src 'none'"),
            ByteArrayInputStream(ByteArray(0)),
        )

    private fun notFoundResponse(): WebResourceResponse =
        WebResourceResponse(
            "text/plain",
            "UTF-8",
            404,
            "Not Found",
            mapOf("Content-Security-Policy" to "default-src 'none'"),
            ByteArrayInputStream(ByteArray(0)),
        )
}
