package dev.planetarium.sky

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContract
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.windowsizeclass.ExperimentalMaterial3WindowSizeClassApi
import androidx.compose.material3.windowsizeclass.calculateWindowSizeClass
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color as ComposeColor
import androidx.core.app.ActivityCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import dev.planetarium.sky.capabilities.media.ForegroundDocumentPickerBus
import dev.planetarium.sky.capabilities.media.MediaPickerContractSelector
import dev.planetarium.sky.capabilities.security.KeystoreHealthState
import dev.planetarium.sky.generated.PluginIndex
import dev.planetarium.sky.kernel.PluginControlStore
import dev.planetarium.sky.kernel.SkyKernelBootstrap
import dev.planetarium.sky.kernel.SkyStartupCrashShield
import dev.planetarium.sky.pluginapi.LocalKernelAssetRenderer
import dev.planetarium.sky.pluginapi.PluginRoute
import dev.planetarium.sky.pluginapi.RouteResult
import dev.planetarium.sky.shell.MainTicketBounds
import dev.planetarium.sky.shell.PlanetariumShellController
import dev.planetarium.sky.shell.PlanetariumWebShell
import dev.planetarium.sky.ui.AppLockGateScreen
import dev.planetarium.sky.ui.PluginHostOverlay
import dev.planetarium.sky.ui.MainTicketPanel
import dev.planetarium.sky.ui.SubTicketPanel
import dev.planetarium.sky.ui.mainTicketEntryRoute
import dev.planetarium.sky.ui.subTicketEntryRoute
import dev.planetarium.sky.ui.shouldShowMainTicketPanel
import dev.planetarium.sky.ui.RecoveryModeScreen
import dev.planetarium.sky.ui.SkyTheme
import dev.planetarium.sky.ui.StartupCrashDiagnosticBanner
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

class MainActivity : AppCompatActivity() {

    private var activeShellController: PlanetariumShellController? = null

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) { result ->
        SkyKernelBootstrap.securityRuntimeOrNull()
            ?.permissionRequestBus
            ?.onActivityResult(result)
    }

    // PLAN.md 7.4 & 11-M4: Photo Picker with automatic SAF ACTION_OPEN_DOCUMENT fallback on non-GMS devices
    private val mediaPickerLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult(),
    ) { result ->
        val pickedUri = if (result.resultCode == Activity.RESULT_OK) result.data?.data else null
        SkyKernelBootstrap.securityRuntimeOrNull()
            ?.mediaRuntime
            ?.mediaPickerBus
            ?.onActivityResult(pickedUri)
    }

    private val openDocumentLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument(),
    ) { pickedUri ->
        SkyKernelBootstrap.securityRuntimeOrNull()
            ?.mediaRuntime
            ?.documentPickerBus
            ?.onOpenDocumentResult(pickedUri)
    }

    private val createDocumentLauncher = registerForActivityResult(
        object : ActivityResultContract<ForegroundDocumentPickerBus.CreateDocumentRequest, Uri?>() {
            override fun createIntent(
                context: Context,
                input: ForegroundDocumentPickerBus.CreateDocumentRequest,
            ): Intent = Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
                addCategory(Intent.CATEGORY_OPENABLE)
                type = input.mimeType
                putExtra(Intent.EXTRA_TITLE, input.suggestedFileName)
            }

            override fun parseResult(resultCode: Int, intent: Intent?): Uri? =
                if (resultCode == Activity.RESULT_OK) intent?.data else null
        },
    ) { createdUri ->
        SkyKernelBootstrap.securityRuntimeOrNull()
            ?.mediaRuntime
            ?.documentPickerBus
            ?.onCreateDocumentResult(createdUri)
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level >= TRIM_MEMORY_UI_HIDDEN || level >= TRIM_MEMORY_BACKGROUND) {
            activeShellController?.purgeTransientCaches(clearHttpDiskCache = false)
            SkyKernelBootstrap.securityRuntimeOrNull()?.mediaRuntime?.onTrimMemory()
        }
    }

    @OptIn(ExperimentalMaterial3WindowSizeClassApi::class)
    override fun onCreate(savedInstanceState: Bundle?) {
        SkyStartupCrashShield.markStage("ACTIVITY_ON_CREATE")
        val deepSkyBarStyle = SystemBarStyle.dark(Color.TRANSPARENT)
        enableEdgeToEdge(
            statusBarStyle = deepSkyBarStyle,
            navigationBarStyle = deepSkyBarStyle,
        )
        super.onCreate(savedInstanceState)

        val initialSafeMode =
            intent?.getBooleanExtra(EXTRA_SAFE_MODE, false) == true ||
                SkyStartupCrashShield.shouldAutoEnterSafeMode

        setContent {
            SkyStartupCrashShield.markStage("COMPOSE_SET_CONTENT")
            val windowSizeClass = calculateWindowSizeClass(this)
            val shellController = remember { PlanetariumShellController() }
            DisposableEffect(shellController) {
                activeShellController = shellController
                onDispose {
                    if (activeShellController === shellController) {
                        activeShellController = null
                    }
                }
            }
            val scope = rememberCoroutineScope()
            val lifecycleOwner = LocalLifecycleOwner.current
            val pendingCrashReport by SkyStartupCrashShield.pendingCrashReport.collectAsState()

            var safeModeActive by rememberSaveable { mutableStateOf(initialSafeMode) }
            var securityCenterActive by rememberSaveable { mutableStateOf(false) }
            var securityCenterSection by rememberSaveable { mutableStateOf("SECURITY") }
            var darkTheme by rememberSaveable { mutableStateOf(true) }

            val (kernelManager, securityRuntime) = remember(safeModeActive) {
                SkyKernelBootstrap.initializeWithContext(
                    context = applicationContext,
                    entries = PluginIndex.entries + DebugPluginEntries.entries(applicationContext.packageName) +
                        externalPluginEntries(applicationContext),
                    forceSafeMode = safeModeActive,
                )
            }

            var renderQualityMode by remember(securityRuntime) {
                mutableStateOf(securityRuntime.pluginControlStore.load().renderQualityMode)
            }

            // Bind foreground Activity permission & Photo Picker/SAF launchers
            DisposableEffect(securityRuntime) {
                securityRuntime.permissionBridge.rationaleChecker = { perm ->
                    ActivityCompat.shouldShowRequestPermissionRationale(this@MainActivity, perm)
                }
                securityRuntime.permissionRequestBus.launcherInvoker = { perms ->
                    permissionLauncher.launch(perms)
                }
                securityRuntime.mediaRuntime.mediaPickerBus.launcherInvoker = {
                    val intent = MediaPickerContractSelector.createPickerIntent(this@MainActivity)
                    mediaPickerLauncher.launch(intent)
                }
                securityRuntime.mediaRuntime.documentPickerBus.openDocumentLauncher = { mimes ->
                    openDocumentLauncher.launch(mimes)
                }
                securityRuntime.mediaRuntime.documentPickerBus.createDocumentLauncher = { req ->
                    createDocumentLauncher.launch(req)
                }
                securityRuntime.mediaRuntime.documentPickerBus.shareChooserLauncher = { shareIntent ->
                    runCatching {
                        this@MainActivity.startActivity(shareIntent)
                        true
                    }.getOrDefault(false)
                }
                onDispose {
                    securityRuntime.permissionBridge.rationaleChecker = null
                    securityRuntime.permissionRequestBus.launcherInvoker = null
                    securityRuntime.mediaRuntime.mediaPickerBus.launcherInvoker = null
                    securityRuntime.mediaRuntime.documentPickerBus.openDocumentLauncher = null
                    securityRuntime.mediaRuntime.documentPickerBus.createDocumentLauncher = null
                    securityRuntime.mediaRuntime.documentPickerBus.shareChooserLauncher = null
                }
            }

            // Track foreground/background transitions for 2-minute AppLock relock (`PLAN.md` 5.5)
            // and 24-hour automatic Hot Backup on background (`PLAN.md` 6.5)
            DisposableEffect(lifecycleOwner, securityRuntime) {
                val observer = LifecycleEventObserver { _, event ->
                    when (event) {
                        Lifecycle.Event.ON_START -> securityRuntime.appLockManager.onAppForegrounded()
                        Lifecycle.Event.ON_STOP -> {
                            if (!isChangingConfigurations) {
                                securityRuntime.appLockManager.onAppBackgrounded()
                                scope.launch {
                                    runCatching {
                                        securityRuntime.storageCoordinator.backupManager
                                            .maybeCreateAutoHotBackupOnBackground()
                                    }
                                }
                            }
                        }
                        else -> Unit
                    }
                }
                lifecycleOwner.lifecycle.addObserver(observer)
                onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
            }

            val snapshots by kernelManager.snapshots.collectAsState()
            val activeRoute by kernelManager.router.currentRoute.collectAsState()
            val unavailableOverlay by kernelManager.router.unavailableOverlay.collectAsState()

            val keystoreHealth by securityRuntime.envelopeKeyManager.healthState.collectAsState()
            val appLockSessionUnlocked by securityRuntime.appLockManager.sessionUnlocked.collectAsState()
            val appLockConfig by securityRuntime.appLockManager.config.collectAsState()

            var hasShellOverlay by rememberSaveable { mutableStateOf(false) }
            var mainTicketBounds by remember { mutableStateOf<MainTicketBounds?>(null) }
            var subTicketBounds by remember { mutableStateOf<Triple<PluginRoute, MainTicketBounds, Boolean>?>(null) }
            var subTicketFallback by remember { mutableStateOf(false) }
            var pendingSensitiveRoute by remember { mutableStateOf<PluginRoute?>(null) }
            var lockErrorMessage by remember { mutableStateOf<String?>(null) }
            var unlockCounter by remember { mutableStateOf(0) }
            var sensitiveAuthAttempt by remember { mutableStateOf(0) }

            val activePluginMeta = remember(snapshots, activeRoute) {
                snapshots.firstOrNull { it.meta.id == activeRoute?.pluginId }?.meta
            }
            val hasDeviceSecureLock = remember(securityRuntime, unlockCounter) {
                securityRuntime.appLockManager.hasDeviceSecureLockScreen()
            }
            val globalLockBlocking = appLockConfig.globalLockEnabled &&
                hasDeviceSecureLock &&
                !appLockSessionUnlocked
            val sensitiveRouteLockBlocking = remember(activePluginMeta, appLockConfig, unlockCounter) {
                activePluginMeta?.sensitive == true &&
                    securityRuntime.appLockManager.requiresPluginUnlock(
                        pluginId = activePluginMeta.id,
                        isPluginSensitive = true,
                    )
            }

            // PLAN.md Section 5.8: Dynamic FLAG_SECURE on sensitive plugins, lock screen, & Recovery/Security Center
            val shouldApplyFlagSecure = keystoreHealth is KeystoreHealthState.RecoveryMode ||
                globalLockBlocking ||
                sensitiveRouteLockBlocking ||
                pendingSensitiveRoute != null ||
                securityCenterActive ||
                activePluginMeta?.sensitive == true

            DisposableEffect(shouldApplyFlagSecure) {
                if (shouldApplyFlagSecure) {
                    window.setFlags(
                        WindowManager.LayoutParams.FLAG_SECURE,
                        WindowManager.LayoutParams.FLAG_SECURE,
                    )
                } else {
                    window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
                }
                onDispose { }
            }

            // Auto-prompt BiometricPrompt when global lock screen appears
            LaunchedEffect(globalLockBlocking) {
                if (globalLockBlocking) {
                    securityRuntime.appLockManager.promptUnlock(
                        activity = this@MainActivity,
                        title = "解锁 kira",
                        subtitle = "全局应用锁已开启，请验证指纹、人脸或锁屏密码",
                    ) { ok, msg ->
                        if (ok) {
                            securityRuntime.appLockManager.markGlobalUnlocked()
                            unlockCounter++
                            lockErrorMessage = null
                        } else {
                            lockErrorMessage = msg
                        }
                    }
                }
            }

            val routeStack = remember(activeRoute, snapshots) {
                kernelManager.router.routeStackSnapshot()
            }
            val mainTicketEntry = remember(activeRoute, snapshots, routeStack) {
                mainTicketEntryRoute(activeRoute, snapshots, routeStack)
            }
            val isMainTicketRoute = mainTicketEntry != null
            val subTicketEntry = remember(activeRoute, snapshots, routeStack) {
                subTicketEntryRoute(activeRoute, snapshots, routeStack)
            }
            val isSubTicketRoute = subTicketEntry != null
            // Late messages from a previous visit must not close or position a new visit.
            val subTicketSession = remember(activeRoute) { java.util.UUID.randomUUID().toString() }
            LaunchedEffect(activeRoute) {
                val current = activeRoute
                if (current == null || subTicketBounds?.first?.pluginId != current.pluginId || subTicketBounds?.first?.path != current.path) {
                    subTicketBounds = null
                }
            }
            val hasMatchingSubBounds = subTicketBounds?.first?.let { boundRoute ->
                boundRoute.pluginId == activeRoute?.pluginId && boundRoute.path == activeRoute?.path
            } == true
            LaunchedEffect(activeRoute, isSubTicketRoute, hasMatchingSubBounds) {
                subTicketFallback = false
                if (isSubTicketRoute && !hasMatchingSubBounds) {
                    delay(5000)
                    subTicketFallback = true
                }
            }
            val hasNativeOverlay = safeModeActive ||
                securityCenterActive ||
                subTicketFallback ||
                (activeRoute != null && !isSubTicketRoute && (!isMainTicketRoute || mainTicketBounds == null)) ||
                unavailableOverlay != null ||
                pendingSensitiveRoute != null
            // A temporary full-page fallback must not pause the WebView that needs to
            // measure the slot; once bounds arrive the real local panel takes over.
            val awaitingMainBounds = isMainTicketRoute && mainTicketBounds == null &&
                !safeModeActive && !securityCenterActive && unavailableOverlay == null && pendingSensitiveRoute == null

            // Predictive back: Recovery Mode -> App Lock -> Native overlay -> WebView sub-ticket -> OS exit
            BackHandler(
                enabled = hasNativeOverlay || hasShellOverlay || activeRoute != null || pendingSensitiveRoute != null,
            ) {
                when {
                    pendingSensitiveRoute != null -> {
                        sensitiveAuthAttempt++
                        pendingSensitiveRoute = null
                        lockErrorMessage = null
                    }
                    securityCenterActive -> {
                        securityCenterActive = false
                    }
                    safeModeActive -> {
                        safeModeActive = false
                    }
                    isSubTicketRoute && !hasNativeOverlay -> {
                        kernelManager.router.navigateBack()
                    }
                    hasShellOverlay && !hasNativeOverlay -> {
                        shellController.dispatchBackToShell()
                    }
                    unavailableOverlay != null || activeRoute != null -> {
                        kernelManager.router.navigateBack()
                    }
                    hasShellOverlay -> {
                        shellController.dispatchBackToShell()
                    }
                }
            }

            val openPluginRoute: (PluginRoute) -> Unit = { route ->
                val meta = snapshots.firstOrNull { it.meta.id == route.pluginId }?.meta
                val needsLock = meta?.sensitive == true &&
                    securityRuntime.appLockManager.requiresPluginUnlock(
                        pluginId = meta.id,
                        isPluginSensitive = true,
                    )
                if (needsLock) {
                    pendingSensitiveRoute = route
                    val attempt = ++sensitiveAuthAttempt
                    securityRuntime.appLockManager.promptUnlock(
                        activity = this@MainActivity,
                        title = "解锁敏感模块：${meta.displayName}",
                        subtitle = "首次进入敏感模块或后台超时后需验证身份",
                    ) { ok, msg ->
                        if (attempt != sensitiveAuthAttempt || pendingSensitiveRoute != route) return@promptUnlock
                        if (ok) {
                            securityRuntime.appLockManager.markPluginUnlocked(route.pluginId)
                            unlockCounter++
                            lockErrorMessage = null
                            pendingSensitiveRoute = null
                            scope.launch { kernelManager.router.navigate(route) }
                        } else {
                            lockErrorMessage = msg
                        }
                    }
                } else {
                    scope.launch { kernelManager.router.navigate(route) }
                }
            }

            CompositionLocalProvider(
                LocalKernelAssetRenderer provides securityRuntime.mediaRuntime.composeRenderer,
            ) {
                SkyTheme(darkTheme = darkTheme) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(ComposeColor(0xFF04060D))
                        .windowInsetsPadding(WindowInsets.systemBars),
                ) {
                    when {
                        // Priority 1: Keystore Recovery Mode (real failure or non-destructive drill)
                        keystoreHealth is KeystoreHealthState.RecoveryMode -> {
                            RecoveryModeScreen(
                                recoveryState = keystoreHealth as KeystoreHealthState.RecoveryMode,
                                securityRuntime = securityRuntime,
                                activity = this@MainActivity,
                                onExitDrill = {
                                    securityRuntime.envelopeKeyManager.exitNonDestructiveRecoveryDrill()
                                },
                            )
                        }

                        // Priority 2: Global App Lock Gate
                        globalLockBlocking -> {
                            AppLockGateScreen(
                                title = "kira 应用锁已保护",
                                subtitle = "请使用生物识别或锁屏密码验证身份后继续访问",
                                errorMessage = lockErrorMessage,
                                onRequestAuthenticate = {
                                    securityRuntime.appLockManager.promptUnlock(
                                        activity = this@MainActivity,
                                        title = "解锁 kira",
                                        subtitle = "验证生物识别或设备锁屏密码",
                                    ) { ok, msg ->
                                        if (ok) {
                                            securityRuntime.appLockManager.markGlobalUnlocked()
                                            unlockCounter++
                                            lockErrorMessage = null
                                        } else {
                                            lockErrorMessage = msg
                                        }
                                    }
                                },
                                onCancelOrBack = null,
                            )
                        }

                        // Priority 3: Sensitive Plugin App Lock Gate (`sensitive = true`)
                        pendingSensitiveRoute != null || sensitiveRouteLockBlocking -> {
                            val targetRoute = pendingSensitiveRoute ?: activeRoute
                            AppLockGateScreen(
                                title = "敏感插件受应用锁保护",
                                subtitle = "进入「${targetRoute?.pluginId ?: "敏感模块"}」前需验证生物识别或锁屏密码（窗口已启用 FLAG_SECURE 防截屏）",
                                errorMessage = lockErrorMessage,
                                onRequestAuthenticate = {
                                    val targetId = targetRoute?.pluginId
                                    val wasPending = pendingSensitiveRoute != null
                                    val attempt = ++sensitiveAuthAttempt
                                    securityRuntime.appLockManager.promptUnlock(
                                        activity = this@MainActivity,
                                        title = "解锁敏感模块",
                                        subtitle = "验证身份以访问敏感插件",
                                    ) { ok, msg ->
                                        if (attempt != sensitiveAuthAttempt ||
                                            (if (wasPending) pendingSensitiveRoute != targetRoute else activeRoute != targetRoute)
                                        ) return@promptUnlock
                                        if (ok) {
                                            if (targetId != null) {
                                                securityRuntime.appLockManager.markPluginUnlocked(targetId)
                                            }
                                            unlockCounter++
                                            lockErrorMessage = null
                                            val routeToOpen = pendingSensitiveRoute
                                            pendingSensitiveRoute = null
                                            if (routeToOpen != null) {
                                                scope.launch {
                                                    val res = kernelManager.router.navigate(routeToOpen)
                                                    if (res is RouteResult.TargetUnavailable) {
                                                        // Already recorded in router
                                                    }
                                                }
                                            }
                                        } else {
                                            lockErrorMessage = msg
                                        }
                                    }
                                },
                                onCancelOrBack = {
                                    sensitiveAuthAttempt++
                                    pendingSensitiveRoute = null
                                    lockErrorMessage = null
                                    if (sensitiveRouteLockBlocking) {
                                        kernelManager.router.navigateBack()
                                    }
                                },
                            )
                        }

                        else -> {
                            // Layer 1: Planetarium 90/120Hz WebView Ticket Shell
                            PlanetariumWebShell(
                                controller = shellController,
                                kernelSnapshots = snapshots,
                                renderQualityMode = renderQualityMode,
                                isOccludedByNativeOverlay = hasNativeOverlay && !awaitingMainBounds && !subTicketFallback,
                                selectedMainRoute = mainTicketEntry,
                                selectedSubRoute = if (isSubTicketRoute) activeRoute else null,
                                subTicketEntryPath = subTicketEntry?.path.orEmpty(),
                                subTicketSession = subTicketSession,
                                onSubTicketBoundsChanged = { route, session, bounds ->
                                    val current = activeRoute
                                    if (session == subTicketSession && current != null && route.pluginId == current.pluginId && route.path == current.path && isSubTicketRoute) {
                                        subTicketBounds = if (bounds != null) Triple(current, bounds, true)
                                        else subTicketBounds?.takeIf { it.first.pluginId == current.pluginId && it.first.path == current.path }
                                            ?.let { Triple(current, it.second, false) }
                                    }
                                },
                                onSubTicketClosed = { route, session ->
                                    val current = activeRoute
                                    if (session == subTicketSession && current != null && route.pluginId == current.pluginId && route.path == current.path && isSubTicketRoute) {
                                        subTicketBounds = null
                                        // A template swipe exits the entire contiguous sub-ticket
                                        // stack. Android/plugin back still pops one screen at a time.
                                        while (subTicketEntryRoute(kernelManager.router.currentRoute.value, snapshots, kernelManager.router.routeStackSnapshot()) != null) {
                                            if (!kernelManager.router.navigateBack()) break
                                        }
                                    }
                                },
                                onOverlayStateChanged = { isOpen ->
                                    hasShellOverlay = isOpen
                                },
                                onMainTicketBoundsChanged = { mainTicketBounds = it },
                                onOpenPluginRoute = openPluginRoute,
                                onRenderQualityChanged = { mode ->
                                    val normalized = PluginControlStore.normalizeRenderQualityMode(mode)
                                    renderQualityMode = normalized
                                    scope.launch(Dispatchers.IO) {
                                        securityRuntime.pluginControlStore.updateRenderQualityMode(normalized)
                                    }
                                },
                                onOpenSecurityCenter = { requestedSection ->
                                    securityCenterSection = requestedSection
                                    securityCenterActive = true
                                },
                                modifier = Modifier.fillMaxSize(),
                            )

                            // The native plugin UI is constrained to the measured, visible Web slot.
                            // Drawer/sub-ticket and full-screen overlays always take precedence.
                            val bounds = mainTicketBounds
                            if (bounds != null && shouldShowMainTicketPanel(activeRoute, snapshots, true, hasNativeOverlay, hasShellOverlay, routeStack)) {
                                BoxWithConstraints(Modifier.fillMaxSize()) {
                                    val width = maxWidth
                                    val height = maxHeight
                                    SkyTheme(darkTheme = true) {
                                        MainTicketPanel(
                                            manager = kernelManager,
                                            snapshots = snapshots,
                                            route = activeRoute,
                                            entryRoute = mainTicketEntry,
                                            modifier = Modifier
                                                .offset(x = width * bounds.left, y = height * bounds.top)
                                                .size(width * (bounds.right - bounds.left), height * (bounds.bottom - bounds.top))
                                                .clipToBounds(),
                                        )
                                    }
                                }
                            }

                            val subRoute = activeRoute
                            val subSlot = subTicketBounds?.takeIf {
                                subRoute != null && it.first.pluginId == subRoute.pluginId && it.first.path == subRoute.path && isSubTicketRoute
                            }
                            val subBounds = subSlot?.second
                            if (!hasNativeOverlay && subBounds != null && subRoute != null) {
                                BoxWithConstraints(Modifier.fillMaxSize()) {
                                    val width = maxWidth
                                    val height = maxHeight
                                    SkyTheme(darkTheme = true) {
                                        SubTicketPanel(
                                            manager = kernelManager,
                                            snapshots = snapshots,
                                            route = subRoute,
                                            modifier = Modifier
                                                // Keep the plugin composed while the Web ticket moves so an
                                                // in-progress form is not reset; move it out of hit-test range.
                                                .offset(x = if (subSlot.third) width * subBounds.left else -width * 2,
                                                    y = if (subSlot.third) height * subBounds.top else -height * 2)
                                                .size(width * (subBounds.right - subBounds.left), height * (subBounds.bottom - subBounds.top)),
                                        )
                                    }
                                }
                            }

                            // Layer 2: Native Compose Overlay
                            if (hasNativeOverlay) {
                                PluginHostOverlay(
                                    kernelManager = kernelManager,
                                    securityRuntime = securityRuntime,
                                    activity = this@MainActivity,
                                    activeRoute = activeRoute,
                                    unavailableOverlay = unavailableOverlay,
                                    safeModeActive = safeModeActive,
                                    securityCenterActive = securityCenterActive,
                                    securityCenterSection = securityCenterSection,
                                    darkTheme = darkTheme,
                                    onToggleTheme = { darkTheme = !darkTheme },
                                    onEnterSafeMode = {
                                        securityCenterActive = false
                                        safeModeActive = true
                                    },
                                    onExitSafeMode = { safeModeActive = false },
                                    onOpenSecurityCenter = {
                                        securityCenterSection = "SECURITY"
                                        securityCenterActive = true
                                    },
                                    onCloseSecurityCenter = { securityCenterActive = false },
                                    windowSizeClass = windowSizeClass,
                                    modifier = Modifier.fillMaxSize(),
                                )
                            }

                            // Layer 3: Startup Crash Diagnostic Shield Banner (if a prior cold start failed)
                            if (pendingCrashReport != null) {
                                StartupCrashDiagnosticBanner(
                                    report = pendingCrashReport!!,
                                    context = applicationContext,
                                    onEnterSafeMode = { safeModeActive = true },
                                    onDismiss = { SkyStartupCrashShield.dismissCrashReport() },
                                    modifier = Modifier.align(Alignment.TopCenter),
                                )
                            }
                        }
                    }
                }
            }
            }
        }
    }

    companion object {
        const val EXTRA_SAFE_MODE = "dev.planetarium.sky.EXTRA_SAFE_MODE"
    }
}
