package dev.planetarium.sky.kernel

import androidx.compose.runtime.Composable
import dev.planetarium.sky.capabilities.security.LogRedactor
import dev.planetarium.sky.pluginapi.AssetService
import dev.planetarium.sky.pluginapi.AudioPlayer
import dev.planetarium.sky.pluginapi.DiagnosticEvent
import dev.planetarium.sky.pluginapi.DiagnosticSeverity
import dev.planetarium.sky.pluginapi.DiagnosticSourceModule
import dev.planetarium.sky.pluginapi.DocumentPicker
import dev.planetarium.sky.pluginapi.EventBus
import dev.planetarium.sky.pluginapi.HomeEntrySpec
import dev.planetarium.sky.pluginapi.InputPortSpec
import dev.planetarium.sky.pluginapi.MediaStore
import dev.planetarium.sky.pluginapi.Notifier
import dev.planetarium.sky.pluginapi.OutputPortSpec
import dev.planetarium.sky.pluginapi.PermissionGate
import dev.planetarium.sky.pluginapi.Plugin
import dev.planetarium.sky.pluginapi.PluginBackgroundTaskHandler
import dev.planetarium.sky.pluginapi.PluginClipboard
import dev.planetarium.sky.pluginapi.PluginContext
import dev.planetarium.sky.pluginapi.PluginDatabase
import dev.planetarium.sky.pluginapi.PluginDeviceCapabilities
import dev.planetarium.sky.pluginapi.PluginEvent
import dev.planetarium.sky.pluginapi.PluginFileShare
import dev.planetarium.sky.pluginapi.PluginHttp
import dev.planetarium.sky.pluginapi.PluginIndexEntry
import dev.planetarium.sky.pluginapi.PluginKeyValueStore
import dev.planetarium.sky.pluginapi.PluginLogger
import dev.planetarium.sky.pluginapi.StructuredDiagnosticLogger
import dev.planetarium.sky.pluginapi.PluginManifestMeta
import dev.planetarium.sky.pluginapi.PluginPipeEndpoint
import dev.planetarium.sky.pluginapi.PluginPortHandler
import dev.planetarium.sky.pluginapi.PluginRegistry
import dev.planetarium.sky.pluginapi.PluginRoute
import dev.planetarium.sky.pluginapi.PluginScreenContext
import dev.planetarium.sky.pluginapi.PluginState
import dev.planetarium.sky.pluginapi.PluginStorage
import dev.planetarium.sky.pluginapi.RawAssetReader
import dev.planetarium.sky.pluginapi.RouteResult
import dev.planetarium.sky.pluginapi.TaskExecutionContext
import dev.planetarium.sky.pluginapi.TaskResult
import dev.planetarium.sky.pluginapi.TaskScheduler
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.reflect.KClass

// ==============================================================================
// 1. Public Runtime Snapshot Model
// ==============================================================================

data class PluginRuntimeSnapshot(
    val meta: PluginManifestMeta,
    val state: PluginState,
    val homeEntries: List<HomeEntrySpec>,
    val registeredRoutes: Set<String>,
    val outputPorts: List<OutputPortSpec> = emptyList(),
    val inputPorts: List<InputPortSpec> = emptyList(),
    val registerDurationMs: Double,
    val slowRegisterWarning: Boolean,
    val lastActivateDurationMs: Double = 0.0,
    val lastDeactivateDurationMs: Double = 0.0,
    val lastMigrationDurationMs: Double = 0.0,
    val lastError: String? = null,
    val isStopping: Boolean = false,
    val stopFailed: Boolean = false,
)

// ==============================================================================
// 2. Microkernel Plugin Lifecycle, Pipeline, & Resource Manager
// ==============================================================================

/**
 * Core microkernel coordinator (`PLAN.md` Sections 4.1, 5, & 8; DeepSeek Harness openness model):
 *
 * 1. **Cold-start laziness**: Invokes ONLY `register(...)` (`< 5ms` budget), NEVER `activate(...)`.
 * 2. **Safe Mode isolation**: Inspects ONLY static [PluginIndexEntry.meta] without instantiating plugins.
 * 3. **Default vs Optional + Uninstallable**: Built-in default plugins (`defaultEnabled = true`) start enabled,
 *    optional plugins (`defaultEnabled = false`) start disabled, and ANY plugin can be uninstalled/reinstalled.
 * 4. **Zero-Coupling User Pipelines**: Standalone modules interact via [pipelineBroker] ONLY when the user
 *    explicitly creates a [dev.planetarium.sky.pluginapi.PipelineWire].
 * 5. **Zero-Leak Deactivation**: Cancels `SupervisorJob`, closes open handles via [resourceLedger], clears
 *    closures (`screens`, `taskHandlers`, `inputPortHandlers`), and drops the [Plugin] reference for GC.
 */
class PluginManager(
    private val entries: List<PluginIndexEntry>,
    val safeMode: Boolean = false,
    initialDisabledIds: Set<String> = emptySet(),
    initialUninstalledIds: Set<String> = emptySet(),
    initialInitializedIds: Set<String>? = null,
    initialQuarantinedIds: Set<String> = emptySet(),
    initialQuarantineReasons: Map<String, String> = emptyMap(),
    storedDataVersions: Map<String, Int> = emptyMap(),
    private val capabilityProvider: PluginCapabilityProvider = InMemoryTestCapabilityProvider(),
    pipelineWireStore: PipelineWireStore = PipelineWireStore(),
    private val registerBudgetMs: Double = 5.0,
    val idleDeactivateTimeoutMs: Long = DEFAULT_IDLE_DEACTIVATE_MS,
    private val stopWaitTimeoutMs: Long = 2_000L,
    private val pluginDispatcher: CoroutineDispatcher = Dispatchers.Default,
    private val nanoClock: () -> Long = System::nanoTime,
    private val logRedactor: (String) -> String = LogRedactor::redact,
    private val onControlStateChanged: (disabledIds: Set<String>, quarantinedIds: Set<String>) -> Unit = { _, _ -> },
    private val onUninstalledIdsChanged: (Set<String>) -> Unit = {},
    private val onQuarantineReasonsChanged: (Map<String, String>) -> Unit = {},
    private val onPluginCoroutineException: (pluginId: String, throwable: Throwable) -> CrashAttributionOutcome? = { _, _ -> null },
    private val onFirstVersionInitialized: (pluginId: String, version: Int) -> Unit = { _, _ -> },
    private val migrationCoordinator: (suspend (pluginId: String, fromVer: Int, toVer: Int, context: PluginContext) -> Unit)? = null,
    private val pluginMigrationExecutor: (suspend (plugin: Plugin, fromVer: Int, toVer: Int, context: PluginContext) -> Unit)? = null,
    private val onPluginDeactivatedCleanup: suspend (pluginId: String) -> Unit = {},
    private val onPluginHardStoppedCleanup: suspend (pluginId: String) -> Unit = {},
    private val deactivatedObjectLeakWatcher: (target: Any, description: String) -> Unit = { _, _ -> },
    private val logSink: (level: String, tag: String, message: String) -> Unit = { _, _, _ -> },
    val enableVariableServiceInput: Boolean = true,
) {
    companion object {
        const val DEFAULT_IDLE_DEACTIVATE_MS: Long = 5L * 60L * 1000L
    }

    private class ManagedPluginRecord(
        val entry: PluginIndexEntry,
        @Volatile var state: PluginState,
    ) {
        var instance: Plugin? = null
        // Pure metadata sets/lists (hold zero closures so INACTIVE state retains zero Plugin references)
        val homeEntries = mutableListOf<HomeEntrySpec>()
        val registeredRoutePaths = linkedSetOf<String>()
        val outputPortSpecs = linkedMapOf<String, OutputPortSpec>()
        val inputPortSpecs = linkedMapOf<String, InputPortSpec>()
        val subscribedEvents = linkedSetOf<KClass<out PluginEvent>>()
        // Closure-bearing maps cleared on every deactivation/uninstall/quarantine
        val screens = linkedMapOf<String, @Composable (PluginScreenContext) -> Unit>()
        val taskHandlers = linkedMapOf<String, PluginBackgroundTaskHandler>()
        val inputPortHandlers = linkedMapOf<String, PluginPortHandler>()

        var registerDurationMs: Double = 0.0
        var lastActivateDurationMs: Double = 0.0
        var lastDeactivateDurationMs: Double = 0.0
        var lastMigrationDurationMs: Double = 0.0
        var slowWarning: Boolean = false
        var activeSupervisorJob: Job? = null
        var activeContext: PluginContext? = null
        var lastError: String? = null
        @Volatile var stopping: Boolean = false
        @Volatile var stopFailed: Boolean = false
        val stopGuard = Any()
        var pendingStopCount: Int = 0
        val criticalStopsQueued = mutableSetOf<String>()
        val mutex = Mutex()
    }

    val resourceLedger: PluginResourceLedger = PluginResourceLedger(logSink = logSink)

    private val kernelScope = CoroutineScope(SupervisorJob() + pluginDispatcher)
    private val variableWakeGuard = Any()
    private var variableWakeTask: Deferred<Boolean>? = null
    private val records = linkedMapOf<String, ManagedPluginRecord>()
    private val uninstalledIds = ConcurrentHashMap.newKeySet<String>().apply { addAll(initialUninstalledIds) }
    private val disabledIds = ConcurrentHashMap.newKeySet<String>().apply {
        addAll(initialDisabledIds)
        for (entry in entries) {
            val id = entry.meta.id
            val alreadyInitialized = initialInitializedIds != null && id in initialInitializedIds
            if (!alreadyInitialized && !entry.meta.defaultEnabled && id !in initialUninstalledIds) {
                add(id)
            }
        }
    }
    private val quarantinedIds = ConcurrentHashMap.newKeySet<String>().apply { addAll(initialQuarantinedIds) }
    private val quarantineReasons = ConcurrentHashMap(initialQuarantineReasons)
    private val persistedVersions = storedDataVersions.toMutableMap()
    private val pendingIdleTimers = ConcurrentHashMap<String, Job>()

    private var _instantiatedPluginCount: Int = 0
    val instantiatedPluginCount: Int get() = _instantiatedPluginCount

    val slowRegistrationWarnings: MutableList<String> = CopyOnWriteArrayList()

    val eventBus: KernelEventBus = KernelEventBus { publishedEvent ->
        if (!safeMode) {
            wakeSubscribersIfNeeded(publishedEvent)
        }
    }

    val serviceLocator: KernelServiceLocator = KernelServiceLocator(
        ownerStateProvider = { pluginId ->
            records[pluginId]?.let { if (it.stopping) PluginState.DATA_LOCKED else it.state }
        },
        variableInputEnabled = enableVariableServiceInput,
    )

    val scopedBlobBroker: KernelScopedBlobBroker = KernelScopedBlobBroker(
        isOwnerEligible = { pluginId -> isPluginEligibleForBackground(pluginId) },
        resolveOwnerStorage = { pluginId ->
            records[pluginId]?.entry?.meta?.let { capabilityProvider.storageFor(it) }
        },
    )

    val pipelineBroker: KernelPipelineBroker = KernelPipelineBroker(
        wireStore = pipelineWireStore,
        isTargetEligible = { pluginId -> isPluginEligibleForBackground(pluginId) },
        ensureTargetActivated = { pluginId ->
            if (activatePlugin(pluginId)) {
                if (router.currentRoute.value?.pluginId != pluginId) {
                    scheduleIdleDeactivation(pluginId)
                }
                records[pluginId]?.activeContext
            } else {
                null
            }
        },
        resolveInputHandler = { pluginId, portId ->
            val rec = records[pluginId]
            val spec = rec?.inputPortSpecs?.get(portId)
            val handler = rec?.inputPortHandlers?.get(portId)
            if (spec != null && handler != null) spec to handler else null
        },
        resolveOutputSpec = { pluginId, portId ->
            records[pluginId]?.outputPortSpecs?.get(portId)
        },
        listDefaultSystemSinks = { protocolId ->
            records.values
                .filter { isPluginEligibleForBackground(it.entry.meta.id) }
                .flatMap { rec ->
                    rec.inputPortSpecs.values
                        .filter { it.isDefaultSystemSink && it.protocolId == protocolId }
                        .map { spec -> rec.entry.meta.id to spec }
                }
        },
        onTargetException = { pluginId, throwable ->
            val outcome = onPluginCoroutineException(pluginId, throwable)
            if (outcome?.newlyQuarantinedPluginId == pluginId) {
                quarantinePlugin(
                    pluginId,
                    outcome.quarantineReason ?: "管道输入处理多次未捕获异常 (${throwable.javaClass.simpleName})",
                )
            }
        },
        logRedactor = logRedactor,
        logSink = logSink,
    )

    val router: PluginRouter = PluginRouter(
        stateResolver = { pluginId -> records[pluginId]?.state },
        isStoppingResolver = { pluginId -> records[pluginId]?.stopping == true },
        hasScreenResolver = { pluginId, path ->
            records[pluginId]?.registeredRoutePaths?.contains(path) == true
        },
        onRouteActivated = { route ->
            kernelScope.launch {
                activatePlugin(route.pluginId)
            }
        },
    )

    private val _snapshots = MutableStateFlow<List<PluginRuntimeSnapshot>>(emptyList())
    val snapshots: StateFlow<List<PluginRuntimeSnapshot>> = _snapshots.asStateFlow()
    private val pipelineConfiguration = KernelPipelineConfiguration(pipelineBroker) { snapshots.value }

    init {
        kernelScope.launch {
            var previousPluginId: String? = null
            router.currentRoute.collect { route ->
                val nextPluginId = route?.pluginId
                if (nextPluginId != null) {
                    cancelIdleTimer(nextPluginId)
                }
                val exited = previousPluginId
                if (exited != null && exited != nextPluginId) {
                    scheduleIdleDeactivation(exited)
                }
                previousPluginId = nextPluginId
            }
        }
    }

    // ==========================================================================
    // 3. Lifecycle & Installation Operations
    // ==========================================================================

    fun bootstrap() {
        check(records.values.none { it.activeContext != null || it.stopping || it.stopFailed }) {
            "Cannot bootstrap while a plugin session is active or stopping"
        }
        for (job in pendingIdleTimers.values) {
            job.cancel()
        }
        pendingIdleTimers.clear()
        records.clear()
        slowRegistrationWarnings.clear()
        _instantiatedPluginCount = 0

        for (entry in entries) {
            val id = entry.meta.id
            val storedVer = persistedVersions[id]
            val initialState = when {
                id in uninstalledIds -> PluginState.UNINSTALLED
                id in quarantinedIds -> PluginState.QUARANTINED
                id in disabledIds -> PluginState.DISABLED
                storedVer != null && storedVer > entry.meta.dataVersion -> PluginState.DATA_LOCKED
                else -> PluginState.REGISTERED
            }

            val record = ManagedPluginRecord(entry = entry, state = initialState)
            when (initialState) {
                PluginState.QUARANTINED -> {
                    record.lastError = quarantineReasons[id] ?: "插件已被内核自动隔离，请排查异常后手动解除隔离"
                }
                PluginState.DATA_LOCKED -> {
                    record.lastError = "检测到降级：本地数据版本 v$storedVer 高于代码版本 v${entry.meta.dataVersion}，已锁定保护数据"
                }
                else -> Unit
            }
            records[id] = record

            if (safeMode ||
                initialState == PluginState.DISABLED ||
                initialState == PluginState.UNINSTALLED ||
                initialState == PluginState.QUARANTINED ||
                initialState == PluginState.DATA_LOCKED
            ) {
                continue
            }

            registerSinglePluginRecord(record)
        }

        publishSnapshots()
    }

    suspend fun activatePlugin(pluginId: String): Boolean {
        if (safeMode) return false
        val record = records[pluginId] ?: return false
        if (record.stopping || record.stopFailed) return false

        return record.mutex.withLock {
            if (record.stopping || record.stopFailed) return@withLock false
            when (record.state) {
                PluginState.ACTIVE -> true
                PluginState.DISABLED,
                PluginState.UNINSTALLED,
                PluginState.QUARANTINED,
                PluginState.DATA_LOCKED -> false
                PluginState.REGISTERED,
                PluginState.INACTIVE -> {
                    val plugin = record.instance ?: runCatching {
                        record.entry.factory().also { created ->
                            _instantiatedPluginCount += 1
                            populateRegistrationIntoRecord(
                                plugin = created,
                                record = record,
                                collectHomeEntries = record.homeEntries.isEmpty(),
                            )
                            record.instance = created
                        }
                    }.getOrElse { err ->
                        record.state = PluginState.QUARANTINED
                        record.lastError = "Instantiation failed: ${logRedactor(err.message.orEmpty())}"
                        quarantinedIds += pluginId
                        notifyControlStateChanged()
                        publishSnapshots()
                        return@withLock false
                    }

                    val supervisor = SupervisorJob()
                    resourceLedger.attachSupervisorJob(pluginId, supervisor)
                    val coroutineHandler = CoroutineExceptionHandler { _, throwable ->
                        val scrubbed = logRedactor(throwable.message ?: throwable.javaClass.simpleName)
                        logSink("ERROR", "Kernel.CoroutineShield", "Uncaught coroutine error in '$pluginId': $scrubbed")
                        val outcome = onPluginCoroutineException(pluginId, throwable)
                        if (outcome?.newlyQuarantinedPluginId == pluginId) {
                            kernelScope.launch {
                                quarantinePlugin(
                                    pluginId,
                                    outcome.quarantineReason ?: "后台协程多次未捕获异常 (${throwable.javaClass.simpleName})",
                                )
                            }
                        }
                    }
                    val scope = CoroutineScope(supervisor + pluginDispatcher + coroutineHandler)
                    val ctx = createPluginContext(record.entry.meta, scope)

                    try {
                        val targetVer = record.entry.meta.dataVersion
                        val storedVer = persistedVersions[pluginId]
                        if (storedVer != null && storedVer > targetVer) {
                            scope.cancel("Plugin dataVersion downgrade locked")
                            serviceLocator.closeVariableSessionsAndDrain(pluginId)
                            resourceLedger.releaseAllForPlugin(pluginId)
                            record.state = PluginState.DATA_LOCKED
                            record.lastError = "检测到降级：本地数据版本 v$storedVer 高于代码版本 v$targetVer"
                            publishSnapshots()
                            return@withLock false
                        }
                        if (storedVer != null && storedVer < targetVer) {
                            val migStartNs = nanoClock()
                            when {
                                pluginMigrationExecutor != null ->
                                    pluginMigrationExecutor.invoke(plugin, storedVer, targetVer, ctx)
                                migrationCoordinator != null ->
                                    migrationCoordinator.invoke(pluginId, storedVer, targetVer, ctx)
                                else ->
                                    plugin.migrateData(storedVer, targetVer, ctx)
                            }
                            record.lastMigrationDurationMs = (nanoClock() - migStartNs) / 1_000_000.0
                            persistedVersions[pluginId] = targetVer
                        }

                        val actStartNs = nanoClock()
                        plugin.activate(ctx)
                        record.lastActivateDurationMs = (nanoClock() - actStartNs) / 1_000_000.0
                        if (storedVer == null) {
                            persistedVersions[pluginId] = targetVer
                            runCatching { onFirstVersionInitialized(pluginId, targetVer) }
                        }
                        record.activeSupervisorJob = supervisor
                        record.activeContext = ctx
                        record.state = PluginState.ACTIVE
                        record.lastError = null
                        publishSnapshots()
                        true
                    } catch (t: Throwable) {
                        scope.cancel("Plugin activate()/migration failed")
                        serviceLocator.closeVariableSessionsAndDrain(pluginId)
                        resourceLedger.releaseAllForPlugin(pluginId)
                        serviceLocator.unregisterAllOwnedBy(pluginId)
                        clearClosuresAndInstanceLocked(record)
                        record.activeSupervisorJob = null
                        record.activeContext = null
                        record.state = PluginState.QUARANTINED
                        val reasonMsg = logRedactor(t.message ?: t.javaClass.simpleName)
                        record.lastError = reasonMsg
                        quarantinedIds += pluginId
                        quarantineReasons[pluginId] = reasonMsg
                        notifyControlStateChanged()
                        router.evictRoutesForPlugin(pluginId)
                        runCatching { onPluginHardStoppedCleanup(pluginId) }
                        logSink("ERROR", "Kernel.PluginManager", "Quarantined '$pluginId' on activate/migrate: $reasonMsg")
                        publishSnapshots()
                        false
                    }
                }
            }
        }
    }

    /**
     * A slow stop continues in kernelScope after the caller's bounded wait expires. During that
     * period the session remains isolated and no replacement may start. False means not yet
     * completed (or unavailable), never that a pending stop was rolled back.
     */
    private suspend fun <T : Any> runStopOperation(
        record: ManagedPluginRecord,
        pending: T,
        criticalKey: String? = null,
        operation: suspend () -> T,
    ): T {
        val id = record.entry.meta.id
        serviceLocator.requireOutsideVariableInvocation(id)
        synchronized(record.stopGuard) {
            if (record.stopFailed || (criticalKey != null && criticalKey in record.criticalStopsQueued) ||
                (criticalKey == null && record.pendingStopCount >= 16)) return pending
            if (criticalKey != null) record.criticalStopsQueued.add(criticalKey)
            record.pendingStopCount++
            record.stopping = true
        }
        router.evictRoutesForPlugin(id)
        publishSnapshots()
        val task = kernelScope.async(start = CoroutineStart.UNDISPATCHED) {
            try {
                record.mutex.withLock {
                    if (record.stopFailed) return@withLock pending
                    try {
                        operation()
                    } catch (failure: Throwable) {
                        // Keep the lock while marking the unknown resource state: no queued
                        // operation may clear it or start a replacement.
                        record.stopFailed = true
                        record.state = PluginState.DATA_LOCKED
                        record.lastError = "停止失败，需重启应用后检查插件状态"
                        logSink("ERROR", "Kernel.PluginManager", "Stop failed for '$id': ${logRedactor(failure.message.orEmpty())}")
                        throw failure
                    }
                }
            } finally {
                synchronized(record.stopGuard) {
                    record.pendingStopCount--
                    if (criticalKey != null) record.criticalStopsQueued.remove(criticalKey)
                    record.stopping = record.pendingStopCount != 0
                }
                publishSnapshots()
            }
        }
        return withTimeoutOrNull(stopWaitTimeoutMs) { task.await() } ?: pending
    }

    suspend fun deactivatePlugin(pluginId: String): Boolean {
        cancelIdleTimer(pluginId)
        val record = records[pluginId] ?: return false
        return runStopOperation(record, false) {
            if (record.state != PluginState.ACTIVE) return@runStopOperation false
            teardownActiveLocked(record)
            record.state = PluginState.INACTIVE
            publishSnapshots()
            true
        }
    }

    suspend fun deactivateAllPlugins() {
        for (id in records.keys.toList()) {
            deactivatePlugin(id)
        }
    }

    suspend fun setPluginEnabled(pluginId: String, enabled: Boolean) {
        cancelIdleTimer(pluginId)
        val record = records[pluginId] ?: return
        if (!enabled) {
            runStopOperation(record, Unit) {
                if (record.state != PluginState.UNINSTALLED) {
                    val priorState = record.state
                    disabledIds += pluginId
                    // Persist the intent even if an in-flight operation takes a long time to drain.
                    notifyControlStateChanged()
                    hardStopPluginLocked(record)
                    record.state = when (priorState) {
                        PluginState.QUARANTINED -> PluginState.QUARANTINED
                        PluginState.DATA_LOCKED -> PluginState.DATA_LOCKED
                        else -> PluginState.DISABLED
                    }
                    publishSnapshots()
                }
            }
            return
        }
        if (record.stopping || record.stopFailed) return
        record.mutex.withLock {
            if (record.stopping || record.stopFailed || record.state == PluginState.UNINSTALLED ||
                record.state == PluginState.DATA_LOCKED) return@withLock
            // Enabling an already active plugin must not create a second live session.
            if (record.state == PluginState.ACTIVE) return@withLock
            disabledIds -= pluginId
            quarantinedIds -= pluginId
            quarantineReasons.remove(pluginId)
            record.lastError = null
            record.state = if (record.instance != null) PluginState.INACTIVE else PluginState.REGISTERED
            if (!safeMode && record.instance == null && record.registeredRoutePaths.isEmpty()) {
                ensurePluginRegisteredLocked(record)
            }
            notifyControlStateChanged()
            publishSnapshots()
        }
    }

    /**
     * Uninstalls any plugin (including built-in default plugins), detaching its shell entries,
     * routes, background tasks, and active resources. Optionally wipes its private encrypted storage.
     * `false` can mean the operation is still pending; consult [snapshots] / `isStopping` rather
     * than assuming that a timed-out request was cancelled. A pending wipe happens only after drain.
     */
    suspend fun uninstallPlugin(
        pluginId: String,
        wipeData: Boolean = false,
    ): Boolean {
        cancelIdleTimer(pluginId)
        val record = records[pluginId] ?: return false
        return runStopOperation(record, false) {
            if (record.state == PluginState.UNINSTALLED) return@runStopOperation false
            hardStopPluginLocked(record)
            record.homeEntries.clear()
            record.registeredRoutePaths.clear()
            record.outputPortSpecs.clear()
            record.inputPortSpecs.clear()
            record.subscribedEvents.clear()
            record.lastError = null

            uninstalledIds += pluginId
            disabledIds -= pluginId
            quarantinedIds -= pluginId
            quarantineReasons.remove(pluginId)
            record.state = PluginState.UNINSTALLED

            if (wipeData) {
                persistedVersions.remove(pluginId)
                // Connections are user-owned, not plugin-private data. Keep them even when
                // wiping the plugin's storage; missing endpoints safely remain unavailable.
                runCatching { capabilityProvider.wipePluginData(pluginId) }
            }

            notifyControlStateChanged()
            publishSnapshots()
            logSink("INFO", "Kernel.PluginManager", "Uninstalled plugin '$pluginId' (wipeData=$wipeData).")
            true
        }
    }

    /**
     * Reinstalls a previously uninstalled built-in/compiled plugin and restores it to [PluginState.REGISTERED].
     */
    suspend fun reinstallPlugin(pluginId: String): Boolean {
        cancelIdleTimer(pluginId)
        val record = records[pluginId] ?: return false
        if (record.stopping || record.stopFailed) return false
        return record.mutex.withLock {
            if (record.stopping || record.stopFailed || record.state != PluginState.UNINSTALLED) {
                return@withLock false
            }
            uninstalledIds -= pluginId
            disabledIds -= pluginId
            quarantinedIds -= pluginId
            quarantineReasons.remove(pluginId)
            record.lastError = null

            val storedVer = persistedVersions[pluginId]
            if (storedVer != null && storedVer > record.entry.meta.dataVersion) {
                record.state = PluginState.DATA_LOCKED
                record.lastError = "检测到降级：本地数据版本 v$storedVer 高于代码版本 v${record.entry.meta.dataVersion}"
            } else {
                record.state = PluginState.REGISTERED
                if (!safeMode) {
                    ensurePluginRegisteredLocked(record)
                }
            }

            notifyControlStateChanged()
            publishSnapshots()
            logSink("INFO", "Kernel.PluginManager", "Reinstalled plugin '$pluginId'.")
            true
        }
    }

    suspend fun quarantinePlugin(pluginId: String, reason: String) {
        cancelIdleTimer(pluginId)
        val record = records[pluginId] ?: return
        serviceLocator.requireOutsideVariableInvocation(pluginId)
        if (record.state == PluginState.UNINSTALLED) return
        val cleanReason = logRedactor(reason)
        // Persist isolation intent before waiting behind any slow stop.
        quarantinedIds += pluginId
        quarantineReasons[pluginId] = cleanReason
        notifyControlStateChanged()
        runStopOperation(record, Unit, criticalKey = "quarantine") {
            if (record.state != PluginState.UNINSTALLED) {
                hardStopPluginLocked(record)
                record.state = PluginState.QUARANTINED
                record.lastError = cleanReason
                publishSnapshots()
            }
        }
    }

    suspend fun unquarantinePlugin(pluginId: String) {
        setPluginEnabled(pluginId, true)
    }

    suspend fun lockPluginData(pluginId: String, reason: String) {
        cancelIdleTimer(pluginId)
        val record = records[pluginId] ?: return
        runStopOperation(record, Unit, criticalKey = "dataLock") {
            if (record.state != PluginState.UNINSTALLED) {
                hardStopPluginLocked(record)
                record.state = PluginState.DATA_LOCKED
                record.lastError = logRedactor(reason)
                publishSnapshots()
            }
        }
    }

    suspend fun onTrimMemory(level: Int): List<String> {
        resourceLedger.recordTrimMemory(level)
        val currentlyVisiblePluginId = router.currentRoute.value?.pluginId
        val deactivatedNow = mutableListOf<String>()
        // 15 = TRIM_MEMORY_RUNNING_CRITICAL、40/60/80 = 后台各档真实内存压力：连当前可见插件也必须停用。
        // 20 = TRIM_MEMORY_UI_HIDDEN 只表示「进程 UI 不再可见」（例如系统文件选择器盖住宿主 Activity），
        // 与内存压力无关；若在这一档强制停用当前插件，SAF 选文件 / .apkg 导入这类跨 Activity 的流程
        // 会连同 pluginScope 一起被取消而静默失败（表现为「点了没反应、导入不了」）。
        val forceAll = level == 15 || level >= 40

        for ((id, record) in records) {
            // Memory-pressure handling must not wait behind a non-cooperative stop.
            if (record.stopping || !record.mutex.tryLock()) continue
            val shouldDeactivate = try {
                if (record.stopping || record.state != PluginState.ACTIVE) {
                    false
                } else {
                    runCatching { record.instance?.onMemoryPressure(level) }
                    forceAll || id != currentlyVisiblePluginId
                }
            } finally {
                record.mutex.unlock()
            }
            if (shouldDeactivate && deactivatePlugin(id)) {
                deactivatedNow += id
            }
        }

        if (deactivatedNow.isNotEmpty()) {
            logSink(
                "INFO",
                "Kernel.MemoryTrim",
                "onTrimMemory(level=$level) deactivated ${deactivatedNow.size} plugin(s): ${deactivatedNow.joinToString()}",
            )
        }
        return deactivatedNow
    }

    fun scheduleIdleDeactivation(pluginId: String) {
        if (idleDeactivateTimeoutMs <= 0L) return
        cancelIdleTimer(pluginId)
        val job = kernelScope.launch {
            delay(idleDeactivateTimeoutMs)
            pendingIdleTimers.remove(pluginId)
            if (router.currentRoute.value?.pluginId != pluginId) {
                if (deactivatePlugin(pluginId)) {
                    logSink(
                        "INFO",
                        "Kernel.AutoDeactivate",
                        "Auto-deactivated idle plugin '$pluginId' after ${idleDeactivateTimeoutMs}ms.",
                    )
                }
            }
        }
        pendingIdleTimers[pluginId] = job
    }

    fun cancelIdleTimer(pluginId: String) {
        pendingIdleTimers.remove(pluginId)?.cancel()
    }

    // ==========================================================================
    // 4. Queries, Port Directory, UI Context, & Task/Shell Execution
    // ==========================================================================

    fun getState(pluginId: String): PluginState? = records[pluginId]?.state

    fun getManifestMeta(pluginId: String): PluginManifestMeta? = records[pluginId]?.entry?.meta

    fun getContextIfActive(pluginId: String): PluginContext? =
        records[pluginId]?.takeUnless { it.stopping || it.stopFailed }?.activeContext

    fun isPluginEligibleForBackground(pluginId: String): Boolean {
        if (safeMode) return false
        val record = records[pluginId] ?: return false
        if (record.stopping || record.stopFailed) return false
        val st = record.state
        return st == PluginState.REGISTERED || st == PluginState.INACTIVE || st == PluginState.ACTIVE
    }

    fun listAvailableOutputPorts(): List<RegisteredOutputPortInfo> =
        records.values
            .filter { it.state != PluginState.UNINSTALLED }
            .flatMap { rec ->
                rec.outputPortSpecs.values.map { spec ->
                    RegisteredOutputPortInfo(
                        pluginId = rec.entry.meta.id,
                        pluginDisplayName = rec.entry.meta.displayName,
                        spec = spec,
                    )
                }
            }

    fun listAvailableInputPorts(): List<RegisteredInputPortInfo> =
        records.values
            .filter { it.state != PluginState.UNINSTALLED }
            .flatMap { rec ->
                rec.inputPortSpecs.values.map { spec ->
                    RegisteredInputPortInfo(
                        pluginId = rec.entry.meta.id,
                        pluginDisplayName = rec.entry.meta.displayName,
                        spec = spec,
                    )
                }
            }

    fun getScreenComposable(
        pluginId: String,
        routePath: String,
    ): (@Composable (PluginScreenContext) -> Unit)? =
        records[pluginId]?.takeUnless { it.stopping || it.stopFailed }?.screens?.get(routePath)

    fun buildScreenContext(route: PluginRoute): PluginScreenContext? {
        val ctx = records[route.pluginId]?.takeUnless { it.stopping || it.stopFailed }?.activeContext ?: return null
        return object : PluginScreenContext {
            override val pluginId: String = route.pluginId
            override val routePath: String = route.path
            override val params: Map<String, String> = route.params
            override val pluginContext: PluginContext = ctx

            override fun navigateTo(route: PluginRoute): RouteResult = router.navigate(route)
            override fun navigateBack(): Boolean = router.navigateBack()
        }
    }

    suspend fun executePluginBackgroundTask(
        pluginId: String,
        taskType: String,
        execContext: TaskExecutionContext,
        params: Map<String, String>,
    ): TaskResult {
        if (safeMode) return TaskResult.FAILURE
        if (!activatePlugin(pluginId)) return TaskResult.FAILURE
        val record = records[pluginId] ?: return TaskResult.FAILURE
        val handler = record.mutex.withLock { record.taskHandlers[taskType] }
        return try {
            val res = if (handler != null) {
                withContext(pluginDispatcher) {
                    handler.execute(execContext, params)
                }
            } else {
                TaskResult.SUCCESS
            }
            if (router.currentRoute.value?.pluginId != pluginId) {
                scheduleIdleDeactivation(pluginId)
            }
            res
        } catch (t: Throwable) {
            val scrubbed = logRedactor(t.message ?: t.javaClass.simpleName)
            logSink("ERROR", "Kernel.TaskRunner", "Background task '$taskType' in '$pluginId' failed: $scrubbed")
            val outcome = onPluginCoroutineException(pluginId, t)
            if (outcome?.newlyQuarantinedPluginId == pluginId) {
                quarantinePlugin(
                    pluginId,
                    outcome.quarantineReason ?: "后台任务多次未捕获异常 (${t.javaClass.simpleName})",
                )
            }
            TaskResult.FAILURE
        }
    }

    suspend fun dispatchPluginShellAction(
        pluginId: String,
        action: String,
        payloadJson: String,
    ): String? {
        if (safeMode) return null
        if (!activatePlugin(pluginId)) return null
        val record = records[pluginId] ?: return null
        val plugin = record.instance ?: return null
        val ctx = record.activeContext ?: return null
        return try {
            withContext(pluginDispatcher) {
                plugin.handleShellAction(action = action, payloadJson = payloadJson, context = ctx)
            }
        } catch (t: Throwable) {
            val scrubbed = logRedactor(t.message ?: t.javaClass.simpleName)
            logSink("ERROR", "Kernel.ShellAction", "Error in '$pluginId' handleShellAction($action): $scrubbed")
            val outcome = onPluginCoroutineException(pluginId, t)
            if (outcome?.newlyQuarantinedPluginId == pluginId) {
                quarantinePlugin(
                    pluginId,
                    outcome.quarantineReason ?: "壳层交互动作多次异常 (${t.javaClass.simpleName})",
                )
            }
            null
        }
    }

    // ==========================================================================
    // 5. Internal Registration, Teardown, & Context Wiring Helpers
    // ==========================================================================

    private fun registerSinglePluginRecord(record: ManagedPluginRecord) {
        val id = record.entry.meta.id
        val startNs = nanoClock()
        try {
            val plugin = record.entry.factory()
            _instantiatedPluginCount += 1
            check(plugin.manifest.id == id) {
                "Plugin manifest id '${plugin.manifest.id}' does not match index id '$id'"
            }
            populateRegistrationIntoRecord(plugin, record, collectHomeEntries = true)
            record.instance = plugin
        } catch (t: Throwable) {
            record.state = PluginState.QUARANTINED
            record.lastError = "register() failed: ${t.javaClass.simpleName}: ${logRedactor(t.message.orEmpty())}"
            quarantinedIds += id
            notifyControlStateChanged()
            logSink("ERROR", "Kernel.PluginManager", "Quarantined '$id' during register(): ${t.message}")
        } finally {
            val elapsedMs = (nanoClock() - startNs).coerceAtLeast(0L) / 1_000_000.0
            record.registerDurationMs = elapsedMs
            if (elapsedMs > registerBudgetMs) {
                record.slowWarning = true
                val msg = "Plugin '$id' register() took ${"%.2f".format(elapsedMs)}ms (> ${registerBudgetMs}ms budget)"
                slowRegistrationWarnings += msg
                logSink("WARN", "Kernel.StartupMonitor", msg)
            }
        }
    }

    private fun ensurePluginRegisteredLocked(record: ManagedPluginRecord) {
        val id = record.entry.meta.id
        runCatching {
            val created = record.entry.factory()
            _instantiatedPluginCount += 1
            populateRegistrationIntoRecord(
                plugin = created,
                record = record,
                collectHomeEntries = true,
            )
            record.instance = created
        }.onFailure { err ->
            record.state = PluginState.QUARANTINED
            quarantinedIds += id
            record.lastError = logRedactor(err.message.orEmpty())
        }
    }

    private fun populateRegistrationIntoRecord(
        plugin: Plugin,
        record: ManagedPluginRecord,
        collectHomeEntries: Boolean,
    ) {
        if (collectHomeEntries) {
            record.homeEntries.clear()
        }
        record.screens.clear()
        record.taskHandlers.clear()
        record.inputPortHandlers.clear()

        val collector = object : PluginRegistry {
            override fun registerHomeEntry(entry: HomeEntrySpec) {
                if (collectHomeEntries) {
                    record.homeEntries += entry
                }
            }

            override fun registerScreen(
                routePath: String,
                content: @Composable (PluginScreenContext) -> Unit,
            ) {
                record.registeredRoutePaths += routePath
                record.screens[routePath] = content
            }

            override fun <E : PluginEvent> subscribeEventType(eventType: KClass<E>) {
                record.subscribedEvents += eventType
            }

            override fun registerTaskHandler(
                taskType: String,
                handler: PluginBackgroundTaskHandler,
            ) {
                record.taskHandlers[taskType] = handler
            }

            override fun registerOutputPort(spec: OutputPortSpec) {
                record.outputPortSpecs[spec.portId] = spec
            }

            override fun registerInputPort(spec: InputPortSpec, handler: PluginPortHandler) {
                record.inputPortSpecs[spec.portId] = spec
                record.inputPortHandlers[spec.portId] = handler
            }
        }
        plugin.register(collector)
    }

    private fun clearClosuresAndInstanceLocked(record: ManagedPluginRecord) {
        record.screens.clear()
        record.taskHandlers.clear()
        record.inputPortHandlers.clear()
        record.instance = null
    }

    private suspend fun hardStopPluginLocked(record: ManagedPluginRecord) {
        val id = record.entry.meta.id
        scopedBlobBroker.bumpEpochAndRevokeAllForPlugin(id)
        pipelineBroker.clearStateSignalsForPlugin(id)
        if (record.state == PluginState.ACTIVE) {
            teardownActiveLocked(record)
        } else {
            clearClosuresAndInstanceLocked(record)
        }
        router.evictRoutesForPlugin(id)
        runCatching { onPluginHardStoppedCleanup(id) }
        if (capabilityProvider is InMemoryTestCapabilityProvider) {
            capabilityProvider.cancelAllTasksForPlugin(id)
        }
    }

    private suspend fun teardownActiveLocked(record: ManagedPluginRecord) = withContext(NonCancellable) {
        val id = record.entry.meta.id
        val oldInstance = record.instance
        val oldContext = record.activeContext

        // Close admissions atomically before deactivate; never release resources under in-flight writes.
        val deactStartNs = nanoClock()
        serviceLocator.closeVariableSessionsAndDrain(id)
        runCatching {
            oldInstance?.deactivate()
        }.onFailure { err ->
            logSink("WARN", "Kernel.PluginManager", "Plugin '$id' threw during deactivate(): ${err.message}")
        }

        serviceLocator.unregisterAllOwnedBy(id)
        scopedBlobBroker.bumpEpochAndRevokeAllForPlugin(id)
        runCatching { capabilityProvider.audioPlayerFor(record.entry.meta).stopAll() }
        resourceLedger.releaseAllForPlugin(id)
        record.activeSupervisorJob?.cancel()
        record.activeSupervisorJob = null
        record.activeContext = null

        clearClosuresAndInstanceLocked(record)
        record.lastDeactivateDurationMs = (nanoClock() - deactStartNs) / 1_000_000.0

        if (capabilityProvider is InMemoryTestCapabilityProvider) {
            capabilityProvider.releaseDeactivateScopedTasks(id)
        }
        runCatching { onPluginDeactivatedCleanup(id) }

        if (oldInstance != null) {
            runCatching {
                deactivatedObjectLeakWatcher(oldInstance, "Deactivated Plugin instance '$id'")
            }
        }
        if (oldContext != null) {
            runCatching {
                deactivatedObjectLeakWatcher(oldContext, "Deactivated PluginContext '$id'")
            }
        }
    }

    private fun wakeSubscribersIfNeeded(event: PluginEvent) {
        for ((id, record) in records) {
            if (record.state == PluginState.REGISTERED || record.state == PluginState.INACTIVE) {
                if (record.subscribedEvents.any { it.isInstance(event) }) {
                    kernelScope.launch {
                        if (activatePlugin(id) && router.currentRoute.value?.pluginId != id) {
                            scheduleIdleDeactivation(id)
                        }
                    }
                }
            }
        }
    }

    /** One host-owned activation shared by all waiting callers. A caller cancelling its wait must
     * not cancel or quarantine a provider that may be migrating/initializing its database. */
    private suspend fun wakeVariableProvider(): Boolean {
        if (!enableVariableServiceInput) return false
        val task = synchronized(variableWakeGuard) {
            variableWakeTask?.takeUnless { it.isCompleted } ?: kernelScope.async(start = CoroutineStart.LAZY) {
                activatePlugin("variables")
            }.also { variableWakeTask = it }
        }
        task.start()
        return task.await()
    }

    private fun createPluginContext(
        meta: PluginManifestMeta,
        scope: CoroutineScope,
    ): PluginContext {
        val id = meta.id
        val scopedServices = serviceLocator.scopedTo(
            id,
            activateVariables = { wakeVariableProvider() },
            pipelineConfiguration = if (id == "connections") pipelineConfiguration else null,
        ) { scope.coroutineContext[Job]?.isActive == true }
        val scopedPipes: PluginPipeEndpoint = pipelineBroker.scopedEndpoint(id)
        val scopedBlobs = scopedBlobBroker.scopedBroker(id)
        val trackedEventBus: EventBus = resourceLedger.wrapEventBus(id, this@PluginManager.eventBus)
        val logger = object : StructuredDiagnosticLogger {
            private fun scrub(msg: String): String {
                val clean = logRedactor(msg)
                return if (meta.sensitive) "[SENSITIVE] $clean" else clean
            }
            override fun d(message: String) = logSink("DEBUG", "Plugin.$id", scrub(message))
            override fun i(message: String) = logSink("INFO", "Plugin.$id", scrub(message))
            override fun w(message: String) = logSink("WARN", "Plugin.$id", scrub(message))
            override fun e(message: String, throwable: Throwable?) =
                logSink("ERROR", "Plugin.$id", "${scrub(message)} ${logRedactor(throwable?.message.orEmpty())}".trim())

            override fun record(event: DiagnosticEvent) {
                val hostEvent = event.copy(sourceModule = DiagnosticSourceModule.PLUGIN, pluginId = id)
                val payload = hostEvent.toCanonicalLine()
                val level = when (hostEvent.severity) {
                    DiagnosticSeverity.DEBUG -> "DEBUG"
                    DiagnosticSeverity.INFO -> "INFO"
                    DiagnosticSeverity.WARN -> "WARN"
                    DiagnosticSeverity.ERROR -> "ERROR"
                }
                logSink(level, "Plugin.$id", payload)
            }
        }

        val pluginStorage: PluginStorage = resourceLedger.wrapStorage(id, capabilityProvider.storageFor(meta))
        val pluginKv: PluginKeyValueStore = capabilityProvider.kvFor(meta)
        val pluginDb: PluginDatabase = capabilityProvider.databaseFor(meta)
        val pluginPermissions: PermissionGate = capabilityProvider.permissionsFor(meta)
        val pluginClipboard: PluginClipboard = capabilityProvider.clipboardFor(meta)
        val pluginFileShare: PluginFileShare = capabilityProvider.fileShareFor(meta)
        val pluginDocuments: DocumentPicker = capabilityProvider.documentsFor(meta)
        val pluginAssets: AssetService = resourceLedger.wrapAssetService(id, capabilityProvider.assetsFor(meta))
        val pluginRawReader: RawAssetReader = resourceLedger.wrapRawAssetReader(id, capabilityProvider.rawAssetsFor(meta))
        val pluginMediaStore: MediaStore = capabilityProvider.mediaStoreFor(meta)
        val pluginAudioPlayer: AudioPlayer = capabilityProvider.audioPlayerFor(meta)
        val pluginScheduler: TaskScheduler = capabilityProvider.schedulerFor(meta)
        val pluginNotifier: Notifier = capabilityProvider.notifierFor(meta)
        val deviceCaps: PluginDeviceCapabilities = capabilityProvider.deviceCapabilities().copy(
            lastMemoryTrimLevel = resourceLedger.currentTrimLevel,
        )

        return object : PluginContext {
            override val pluginId: String = id
            override val manifest: PluginManifestMeta = meta
            override val pluginScope: CoroutineScope = scope
            override val navigator = router
            override val eventBus = trackedEventBus
            override val services = scopedServices
            override val pipes: PluginPipeEndpoint = scopedPipes
            override val blobs = scopedBlobs
            override val logger: PluginLogger = logger
            override val storage: PluginStorage = pluginStorage
            override val kv: PluginKeyValueStore = pluginKv
            override val database: PluginDatabase = pluginDb
            override val permissions: PermissionGate = pluginPermissions
            override val clipboard: PluginClipboard = pluginClipboard
            override val fileShare: PluginFileShare = pluginFileShare
            override val documents: DocumentPicker = pluginDocuments
            override val device: PluginDeviceCapabilities = deviceCaps
            override val assets: AssetService = pluginAssets
            override val mediaStore: MediaStore = pluginMediaStore
            override val scheduler: TaskScheduler = pluginScheduler
            override val notifications: Notifier = pluginNotifier
            override val http: PluginHttp = object : PluginHttp {}
            override val audio: AudioPlayer = pluginAudioPlayer
            override val rawAssets: RawAssetReader = pluginRawReader
        }
    }

    private fun notifyControlStateChanged() {
        runCatching {
            onQuarantineReasonsChanged(quarantineReasons.filterKeys { it in quarantinedIds })
            onUninstalledIdsChanged(uninstalledIds.toSet())
            onControlStateChanged(disabledIds.toSet(), quarantinedIds.toSet())
        }
    }

    private fun publishSnapshots() {
        _snapshots.value = records.values.map { rec ->
            PluginRuntimeSnapshot(
                meta = rec.entry.meta,
                state = rec.state,
                homeEntries = rec.homeEntries.toList(),
                registeredRoutes = rec.registeredRoutePaths.toSet(),
                outputPorts = rec.outputPortSpecs.values.toList(),
                inputPorts = rec.inputPortSpecs.values.toList(),
                registerDurationMs = rec.registerDurationMs,
                slowRegisterWarning = rec.slowWarning,
                lastActivateDurationMs = rec.lastActivateDurationMs,
                lastDeactivateDurationMs = rec.lastDeactivateDurationMs,
                lastMigrationDurationMs = rec.lastMigrationDurationMs,
                lastError = rec.lastError,
                isStopping = rec.stopping,
                stopFailed = rec.stopFailed,
            )
        }
    }
}
