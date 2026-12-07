package dev.planetarium.sky.pluginapi

/** Host-inspected declarations, not direct access to another plugin instance. */
data class ConfigOutputPort(val pluginId: String, val pluginName: String, val spec: OutputPortSpec)
data class ConfigInputPort(val pluginId: String, val pluginName: String, val spec: InputPortSpec)

enum class ConfigStoreState { AVAILABLE, READ_FAILED, WRITE_FAILED }

data class PipelineConfigurationSnapshot(
    val outputs: List<ConfigOutputPort>,
    val inputs: List<ConfigInputPort>,
    val wires: List<PipelineWire>,
    val store: ConfigStoreState,
)

data class PipelineWireDraft(
    val name: String,
    val sourcePluginId: String,
    val sourcePortId: String,
    val targetPluginId: String,
    val targetPortId: String,
    val fieldMapping: Map<String, String> = emptyMap(),
    val staticBindings: Map<String, PipeValue> = emptyMap(),
    val enabled: Boolean = true,
)

sealed interface PipelineConfigResult {
    data class Snapshot(val value: PipelineConfigurationSnapshot) : PipelineConfigResult
    data class Saved(val wire: PipelineWire) : PipelineConfigResult
    data object Deleted : PipelineConfigResult
    data class Invalid(val reason: String) : PipelineConfigResult
    data object Conflict : PipelineConfigResult
    data object NotFound : PipelineConfigResult
    data object StoreUnavailable : PipelineConfigResult
    data object Unavailable : PipelineConfigResult
    data object Busy : PipelineConfigResult
}

/**
 * User-directed connection configuration. Only the built-in connections plugin is granted
 * this capability, bound to its active session; a retained reference becomes unavailable on
 * stop. Mutations immediately persist before acknowledgement. `expected` protects a user's
 * edit from overwriting a concurrently changed/deleted connection.
 */
interface PipelineConfiguration : PluginService {
    suspend fun inspect(): PipelineConfigResult
    suspend fun create(draft: PipelineWireDraft): PipelineConfigResult
    suspend fun replace(expected: PipelineWire, draft: PipelineWireDraft): PipelineConfigResult
    suspend fun setEnabled(expected: PipelineWire, enabled: Boolean): PipelineConfigResult
    suspend fun delete(expected: PipelineWire): PipelineConfigResult
}
