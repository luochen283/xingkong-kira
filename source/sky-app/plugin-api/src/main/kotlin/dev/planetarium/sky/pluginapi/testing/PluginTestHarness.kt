package dev.planetarium.sky.pluginapi.testing

import android.net.Uri
import androidx.compose.runtime.Composable
import dev.planetarium.sky.pluginapi.AssetRef
import dev.planetarium.sky.pluginapi.AssetService
import dev.planetarium.sky.pluginapi.AudioCapabilities
import dev.planetarium.sky.pluginapi.AudioClip
import dev.planetarium.sky.pluginapi.AudioPlaybackState
import dev.planetarium.sky.pluginapi.AudioPlayer
import dev.planetarium.sky.pluginapi.BackgroundPolicy
import dev.planetarium.sky.pluginapi.BundledAsset
import dev.planetarium.sky.pluginapi.DeferredFeatureException
import dev.planetarium.sky.pluginapi.DocumentPickResult
import dev.planetarium.sky.pluginapi.DocumentPicker
import dev.planetarium.sky.pluginapi.DocumentSaveResult
import dev.planetarium.sky.pluginapi.DocumentShareResult
import dev.planetarium.sky.pluginapi.DiagnosticEvent
import dev.planetarium.sky.pluginapi.EventBus
import dev.planetarium.sky.pluginapi.ExactScheduleOutcome
import dev.planetarium.sky.pluginapi.HomeEntrySpec
import dev.planetarium.sky.pluginapi.InputPortSpec
import dev.planetarium.sky.pluginapi.MediaRef
import dev.planetarium.sky.pluginapi.MediaStore
import dev.planetarium.sky.pluginapi.NotificationSendResult
import dev.planetarium.sky.pluginapi.Notifier
import dev.planetarium.sky.pluginapi.OutputPortSpec
import dev.planetarium.sky.pluginapi.Permission
import dev.planetarium.sky.pluginapi.PermissionGate
import dev.planetarium.sky.pluginapi.PermissionGrantState
import dev.planetarium.sky.pluginapi.PickedDocument
import dev.planetarium.sky.pluginapi.PipeDeliveryReceipt
import dev.planetarium.sky.pluginapi.PipeDeliveryStatus
import dev.planetarium.sky.pluginapi.PipePacket
import dev.planetarium.sky.pluginapi.PipeValue
import dev.planetarium.sky.pluginapi.PlaybackOptions
import dev.planetarium.sky.pluginapi.PlaybackResult
import dev.planetarium.sky.pluginapi.PlaybackStatus
import dev.planetarium.sky.pluginapi.Plugin
import dev.planetarium.sky.pluginapi.PluginBackgroundTaskHandler
import dev.planetarium.sky.pluginapi.PluginBlobBroker
import dev.planetarium.sky.pluginapi.PluginClipboard
import dev.planetarium.sky.pluginapi.PluginContext
import dev.planetarium.sky.pluginapi.PluginDatabase
import dev.planetarium.sky.pluginapi.PluginDeviceCapabilities
import dev.planetarium.sky.pluginapi.PluginEvent
import dev.planetarium.sky.pluginapi.PluginFileShare
import dev.planetarium.sky.pluginapi.PluginHttp
import dev.planetarium.sky.pluginapi.PluginKeyValueStore
import dev.planetarium.sky.pluginapi.StructuredDiagnosticLogger
import dev.planetarium.sky.pluginapi.PluginManifestMeta
import dev.planetarium.sky.pluginapi.PluginNavigator
import dev.planetarium.sky.pluginapi.PluginNotificationSpec
import dev.planetarium.sky.pluginapi.PluginPipeEndpoint
import dev.planetarium.sky.pluginapi.PluginPortHandler
import dev.planetarium.sky.pluginapi.PluginRegistry
import dev.planetarium.sky.pluginapi.PluginRoute
import dev.planetarium.sky.pluginapi.PluginScreenContext
import dev.planetarium.sky.pluginapi.PluginService
import dev.planetarium.sky.pluginapi.PluginSqlTransaction
import dev.planetarium.sky.pluginapi.PluginStorage
import dev.planetarium.sky.pluginapi.PluginTaskQuotaSnapshot
import dev.planetarium.sky.pluginapi.RawAssetReader
import dev.planetarium.sky.pluginapi.RouteResult
import dev.planetarium.sky.pluginapi.ServiceLocator
import dev.planetarium.sky.pluginapi.SqlRow
import dev.planetarium.sky.pluginapi.SysAsset
import dev.planetarium.sky.pluginapi.TaskExecutionContext
import dev.planetarium.sky.pluginapi.TaskResult
import dev.planetarium.sky.pluginapi.TaskScheduler
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okio.Buffer
import okio.Source
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.security.MessageDigest
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.reflect.KClass

/**
 * M6 (`PLAN.md` Section 11 & Section 12) — Pure-JVM Plugin Registration Collector for Unit Tests.
 *
 * Captures [HomeEntrySpec]s, screen routes, event subscriptions, and background task handlers
 * registered during [Plugin.register] without booting the Android runtime.
 */
class FakePluginRegistry(
    val pluginId: String = "test_plugin",
) : PluginRegistry {

    private val _homeEntries = mutableListOf<HomeEntrySpec>()
    val homeEntries: List<HomeEntrySpec> get() = _homeEntries.toList()

    private val _screens = linkedMapOf<String, @Composable (PluginScreenContext) -> Unit>()
    val screenRoutes: Set<String> get() = _screens.keys.toSet()

    private val _subscribedEvents = linkedSetOf<KClass<out PluginEvent>>()
    val subscribedEventTypes: Set<KClass<out PluginEvent>> get() = _subscribedEvents.toSet()

    private val _taskHandlers = linkedMapOf<String, PluginBackgroundTaskHandler>()
    val taskHandlers: Map<String, PluginBackgroundTaskHandler> get() = _taskHandlers.toMap()

    private val _outputPorts = linkedMapOf<String, OutputPortSpec>()
    val outputPorts: Map<String, OutputPortSpec> get() = _outputPorts.toMap()

    private val _inputPorts = linkedMapOf<String, Pair<InputPortSpec, PluginPortHandler>>()
    val inputPorts: Map<String, InputPortSpec> get() = _inputPorts.mapValues { it.value.first }

    override fun registerHomeEntry(entry: HomeEntrySpec) {
        _homeEntries += entry
    }

    override fun registerScreen(routePath: String, content: @Composable (PluginScreenContext) -> Unit) {
        require(routePath.isNotBlank() && !routePath.contains("..")) {
            "Invalid plugin routePath: '$routePath'"
        }
        _screens[routePath] = content
    }

    override fun <E : PluginEvent> subscribeEventType(eventType: KClass<E>) {
        _subscribedEvents += eventType
    }

    override fun registerTaskHandler(taskType: String, handler: PluginBackgroundTaskHandler) {
        require(taskType.isNotBlank()) { "taskType must not be blank" }
        _taskHandlers[taskType] = handler
    }

    override fun registerOutputPort(spec: OutputPortSpec) {
        require(spec.portId.isNotBlank()) { "Output portId must not be blank" }
        _outputPorts[spec.portId] = spec
    }

    override fun registerInputPort(spec: InputPortSpec, handler: PluginPortHandler) {
        require(spec.portId.isNotBlank()) { "Input portId must not be blank" }
        _inputPorts[spec.portId] = spec to handler
    }

    /**
     * Directly invokes a registered input port handler in unit tests.
     */
    suspend fun invokeInputPort(
        portId: String,
        context: PluginContext,
        payload: Map<String, PipeValue> = emptyMap(),
        sourcePluginId: String = "test_source",
        sourcePortId: String = "test_out",
    ): Map<String, PipeValue> {
        val (_, handler) = _inputPorts[portId]
            ?: error("No input port registered for portId='$portId' in plugin '$pluginId'")
        val packet = PipePacket(
            wireId = "test-wire-$portId",
            sourcePluginId = sourcePluginId,
            sourcePortId = sourcePortId,
            targetPluginId = pluginId,
            targetPortId = portId,
            payload = payload,
        )
        return handler.onPacket(context, packet)
    }

    /**
     * Executes a registered background task handler in unit tests, simulating checkpoint persistence
     * across retries (`PLAN.md` Section 6.1 & Section 8).
     */
    suspend fun executeTask(
        taskType: String,
        params: Map<String, String> = emptyMap(),
        taskId: String = "test-task-$taskType",
        runAttemptCount: Int = 0,
        isExactAlarm: Boolean = false,
        initialCheckpoint: String? = null,
    ): Pair<TaskResult, String?> {
        val handler = _taskHandlers[taskType]
            ?: error("No task handler registered for taskType='$taskType' in plugin '$pluginId'")
        val execCtx = FakeTaskExecutionContext(
            pluginId = pluginId,
            taskId = taskId,
            taskType = taskType,
            runAttemptCount = runAttemptCount,
            isExactAlarm = isExactAlarm,
            currentCheckpoint = initialCheckpoint,
        )
        val result = handler.execute(execCtx, params)
        val retainedCheckpoint = if (result == TaskResult.SUCCESS) null else execCtx.currentCheckpoint
        return result to retainedCheckpoint
    }
}

class FakeTaskExecutionContext(
    override val pluginId: String,
    override val taskId: String,
    override val taskType: String,
    override val runAttemptCount: Int = 0,
    override val isExactAlarm: Boolean = false,
    var currentCheckpoint: String? = null,
) : TaskExecutionContext {
    override suspend fun readCheckpoint(): String? = currentCheckpoint
    override suspend fun saveCheckpoint(checkpoint: String) {
        currentCheckpoint = checkpoint
    }
}

/**
 * In-memory [PluginKeyValueStore] for plugin unit tests.
 */
class FakeKeyValueStore : PluginKeyValueStore {
    private val map = ConcurrentHashMap<String, Any>()
    private val snapshotFlow = MutableStateFlow<Map<String, String>>(emptyMap())

    private fun refreshFlow() {
        snapshotFlow.value = map.entries.associate { (k, v) -> k to v.toString() }
    }

    override suspend fun getString(key: String): String? = map[key] as? String

    override suspend fun putString(key: String, value: String) {
        map[key] = value
        refreshFlow()
    }

    override suspend fun getLong(key: String): Long? = map[key] as? Long

    override suspend fun putLong(key: String, value: Long) {
        map[key] = value
        refreshFlow()
    }

    override suspend fun getBoolean(key: String): Boolean? = map[key] as? Boolean

    override suspend fun putBoolean(key: String, value: Boolean) {
        map[key] = value
        refreshFlow()
    }

    override suspend fun remove(key: String) {
        map.remove(key)
        refreshFlow()
    }

    override suspend fun clear() {
        map.clear()
        refreshFlow()
    }

    override fun observeEntries(): Flow<Map<String, String>> = snapshotFlow.asStateFlow()
}

/**
 * In-memory [PluginStorage] with kernel-equivalent path-confinement validation (`..` / leading `/` rejected).
 */
class FakePluginStorage : PluginStorage {
    private val files = ConcurrentHashMap<String, ByteArray>()
    private val cacheFiles = ConcurrentHashMap<String, ByteArray>()

    private fun normalizeRelativePath(raw: String): String {
        val trimmed = raw.trim().replace('\\', '/')
        require(trimmed.isNotEmpty()) { "Storage relativePath must not be empty." }
        require(!trimmed.startsWith("/")) { "Absolute path '$raw' is forbidden." }
        val segments = trimmed.split('/')
        require(segments.none { it.isEmpty() || it == "." || it == ".." }) {
            "Path traversal or empty segment forbidden in '$raw'."
        }
        return segments.joinToString("/")
    }

    private fun storeFor(inCache: Boolean) = if (inCache) cacheFiles else files

    override suspend fun writeAtomic(relativePath: String, bytes: ByteArray, inCache: Boolean) {
        val key = normalizeRelativePath(relativePath)
        storeFor(inCache)[key] = bytes.copyOf()
    }

    override suspend fun readBytes(relativePath: String, inCache: Boolean): ByteArray? {
        val key = normalizeRelativePath(relativePath)
        return storeFor(inCache)[key]?.copyOf()
    }

    override suspend fun writeStreamAtomic(
        relativePath: String,
        inCache: Boolean,
        writer: (OutputStream) -> Unit,
    ) {
        val key = normalizeRelativePath(relativePath)
        val out = ByteArrayOutputStream()
        out.use(writer)
        storeFor(inCache)[key] = out.toByteArray()
    }

    override suspend fun openReadStream(relativePath: String, inCache: Boolean): InputStream? {
        val bytes = readBytes(relativePath, inCache) ?: return null
        return ByteArrayInputStream(bytes)
    }

    override suspend fun delete(relativePath: String, inCache: Boolean): Boolean {
        val key = normalizeRelativePath(relativePath)
        return storeFor(inCache).remove(key) != null
    }

    override suspend fun listFiles(prefix: String, inCache: Boolean): List<String> {
        val cleanPrefix = prefix.trim().trimStart('/').replace('\\', '/')
        if (cleanPrefix.isNotEmpty()) {
            require(!cleanPrefix.contains("..")) { "Path traversal forbidden in prefix '$prefix'." }
        }
        return storeFor(inCache).keys
            .filter { cleanPrefix.isEmpty() || it.startsWith(cleanPrefix) }
            .sorted()
    }
}

/**
 * Pure-JVM [PluginDatabase] test double with transactional rollback simulation and customizable SQL handler.
 *
 * Allows plugins to unit-test transactional writes, rollbacks on thrown exceptions, and query parsing
 * without loading native SQLCipher `.so` binaries on a host JVM.
 */
class FakePluginDatabase(
    var queryHandler: (sql: String, bindArgs: List<Any?>) -> List<SqlRow> = { _, _ -> emptyList() },
    var execHandler: (sql: String, bindArgs: List<Any?>) -> Unit = { _, _ -> },
) : PluginDatabase {

    data class ExecutedStatement(val sql: String, val bindArgs: List<Any?>)

    private val mutex = Mutex()
    private val committedLog = mutableListOf<ExecutedStatement>()

    val executedStatements: List<ExecutedStatement>
        get() = committedLog.toList()

    var transactionCount: Int = 0
        private set

    var rollbackCount: Int = 0
        private set

    override suspend fun <T> inTransaction(block: PluginSqlTransaction.() -> T): T = mutex.withLock {
        val staged = mutableListOf<ExecutedStatement>()
        val tx = object : PluginSqlTransaction {
            override fun exec(sql: String, bindArgs: List<Any?>) {
                staged += ExecutedStatement(sql.trim(), bindArgs.toList())
                execHandler(sql, bindArgs)
            }

            override fun query(sql: String, bindArgs: List<Any?>): List<SqlRow> =
                queryHandler(sql, bindArgs)
        }
        try {
            val result = tx.block()
            committedLog += staged
            transactionCount++
            result
        } catch (t: Throwable) {
            rollbackCount++
            throw t
        }
    }

    override suspend fun query(sql: String, bindArgs: List<Any?>): List<SqlRow> =
        mutex.withLock { queryHandler(sql, bindArgs) }

    override suspend fun integrityCheck(): String = "ok"
}

/**
 * Manifest-enforcing [PermissionGate] test double (`PLAN.md` Section 5.3).
 *
 * Calling [status] or [request] for a [Permission] NOT declared in `manifest.permissions`
 * throws [IllegalStateException] — matching the real kernel so unit tests catch undeclared permissions!
 */
class FakePermissionGate(
    private val declaredPermissions: Set<Permission>,
    initialGrants: Map<Permission, PermissionGrantState> = emptyMap(),
) : PermissionGate {

    private val stateMap = MutableStateFlow(
        declaredPermissions.associateWith { perm ->
            initialGrants[perm] ?: PermissionGrantState.DENIED
        }
    )

    /** Configures what [request] will transition [permission] to when invoked by the plugin. */
    private val nextRequestOutcomes = ConcurrentHashMap<Permission, PermissionGrantState>()

    val requestedPermissionsLog = CopyOnWriteArrayList<Permission>()

    fun setGrantState(permission: Permission, state: PermissionGrantState) {
        requireDeclared(permission)
        stateMap.update { it + (permission to state) }
    }

    fun setNextRequestOutcome(permission: Permission, outcome: PermissionGrantState) {
        requireDeclared(permission)
        nextRequestOutcomes[permission] = outcome
    }

    private fun requireDeclared(permission: Permission) {
        check(permission in declaredPermissions) {
            "[PermissionGate Violation] Permission.${permission.name} was requested/queried at runtime " +
                "but is NOT declared in kernelPlugin { permissions(...) } (declared=$declaredPermissions)."
        }
    }

    override suspend fun status(permission: Permission): PermissionGrantState {
        requireDeclared(permission)
        return stateMap.value[permission] ?: PermissionGrantState.DENIED
    }

    override suspend fun request(permission: Permission): PermissionGrantState {
        requireDeclared(permission)
        requestedPermissionsLog += permission
        val current = stateMap.value[permission] ?: PermissionGrantState.DENIED
        if (current == PermissionGrantState.GRANTED) return PermissionGrantState.GRANTED
        if (current == PermissionGrantState.PERMANENTLY_DENIED) return PermissionGrantState.PERMANENTLY_DENIED
        val outcome = nextRequestOutcomes[permission] ?: PermissionGrantState.GRANTED
        stateMap.update { it + (permission to outcome) }
        return outcome
    }

    override fun observeStatuses(): Flow<Map<Permission, PermissionGrantState>> = stateMap.asStateFlow()
}

/**
 * Read-only [AssetService] test double that verifies plugin ownership on [BundledAsset] references.
 */
class FakeAssetService(
    private val ownerPluginId: String,
    private val rawAssetsMap: Map<String, ByteArray> = emptyMap(),
) : AssetService {

    val resolvedSysAssets = CopyOnWriteArrayList<SysAsset>()
    val resolvedBundledAssets = CopyOnWriteArrayList<BundledAsset>()

    override fun sys(key: SysAsset): AssetRef {
        resolvedSysAssets += key
        return AssetRef.Sys(asset = key)
    }

    override fun bundled(key: BundledAsset): AssetRef {
        check(key.pluginId == ownerPluginId) {
            "[Asset Isolation Violation] Plugin '$ownerPluginId' cannot resolve BundledAsset owned by '${key.pluginId}'."
        }
        resolvedBundledAssets += key
        return when (key) {
            is BundledAsset.Vector -> AssetRef.BundledVector(
                ownerPluginId = key.pluginId,
                name = key.name,
                drawableResId = key.drawableResId,
                fallbackSvgPath = key.fallbackSvgRelativePath,
            )
            is BundledAsset.Image -> AssetRef.BundledBitmap(key.pluginId, key.relativePath)
            is BundledAsset.Animated -> AssetRef.BundledAnimated(key.pluginId, key.relativePath)
            is BundledAsset.Lottie -> AssetRef.BundledLottie(key.pluginId, key.relativePath)
            is BundledAsset.Sprite -> AssetRef.BundledSprite(
                ownerPluginId = key.pluginId,
                name = key.name,
                imageRelativePath = key.imageRelativePath,
                descriptorRelativePath = key.descriptorRelativePath,
            )
            is BundledAsset.Html -> AssetRef.BundledHtml(key.pluginId, key.name, key.entryRelativePath)
            is BundledAsset.Script -> AssetRef.BundledScript(key.pluginId, key.name, key.entryRelativePath)
            is BundledAsset.Audio -> AssetRef.BundledAudio(key.pluginId, key.relativePath)
            is BundledAsset.Raw -> throw DeferredFeatureException("D-05")
        }
    }

    override fun openRaw(key: BundledAsset.Raw): InputStream {
        check(key.pluginId == ownerPluginId) {
            "[Asset Isolation Violation] Plugin '$ownerPluginId' cannot open Raw asset owned by '${key.pluginId}'."
        }
        val bytes = rawAssetsMap[key.relativePath]
            ?: throw DeferredFeatureException("D-05", "Raw asset '${key.relativePath}' not registered in FakeAssetService.")
        return ByteArrayInputStream(bytes)
    }
}

/**
 * Pure-JVM content-addressed [MediaStore] test double (`media://<pluginId>/<sha256>.<ext>`).
 */
class FakeMediaStore(
    private val pluginId: String,
    private val maxSingleImportBytes: Long = 20L * 1024L * 1024L,
) : MediaStore {

    private val blobs = ConcurrentHashMap<String, ByteArray>()
    private val entriesFlow = MutableStateFlow<List<MediaRef>>(emptyList())
    private val uriPayloads = ConcurrentHashMap<Uri, Pair<ByteArray, String>>()

    var nextPickedImage: Pair<ByteArray, String>? = null

    fun registerMockUri(uri: Uri, bytes: ByteArray, mime: String = "image/png") {
        uriPayloads[uri] = bytes.copyOf() to mime
    }

    fun readStoredBytes(ref: MediaRef): ByteArray? = blobs[ref.fileName]?.copyOf()

    override suspend fun import(uri: Uri): MediaRef {
        val (bytes, mime) = uriPayloads[uri]
            ?: error("URI '$uri' was not registered in FakeMediaStore.registerMockUri(...)")
        return putBytes(bytes, mime)
    }

    override suspend fun pickAndImportImage(): MediaRef? {
        val picked = nextPickedImage ?: return null
        return putBytes(picked.first, picked.second)
    }

    override suspend fun put(source: Source, mime: String): MediaRef {
        val buf = Buffer()
        buf.writeAll(source)
        val bytes = buf.readByteArray()
        require(bytes.isNotEmpty()) { "Cannot store empty media payload." }
        require(bytes.size.toLong() <= maxSingleImportBytes) {
            "Media payload (${bytes.size} B) exceeds single-import limit ($maxSingleImportBytes B)."
        }
        val sha256 = MessageDigest.getInstance("SHA-256")
            .digest(bytes)
            .joinToString("") { "%02x".format(it) }
        val ext = when (mime.lowercase()) {
            "image/png" -> "png"
            "image/jpeg", "image/jpg" -> "jpg"
            "image/webp" -> "webp"
            "image/gif" -> "gif"
            else -> "bin"
        }
        val ref = MediaRef(
            pluginId = pluginId,
            sha256 = sha256,
            extension = ext,
            mime = mime,
            sizeBytes = bytes.size.toLong(),
            createdAtEpochMs = System.currentTimeMillis(),
        )
        blobs[ref.fileName] = bytes
        entriesFlow.update { current ->
            (current.filterNot { it.fileName == ref.fileName } + ref)
        }
        return ref
    }

    override suspend fun delete(ref: MediaRef) {
        check(ref.pluginId == pluginId) { "Cannot delete MediaRef belonging to '${ref.pluginId}'." }
        blobs.remove(ref.fileName)
        entriesFlow.update { current -> current.filterNot { it.fileName == ref.fileName } }
    }

    override fun observe(): Flow<List<MediaRef>> = entriesFlow.asStateFlow()
}

/**
 * Policy-enforcing [TaskScheduler] test double (`PLAN.md` Section 8).
 */
class FakeTaskScheduler(
    private val manifest: PluginManifestMeta,
    var exactAlarmsAllowedBySystem: Boolean = true,
) : TaskScheduler {

    data class ScheduledTaskRecord(
        val id: String,
        val taskType: String,
        val kind: String,
        val params: Map<String, String>,
        val delayOrIntervalOrTrigger: Long,
        val cancelOnDeactivate: Boolean,
    )

    private val scheduled = linkedMapOf<String, ScheduledTaskRecord>()
    val scheduledTasks: List<ScheduledTaskRecord> get() = scheduled.values.toList()

    override suspend fun scheduleOneOff(
        taskId: String,
        taskType: String,
        initialDelayMs: Long,
        params: Map<String, String>,
        replaceExisting: Boolean,
        cancelOnDeactivate: Boolean,
    ) {
        check(manifest.background != BackgroundPolicy.None) {
            "[TaskScheduler Violation] Plugin '${manifest.id}' has BackgroundPolicy.None and cannot schedule background tasks."
        }
        if (replaceExisting || taskId !in scheduled) {
            scheduled[taskId] = ScheduledTaskRecord(
                id = taskId,
                taskType = taskType,
                kind = "ONE_OFF",
                params = params,
                delayOrIntervalOrTrigger = initialDelayMs,
                cancelOnDeactivate = cancelOnDeactivate,
            )
        }
    }

    override suspend fun schedulePeriodic(
        taskId: String,
        taskType: String,
        intervalMinutes: Long,
        params: Map<String, String>,
        replaceExisting: Boolean,
    ) {
        check(manifest.background != BackgroundPolicy.None) {
            "[TaskScheduler Violation] Plugin '${manifest.id}' has BackgroundPolicy.None and cannot schedule periodic tasks."
        }
        require(intervalMinutes >= 15L) { "WorkManager minimum periodic interval is 15 minutes (got $intervalMinutes)." }
        if (replaceExisting || taskId !in scheduled) {
            scheduled[taskId] = ScheduledTaskRecord(
                id = taskId,
                taskType = taskType,
                kind = "PERIODIC",
                params = params,
                delayOrIntervalOrTrigger = intervalMinutes,
                cancelOnDeactivate = false,
            )
        }
    }

    override suspend fun scheduleExact(
        alarmId: String,
        taskType: String,
        triggerAtEpochMillis: Long,
        params: Map<String, String>,
        cancelOnDeactivate: Boolean,
    ): ExactScheduleOutcome {
        if (manifest.background != BackgroundPolicy.Exact) {
            return ExactScheduleOutcome.REJECTED_POLICY
        }
        scheduled[alarmId] = ScheduledTaskRecord(
            id = alarmId,
            taskType = taskType,
            kind = if (exactAlarmsAllowedBySystem) "EXACT" else "EXACT_FALLBACK_WORK",
            params = params,
            delayOrIntervalOrTrigger = triggerAtEpochMillis,
            cancelOnDeactivate = cancelOnDeactivate,
        )
        return if (exactAlarmsAllowedBySystem) {
            ExactScheduleOutcome.SCHEDULED_EXACT
        } else {
            ExactScheduleOutcome.FALLBACK_INEXACT_NO_PERMISSION
        }
    }

    override suspend fun cancel(taskOrAlarmId: String) {
        scheduled.remove(taskOrAlarmId)
    }

    override suspend fun cancelAll() {
        scheduled.clear()
    }

    fun releaseDeactivateScopedTasks() {
        scheduled.entries.removeIf { it.value.cancelOnDeactivate }
    }

    fun clearAllSync() {
        scheduled.clear()
    }

    fun activeCount(): Int = scheduled.size

    override suspend fun quotaSnapshot(): PluginTaskQuotaSnapshot = PluginTaskQuotaSnapshot(
        pluginId = manifest.id,
        activeScheduledCount = scheduled.size,
    )
}

/**
 * Permission-aware [Notifier] test double (`PLAN.md` Section 8 & 9.4).
 */
class FakeNotifier(
    private val manifest: PluginManifestMeta,
    private val permissionGate: PermissionGate,
    var systemNotificationsEnabled: Boolean = true,
) : Notifier {

    private val active = linkedMapOf<Int, PluginNotificationSpec>()
    val postedNotifications: List<PluginNotificationSpec> get() = active.values.toList()
    var openedSettingsCount: Int = 0
        private set

    override fun areNotificationsEnabled(): Boolean = systemNotificationsEnabled

    override suspend fun notify(
        spec: PluginNotificationSpec,
        requestPermissionIfNeeded: Boolean,
    ): NotificationSendResult {
        check(Permission.POST_NOTIFICATIONS in manifest.permissions) {
            "[Notifier Violation] Plugin '${manifest.id}' must declare Permission.POST_NOTIFICATIONS in kernelPlugin {}."
        }
        if (!systemNotificationsEnabled) {
            return NotificationSendResult.SYSTEM_OR_CHANNEL_DISABLED
        }
        val grant = if (requestPermissionIfNeeded) {
            permissionGate.request(Permission.POST_NOTIFICATIONS)
        } else {
            permissionGate.status(Permission.POST_NOTIFICATIONS)
        }
        if (grant != PermissionGrantState.GRANTED) {
            return NotificationSendResult.PERMISSION_DENIED
        }
        active[spec.notificationId] = spec
        return NotificationSendResult.SENT
    }

    override fun cancel(notificationId: Int) {
        active.remove(notificationId)
    }

    override fun cancelAll() {
        active.clear()
    }

    override fun openSystemNotificationSettings(): Boolean {
        openedSettingsCount++
        return true
    }
}

class FakeEventBus : EventBus {
    private val flow = MutableSharedFlow<PluginEvent>(extraBufferCapacity = 64)
    val publishedEvents = CopyOnWriteArrayList<PluginEvent>()

    override fun publish(event: PluginEvent) {
        publishedEvents += event
        flow.tryEmit(event)
    }

    override fun <E : PluginEvent> observe(eventType: KClass<E>): Flow<E> =
        flow.filter { eventType.isInstance(it) }.let {
            @Suppress("UNCHECKED_CAST")
            it as Flow<E>
        }

    override fun observeTopic(topic: String): Flow<PluginEvent> =
        flow.filter { it.topic == topic }
}

class FakeServiceLocator : ServiceLocator {
    private val services = ConcurrentHashMap<KClass<out PluginService>, PluginService>()

    override fun <S : PluginService> register(contract: KClass<S>, implementation: S) {
        services[contract] = implementation
    }

    override fun <S : PluginService> unregister(contract: KClass<S>) {
        services.remove(contract)
    }

    @Suppress("UNCHECKED_CAST")
    override fun <S : PluginService> find(contract: KClass<S>): S? =
        services[contract] as? S
}

class FakePluginNavigator(
    initialRoute: PluginRoute? = null,
) : PluginNavigator {
    private val _currentRoute = MutableStateFlow(initialRoute)
    override val currentRoute: StateFlow<PluginRoute?> = _currentRoute.asStateFlow()

    val history = mutableListOf<PluginRoute>().apply {
        if (initialRoute != null) add(initialRoute)
    }

    override fun navigate(route: PluginRoute): RouteResult {
        history += route
        _currentRoute.value = route
        return RouteResult.Navigated(route)
    }

    override fun navigateBack(): Boolean {
        if (history.isEmpty()) return false
        history.removeAt(history.lastIndex)
        _currentRoute.value = history.lastOrNull()
        return true
    }
}

class FakeClipboard : PluginClipboard {
    data class ClipEntry(val label: String, val text: String, val sensitive: Boolean)
    val copiedClips = CopyOnWriteArrayList<ClipEntry>()

    override fun copyText(label: String, text: String, sensitive: Boolean) {
        copiedClips += ClipEntry(label, text, sensitive)
    }
}

class FakeFileShare(private val storage: FakePluginStorage, private val pluginId: String) : PluginFileShare {
    val exportedUris = CopyOnWriteArrayList<String>()

    override suspend fun createReadOnlyShareUri(relativePath: String, displayFileName: String): String? {
        storage.readBytes(relativePath) ?: return null
        val uri = "content://dev.planetarium.sky.fileprovider/plugin_exports/$pluginId/$displayFileName"
        exportedUris += uri
        return uri
    }
}

class FakePipeEndpoint : PluginPipeEndpoint {
    data class EmittedRecord(val portId: String, val payload: Map<String, PipeValue>)

    val emittedPackets = CopyOnWriteArrayList<EmittedRecord>()
    val activeWiredPorts = ConcurrentHashMap.newKeySet<String>()
    private val stateSignalFlows = ConcurrentHashMap<String, MutableStateFlow<Map<String, PipeValue>>>()
    var stubResponder: (suspend (portId: String, payload: Map<String, PipeValue>) -> List<PipeDeliveryReceipt>)? = null

    fun pushStateSignal(portId: String, payload: Map<String, PipeValue>) {
        stateSignalFlows.computeIfAbsent(portId) { MutableStateFlow(payload) }.value = payload
    }

    override fun hasActiveWires(portId: String): Boolean = portId in activeWiredPorts

    override fun observeStateSignal(portId: String): Flow<Map<String, PipeValue>> =
        stateSignalFlows.computeIfAbsent(portId) { MutableStateFlow(emptyMap()) }.asStateFlow()

    override suspend fun emit(
        portId: String,
        payload: Map<String, PipeValue>,
    ): List<PipeDeliveryReceipt> {
        emittedPackets += EmittedRecord(portId, payload)
        stubResponder?.let { return it(portId, payload) }
        return if (portId in activeWiredPorts) {
            listOf(
                PipeDeliveryReceipt(
                    wireId = "fake-wire-$portId",
                    targetPluginId = "fake_target",
                    targetPortId = "in",
                    status = PipeDeliveryStatus.DELIVERED,
                )
            )
        } else {
            emptyList()
        }
    }
}

class FakeBlobBroker(
    private val storage: PluginStorage,
) : PluginBlobBroker {
    private data class Entry(
        val relativePath: String,
        val inCache: Boolean,
        val mimeType: String,
        val byteSize: Long,
        var revoked: Boolean = false,
    )

    private val tokens = ConcurrentHashMap<String, Entry>()

    override suspend fun mintStorageBlob(
        relativePath: String,
        mimeType: String,
        byteSize: Long,
        inCache: Boolean,
        ttlMs: Long,
    ): PipeValue.BlobRef {
        val token = "fake-blob-${System.nanoTime()}-${tokens.size}"
        tokens[token] = Entry(relativePath, inCache, mimeType, byteSize)
        return PipeValue.BlobRef(token = token, mimeType = mimeType, byteSize = byteSize)
    }

    override suspend fun openBlobStream(token: String): InputStream? {
        val entry = tokens[token] ?: return null
        if (entry.revoked) return null
        return storage.openReadStream(entry.relativePath, inCache = entry.inCache)
    }

    override fun revokeBlob(token: String): Boolean {
        val entry = tokens[token] ?: return false
        entry.revoked = true
        tokens.remove(token)
        return true
    }

    fun revokeAll() {
        tokens.clear()
    }
}

class FakeAudioPlayer(
    var isAvailable: Boolean = true,
    var simulatedDurationMs: Long = 12L,
) : AudioPlayer {
    data class PlayedRecord(
        val clip: AudioClip,
        val options: PlaybackOptions,
    )

    val playedClips = CopyOnWriteArrayList<PlayedRecord>()
    var stopCount: Int = 0
        private set
    var customPlayHandler: (suspend (AudioClip, PlaybackOptions) -> PlaybackResult)? = null
    private val stateFlow = MutableStateFlow(AudioPlaybackState())

    override val capabilities: AudioCapabilities
        get() = AudioCapabilities(available = isAvailable)

    override suspend fun play(clip: AudioClip, options: PlaybackOptions): PlaybackResult {
        if (!isAvailable) return PlaybackResult.unavailable()
        playedClips += PlayedRecord(clip, options)
        stateFlow.value = AudioPlaybackState(
            isPlaying = true,
            activeTag = options.tag,
            activeSourcePluginId = options.originPluginId,
        )
        return try {
            customPlayHandler?.invoke(clip, options)
                ?: PlaybackResult(PlaybackStatus.COMPLETED, durationMs = simulatedDurationMs)
        } finally {
            stateFlow.value = AudioPlaybackState()
        }
    }

    override fun stopAll() {
        stopCount += 1
        stateFlow.value = AudioPlaybackState()
    }

    override fun observePlayback(): Flow<AudioPlaybackState> = stateFlow.asStateFlow()
}

class FakePluginLogger : StructuredDiagnosticLogger {
    data class LogRecord(val level: String, val message: String, val throwable: Throwable? = null)

    private val mutableRecords = CopyOnWriteArrayList<LogRecord>()
    private val mutableEvents = CopyOnWriteArrayList<DiagnosticEvent>()
    val records: List<LogRecord> get() = Collections.unmodifiableList(mutableRecords.toList())
    val events: List<DiagnosticEvent> get() = Collections.unmodifiableList(mutableEvents.toList())

    override fun d(message: String) {
        mutableRecords += LogRecord("D", message)
    }

    override fun i(message: String) {
        mutableRecords += LogRecord("I", message)
    }

    override fun w(message: String) {
        mutableRecords += LogRecord("W", message)
    }

    override fun e(message: String, throwable: Throwable?) {
        mutableRecords += LogRecord("E", message, throwable)
    }

    override fun record(event: DiagnosticEvent) {
        mutableEvents += event
    }
}

/**
 * M6 (`PLAN.md` Section 11 & Section 12) — Ready-to-use `FakePluginContext` for plugin unit tests.
 *
 * Usage in `plugins/plugin-<id>/src/test/...`:
 * ```kotlin
 * @Test
 * fun `plugin registers routes and persists state`() = runTest {
 *     val plugin = MyPlugin()
 *     val registry = FakePluginRegistry(plugin.manifest.id)
 *     plugin.register(registry)
 *
 *     val context = FakePluginContext(
 *         manifest = plugin.manifest,
 *         dispatcher = UnconfinedTestDispatcher(testScheduler),
 *     )
 *     plugin.activate(context)
 *     // assert on context.kv, context.storage, context.permissions, context.assets, etc.
 *     context.shutdown(plugin)
 * }
 * ```
 */
class FakePluginContext(
    override val manifest: PluginManifestMeta,
    dispatcher: CoroutineDispatcher = Dispatchers.Unconfined,
    initialPermissionGrants: Map<Permission, PermissionGrantState> = emptyMap(),
    override val device: PluginDeviceCapabilities = PluginDeviceCapabilities(),
    rawAssetsMap: Map<String, ByteArray> = emptyMap(),
) : PluginContext {

    override val pluginId: String get() = manifest.id

    private val supervisorJob = SupervisorJob()
    override val pluginScope: CoroutineScope = CoroutineScope(supervisorJob + dispatcher)

    override val navigator: FakePluginNavigator = FakePluginNavigator()
    override val eventBus: FakeEventBus = FakeEventBus()
    override val services: FakeServiceLocator = FakeServiceLocator()
    override val pipes: FakePipeEndpoint = FakePipeEndpoint()
    override val logger: FakePluginLogger = FakePluginLogger()

    override val storage: FakePluginStorage = FakePluginStorage()
    override val blobs: FakeBlobBroker = FakeBlobBroker(storage)
    override val kv: FakeKeyValueStore = FakeKeyValueStore()
    override val database: FakePluginDatabase = FakePluginDatabase()
    override val permissions: FakePermissionGate = FakePermissionGate(
        declaredPermissions = manifest.permissions,
        initialGrants = initialPermissionGrants,
    )
    override val clipboard: FakeClipboard = FakeClipboard()
    override val fileShare: FakeFileShare = FakeFileShare(storage, manifest.id)
    override val documents: FakeDocumentPicker = FakeDocumentPicker(storage)

    override val assets: FakeAssetService = FakeAssetService(
        ownerPluginId = manifest.id,
        rawAssetsMap = rawAssetsMap,
    )
    override val mediaStore: FakeMediaStore = FakeMediaStore(pluginId = manifest.id)
    override val scheduler: FakeTaskScheduler = FakeTaskScheduler(manifest = manifest)
    override val notifications: FakeNotifier = FakeNotifier(
        manifest = manifest,
        permissionGate = permissions,
    )

    override val http: PluginHttp = object : PluginHttp {}
    override val audio: FakeAudioPlayer = FakeAudioPlayer()
    override val rawAssets: RawAssetReader = object : RawAssetReader {
        override fun openRaw(key: String): InputStream =
            rawAssetsMap[key]?.let(::ByteArrayInputStream)
                ?: throw DeferredFeatureException("D-05")
    }

    val isScopeActive: Boolean get() = supervisorJob.isActive

    /**
     * Simulates kernel deactivation: invokes [Plugin.deactivate] and cancels [pluginScope].
     */
    suspend fun shutdown(plugin: Plugin? = null) {
        plugin?.deactivate()
        blobs.revokeAll()
        pluginScope.cancel("FakePluginContext shutdown")
    }

    /**
     * Creates a [PluginScreenContext] backed by this [FakePluginContext] for screen-level helper tests.
     */
    fun screenContext(
        routePath: String = "main",
        params: Map<String, String> = emptyMap(),
    ): PluginScreenContext = object : PluginScreenContext {
        override val pluginId: String get() = manifest.id
        override val routePath: String get() = routePath
        override val params: Map<String, String> get() = params
        override val pluginContext: PluginContext get() = this@FakePluginContext
        override fun navigateTo(route: PluginRoute): RouteResult = navigator.navigate(route)
        override fun navigateBack(): Boolean = navigator.navigateBack()
    }
}

/**
 * Pure-JVM [DocumentPicker] test double backed by [FakePluginStorage] with configurable
 * staged imports, saved-file captures, and quota enforcement.
 */
class FakeDocumentPicker(
    private val storage: PluginStorage,
    var maxDocumentBytes: Long = 268_435_456L,
) : DocumentPicker {

    data class StagedImport(
        val displayName: String,
        val bytes: ByteArray,
        val mimeType: String? = "application/octet-stream",
    )

    data class PickCallRecord(
        val mimeTypes: List<String>,
        val targetPrefix: String,
        val inCache: Boolean,
    )

    data class SavedDocumentRecord(
        val sourceRelativePath: String,
        val suggestedFileName: String,
        val mimeType: String,
        val bytes: ByteArray,
    )

    data class SharedDocumentRecord(
        val sourceRelativePath: String,
        val displayFileName: String,
        val mimeType: String,
        val chooserTitle: String?,
    )

    override var available: Boolean = true
    var cancelNextSave: Boolean = false
    private val importQueue = ArrayDeque<StagedImport?>()
    val pickCalls = CopyOnWriteArrayList<PickCallRecord>()
    val savedDocuments = CopyOnWriteArrayList<SavedDocumentRecord>()
    val sharedDocuments = CopyOnWriteArrayList<SharedDocumentRecord>()

    fun enqueueImport(displayName: String, bytes: ByteArray, mimeType: String? = "application/octet-stream") {
        importQueue.addLast(StagedImport(displayName, bytes.copyOf(), mimeType))
    }

    fun enqueueCancelledImport() {
        importQueue.addLast(null)
    }

    override suspend fun pickAndImport(
        mimeTypes: List<String>,
        targetPrefix: String,
        inCache: Boolean,
    ): DocumentPickResult {
        if (!available) return DocumentPickResult.Unavailable
        pickCalls += PickCallRecord(mimeTypes = mimeTypes.toList(), targetPrefix = targetPrefix, inCache = inCache)
        if (importQueue.isEmpty()) return DocumentPickResult.Cancelled
        val staged = importQueue.removeFirst() ?: return DocumentPickResult.Cancelled
        if (staged.bytes.size.toLong() > maxDocumentBytes) {
            return DocumentPickResult.TooLarge(maxDocumentBytes)
        }
        val safePrefix = targetPrefix.trim('/').ifBlank { "imports" }
        val safeName = staged.displayName.replace(Regex("[^A-Za-z0-9_.-]"), "_").ifBlank { "document.bin" }
        val relPath = "$safePrefix/${System.nanoTime()}_$safeName"
        storage.writeStreamAtomic(relPath, inCache = inCache) { out ->
            out.write(staged.bytes)
        }
        return DocumentPickResult.Imported(
            PickedDocument(
                relativePath = relPath,
                displayName = staged.displayName,
                mimeType = staged.mimeType,
                sizeBytes = staged.bytes.size.toLong(),
                inCache = inCache,
            )
        )
    }

    override suspend fun saveAs(
        sourceRelativePath: String,
        suggestedFileName: String,
        mimeType: String,
        inCache: Boolean,
    ): DocumentSaveResult {
        if (!available) return DocumentSaveResult.Unavailable
        if (cancelNextSave) {
            cancelNextSave = false
            return DocumentSaveResult.Cancelled
        }
        val bytes = storage.readBytes(sourceRelativePath, inCache = inCache)
            ?: return DocumentSaveResult.MissingSource
        savedDocuments += SavedDocumentRecord(
            sourceRelativePath = sourceRelativePath,
            suggestedFileName = suggestedFileName,
            mimeType = mimeType,
            bytes = bytes,
        )
        return DocumentSaveResult.Saved(bytes.size.toLong())
    }

    override suspend fun share(
        sourceRelativePath: String,
        displayFileName: String,
        mimeType: String,
        chooserTitle: String?,
    ): DocumentShareResult {
        if (!available) return DocumentShareResult.Unavailable
        val exists = storage.readBytes(sourceRelativePath, inCache = false) != null
        if (!exists) return DocumentShareResult.MissingSource
        sharedDocuments += SharedDocumentRecord(
            sourceRelativePath = sourceRelativePath,
            displayFileName = displayFileName,
            mimeType = mimeType,
            chooserTitle = chooserTitle,
        )
        return DocumentShareResult.Launched
    }
}

