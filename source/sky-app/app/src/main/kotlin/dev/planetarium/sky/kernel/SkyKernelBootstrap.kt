package dev.planetarium.sky.kernel

import android.content.Context
import android.content.pm.ApplicationInfo
import android.os.Build
import android.util.Log
import dev.planetarium.sky.capabilities.media.KernelMediaRuntime
import dev.planetarium.sky.capabilities.media.MediaPickerContractSelector
import dev.planetarium.sky.capabilities.notify.AndroidNotificationPlatformAdapter
import dev.planetarium.sky.capabilities.notify.KernelNotificationManager
import dev.planetarium.sky.capabilities.permission.AndroidSystemPermissionBridge
import dev.planetarium.sky.capabilities.permission.ForegroundPermissionRequestBus
import dev.planetarium.sky.capabilities.permission.KernelPermissionGateManager
import dev.planetarium.sky.capabilities.scheduler.AndroidSchedulerPlatformDriver
import dev.planetarium.sky.capabilities.scheduler.KernelTaskSchedulerManager
import dev.planetarium.sky.capabilities.security.AndroidKeystoreMasterKeyProvider
import dev.planetarium.sky.capabilities.security.AppLockManager
import dev.planetarium.sky.capabilities.security.EnvelopeKeyManager
import dev.planetarium.sky.capabilities.security.KeystoreHealthState
import dev.planetarium.sky.capabilities.security.LogRedactor
import dev.planetarium.sky.capabilities.security.RotatingSanitizedLogStore
import dev.planetarium.sky.capabilities.security.SensitiveClipboardManager
import dev.planetarium.sky.capabilities.storage.KernelStorageCoordinator
import dev.planetarium.sky.capabilities.storage.executePluginMigrationWithRollback
import dev.planetarium.sky.kernel.compat.DeviceProbe
import dev.planetarium.sky.kernel.compat.VendorSettingsNavigator
import dev.planetarium.sky.pluginapi.AssetService
import dev.planetarium.sky.pluginapi.AudioPlayer
import dev.planetarium.sky.pluginapi.DocumentPicker
import dev.planetarium.sky.pluginapi.MediaStore
import dev.planetarium.sky.pluginapi.Notifier
import dev.planetarium.sky.pluginapi.PermissionGate
import dev.planetarium.sky.pluginapi.PluginClipboard
import dev.planetarium.sky.pluginapi.PluginDatabase
import dev.planetarium.sky.pluginapi.PluginDeviceCapabilities
import dev.planetarium.sky.pluginapi.PluginFileShare
import dev.planetarium.sky.pluginapi.PluginIndexEntry
import dev.planetarium.sky.pluginapi.PluginKeyValueStore
import dev.planetarium.sky.pluginapi.PluginManifestMeta
import dev.planetarium.sky.pluginapi.PluginStorage
import dev.planetarium.sky.pluginapi.RawAssetReader
import dev.planetarium.sky.pluginapi.TaskResult
import dev.planetarium.sky.pluginapi.TaskScheduler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.io.File

// ==============================================================================
// 1. Host Capability Assembly Runtime (`PluginCapabilityProvider` Implementation)
// ==============================================================================

/**
 * Process-wide Security, Encrypted Storage, Backup, Crash Attribution, Scheduler, Notification,
 * & Sanitized Log Runtime assembled at the host composition root (`:app`).
 */
class SkySecurityRuntime(
    val appContext: Context,
    val logStore: RotatingSanitizedLogStore,
    val envelopeKeyManager: EnvelopeKeyManager,
    val storageCoordinator: KernelStorageCoordinator,
    val mediaRuntime: KernelMediaRuntime,
    val permissionGateManager: KernelPermissionGateManager,
    val permissionBridge: AndroidSystemPermissionBridge,
    val permissionRequestBus: ForegroundPermissionRequestBus,
    val appLockManager: AppLockManager,
    val clipboardManager: SensitiveClipboardManager,
    val pluginControlStore: PluginControlStore,
    val pipelineWireStore: PipelineWireStore,
    val crashAttributionEngine: CrashAttributionEngine,
    val schedulerManager: KernelTaskSchedulerManager,
    val notificationManager: KernelNotificationManager,
    val blockedNotificationGuidePluginFlow: StateFlow<String?>,
    private val clearBlockedNotificationPrompt: () -> Unit,
) : PluginCapabilityProvider {

    fun dismissBlockedNotificationGuide() = clearBlockedNotificationPrompt()

    override fun storageFor(meta: PluginManifestMeta): PluginStorage =
        storageCoordinator.bundleForPlugin(meta.id, meta.dataVersion).storage

    override fun kvFor(meta: PluginManifestMeta): PluginKeyValueStore =
        storageCoordinator.bundleForPlugin(meta.id, meta.dataVersion).kv

    override fun databaseFor(meta: PluginManifestMeta): PluginDatabase =
        storageCoordinator.bundleForPlugin(meta.id, meta.dataVersion).database

    override fun permissionsFor(meta: PluginManifestMeta): PermissionGate =
        permissionGateManager.gateForPlugin(meta)

    override fun clipboardFor(meta: PluginManifestMeta): PluginClipboard = clipboardManager

    override fun fileShareFor(meta: PluginManifestMeta): PluginFileShare =
        storageCoordinator.bundleForPlugin(meta.id, meta.dataVersion).fileShare

    override fun documentsFor(meta: PluginManifestMeta): DocumentPicker {
        val bundle = storageCoordinator.bundleForPlugin(meta.id, meta.dataVersion)
        return mediaRuntime.documentPickerFor(meta.id, bundle.storage, bundle.fileShare)
    }

    override fun assetsFor(meta: PluginManifestMeta): AssetService =
        mediaRuntime.assetServiceFor(meta.id)

    override fun rawAssetsFor(meta: PluginManifestMeta): RawAssetReader =
        mediaRuntime.rawAssetReaderFor(meta.id)

    override fun mediaStoreFor(meta: PluginManifestMeta): MediaStore =
        mediaRuntime.mediaStoreFor(meta.id, meta.dataVersion)

    override fun audioPlayerFor(meta: PluginManifestMeta): AudioPlayer {
        val bundle = storageCoordinator.bundleForPlugin(meta.id, meta.dataVersion)
        return mediaRuntime.audioPlayerFor(meta.id, bundle.storage)
    }

    override fun schedulerFor(meta: PluginManifestMeta): TaskScheduler =
        schedulerManager.schedulerForPlugin(meta)

    override fun notifierFor(meta: PluginManifestMeta): Notifier =
        notificationManager.notifierForPlugin(meta, permissionsFor(meta))

    override suspend fun wipePluginData(pluginId: String) {
        schedulerManager.cancelAllForPlugin(pluginId)
        notificationManager.cancelAllForPlugin(pluginId)
        storageCoordinator.wipePluginData(pluginId)
    }

    override fun deviceCapabilities(): PluginDeviceCapabilities = PluginDeviceCapabilities(
        sdkInt = Build.VERSION.SDK_INT,
        keystoreBackend = envelopeKeyManager.currentBackendLabel,
        supportsAppLockAuth = appLockManager.hasDeviceSecureLockScreen(),
        hasSecureLockScreen = appLockManager.hasDeviceSecureLockScreen(),
        supportsPartialPhotoAccess = Build.VERSION.SDK_INT >= 34,
        supportsSensitiveClipboardFlag = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU,
        supportsWebViewSnapshot = mediaRuntime.webViewPool.supportsSnapshotCapture(),
        supportsWebViewLive = mediaRuntime.webViewPool.isWebViewAvailable(),
        supportsPhotoPickerNative = MediaPickerContractSelector.isNativePhotoPickerSupported(appContext),
        supportsExactAlarm = schedulerManager.canScheduleExactAlarms(),
        areNotificationsEnabled = notificationManager.areSystemNotificationsEnabled(),
        ignoringBatteryOptimizations = VendorSettingsNavigator.isIgnoringBatteryOptimizations(appContext),
    )
}

// ==============================================================================
// 2. Host Harness Composition Root (`SkyKernelBootstrap`)
// ==============================================================================

/**
 * Cordis-style Host Composition Root wiring the pure `:kernel` engine to concrete Android
 * capability modules (`:capabilities:*`) without coupling `:kernel` to concrete implementations.
 */
object SkyKernelBootstrap {
    const val KERNEL_MILESTONE: String = "M6"

    private val backgroundScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @Volatile
    var launcherActivityClass: Class<*>? = null

    @Volatile
    var debugLeakWatcher: ((target: Any, description: String) -> Unit)? = null

    @Volatile
    private var activeManager: PluginManager? = null

    @Volatile
    private var activeSecurityRuntime: SkySecurityRuntime? = null

    @Volatile
    private var janitorScheduledOnce: Boolean = false

    fun currentOrNull(): PluginManager? = activeManager

    fun securityRuntimeOrNull(): SkySecurityRuntime? = activeSecurityRuntime

    fun initializeWithContext(
        context: Context,
        entries: List<PluginIndexEntry>,
        forceSafeMode: Boolean = false,
        forceRecreateManager: Boolean = false,
    ): Pair<PluginManager, SkySecurityRuntime> {
        synchronized(this) {
            val appCtx = context.applicationContext
            SkyStartupCrashShield.install(appCtx)
            SkyStartupCrashShield.markStage("SECURITY_VERIFY")

            val existingRuntime = activeSecurityRuntime ?: buildSecurityRuntime(appCtx).also {
                activeSecurityRuntime = it
            }
            SkyStartupCrashShield.attachCrashAttributionEngine(existingRuntime.crashAttributionEngine)
            SkyStartupCrashShield.onHealthyBootCommittedHook = {
                existingRuntime.storageCoordinator.backupManager.cleanupPreRestoreAfterHealthyBoot()
            }
            SkyStartupCrashShield.crashLogSinkHook = { level, tag, msg ->
                existingRuntime.logStore.append(level, tag, msg)
            }

            val health = existingRuntime.envelopeKeyManager.initializeAndVerify(forceRecheck = false)
            val inRecovery = health is KeystoreHealthState.RecoveryMode

            if (!inRecovery && !janitorScheduledOnce) {
                janitorScheduledOnce = true
                backgroundScope.launch {
                    val cleaned = runCatching {
                        existingRuntime.storageCoordinator.performStartupTmpCleanup()
                    }.getOrDefault(0)
                    if (cleaned > 0) {
                        existingRuntime.logStore.append(
                            "INFO",
                            "Kernel.Janitor",
                            "Cleaned $cleaned residual *.tmp file(s).",
                        )
                    }
                    runCatching {
                        existingRuntime.schedulerManager.initializeState()
                        existingRuntime.schedulerManager.restoreExactAlarmsOnBoot()
                    }
                }
            }

            val effectiveSafeOrRecovery = forceSafeMode || inRecovery || SkyStartupCrashShield.shouldAutoEnterSafeMode
            val currentMgr = activeManager
            if (!forceRecreateManager && currentMgr != null && currentMgr.safeMode == effectiveSafeOrRecovery) {
                return currentMgr to existingRuntime
            }

            if (currentMgr != null) {
                backgroundScope.launch(Dispatchers.Default) {
                    runCatching { currentMgr.deactivateAllPlugins() }
                }
            }

            SkyStartupCrashShield.markStage("KERNEL_BOOTSTRAP")
            val persistedControl = existingRuntime.pluginControlStore.loadAndInitializeDefaults(entries)
            val storedVersions = if (inRecovery) {
                emptyMap()
            } else {
                existingRuntime.storageCoordinator.dataVersionStore.readVersionMap()
            }

            var latestReasons: Map<String, String> = persistedControl.quarantineReasons
            var latestUninstalled: Set<String> = persistedControl.uninstalledIds
            val bootSession = System.currentTimeMillis()

            val manager = PluginManager(
                entries = entries,
                safeMode = effectiveSafeOrRecovery,
                initialDisabledIds = persistedControl.disabledIds,
                initialUninstalledIds = persistedControl.uninstalledIds,
                initialInitializedIds = persistedControl.initializedPluginIds,
                initialQuarantinedIds = persistedControl.quarantinedIds,
                initialQuarantineReasons = persistedControl.quarantineReasons,
                storedDataVersions = storedVersions,
                capabilityProvider = existingRuntime,
                pipelineWireStore = existingRuntime.pipelineWireStore,
                logRedactor = LogRedactor::redact,
                onQuarantineReasonsChanged = { reasons ->
                    latestReasons = reasons
                },
                onUninstalledIdsChanged = { uninstalled ->
                    latestUninstalled = uninstalled
                },
                onControlStateChanged = { disabled, quarantined ->
                    existingRuntime.pluginControlStore.save(
                        disabledIds = disabled,
                        quarantinedIds = quarantined,
                        quarantineReasons = latestReasons,
                        uninstalledIds = latestUninstalled,
                    )
                },
                onPluginCoroutineException = { pid, throwable ->
                    existingRuntime.crashAttributionEngine.recordCrashAndEvaluateQuarantine(
                        throwable = throwable,
                        origin = "PLUGIN_COROUTINE",
                        bootSessionId = bootSession,
                        explicitPluginId = pid,
                        isStartupWindow = false,
                    )
                },
                onFirstVersionInitialized = { pid, ver ->
                    existingRuntime.storageCoordinator.dataVersionStore.recordVersion(
                        pluginId = pid,
                        newVersion = ver,
                    )
                },
                pluginMigrationExecutor = { plugin, fromVer, toVer, pluginCtx ->
                    executePluginMigrationWithRollback(
                        pluginId = plugin.manifest.id,
                        fromVer = fromVer,
                        toVer = toVer,
                        context = pluginCtx,
                        backupManager = existingRuntime.storageCoordinator.backupManager,
                        dataVersionStore = existingRuntime.storageCoordinator.dataVersionStore,
                        closePluginHandles = { id -> existingRuntime.storageCoordinator.closePluginBundle(id) },
                        plugin = plugin,
                    )
                },
                onPluginDeactivatedCleanup = { pid ->
                    existingRuntime.schedulerManager.onPluginDeactivated(pid)
                },
                onPluginHardStoppedCleanup = { pid ->
                    existingRuntime.schedulerManager.cancelAllForPlugin(pid)
                    existingRuntime.notificationManager.cancelAllForPlugin(pid)
                },
                deactivatedObjectLeakWatcher = { target, desc ->
                    debugLeakWatcher?.invoke(target, desc)
                },
                logSink = { level, tag, message ->
                    existingRuntime.logStore.append(level, tag, message)
                },
                enableVariableServiceInput = false,
            )
            manager.bootstrap()
            activeManager = manager
            return manager to existingRuntime
        }
    }

    fun onTrimMemory(level: Int) {
        val sec = activeSecurityRuntime
        val mgr = activeManager
        if (level >= 10) {
            runCatching { sec?.mediaRuntime?.onTrimMemory() }
        }
        if (mgr != null) {
            backgroundScope.launch(Dispatchers.Default) {
                runCatching { mgr.onTrimMemory(level) }
            }
        }
    }

    private fun buildSecurityRuntime(appCtx: Context): SkySecurityRuntime {
        val isDebuggable = (appCtx.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0
        val logStore = RotatingSanitizedLogStore(
            logDir = File(appCtx.filesDir, "logs"),
            isDebugBuild = isDebuggable,
            platformSink = { level, tag, scrubbed ->
                runCatching {
                    when (level) {
                        "ERROR" -> Log.e(tag, scrubbed)
                        "WARN" -> Log.w(tag, scrubbed)
                        "INFO" -> Log.i(tag, scrubbed)
                        else -> if (isDebuggable) Log.d(tag, scrubbed)
                    }
                }
            },
        )

        val pluginControlStore = PluginControlStore(
            stateFile = File(appCtx.filesDir, "kernel/plugin_control_state.json"),
        )
        val pipelineWireStore = PipelineWireStore(
            wireFile = File(appCtx.filesDir, "kernel/pipeline_wires.json"),
        )
        val crashAttributionEngine = CrashAttributionEngine(
            filesDir = appCtx.filesDir,
            controlStore = pluginControlStore,
        )

        val envelopeKeyManager = EnvelopeKeyManager(
            filesDir = appCtx.filesDir,
            masterKeyProvider = AndroidKeystoreMasterKeyProvider(appCtx),
            deviceSummaryProvider = {
                runCatching {
                    val p = DeviceProbe.collect(appCtx)
                    "${p.vendorAndModel} / ${p.systemVersion} / API ${p.sdkInt} / WebView ${p.webViewPackageAndVersion}"
                }.getOrDefault("Android API ${Build.VERSION.SDK_INT}")
            },
            onRecoveryLogged = { msg ->
                logStore.append("ERROR", "Kernel.Recovery", msg)
            },
        )
        envelopeKeyManager.initializeAndVerify(forceRecheck = false)

        val storageCoordinator = KernelStorageCoordinator(
            appContext = appCtx,
            filesDir = appCtx.filesDir,
            cacheDir = appCtx.cacheDir,
            envelopeKeyManager = envelopeKeyManager,
        )

        val mediaRuntime = KernelMediaRuntime(
            appContext = appCtx,
            filesDir = appCtx.filesDir,
            cacheDir = appCtx.cacheDir,
            databaseProvider = { pid, schemaVer ->
                storageCoordinator.bundleForPlugin(pid, schemaVer).database
            },
            streamingAeadProvider = { pid ->
                envelopeKeyManager.pluginStreamingAead(pid)
            },
            kernelAudioSettingsAeadProvider = {
                if (envelopeKeyManager.isInRecoveryMode) null
                else runCatching { envelopeKeyManager.kernelInternalAead("audio_settings") }.getOrNull()
            },
        ).apply {
            audioEngineHub.blobStreamOpener = { token ->
                activeManager?.scopedBlobBroker?.openStream(token)
            }
        }

        val permBus = ForegroundPermissionRequestBus()
        val permBridge = AndroidSystemPermissionBridge(appCtx).apply {
            promptLauncher = { perms -> permBus.request(perms) }
        }
        val permissionGateManager = KernelPermissionGateManager(
            ledgerFile = File(appCtx.filesDir, "security/permission_ledger.enc"),
            aeadProvider = {
                if (envelopeKeyManager.isInRecoveryMode) null
                else runCatching { envelopeKeyManager.kernelInternalAead("permissions") }.getOrNull()
            },
            osBridge = permBridge,
            onSecurityWarning = { warn ->
                logStore.append("WARN", "Kernel.PermissionGate", warn)
            },
        )

        val appLockManager = AppLockManager(
            appContext = appCtx,
            configFile = File(appCtx.filesDir, "security/applock_config.enc"),
            aeadProvider = {
                if (envelopeKeyManager.isInRecoveryMode) null
                else runCatching { envelopeKeyManager.kernelInternalAead("applock") }.getOrNull()
            },
        )

        val clipboardScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val clipboardManager = SensitiveClipboardManager(
            appContext = appCtx,
            scope = clipboardScope,
        )

        val blockedNotifyGuideFlow = MutableStateFlow<String?>(null)
        val notificationManager = KernelNotificationManager(
            platform = AndroidNotificationPlatformAdapter(
                appContext = appCtx,
                launcherActivityProvider = { launcherActivityClass },
            ),
            onSystemNotificationBlockedFirstTime = { pid ->
                blockedNotifyGuideFlow.value = pid
                logStore.append(
                    "WARN",
                    "Kernel.Notify",
                    "System notifications disabled on first send by '$pid'; surfaced settings guide.",
                )
            },
        )

        val schedulerAeadBytes = "sky_scheduler_state_v1".encodeToByteArray()
        val schedulerManager = KernelTaskSchedulerManager(
            stateFile = File(appCtx.filesDir, "scheduler/scheduler_ledger.enc"),
            driver = AndroidSchedulerPlatformDriver(appCtx),
            encryptBytes = { plain ->
                if (envelopeKeyManager.isInRecoveryMode) plain
                else envelopeKeyManager.kernelInternalAead("scheduler").encrypt(plain, schedulerAeadBytes)
            },
            decryptBytes = { cipher ->
                if (envelopeKeyManager.isInRecoveryMode) cipher
                else envelopeKeyManager.kernelInternalAead("scheduler").decrypt(cipher, schedulerAeadBytes)
            },
            isPluginEligibleToRun = { pid ->
                activeManager?.isPluginEligibleForBackground(pid) ?: false
            },
            taskExecutor = { pid, _, taskType, _, _, params, execCtx ->
                val mgr = activeManager
                if (mgr == null) TaskResult.RETRY
                else mgr.executePluginBackgroundTask(pid, taskType, execCtx, params)
            },
            onSelfTestMilestone = { state, finishedBoth ->
                if (finishedBoth) {
                    notificationManager.postSystemDiagnosticNotice(
                        notificationId = 5001,
                        title = "后台定时测试已完成",
                        body = state.formatReportNote(),
                    )
                }
            },
            logSink = { level, tag, message ->
                logStore.append(level, tag, message)
            },
        )
        KernelTaskSchedulerManager.processInstance = schedulerManager
        KernelTaskSchedulerManager.bootEnsureInitializedHook = {
            activeSecurityRuntime?.schedulerManager
        }

        logStore.append(
            "INFO",
            "Kernel.Bootstrap",
            "kira Microkernel Runtime initialized (keystoreBackend=${envelopeKeyManager.currentBackendLabel}).",
        )

        return SkySecurityRuntime(
            appContext = appCtx,
            logStore = logStore,
            envelopeKeyManager = envelopeKeyManager,
            storageCoordinator = storageCoordinator,
            mediaRuntime = mediaRuntime,
            permissionGateManager = permissionGateManager,
            permissionBridge = permBridge,
            permissionRequestBus = permBus,
            appLockManager = appLockManager,
            clipboardManager = clipboardManager,
            pluginControlStore = pluginControlStore,
            pipelineWireStore = pipelineWireStore,
            crashAttributionEngine = crashAttributionEngine,
            schedulerManager = schedulerManager,
            notificationManager = notificationManager,
            blockedNotificationGuidePluginFlow = blockedNotifyGuideFlow.asStateFlow(),
            clearBlockedNotificationPrompt = { blockedNotifyGuideFlow.value = null },
        )
    }
}
