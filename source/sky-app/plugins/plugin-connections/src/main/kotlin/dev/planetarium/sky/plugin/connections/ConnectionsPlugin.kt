package dev.planetarium.sky.plugin.connections

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import dev.planetarium.sky.pluginapi.*
import kotlinx.coroutines.launch

class ConnectionsPlugin : Plugin {
    override val manifest: PluginManifestMeta = GeneratedManifest.META
    override fun register(registry: PluginRegistry) {
        registry.registerHomeEntry(HomeEntrySpec(title = "连接配置", subtitle = "管理模块之间的数据连接", routePath = "main", target = PluginSurfaceTarget.SUB_TICKET))
        registry.registerScreen("main") { screen -> ConnectionsScreen(screen) }
    }
    override suspend fun activate(context: PluginContext) = Unit
    override suspend fun deactivate() = Unit
}

@Composable
private fun ConnectionsScreen(screen: PluginScreenContext) {
    val service = remember(screen.pluginContext) { screen.pluginContext.services.find(PipelineConfiguration::class) }
    val scope = rememberCoroutineScope()
    var snapshot by remember { mutableStateOf<PipelineConfigurationSnapshot?>(null) }
    var message by remember { mutableStateOf("") }
    var editing by remember { mutableStateOf<PipelineWire?>(null) }
    var creating by remember { mutableStateOf(false) }
    var pendingDelete by remember { mutableStateOf<PipelineWire?>(null) }
    var busy by remember { mutableStateOf(false) }
    suspend fun refresh() {
        when (val result = service?.inspect()) {
            is PipelineConfigResult.Snapshot -> snapshot = result.value
            else -> message = "连接配置暂不可用，请返回后重试。"
        }
    }
    fun perform(operation: suspend () -> PipelineConfigResult) {
        if (busy) return
        busy = true
        scope.launch {
            try {
                when (val result = operation()) {
                    is PipelineConfigResult.Saved, PipelineConfigResult.Deleted -> {
                        message = "已保存"
                        editing = null; creating = false; pendingDelete = null
                    }
                    is PipelineConfigResult.Invalid -> message = result.reason
                    PipelineConfigResult.Conflict, PipelineConfigResult.NotFound -> message = "连接已被更改，请刷新后重新操作。"
                    PipelineConfigResult.StoreUnavailable -> message = "连接数据不可用，修改未确认。请先备份数据。"
                    PipelineConfigResult.Busy -> message = "操作较多，请稍后再试。"
                    else -> message = "连接配置暂不可用，请返回后重试。"
                }
                refresh()
            } finally { busy = false }
        }
    }
    LaunchedEffect(service) { refresh() }
    Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text("连接配置", style = MaterialTheme.typography.headlineSmall)
        Text("模块默认独立运行。只有你建立并启用连接后，数据才会按所选方向传递。")
        if (message.isNotBlank()) Text(message, color = MaterialTheme.colorScheme.primary)
        val data = snapshot
        if (data == null) {
            Text("正在读取连接，或连接工具暂不可用。")
        } else {
            if (data.store != ConfigStoreState.AVAILABLE) {
                Text(if (data.store == ConfigStoreState.READ_FAILED) "连接数据无法读取，已暂停修改和传递，原文件未主动覆盖。请先备份数据。" else "连接保存结果不确定，已暂停修改和后续传递。请备份数据后重新打开应用检查。", color = MaterialTheme.colorScheme.error)
            }
            if (data.outputs.isEmpty() || data.inputs.isEmpty()) Text("没有可连接的输出或输入端口。请先启用提供端口的模块。")
            Button(onClick = { editing = null; creating = true }, enabled = !busy && data.store == ConfigStoreState.AVAILABLE && data.outputs.isNotEmpty() && data.inputs.isNotEmpty()) { Text("新建连接") }
            if (data.wires.isEmpty()) Text("还没有连接。")
            data.wires.forEach { wire ->
                val source = data.outputs.firstOrNull { it.pluginId == wire.sourcePluginId && it.spec.portId == wire.sourcePortId }
                val target = data.inputs.firstOrNull { it.pluginId == wire.targetPluginId && it.spec.portId == wire.targetPortId }
                Column(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(wire.name.ifBlank { "${wire.sourcePluginId} → ${wire.targetPluginId}" }, style = MaterialTheme.typography.titleMedium)
                    Text("${source?.pluginName ?: wire.sourcePluginId} · ${source?.spec?.displayName ?: wire.sourcePortId} → ${target?.pluginName ?: wire.targetPluginId} · ${target?.spec?.displayName ?: wire.targetPortId}")
                    Text(if (source == null || target == null) "端口不可用，连接已保留。启用或重新安装模块后可恢复。" else if (wire.enabled) "已启用" else "已停用")
                    Column(verticalArrangement = Arrangement.spacedBy(0.dp)) {
                        TextButton(onClick = { editing = wire; creating = false }, enabled = !busy && data.store == ConfigStoreState.AVAILABLE && source != null && target != null) { Text("编辑") }
                        TextButton(onClick = { perform { service!!.setEnabled(wire, !wire.enabled) } }, enabled = !busy && data.store == ConfigStoreState.AVAILABLE) { Text(if (wire.enabled) "停用" else "启用") }
                        TextButton(onClick = { pendingDelete = wire }, enabled = !busy && data.store == ConfigStoreState.AVAILABLE) { Text("删除") }
                    }
                }
            }
        }
        OutlinedButton(onClick = { scope.launch { refresh() } }, enabled = !busy) { Text("刷新") }
        OutlinedButton(onClick = { screen.navigateBack() }) { Text("返回") }
    }
    pendingDelete?.let { wire ->
        AlertDialog(onDismissRequest = { pendingDelete = null }, title = { Text("删除连接？") }, text = { Text("删除后模块之间将不再通过这条连接传递数据。") },
            confirmButton = { TextButton(onClick = { perform { service!!.delete(wire) } }, enabled = !busy) { Text("删除") } },
            dismissButton = { TextButton(onClick = { pendingDelete = null }) { Text("取消") } })
    }
    if ((creating || editing != null) && snapshot != null) {
        ConnectionEditor(snapshot!!, editing, busy, message, onCancel = { creating = false; editing = null }, onSave = { draft ->
            val old = editing
            perform { if (old == null) service!!.create(draft) else service!!.replace(old, draft) }
        })
    }
}

@Composable
private fun ConnectionEditor(data: PipelineConfigurationSnapshot, old: PipelineWire?, busy: Boolean, message: String, onCancel: () -> Unit, onSave: (PipelineWireDraft) -> Unit) {
    var outIndex by remember(old) { mutableStateOf(data.outputs.indexOfFirst { it.pluginId == old?.sourcePluginId && it.spec.portId == old?.sourcePortId }.coerceAtLeast(0)) }
    var inIndex by remember(old) { mutableStateOf(data.inputs.indexOfFirst { it.pluginId == old?.targetPluginId && it.spec.portId == old?.targetPortId }.coerceAtLeast(0)) }
    var name by remember(old) { mutableStateOf(old?.name.orEmpty()) }
    var error by remember { mutableStateOf("") }
    if (data.outputs.isEmpty() || data.inputs.isEmpty()) return
    val output = data.outputs[outIndex.coerceIn(0, data.outputs.lastIndex)]
    val input = data.inputs[inIndex.coerceIn(0, data.inputs.lastIndex)]
    val sameEndpoints = old != null && old.sourcePluginId == output.pluginId && old.sourcePortId == output.spec.portId && old.targetPluginId == input.pluginId && old.targetPortId == input.spec.portId
    val orphaned = sameEndpoints && old != null && (
        old.fieldMapping.any { (src, dst) ->
            val a = output.spec.fields.firstOrNull { it.key == src }
            val b = input.spec.fields.firstOrNull { it.key == dst }
            a == null || b == null || a.type != b.type || old.staticBindings.containsKey(dst)
        } || old.fieldMapping.values.toSet().size != old.fieldMapping.size ||
            old.staticBindings.any { (key, value) ->
                val field = input.spec.fields.firstOrNull { it.key == key }
                field == null || !value.matches(field.type)
            }
        )
    val fields = remember(output, input, old) {
        input.spec.fields.associate { field ->
            val mapped = if (sameEndpoints) old!!.fieldMapping.entries.firstOrNull { it.value == field.key }?.key else null
            val constant = if (sameEndpoints) old!!.staticBindings[field.key] else null
            val mode = when { constant != null -> "constant"; mapped != null -> "src:$mapped"; else -> "auto" }
            field.key to FieldEditorState(mutableStateOf(mode), mutableStateOf(constant?.asInput().orEmpty()))
        }
    }
    AlertDialog(onDismissRequest = onCancel, title = { Text(if (old == null) "新建连接" else "编辑连接") }, text = {
        Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(value = name, onValueChange = { if (it.length <= 128) name = it }, label = { Text("连接名称（可留空）") }, singleLine = true)
            Text("输出：${output.pluginName} · ${output.spec.displayName}")
            if (data.outputs.size > 1) OutlinedButton(onClick = { outIndex = (outIndex + 1) % data.outputs.size; error = "" }) { Text("切换输出端口") }
            Text("输入：${input.pluginName} · ${input.spec.displayName}")
            if (data.inputs.size > 1) OutlinedButton(onClick = { inIndex = (inIndex + 1) % data.inputs.size; error = "" }) { Text("切换输入端口") }
            Text("字段默认使用同名输出或目标默认值；常量优先。")
            input.spec.fields.forEach { field ->
                val state = fields.getValue(field.key)
                val constantOption = if (field.type == PortFieldType.BLOB_REF) emptyList() else listOf("constant")
                val choices = listOf("auto") + output.spec.fields.filter { it.type == field.type }.map { "src:${it.key}" } + constantOption
                val mode = state.mode.value
                val label = when (mode) { "auto" -> "同名或默认值"; "constant" -> "固定值"; else -> "输出字段：${mode.removePrefix("src:")}" }
                Text("${field.label}${if (field.required) "（必填）" else ""} · ${field.type.chinese()}")
                OutlinedButton(onClick = { state.mode.value = choices[(choices.indexOf(mode).coerceAtLeast(0) + 1) % choices.size] }) { Text(label + " · 切换") }
                if (mode == "constant") OutlinedTextField(value = state.value.value, onValueChange = { if (it.length <= 4096) state.value.value = it }, label = { Text(if (field.type == PortFieldType.BOOL) "固定值（true 或 false）" else "固定值") })
            }
            if (orphaned) Text("原连接包含当前端口不再提供的字段；为避免丢失配置，请恢复原模块后编辑，或明确选择其他端口。", color = MaterialTheme.colorScheme.error)
            if (error.isNotBlank()) Text(error, color = MaterialTheme.colorScheme.error)
            if (message.isNotBlank() && message != "已保存") Text(message, color = MaterialTheme.colorScheme.error)
        }
    }, confirmButton = {
        TextButton(enabled = !busy && !orphaned, onClick = {
            val mapping = linkedMapOf<String, String>()
            val bindings = linkedMapOf<String, PipeValue>()
            var problem: String? = null
            input.spec.fields.forEach { field ->
                val state = fields.getValue(field.key)
                when (val mode = state.mode.value) {
                    "auto" -> Unit
                    "constant" -> {
                        val parsed = parseConstant(field.type, state.value.value)
                        if (parsed == null) problem = "${field.label}的固定值格式不正确" else bindings[field.key] = parsed
                    }
                    else -> if (mapping.put(mode.removePrefix("src:"), field.key) != null) problem = "同一个输出字段只能映射到一个目标字段"
                }
            }
            if (problem != null) error = problem!! else onSave(PipelineWireDraft(name, output.pluginId, output.spec.portId, input.pluginId, input.spec.portId, mapping, bindings, old?.enabled ?: true))
        }) { Text("保存") }
    }, dismissButton = { TextButton(onClick = onCancel) { Text("取消") } })
}

private data class FieldEditorState(val mode: androidx.compose.runtime.MutableState<String>, val value: androidx.compose.runtime.MutableState<String>)
private fun PortFieldType.chinese() = when (this) { PortFieldType.TEXT -> "文字"; PortFieldType.INT -> "整数"; PortFieldType.DECIMAL -> "小数"; PortFieldType.BOOL -> "真假"; PortFieldType.BLOB_REF -> "加密媒体句柄" }
private fun PipeValue.asInput() = when (this) { is PipeValue.Text -> value; is PipeValue.IntVal -> value.toString(); is PipeValue.DecimalVal -> value.toString(); is PipeValue.BoolVal -> value.toString(); is PipeValue.BlobRef -> "" }
private fun parseConstant(type: PortFieldType, raw: String): PipeValue? = when (type) {
    PortFieldType.TEXT -> PipeValue.Text(raw)
    PortFieldType.INT -> raw.trim().toLongOrNull()?.let { PipeValue.IntVal(it) }
    PortFieldType.DECIMAL -> raw.trim().toDoubleOrNull()?.takeIf { it.isFinite() }?.let { PipeValue.DecimalVal(it) }
    PortFieldType.BOOL -> raw.trim().toBooleanStrictOrNull()?.let { PipeValue.BoolVal(it) }
    PortFieldType.BLOB_REF -> null
}

private fun PipeValue.matches(type: PortFieldType): Boolean = when (this) {
    is PipeValue.Text -> type == PortFieldType.TEXT && value.length <= 4096
    is PipeValue.IntVal -> type == PortFieldType.INT
    is PipeValue.DecimalVal -> type == PortFieldType.DECIMAL && value.isFinite()
    is PipeValue.BoolVal -> type == PortFieldType.BOOL
    is PipeValue.BlobRef -> type == PortFieldType.BLOB_REF
}
