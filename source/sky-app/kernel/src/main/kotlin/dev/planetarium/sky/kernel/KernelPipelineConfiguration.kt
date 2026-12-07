package dev.planetarium.sky.kernel

import dev.planetarium.sky.pluginapi.ConfigInputPort
import dev.planetarium.sky.pluginapi.ConfigOutputPort
import dev.planetarium.sky.pluginapi.ConfigStoreState
import dev.planetarium.sky.pluginapi.PipeValue
import dev.planetarium.sky.pluginapi.PipelineConfigResult
import dev.planetarium.sky.pluginapi.PipelineConfiguration
import dev.planetarium.sky.pluginapi.PipelineConfigurationSnapshot
import dev.planetarium.sky.pluginapi.PipelineWire
import dev.planetarium.sky.pluginapi.PipelineWireDraft
import dev.planetarium.sky.pluginapi.PluginState
import dev.planetarium.sky.pluginapi.PortFieldType
import java.util.UUID

/** Host-only backend. Consumers must reach it through the lifecycle-bound identity gateway. */
internal class KernelPipelineConfiguration(
    private val broker: KernelPipelineBroker,
    private val plugins: () -> List<PluginRuntimeSnapshot>,
) : PipelineConfiguration {
    override suspend fun inspect(): PipelineConfigResult = synchronized(broker) {
        val eligible = plugins().filter { !it.isStopping && !it.stopFailed && it.state in AVAILABLE_STATES }
        PipelineConfigResult.Snapshot(PipelineConfigurationSnapshot(
            outputs = eligible.flatMap { p -> p.outputPorts.map { ConfigOutputPort(p.meta.id, p.meta.displayName, it) } },
            inputs = eligible.flatMap { p -> p.inputPorts.map { ConfigInputPort(p.meta.id, p.meta.displayName, it) } },
            wires = broker.wires.value.toList(),
            store = when (broker.storageStatus.value) {
                PipelineStoreStatus.AVAILABLE -> ConfigStoreState.AVAILABLE
                PipelineStoreStatus.READ_FAILED -> ConfigStoreState.READ_FAILED
                PipelineStoreStatus.WRITE_FAILED -> ConfigStoreState.WRITE_FAILED
            },
        ))
    }

    override suspend fun create(draft: PipelineWireDraft): PipelineConfigResult = synchronized(broker) {
        if (broker.storageStatus.value != PipelineStoreStatus.AVAILABLE) return@synchronized PipelineConfigResult.StoreUnavailable
        if (broker.wires.value.size >= 1024) return@synchronized PipelineConfigResult.Invalid("连接数量已达上限")
        validate(draft)?.let { return@synchronized PipelineConfigResult.Invalid(it) }
        val existingIds = broker.wires.value.mapTo(mutableSetOf()) { it.wireId }
        var id: String
        do { id = UUID.randomUUID().toString() } while (id in existingIds)
        val wire = draft.toWire(id)
        if (!broker.upsertWire(wire)) return@synchronized PipelineConfigResult.StoreUnavailable
        PipelineConfigResult.Saved(checkNotNull(broker.wires.value.firstOrNull { it.wireId == id }))
    }

    override suspend fun replace(expected: PipelineWire, draft: PipelineWireDraft): PipelineConfigResult = synchronized(broker) {
        if (broker.storageStatus.value != PipelineStoreStatus.AVAILABLE) return@synchronized PipelineConfigResult.StoreUnavailable
        val existing = broker.wires.value.firstOrNull { it.wireId == expected.wireId } ?: return@synchronized PipelineConfigResult.NotFound
        if (existing != expected) return@synchronized PipelineConfigResult.Conflict
        validate(draft)?.let { return@synchronized PipelineConfigResult.Invalid(it) }
        val wire = draft.toWire(existing.wireId)
        if (!broker.upsertWire(wire)) return@synchronized PipelineConfigResult.StoreUnavailable
        PipelineConfigResult.Saved(checkNotNull(broker.wires.value.firstOrNull { it.wireId == wire.wireId }))
    }

    override suspend fun setEnabled(expected: PipelineWire, enabled: Boolean): PipelineConfigResult = synchronized(broker) {
        if (broker.storageStatus.value != PipelineStoreStatus.AVAILABLE) return@synchronized PipelineConfigResult.StoreUnavailable
        val existing = broker.wires.value.firstOrNull { it.wireId == expected.wireId } ?: return@synchronized PipelineConfigResult.NotFound
        if (existing != expected) return@synchronized PipelineConfigResult.Conflict
        if (!broker.setWireEnabled(existing.wireId, enabled)) return@synchronized PipelineConfigResult.StoreUnavailable
        PipelineConfigResult.Saved(checkNotNull(broker.wires.value.firstOrNull { it.wireId == existing.wireId }))
    }

    override suspend fun delete(expected: PipelineWire): PipelineConfigResult = synchronized(broker) {
        if (broker.storageStatus.value != PipelineStoreStatus.AVAILABLE) return@synchronized PipelineConfigResult.StoreUnavailable
        val existing = broker.wires.value.firstOrNull { it.wireId == expected.wireId } ?: return@synchronized PipelineConfigResult.NotFound
        if (existing != expected) return@synchronized PipelineConfigResult.Conflict
        if (!broker.removeWire(existing.wireId)) return@synchronized PipelineConfigResult.StoreUnavailable
        PipelineConfigResult.Deleted
    }

    private fun validate(draft: PipelineWireDraft): String? {
        if (draft.name.length > 128 || draft.fieldMapping.size > 64 || draft.staticBindings.size > 64) return "名称或字段数量超出限制"
        if (draft.sourcePluginId == draft.targetPluginId && draft.sourcePortId == draft.targetPortId) return "不能连接同一个端口"
        val active = plugins().filter { !it.isStopping && !it.stopFailed && it.state in AVAILABLE_STATES }
        val src = active.firstOrNull { it.meta.id == draft.sourcePluginId }?.outputPorts?.firstOrNull { it.portId == draft.sourcePortId }
            ?: return "输出模块或端口不可用"
        val dst = active.firstOrNull { it.meta.id == draft.targetPluginId }?.inputPorts?.firstOrNull { it.portId == draft.targetPortId }
            ?: return "输入模块或端口不可用"
        val srcFields = src.fields.associateBy { it.key }
        val dstFields = dst.fields.associateBy { it.key }
        if (srcFields.size != src.fields.size || dstFields.size != dst.fields.size || src.fields.size > 64 || dst.fields.size > 64) return "端口字段声明无效"
        if (draft.fieldMapping.values.toSet().size != draft.fieldMapping.size) return "多个源字段不能映射到同一目标字段"
        for ((source, target) in draft.fieldMapping) {
            val from = srcFields[source] ?: return "映射中的源字段不存在"
            val to = dstFields[target] ?: return "映射中的目标字段不存在"
            if (from.type != to.type) return "映射字段类型不一致"
        }
        for ((key, value) in draft.staticBindings) {
            val target = dstFields[key] ?: return "常量的目标字段不存在"
            val valid = when (value) {
                is PipeValue.Text -> target.type == PortFieldType.TEXT && value.value.length <= 4096
                is PipeValue.IntVal -> target.type == PortFieldType.INT
                is PipeValue.DecimalVal -> target.type == PortFieldType.DECIMAL && value.value.isFinite()
                is PipeValue.BoolVal -> target.type == PortFieldType.BOOL
                is PipeValue.BlobRef -> false
            }
            if (!valid) return "常量类型或数值不正确"
        }
        for (field in dst.fields) {
            val implicit = srcFields[field.key]
            val mapped = draft.fieldMapping.values.contains(field.key)
            val bound = draft.staticBindings.containsKey(field.key)
            if (!bound && !mapped && implicit != null && implicit.type != field.type) return "同名字段类型不一致，请映射或绑定常量"
            if (field.required && field.defaultValue == null && !bound && !mapped && implicit == null) return "必填字段 ${field.label} 尚未绑定"
        }
        return null
    }

    private fun PipelineWireDraft.toWire(id: String) = PipelineWire(
        wireId = id, name = name.trim(), sourcePluginId = sourcePluginId, sourcePortId = sourcePortId,
        targetPluginId = targetPluginId, targetPortId = targetPortId,
        fieldMapping = fieldMapping.toMap(), staticBindings = staticBindings.toMap(), enabled = enabled,
    )

    private companion object {
        val AVAILABLE_STATES = setOf(PluginState.REGISTERED, PluginState.INACTIVE, PluginState.ACTIVE)
    }
}
