package dev.planetarium.sky.pluginapi

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow

/**
 * Unified Reactive Event-Pipe v2 Contract (DeepSeek Harness / Cordis + Scoped Capability Tokens):
 *
 * Design Principles:
 * 1. **Zero Implicit Coupling by Default**: Plugins declare local [OutputPortSpec]s and [InputPortSpec]s
 *    without knowing or referencing any other plugin ID or service interface.
 * 2. **User-Owned Explicit Wiring + Optional Protocol System Sink**: Data flows across explicit
 *    user-configured [PipelineWire]s, or—when unwired—falls back to an eligible built-in default
 *    system sink matching [OutputPortSpec.protocolId] (such as `sky.audio.play.v1`). User explicit
 *    wires always override default system sinks.
 * 3. **Bounded Memory & Fault Isolation**: Inline [PipePacket.payload] maps are strictly capped at
 *    `256 KiB`; binary/audio payloads pass zero-copy [PipeValue.BlobRef] tokens backed by
 *    [PluginBlobBroker]. Downstream failures never propagate to upstream emitters.
 */
object PluginPipeProtocols {
    const val AUDIO_PLAY_V1: String = "sky.audio.play.v1"
}

enum class PipeChannelKind {
    /** Discrete fire-and-deliver packet channel. */
    EVENT,

    /** Conflated retained latest-value reactive signal channel (`StateFlow` semantics). */
    STATE_SIGNAL,
}

sealed interface PipeValue {
    data class Text(val value: String) : PipeValue
    data class IntVal(val value: Long) : PipeValue
    data class DecimalVal(val value: Double) : PipeValue
    data class BoolVal(val value: Boolean) : PipeValue
    data class BlobRef(
        val token: String,
        val mimeType: String = "application/octet-stream",
        val byteSize: Long = -1L,
    ) : PipeValue
}

fun Map<String, PipeValue>.getText(key: String): String? = when (val v = this[key]) {
    is PipeValue.Text -> v.value
    is PipeValue.IntVal -> v.value.toString()
    is PipeValue.DecimalVal -> v.value.toString()
    is PipeValue.BoolVal -> v.value.toString()
    is PipeValue.BlobRef -> null
    null -> null
}

fun Map<String, PipeValue>.getLong(key: String): Long? = when (val v = this[key]) {
    is PipeValue.IntVal -> v.value
    is PipeValue.DecimalVal -> v.value.toLong()
    is PipeValue.Text -> v.value.toLongOrNull()
    is PipeValue.BoolVal -> if (v.value) 1L else 0L
    is PipeValue.BlobRef -> null
    null -> null
}

fun Map<String, PipeValue>.getDouble(key: String): Double? = when (val v = this[key]) {
    is PipeValue.DecimalVal -> v.value
    is PipeValue.IntVal -> v.value.toDouble()
    is PipeValue.Text -> v.value.toDoubleOrNull()
    is PipeValue.BoolVal -> if (v.value) 1.0 else 0.0
    is PipeValue.BlobRef -> null
    null -> null
}

fun Map<String, PipeValue>.getBoolean(key: String): Boolean? = when (val v = this[key]) {
    is PipeValue.BoolVal -> v.value
    is PipeValue.Text -> v.value.toBooleanStrictOrNull()
    is PipeValue.IntVal -> v.value != 0L
    is PipeValue.DecimalVal -> v.value != 0.0
    is PipeValue.BlobRef -> null
    null -> null
}

fun Map<String, PipeValue>.getBlobRef(key: String): PipeValue.BlobRef? =
    this[key] as? PipeValue.BlobRef

enum class PortFieldType {
    TEXT,
    INT,
    DECIMAL,
    BOOL,
    BLOB_REF,
}

data class PortFieldSpec(
    val key: String,
    val label: String,
    val type: PortFieldType,
    val required: Boolean = false,
    val defaultValue: PipeValue? = null,
)

data class OutputPortSpec(
    val portId: String,
    val displayName: String,
    val description: String = "",
    val fields: List<PortFieldSpec> = emptyList(),
    val channelKind: PipeChannelKind = PipeChannelKind.EVENT,
    val protocolId: String? = null,
)

data class InputPortSpec(
    val portId: String,
    val displayName: String,
    val description: String = "",
    val fields: List<PortFieldSpec> = emptyList(),
    val channelKind: PipeChannelKind = PipeChannelKind.EVENT,
    val protocolId: String? = null,
    val isDefaultSystemSink: Boolean = false,
)

data class PipePacket(
    val wireId: String,
    val sourcePluginId: String,
    val sourcePortId: String,
    val targetPluginId: String,
    val targetPortId: String,
    val payload: Map<String, PipeValue>,
    val hopDepth: Int = 0,
    val timestampEpochMs: Long = System.currentTimeMillis(),
)

enum class PipeDeliveryStatus {
    DELIVERED,
    SKIPPED_WIRE_DISABLED,
    SKIPPED_TARGET_UNAVAILABLE,
    SKIPPED_CYCLE_GUARD,
    FAILED_TARGET_ERROR,
    SKIPPED_STORE_UNAVAILABLE,
    REJECTED_PAYLOAD_TOO_LARGE,
}

data class PipeDeliveryReceipt(
    val wireId: String,
    val targetPluginId: String,
    val targetPortId: String,
    val status: PipeDeliveryStatus,
    val response: Map<String, PipeValue> = emptyMap(),
    val diagnosticMessage: String? = null,
)

/**
 * User-configured directed connection between one module's output port and another module's input port.
 */
data class PipelineWire(
    val wireId: String,
    val name: String = "",
    val sourcePluginId: String,
    val sourcePortId: String,
    val targetPluginId: String,
    val targetPortId: String,
    val fieldMapping: Map<String, String> = emptyMap(),
    val staticBindings: Map<String, PipeValue> = emptyMap(),
    val enabled: Boolean = true,
)

fun interface PluginPortHandler {
    suspend fun onPacket(
        context: PluginContext,
        packet: PipePacket,
    ): Map<String, PipeValue>
}

/**
 * Scoped pipeline gateway exposed on [PluginContext.pipes].
 * Plugins emit only to their own declared `portId` and remain 100% decoupled when unwired.
 */
interface PluginPipeEndpoint {
    fun hasActiveWires(portId: String): Boolean = false

    suspend fun emit(
        portId: String,
        payload: Map<String, PipeValue> = emptyMap(),
    ): List<PipeDeliveryReceipt> = emptyList()

    fun observeStateSignal(portId: String): Flow<Map<String, PipeValue>> = emptyFlow()

    companion object {
        val NoOp: PluginPipeEndpoint = object : PluginPipeEndpoint {}
    }
}
