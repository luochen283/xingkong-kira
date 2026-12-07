package dev.planetarium.sky.shell

import android.annotation.SuppressLint
import android.graphics.Color
import android.view.View
import android.view.ViewGroup
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.pm.PackageInfoCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.webkit.JavaScriptReplyProxy
import androidx.webkit.WebSettingsCompat
import androidx.webkit.WebViewAssetLoader
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import dev.planetarium.sky.capabilities.media.HostAudioSettings
import dev.planetarium.sky.kernel.PluginControlStore
import dev.planetarium.sky.kernel.PluginRuntimeSnapshot
import dev.planetarium.sky.kernel.SkyKernelBootstrap
import dev.planetarium.sky.kernel.SkyStartupCrashShield
import dev.planetarium.sky.pluginapi.PluginRoute
import dev.planetarium.sky.pluginapi.PluginState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.floatOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.ByteArrayInputStream

// ==============================================================================
// 1. Offline Asset Origin, CSP Constants, & Bridge Snapshot DTOs
// ==============================================================================

private const val ASSET_HOST = "appassets.androidplatform.net"
private const val SHELL_ORIGIN = "https://$ASSET_HOST"
private const val SHELL_PATH_PREFIX = "/assets/shell/planetarium/"
private const val SHELL_ENTRY_URL = "$SHELL_ORIGIN${SHELL_PATH_PREFIX}index.html"

private const val SHELL_CSP_HEADER =
    "default-src 'self'; " +
        "script-src 'self'; " +
        "style-src 'self' 'unsafe-inline'; " +
        "img-src 'self' data: blob:; " +
        "font-src 'self'; " +
        "connect-src 'none'; " +
        "object-src 'none'; " +
        "frame-ancestors 'none'; " +
        "base-uri 'none'"

internal val shellJson = Json {
    encodeDefaults = true
    ignoreUnknownKeys = true
}

@Serializable
internal data class BridgeHomeEntryDto(
    val title: String,
    val subtitle: String,
    val routePath: String,
    val badgeCode: String,
    val target: String = "MAIN_TICKET",
    val iconSymbol: String = "#icon-starburst",
    val chartId: String? = null,
    val secCode: String = "",
)

@Serializable
internal data class BridgePluginDto(
    val id: String,
    val displayName: String,
    val state: String,
    val dataVersion: Int,
    val registerDurationMs: Double,
    val diagnosticReason: String? = null,
    val homeEntries: List<BridgeHomeEntryDto>,
)

@Serializable
internal data class BridgeMainTicketSelectionDto(val pluginId: String = "", val path: String = "")

@Serializable
internal data class BridgeSubTicketSelectionDto(val pluginId: String = "", val path: String = "", val session: String = "", val entryPath: String = "")

@Serializable
internal data class BridgeAudioSettingsDto(
    val globalMuted: Boolean = false,
    val speechSpeed: Float = 1.0f,
    val mutedPluginIds: List<String> = emptyList(),
)

@Serializable
internal data class BridgeKernelSnapshotDto(
    val milestone: String,
    val renderQualityMode: String = "ultra",
    val audioSettings: BridgeAudioSettingsDto = BridgeAudioSettingsDto(),
    val plugins: List<BridgePluginDto>,
)

internal fun encodeKernelSnapshotJson(
    kernelSnapshots: List<PluginRuntimeSnapshot>,
    milestone: String = SkyKernelBootstrap.KERNEL_MILESTONE,
    renderQualityMode: String = "ultra",
    audioSettings: HostAudioSettings = HostAudioSettings(),
): String {
    val normalizedQuality = PluginControlStore.normalizeRenderQualityMode(renderQualityMode)
    return runCatching {
        val dto = BridgeKernelSnapshotDto(
            milestone = milestone,
            renderQualityMode = normalizedQuality,
            audioSettings = BridgeAudioSettingsDto(
                globalMuted = audioSettings.globalMuted,
                speechSpeed = audioSettings.speechSpeed,
                mutedPluginIds = audioSettings.mutedPluginIds.sorted(),
            ),
            plugins = kernelSnapshots
                .filter { it.state != PluginState.UNINSTALLED }
                .map { snap ->
                    BridgePluginDto(
                        id = snap.meta.id,
                        displayName = snap.meta.displayName,
                        state = if (snap.isStopping) PluginState.DATA_LOCKED.name else snap.state.name,
                        dataVersion = snap.meta.dataVersion,
                        registerDurationMs = snap.registerDurationMs,
                        diagnosticReason = if (snap.isStopping) "正在停止，等待当前任务结束" else snap.lastError,
                        homeEntries = snap.homeEntries.map { he ->
                            BridgeHomeEntryDto(
                                title = he.title,
                                subtitle = he.subtitle,
                                routePath = he.routePath,
                                badgeCode = he.badgeCode,
                                target = he.target.name,
                                iconSymbol = he.iconSymbol,
                                chartId = he.chartId,
                                secCode = he.secCode,
                            )
                        },
                    )
                },
        )
        shellJson.encodeToString(BridgeKernelSnapshotDto.serializer(), dto)
    }.getOrElse {
        """{"milestone":"$milestone","renderQualityMode":"$normalizedQuality","plugins":[]}"""
    }
}

// ==============================================================================
// 2. Shell Controller & WebView Composable Host
// ==============================================================================

class PlanetariumShellController {
    internal var webViewRef: WebView? = null
    internal var replyProxyRef: JavaScriptReplyProxy? = null
    internal var isWebViewPaused: Boolean = false

    fun dispatchBackToShell() {
        webViewRef?.evaluateJavascript(
            "window.__handlePlanetariumHostBack && window.__handlePlanetariumHostBack();",
            null,
        )
    }

    fun purgeTransientCaches(clearHttpDiskCache: Boolean = false) {
        val wv = webViewRef ?: return
        wv.post {
            wv.evaluateJavascript(
                "window.planetariumApp && window.planetariumApp.purgeTransientGpuCaches && window.planetariumApp.purgeTransientGpuCaches();",
                null,
            )
            if (clearHttpDiskCache) {
                runCatching { wv.clearCache(false) }
            }
        }
    }

    @SuppressLint("RequiresFeature")
    internal fun pushJsonToShell(type: String, rawPayloadJson: String) {
        val envelope = """{"type":"$type","payload":$rawPayloadJson}"""
        val proxy = replyProxyRef
        if (proxy != null && WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER)) {
            runCatching { proxy.postMessage(envelope) }
        } else {
            val jsSafeEnvelope = envelope
                .replace("\u2028", "\\u2028")
                .replace("\u2029", "\\u2029")
            webViewRef?.evaluateJavascript(
                "window.__onPlanetariumHostEnvelope && window.__onPlanetariumHostEnvelope($jsSafeEnvelope);",
                null,
            )
        }
    }

    internal fun applyPauseState(paused: Boolean) {
        val wv = webViewRef ?: return
        val jsFlag = if (paused) "true" else "false"
        wv.evaluateJavascript(
            "window.planetariumApp && window.planetariumApp.setHostPaused($jsFlag);",
            null,
        )
    }
}

@SuppressLint("SetJavaScriptEnabled", "RequiresFeature")
@Composable
internal fun PlanetariumWebShell(
    controller: PlanetariumShellController,
    kernelSnapshots: List<PluginRuntimeSnapshot>,
    renderQualityMode: String,
    isOccludedByNativeOverlay: Boolean,
    selectedMainRoute: PluginRoute?,
    selectedSubRoute: PluginRoute?,
    subTicketEntryPath: String,
    subTicketSession: String,
    onSubTicketBoundsChanged: (PluginRoute, String, MainTicketBounds?) -> Unit,
    onSubTicketClosed: (PluginRoute, String) -> Unit,
    onOverlayStateChanged: (Boolean) -> Unit,
    onMainTicketBoundsChanged: (MainTicketBounds?) -> Unit,
    onOpenPluginRoute: (PluginRoute) -> Unit,
    onRenderQualityChanged: (String) -> Unit,
    onOpenSecurityCenter: (String) -> Unit = {},
    modifier: Modifier = Modifier,
) {
    val scope = rememberCoroutineScope()
    val lifecycleOwner = LocalLifecycleOwner.current
    var isLifecycleStarted by remember { mutableStateOf(true) }
    var pageReady by remember { mutableStateOf(false) }

    val audioSettingsFlow = SkyKernelBootstrap.securityRuntimeOrNull()?.mediaRuntime?.audioEngineHub?.settingsFlow
    val hostAudioSettings = if (audioSettingsFlow != null) {
        val collected by audioSettingsFlow.collectAsState()
        collected
    } else {
        HostAudioSettings()
    }

    val snapshotPayloadJson = remember(kernelSnapshots, renderQualityMode, hostAudioSettings) {
        encodeKernelSnapshotJson(
            kernelSnapshots = kernelSnapshots,
            renderQualityMode = renderQualityMode,
            audioSettings = hostAudioSettings,
        )
    }
    val latestSnapshotPayloadJson by rememberUpdatedState(snapshotPayloadJson)
    val latestSelectedSubRoute by rememberUpdatedState(selectedSubRoute)
    val latestSubTicketSession by rememberUpdatedState(subTicketSession)
    val latestOnSubTicketBoundsChanged by rememberUpdatedState(onSubTicketBoundsChanged)
    val latestOnSubTicketClosed by rememberUpdatedState(onSubTicketClosed)
    val latestOnOverlayStateChanged by rememberUpdatedState(onOverlayStateChanged)
    val latestOnMainTicketBoundsChanged by rememberUpdatedState(onMainTicketBoundsChanged)
    val latestOnOpenPluginRoute by rememberUpdatedState(onOpenPluginRoute)
    val latestOnRenderQualityChanged by rememberUpdatedState(onRenderQualityChanged)
    val latestOnOpenSecurityCenter by rememberUpdatedState(onOpenSecurityCenter)

    LaunchedEffect(snapshotPayloadJson, pageReady) {
        if (pageReady) {
            controller.pushJsonToShell("KERNEL_SNAPSHOT", snapshotPayloadJson)
        }
    }
    LaunchedEffect(selectedMainRoute, pageReady) {
        if (pageReady) {
            val selection = BridgeMainTicketSelectionDto(selectedMainRoute?.pluginId.orEmpty(), selectedMainRoute?.path.orEmpty())
            controller.pushJsonToShell("MAIN_TICKET_SELECTION", shellJson.encodeToString(BridgeMainTicketSelectionDto.serializer(), selection))
        }
    }

    LaunchedEffect(selectedSubRoute, subTicketEntryPath, subTicketSession, pageReady) {
        if (pageReady) {
            val selection = BridgeSubTicketSelectionDto(selectedSubRoute?.pluginId.orEmpty(), selectedSubRoute?.path.orEmpty(), subTicketSession, subTicketEntryPath)
            controller.pushJsonToShell("SUB_TICKET_SELECTION", shellJson.encodeToString(BridgeSubTicketSelectionDto.serializer(), selection))
        }
    }

    val shouldPauseShell = !isLifecycleStarted || isOccludedByNativeOverlay
    LaunchedEffect(shouldPauseShell, pageReady) {
        val wv = controller.webViewRef ?: return@LaunchedEffect
        if (shouldPauseShell) {
            if (pageReady) {
                controller.applyPauseState(true)
            }
            if (!controller.isWebViewPaused) {
                controller.isWebViewPaused = true
                wv.onPause()
            }
        } else if (controller.isWebViewPaused) {
            controller.isWebViewPaused = false
            wv.onResume()
            if (pageReady) {
                controller.applyPauseState(false)
            }
        }
    }

    DisposableEffect(lifecycleOwner, controller) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_START -> {
                    isLifecycleStarted = true
                    controller.webViewRef?.resumeTimers()
                }
                Lifecycle.Event.ON_STOP -> {
                    isLifecycleStarted = false
                    if (pageReady) {
                        controller.applyPauseState(true)
                    }
                    controller.webViewRef?.let { wv ->
                        if (!controller.isWebViewPaused) {
                            controller.isWebViewPaused = true
                            wv.onPause()
                        }
                        wv.pauseTimers()
                    }
                }
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            latestOnMainTicketBoundsChanged(null)
            latestSelectedSubRoute?.let { latestOnSubTicketBoundsChanged(it, latestSubTicketSession, null) }
            controller.replyProxyRef = null
            controller.isWebViewPaused = false
            controller.webViewRef?.let { wv ->
                wv.stopLoading()
                wv.destroy()
            }
            controller.webViewRef = null
        }
    }

    AndroidView(
        modifier = modifier,
        update = { webView ->
            webView.visibility = if (isOccludedByNativeOverlay) View.INVISIBLE else View.VISIBLE
        },
        factory = { ctx ->
            SkyStartupCrashShield.markStage("WEBSHELL_MOUNTED")
            val appCtx = ctx.applicationContext
            val appVersionCode = runCatching {
                val pInfo = appCtx.packageManager.getPackageInfo(appCtx.packageName, 0)
                PackageInfoCompat.getLongVersionCode(pInfo).toInt()
            }.getOrDefault(13)
            // Content-addressed SHA-256 ETag generated by VerifyAndStageShellAssetsTask (`shell/etag.txt`),
            // ensuring stale WebView HTTP caches never mask internal shell asset changes.
            val shellAssetHash = runCatching {
                appCtx.assets.open("shell/etag.txt").bufferedReader().use { it.readText().trim() }
            }.getOrNull()?.takeIf { it.isNotEmpty() } ?: "v$appVersionCode"
            val versionedEtag = "\"sky-shell-$shellAssetHash\""
            val shellRevisionStamp = appVersionCode xor shellAssetHash.hashCode()

            val assetLoader = WebViewAssetLoader.Builder()
                .setDomain(ASSET_HOST)
                .addPathHandler("/assets/", WebViewAssetLoader.AssetsPathHandler(appCtx))
                .build()

            WebView(ctx).apply {
                layoutParams = ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT,
                )
                setBackgroundColor(Color.parseColor("#04060D"))
                isVerticalScrollBarEnabled = false
                isHorizontalScrollBarEnabled = false
                overScrollMode = View.OVER_SCROLL_NEVER

                settings.apply {
                    javaScriptEnabled = true
                    allowFileAccess = false
                    allowContentAccess = false
                    domStorageEnabled = true
                    javaScriptCanOpenWindowsAutomatically = false
                    setSupportMultipleWindows(false)
                    mediaPlaybackRequiresUserGesture = true
                    cacheMode = WebSettings.LOAD_DEFAULT
                    textZoom = 100

                    if (WebViewFeature.isFeatureSupported(WebViewFeature.ALGORITHMIC_DARKENING)) {
                        WebSettingsCompat.setAlgorithmicDarkeningAllowed(this, false)
                    }
                }

                val didUpgradeShell = SkyKernelBootstrap.securityRuntimeOrNull()
                    ?.pluginControlStore
                    ?.markShellAssetVersionVerified(shellRevisionStamp) == true
                if (didUpgradeShell) {
                    runCatching { clearCache(false) }
                }

                if (WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER)) {
                    WebViewCompat.addWebMessageListener(
                        this,
                        "planetariumHost",
                        setOf(SHELL_ORIGIN),
                    ) { _, message, sourceOrigin, isMainFrame, replyProxy ->
                        if (!isMainFrame || sourceOrigin.toString() != SHELL_ORIGIN) {
                            return@addWebMessageListener
                        }
                        controller.replyProxyRef = replyProxy
                        val rawData = message.data ?: return@addWebMessageListener
                        handleShellMessage(
                            rawJson = rawData,
                            controller = controller,
                            currentKernelSnapshotJson = { latestSnapshotPayloadJson },
                            onOverlayStateChanged = { latestOnOverlayStateChanged(it) },
                            onMainTicketBoundsChanged = { latestOnMainTicketBoundsChanged(it) },
                            onSubTicketBoundsChanged = { route, session, bounds -> latestOnSubTicketBoundsChanged(route, session, bounds) },
                            onSubTicketClosed = { route, session -> latestOnSubTicketClosed(route, session) },
                            onOpenPluginRoute = { latestOnOpenPluginRoute(it) },
                            onRenderQualityChanged = { latestOnRenderQualityChanged(it) },
                            onOpenSecurityCenter = { latestOnOpenSecurityCenter(it) },
                            dispatchPluginAction = { pluginId, action, payloadStr ->
                                scope.launch {
                                    val replyJson = SkyKernelBootstrap.currentOrNull()
                                        ?.dispatchPluginShellAction(pluginId, action, payloadStr)
                                    if (replyJson != null) {
                                        withContext(Dispatchers.Main) {
                                            controller.pushJsonToShell(
                                                "PLUGIN_SHELL_STATE",
                                                """{"pluginId":"$pluginId","data":$replyJson}""",
                                            )
                                        }
                                    }
                                }
                            },
                        )
                    }
                }

                webViewClient = object : WebViewClient() {
                    override fun shouldInterceptRequest(
                        view: WebView,
                        request: WebResourceRequest,
                    ): WebResourceResponse? {
                        val url = request.url ?: return forbiddenResponse()
                        val path = url.path ?: ""
                        val isAllowedShellAsset =
                            url.scheme == "https" &&
                                url.host == ASSET_HOST &&
                                path.startsWith(SHELL_PATH_PREFIX)

                        if (!isAllowedShellAsset) {
                            return forbiddenResponse()
                        }

                        val clientTag = request.requestHeaders?.entries
                            ?.firstOrNull { it.key.equals("If-None-Match", ignoreCase = true) }
                            ?.value
                        if (!path.endsWith(".html") && clientTag == versionedEtag) {
                            return WebResourceResponse(
                                null,
                                null,
                                304,
                                "Not Modified",
                                mapOf(
                                    "ETag" to versionedEtag,
                                    "Cache-Control" to "private, no-cache",
                                ),
                                ByteArrayInputStream(ByteArray(0)),
                            )
                        }

                        val response = assetLoader.shouldInterceptRequest(url) ?: return forbiddenResponse()
                        val headers = response.responseHeaders?.toMutableMap() ?: mutableMapOf()
                        headers["X-Content-Type-Options"] = "nosniff"

                        when {
                            path.endsWith(".html") -> {
                                headers["Content-Security-Policy"] = SHELL_CSP_HEADER
                                headers["Cache-Control"] = "no-store"
                            }
                            path.endsWith(".js") ||
                                path.endsWith(".css") ||
                                path.endsWith(".ttf") ||
                                path.endsWith(".woff") ||
                                path.endsWith(".woff2") -> {
                                headers["Cache-Control"] = "private, no-cache"
                                headers["ETag"] = versionedEtag
                            }
                        }
                        response.responseHeaders = headers
                        return response
                    }

                    override fun shouldOverrideUrlLoading(
                        view: WebView,
                        request: WebResourceRequest,
                    ): Boolean {
                        val url = request.url ?: return true
                        val allowed = url.scheme == "https" &&
                            url.host == ASSET_HOST &&
                            (url.path ?: "").startsWith(SHELL_PATH_PREFIX)
                        return !allowed
                    }

                    override fun onPageStarted(view: WebView, url: String?, favicon: android.graphics.Bitmap?) {
                        super.onPageStarted(view, url, favicon)
                        pageReady = false
                        latestOnMainTicketBoundsChanged(null)
                        latestSelectedSubRoute?.let { latestOnSubTicketBoundsChanged(it, latestSubTicketSession, null) }
                    }

                    override fun onPageFinished(view: WebView, url: String?) {
                        super.onPageFinished(view, url)
                        if (url != null && url.startsWith(SHELL_ORIGIN + SHELL_PATH_PREFIX)) {
                            pageReady = true
                            SkyStartupCrashShield.scheduleHealthyBootAfterFirstFrame()
                            controller.pushJsonToShell("KERNEL_SNAPSHOT", latestSnapshotPayloadJson)
                        }
                    }
                }

                controller.webViewRef = this
                loadUrl(SHELL_ENTRY_URL)
            }
        },
    )
}

// ==============================================================================
// 3. Origin-Verified Host Message Dispatcher & Security Fallback
// ==============================================================================

private fun handleShellMessage(
    rawJson: String,
    controller: PlanetariumShellController,
    currentKernelSnapshotJson: () -> String,
    onOverlayStateChanged: (Boolean) -> Unit,
    onMainTicketBoundsChanged: (MainTicketBounds?) -> Unit,
    onSubTicketBoundsChanged: (PluginRoute, String, MainTicketBounds?) -> Unit,
    onSubTicketClosed: (PluginRoute, String) -> Unit,
    onOpenPluginRoute: (PluginRoute) -> Unit,
    onRenderQualityChanged: (String) -> Unit,
    onOpenSecurityCenter: (String) -> Unit = {},
    dispatchPluginAction: (pluginId: String, action: String, payloadJson: String) -> Unit = { _, _, _ -> },
) {
    val jsonObj = runCatching { shellJson.parseToJsonElement(rawJson).jsonObject }.getOrNull() ?: return
    val type = jsonObj["type"]?.jsonPrimitive?.content ?: return

    when (type) {
        "REQUEST_KERNEL_SNAPSHOT" -> {
            controller.pushJsonToShell("KERNEL_SNAPSHOT", currentKernelSnapshotJson())
        }
        "PLUGIN_SHELL_ACTION" -> {
            val pluginId = jsonObj["pluginId"]?.jsonPrimitive?.content ?: return
            val action = jsonObj["action"]?.jsonPrimitive?.content ?: return
            val payloadStr = jsonObj["payload"]?.toString() ?: "{}"
            dispatchPluginAction(pluginId, action, payloadStr)
        }
        "SET_RENDER_QUALITY" -> {
            val mode = jsonObj["mode"]?.jsonPrimitive?.content ?: return
            onRenderQualityChanged(PluginControlStore.normalizeRenderQualityMode(mode))
        }
        "SET_AUDIO_PREFERENCES" -> {
            val hub = SkyKernelBootstrap.securityRuntimeOrNull()?.mediaRuntime?.audioEngineHub ?: return
            val nextGlobalMuted = jsonObj["globalMuted"]?.jsonPrimitive?.booleanOrNull
            val nextSpeed = jsonObj["speechSpeed"]?.jsonPrimitive?.floatOrNull
            val targetPluginId = jsonObj["pluginId"]?.jsonPrimitive?.content?.trim().orEmpty()
            val pluginSoundEnabled = jsonObj["pluginSoundEnabled"]?.jsonPrimitive?.booleanOrNull
            hub.updateSettings { prev ->
                var cur = prev
                if (nextGlobalMuted != null) cur = cur.copy(globalMuted = nextGlobalMuted)
                if (nextSpeed != null) cur = cur.copy(speechSpeed = nextSpeed)
                if (targetPluginId.isNotEmpty() && pluginSoundEnabled != null) {
                    val nextMuted = if (pluginSoundEnabled) prev.mutedPluginIds - targetPluginId else prev.mutedPluginIds + targetPluginId
                    cur = cur.copy(mutedPluginIds = nextMuted)
                }
                cur
            }
        }
        "PURGE_SHELL_CACHE" -> {
            controller.purgeTransientCaches(clearHttpDiskCache = true)
            SkyKernelBootstrap.securityRuntimeOrNull()?.mediaRuntime?.onTrimMemory()
        }
        "NAV_OVERLAY_STATE" -> {
            val isOpen = jsonObj["hasOpenOverlay"]?.jsonPrimitive?.booleanOrNull ?: false
            onOverlayStateChanged(isOpen)
        }
        "MAIN_TICKET_BOUNDS" -> onMainTicketBoundsChanged(parseMainTicketBounds(jsonObj))
        "SUB_TICKET_BOUNDS", "SUB_TICKET_CLOSED" -> {
            val pluginId = jsonObj["pluginId"]?.jsonPrimitive?.content ?: return
            val path = jsonObj["path"]?.jsonPrimitive?.content ?: return
            val route = PluginRoute.parse("$pluginId/$path") ?: return
            val session = jsonObj["session"]?.jsonPrimitive?.content ?: return
            if (type == "SUB_TICKET_CLOSED") onSubTicketClosed(route, session)
            else onSubTicketBoundsChanged(route, session, parseMainTicketBounds(jsonObj))
        }
        "OPEN_PLUGIN_ROUTE" -> {
            val pluginId = jsonObj["pluginId"]?.jsonPrimitive?.content ?: return
            val path = jsonObj["path"]?.jsonPrimitive?.content?.ifEmpty { "main" } ?: "main"
            val route = PluginRoute.parse("$pluginId/$path") ?: return
            onOpenPluginRoute(route)
        }
        "OPEN_SECURITY_CENTER" -> {
            val section = jsonObj["section"]?.jsonPrimitive?.content?.uppercase() ?: "SECURITY"
            onOpenSecurityCenter(section)
        }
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
