package dev.planetarium.sky.kernel

import dev.planetarium.sky.capabilities.security.AtomicFileIo
import dev.planetarium.sky.pluginapi.InputPortSpec
import dev.planetarium.sky.pluginapi.OutputPortSpec
import dev.planetarium.sky.pluginapi.PipeChannelKind
import dev.planetarium.sky.pluginapi.PipeDeliveryReceipt
import dev.planetarium.sky.pluginapi.PipeDeliveryStatus
import dev.planetarium.sky.pluginapi.PipePacket
import dev.planetarium.sky.pluginapi.PipeValue
import dev.planetarium.sky.pluginapi.PipelineWire
import dev.planetarium.sky.pluginapi.PluginContext
import dev.planetarium.sky.pluginapi.PluginPipeEndpoint
import dev.planetarium.sky.pluginapi.PluginPortHandler
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.nio.charset.StandardCharsets
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.coroutineContext

// ==============================================================================
// 1. Persistence DTOs & Atomic Wire Store
// ==============================================================================

@Serializable
internal data class StoredPipeValueDto(
    val kind: String,
    val raw: String,
) {
    fun toDomain(): PipeValue = when (kind) {
        "int" -> PipeValue.IntVal(requireNotNull(raw.toLongOrNull()) { "Invalid stored integer" })
        "decimal" -> PipeValue.DecimalVal(requireNotNull(raw.toDoubleOrNull()) { "Invalid stored decimal" })
        "bool" -> PipeValue.BoolVal(requireNotNull(raw.toBooleanStrictOrNull()) { "Invalid stored boolean" })
        "text" -> PipeValue.Text(raw)
        else -> error("Unknown stored value kind")
    }

    companion object {
        fun fromDomain(v: PipeValue): StoredPipeValueDto = when (v) {
            is PipeValue.Text -> StoredPipeValueDto("text", v.value)
            is PipeValue.IntVal -> StoredPipeValueDto("int", v.value.toString())
            is PipeValue.DecimalVal -> StoredPipeValueDto("decimal", v.value.toString())
            is PipeValue.BoolVal -> StoredPipeValueDto("bool", v.value.toString())
            is PipeValue.BlobRef -> error("Ephemeral BlobRef cannot be persisted in static wire bindings")
        }
    }
}

@Serializable
internal data class StoredPipelineWireDto(
    val wireId: String,
    val name: String = "",
    val sourcePluginId: String,
    val sourcePortId: String,
    val targetPluginId: String,
    val targetPortId: String,
    val fieldMapping: Map<String, String> = emptyMap(),
    val staticBindings: Map<String, StoredPipeValueDto> = emptyMap(),
    val enabled: Boolean = true,
) {
    fun toDomain(): PipelineWire = PipelineWire(
        wireId = wireId,
        name = name,
        sourcePluginId = sourcePluginId,
        sourcePortId = sourcePortId,
        targetPluginId = targetPluginId,
        targetPortId = targetPortId,
        fieldMapping = fieldMapping,
        staticBindings = staticBindings.mapValues { it.value.toDomain() },
        enabled = enabled,
    )

    companion object {
        fun fromDomain(w: PipelineWire): StoredPipelineWireDto = StoredPipelineWireDto(
            wireId = w.wireId,
            name = w.name,
            sourcePluginId = w.sourcePluginId,
            sourcePortId = w.sourcePortId,
            targetPluginId = w.targetPluginId,
            targetPortId = w.targetPortId,
            fieldMapping = w.fieldMapping,
            staticBindings = w.staticBindings.mapValues { StoredPipeValueDto.fromDomain(it.value) },
            enabled = w.enabled,
        )
    }
}

@Serializable
internal data class StoredPipelineLedgerDto(
    val formatVersion: Int = 1,
    val wires: List<StoredPipelineWireDto> = emptyList(),
)

/**
 * Persists user-created [PipelineWire] connections atomically in `filesDir/kernel/pipeline_wires.json`.
 * When [wireFile] is `null`, operates purely in-memory for unit tests.
 */
class PipelineWireStore(
    private val wireFile: File? = null,
) {
    private val json = Json {
        // A newer/unknown schema must not be read and later rewritten with fields dropped.
        ignoreUnknownKeys = false
        encodeDefaults = true
    }

    @Synchronized
    fun load(): List<PipelineWire> {
        val file = wireFile ?: return emptyList()
        if (!file.exists()) return emptyList()
        check(file.isFile) { "Connection store is not a regular file" }
        val raw = file.readText(StandardCharsets.UTF_8)
        val ledger = json.decodeFromString(StoredPipelineLedgerDto.serializer(), raw)
        check(ledger.formatVersion == 1) { "Unsupported connection store version" }
        val result = ledger.wires.map { it.toDomain() }
        check(result.all { it.wireId.isNotBlank() } && result.map { it.wireId }.toSet().size == result.size) {
            "Invalid or duplicate connection ID"
        }
        return result
    }

    @Synchronized
    fun save(wires: List<PipelineWire>) {
        val file = wireFile ?: return
        val dto = StoredPipelineLedgerDto(
            wires = wires.map { StoredPipelineWireDto.fromDomain(it) },
        )
        val bytes = json.encodeToString(StoredPipelineLedgerDto.serializer(), dto)
            .toByteArray(StandardCharsets.UTF_8)
        AtomicFileIo.writeBytesAtomic(file, bytes)
    }
}

// ==============================================================================
// 2. Public Port Inspection Models & Coroutine Hop Context
// ==============================================================================

data class RegisteredOutputPortInfo(
    val pluginId: String,
    val pluginDisplayName: String,
    val spec: OutputPortSpec,
)

data class RegisteredInputPortInfo(
    val pluginId: String,
    val pluginDisplayName: String,
    val spec: InputPortSpec,
)

private class PipelineHopContext(
    val depth: Int,
) : AbstractCoroutineContextElement(Key) {
    companion object Key : CoroutineContext.Key<PipelineHopContext>
}

// ==============================================================================
// 3. Kernel Pipeline Broker (User-Directed Module Flow Engine)
// ==============================================================================

/**
 * Mediates opt-in, user-configured pipeline connections between standalone plugins.
 *
 * - Default zero coupling: unwired emissions finish in O(1) without touching any other module.
 * - Cycle guard: caps transitive hops at [MAX_PIPELINE_HOPS] per coroutine chain.
 * - Fault isolation: target errors are attributed to the target plugin and never propagate to the source.
 */
enum class PipelineStoreStatus { AVAILABLE, READ_FAILED, WRITE_FAILED }

private fun PipelineWire.frozen(): PipelineWire = copy(
    fieldMapping = Collections.unmodifiableMap(LinkedHashMap(fieldMapping)),
    staticBindings = Collections.unmodifiableMap(LinkedHashMap(staticBindings)),
)

class KernelPipelineBroker(
    private val wireStore: PipelineWireStore = PipelineWireStore(),
    private val isTargetEligible: (pluginId: String) -> Boolean,
    private val ensureTargetActivated: suspend (pluginId: String) -> PluginContext?,
    private val resolveInputHandler: (pluginId: String, portId: String) -> Pair<InputPortSpec, PluginPortHandler>?,
    private val resolveOutputSpec: (pluginId: String, portId: String) -> OutputPortSpec? = { _, _ -> null },
    private val listDefaultSystemSinks: (protocolId: String) -> List<Pair<String, InputPortSpec>> = { emptyList() },
    private val onTargetException: suspend (pluginId: String, throwable: Throwable) -> Unit = { _, _ -> },
    private val logRedactor: (String) -> String = { it },
    private val logSink: (level: String, tag: String, message: String) -> Unit = { _, _, _ -> },
) {
    companion object {
        const val MAX_PIPELINE_HOPS = 4
        const val MAX_INLINE_PAYLOAD_BYTES = 256 * 1024

        internal fun estimateInlinePayloadBytes(payload: Map<String, PipeValue>): Int {
            var total = 0
            for ((k, v) in payload) {
                total += k.length * 2 + 16
                total += when (v) {
                    is PipeValue.Text -> v.value.length * 2
                    is PipeValue.IntVal -> 8
                    is PipeValue.DecimalVal -> 8
                    is PipeValue.BoolVal -> 1
                    is PipeValue.BlobRef -> v.token.length * 2 + v.mimeType.length * 2 + 8
                }
                if (total > MAX_INLINE_PAYLOAD_BYTES) return total
            }
            return total
        }
    }

    private val stateSignals = ConcurrentHashMap<String, MutableStateFlow<Map<String, PipeValue>>>()

    private val loadedWires = try { wireStore.load() } catch (_: Exception) { null }
    private val wireMap = linkedMapOf<String, PipelineWire>().apply {
        loadedWires.orEmpty().forEach { put(it.wireId, it.frozen()) }
    }
    private val _storageStatus = MutableStateFlow(
        if (loadedWires == null) PipelineStoreStatus.READ_FAILED else PipelineStoreStatus.AVAILABLE,
    )
    val storageStatus: StateFlow<PipelineStoreStatus> = _storageStatus.asStateFlow()
    private val _wires = MutableStateFlow(wireMap.values.toList())
    val wires: StateFlow<List<PipelineWire>> = _wires.asStateFlow()

    @Synchronized
    fun upsertWire(wire: PipelineWire): Boolean {
        require(wire.wireId.isNotBlank()) { "wireId must not be blank" }
        require(wire.sourcePluginId != wire.targetPluginId || wire.sourcePortId != wire.targetPortId) {
            "Self-loop wire on identical plugin port is not allowed"
        }
        val next = LinkedHashMap(wireMap)
        next[wire.wireId] = wire.frozen()
        return persistAndPublishLocked(next)
    }

    @Synchronized
    fun setWireEnabled(wireId: String, enabled: Boolean): Boolean {
        val existing = wireMap[wireId] ?: return false
        val next = LinkedHashMap(wireMap)
        next[wireId] = existing.copy(enabled = enabled)
        return persistAndPublishLocked(next)
    }

    @Synchronized
    fun removeWire(wireId: String): Boolean {
        if (wireId !in wireMap) return false
        val next = LinkedHashMap(wireMap)
        next.remove(wireId)
        return persistAndPublishLocked(next)
    }

    @Synchronized
    fun removeWiresForPlugin(pluginId: String): Int {
        val next = LinkedHashMap(wireMap)
        next.entries.removeIf { (_, w) -> w.sourcePluginId == pluginId || w.targetPluginId == pluginId }
        val removedCount = wireMap.size - next.size
        return if (removedCount > 0 && persistAndPublishLocked(next)) removedCount else 0
    }

    fun clearStateSignalsForPlugin(pluginId: String) {
        val prefix = "$pluginId:"
        stateSignals.keys.removeIf { it.startsWith(prefix) }
    }

    fun scopedEndpoint(sourcePluginId: String): PluginPipeEndpoint = object : PluginPipeEndpoint {
        override fun hasActiveWires(portId: String): Boolean {
            if (_storageStatus.value != PipelineStoreStatus.AVAILABLE) return false
            return effectiveWires(sourcePluginId, portId).any { it.enabled && isTargetEligible(it.targetPluginId) }
        }

        override fun observeStateSignal(portId: String): Flow<Map<String, PipeValue>> =
            stateSignals.computeIfAbsent("$sourcePluginId:$portId") { MutableStateFlow(emptyMap()) }.asStateFlow()

        override suspend fun emit(
            portId: String,
            payload: Map<String, PipeValue>,
        ): List<PipeDeliveryReceipt> = dispatchFromPort(
            sourcePluginId = sourcePluginId,
            sourcePortId = portId,
            rawPayload = payload,
        )
    }

    suspend fun dispatchFromPort(
        sourcePluginId: String,
        sourcePortId: String,
        rawPayload: Map<String, PipeValue>,
    ): List<PipeDeliveryReceipt> {
        val candidates = effectiveWires(sourcePluginId, sourcePortId)
        if (candidates.isEmpty()) return emptyList()
        if (_storageStatus.value != PipelineStoreStatus.AVAILABLE) {
            return candidates.map { wire ->
                PipeDeliveryReceipt(
                    wireId = wire.wireId,
                    targetPluginId = wire.targetPluginId,
                    targetPortId = wire.targetPortId,
                    status = PipeDeliveryStatus.SKIPPED_STORE_UNAVAILABLE,
                    diagnosticMessage = "连接数据不可用，已暂停传递",
                )
            }
        }
        val estimatedBytes = estimateInlinePayloadBytes(rawPayload)
        if (estimatedBytes > MAX_INLINE_PAYLOAD_BYTES) {
            logSink(
                "WARN",
                "Kernel.Pipeline",
                "Rejected oversized inline payload ($estimatedBytes B > $MAX_INLINE_PAYLOAD_BYTES B) from '$sourcePluginId:$sourcePortId'.",
            )
            return candidates.map { wire ->
                PipeDeliveryReceipt(
                    wireId = wire.wireId,
                    targetPluginId = wire.targetPluginId,
                    targetPortId = wire.targetPortId,
                    status = PipeDeliveryStatus.REJECTED_PAYLOAD_TOO_LARGE,
                    diagnosticMessage = "管道内联载荷超过 256 KiB 安全上限，二进制数据请使用 BlobRef",
                )
            }
        }

        val currentDepth = coroutineContext[PipelineHopContext]?.depth ?: 0
        if (currentDepth >= MAX_PIPELINE_HOPS) {
            logSink(
                "WARN",
                "Kernel.Pipeline",
                "Cycle guard stopped emission from '$sourcePluginId:$sourcePortId' at hopDepth=$currentDepth.",
            )
            return candidates.map { wire ->
                PipeDeliveryReceipt(
                    wireId = wire.wireId,
                    targetPluginId = wire.targetPluginId,
                    targetPortId = wire.targetPortId,
                    status = PipeDeliveryStatus.SKIPPED_CYCLE_GUARD,
                    diagnosticMessage = "超过最大管道跳数 ($MAX_PIPELINE_HOPS)，已自动阻断循环连接",
                )
            }
        }

        val receipts = ArrayList<PipeDeliveryReceipt>(candidates.size)
        for (wire in candidates) {
            if (!wire.enabled) {
                receipts += PipeDeliveryReceipt(
                    wireId = wire.wireId,
                    targetPluginId = wire.targetPluginId,
                    targetPortId = wire.targetPortId,
                    status = PipeDeliveryStatus.SKIPPED_WIRE_DISABLED,
                )
                continue
            }

            if (!isTargetEligible(wire.targetPluginId)) {
                receipts += PipeDeliveryReceipt(
                    wireId = wire.wireId,
                    targetPluginId = wire.targetPluginId,
                    targetPortId = wire.targetPortId,
                    status = PipeDeliveryStatus.SKIPPED_TARGET_UNAVAILABLE,
                    diagnosticMessage = "目标模块当前处于停用、已卸载或保护状态",
                )
                continue
            }

            val targetCtx = ensureTargetActivated(wire.targetPluginId)
            val resolved = resolveInputHandler(wire.targetPluginId, wire.targetPortId)
            if (targetCtx == null || resolved == null) {
                receipts += PipeDeliveryReceipt(
                    wireId = wire.wireId,
                    targetPluginId = wire.targetPluginId,
                    targetPortId = wire.targetPortId,
                    status = PipeDeliveryStatus.SKIPPED_TARGET_UNAVAILABLE,
                    diagnosticMessage = "目标模块或输入端口不可用",
                )
                continue
            }

            val (inputSpec, handler) = resolved
            val transformedPayload = buildTargetPayload(
                sourcePayload = rawPayload,
                wire = wire,
                inputSpec = inputSpec,
            )
            if (inputSpec.channelKind == PipeChannelKind.STATE_SIGNAL ||
                resolveOutputSpec(sourcePluginId, sourcePortId)?.channelKind == PipeChannelKind.STATE_SIGNAL
            ) {
                stateSignals.computeIfAbsent("${wire.targetPluginId}:${wire.targetPortId}") {
                    MutableStateFlow(transformedPayload)
                }.value = transformedPayload
            }
            val packet = PipePacket(
                wireId = wire.wireId,
                sourcePluginId = sourcePluginId,
                sourcePortId = sourcePortId,
                targetPluginId = wire.targetPluginId,
                targetPortId = wire.targetPortId,
                payload = transformedPayload,
                hopDepth = currentDepth + 1,
            )

            val receipt = try {
                val reply = withContext(PipelineHopContext(currentDepth + 1)) {
                    handler.onPacket(targetCtx, packet)
                }
                PipeDeliveryReceipt(
                    wireId = wire.wireId,
                    targetPluginId = wire.targetPluginId,
                    targetPortId = wire.targetPortId,
                    status = PipeDeliveryStatus.DELIVERED,
                    response = reply,
                )
            } catch (t: Throwable) {
                val scrubbed = logRedactor(t.message ?: t.javaClass.simpleName)
                logSink(
                    "ERROR",
                    "Kernel.Pipeline",
                    "Target '${wire.targetPluginId}:${wire.targetPortId}' failed on wire '${wire.wireId}': $scrubbed",
                )
                onTargetException(wire.targetPluginId, t)
                PipeDeliveryReceipt(
                    wireId = wire.wireId,
                    targetPluginId = wire.targetPluginId,
                    targetPortId = wire.targetPortId,
                    status = PipeDeliveryStatus.FAILED_TARGET_ERROR,
                    diagnosticMessage = scrubbed,
                )
            }
            receipts += receipt
        }
        return receipts
    }

    @Synchronized
    private fun matchingWires(sourcePluginId: String, sourcePortId: String): List<PipelineWire> =
        wireMap.values.filter { it.sourcePluginId == sourcePluginId && it.sourcePortId == sourcePortId }

    private fun effectiveWires(sourcePluginId: String, sourcePortId: String): List<PipelineWire> {
        val explicit = matchingWires(sourcePluginId, sourcePortId)
        if (explicit.isNotEmpty()) return explicit
        val outputSpec = resolveOutputSpec(sourcePluginId, sourcePortId) ?: return emptyList()
        val protocol = outputSpec.protocolId?.takeIf { it.isNotBlank() } ?: return emptyList()
        return listDefaultSystemSinks(protocol)
            .filter { (targetPluginId, _) -> targetPluginId != sourcePluginId }
            .map { (targetPluginId, inputSpec) ->
                PipelineWire(
                    wireId = "sys-auto:$protocol:$sourcePluginId:$sourcePortId->$targetPluginId:${inputSpec.portId}",
                    name = "系统默认路由 ($protocol)",
                    sourcePluginId = sourcePluginId,
                    sourcePortId = sourcePortId,
                    targetPluginId = targetPluginId,
                    targetPortId = inputSpec.portId,
                    enabled = true,
                )
            }
    }

    private fun buildTargetPayload(
        sourcePayload: Map<String, PipeValue>,
        wire: PipelineWire,
        inputSpec: InputPortSpec,
    ): Map<String, PipeValue> {
        val out = linkedMapOf<String, PipeValue>()
        // 1. Apply input port schema defaults first
        for (field in inputSpec.fields) {
            field.defaultValue?.let { defaultVal ->
                out[field.key] = defaultVal
            }
        }
        // 2. Pass through matching keys from source payload
        for ((k, v) in sourcePayload) {
            out[k] = v
        }
        // 3. Apply explicit sourceKey -> targetKey mappings configured on the wire
        for ((srcKey, dstKey) in wire.fieldMapping) {
            val mappedVal = sourcePayload[srcKey]
            if (mappedVal != null) {
                out[dstKey] = mappedVal
            }
        }
        // 4. Apply user-configured static parameter bindings (highest precedence)
        for ((k, v) in wire.staticBindings) {
            out[k] = v
        }
        return out
    }

    private fun persistAndPublishLocked(next: LinkedHashMap<String, PipelineWire>): Boolean {
        if (_storageStatus.value != PipelineStoreStatus.AVAILABLE) return false
        val list = next.values.toList()
        try {
            wireStore.save(list)
        } catch (_: Exception) {
            // The durable outcome may be uncertain. Never continue overwriting the store or
            // publish a candidate as committed; require a fresh successful load on restart.
            _storageStatus.value = PipelineStoreStatus.WRITE_FAILED
            return false
        }
        wireMap.clear()
        wireMap.putAll(next)
        _wires.value = list
        return true
    }
}
