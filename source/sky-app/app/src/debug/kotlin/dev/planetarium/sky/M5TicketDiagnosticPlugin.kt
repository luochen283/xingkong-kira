package dev.planetarium.sky

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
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
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

/** Only installed in the opted-in .m1test application ID, never the production package. */
internal class M5TicketDiagnosticPlugin : Plugin {
    override val manifest get() = meta
    override fun register(registry: PluginRegistry) {
        registry.registerHomeEntry(HomeEntrySpec("主票测试一", "测试第一个交互页面", "first", target = PluginSurfaceTarget.MAIN_TICKET))
        registry.registerHomeEntry(HomeEntrySpec("主票测试二", "测试第二个交互页面", "second", target = PluginSurfaceTarget.MAIN_TICKET))
        registry.registerHomeEntry(HomeEntrySpec("完整页面测试", "检查副券页面和返回", "details", target = PluginSurfaceTarget.SUB_TICKET))
        registry.registerScreen("first") { TestCounter(it, "first", "主票测试一") }
        registry.registerScreen("second") { TestCounter(it, "second", "主票测试二") }
        registry.registerScreen("details") { TestCounter(it, "details", "完整页面测试", showChild = true) }
        registry.registerScreen("details_child") { TestCounter(it, "details_child", "联票内部页面测试") }
        registry.registerOutputPort(OutputPortSpec("test_out", "测试输出", fields = listOf(PortFieldSpec("amount", "数值", PortFieldType.INT))))
    }
    override suspend fun activate(context: PluginContext) = Unit
    override suspend fun deactivate() = Unit
    companion object {
        private val meta = PluginManifestMeta("m5_debug", "主票测试", "dev.planetarium.sky.plugin.m5_debug", 1, false, BackgroundPolicy.None, emptySet())
        val entry = PluginIndexEntry(meta) { M5TicketDiagnosticPlugin() }
    }
}

@Composable
private fun TestCounter(screen: PluginScreenContext, key: String, title: String, showChild: Boolean = false) {
    val scope = rememberCoroutineScope()
    var value by remember(key) { mutableStateOf<Long?>(null) }
    var busy by remember(key) { mutableStateOf(false) }
    var failure by remember(key) { mutableStateOf(false) }
    var pipeResult by remember(key) { mutableStateOf("") }
    LaunchedEffect(key) { value = screen.pluginContext.kv.getLong(key) ?: 0L }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(title, style = MaterialTheme.typography.titleMedium)
        Text("测试计数：${value?.toString() ?: "读取中"}")
        Button(modifier = Modifier.fillMaxWidth(), enabled = !busy && value != null, onClick = {
            busy = true
            scope.launch {
                try {
                    val next = (value ?: 0L) + 1L
                    screen.pluginContext.kv.putLong(key, next)
                    value = next
                    failure = false
                } catch (cancelled: CancellationException) { throw cancelled }
                catch (_: Exception) { failure = true } finally { busy = false }
            }
        }) { Text("增加计数") }
        if (failure) Text("保存失败，请重试。")
        if (key == "first") {
            Button(onClick = {
                scope.launch {
                    try {
                        val receipts = screen.pluginContext.pipes.emit("test_out", mapOf("amount" to PipeValue.IntVal(7)))
                        pipeResult = if (receipts.isEmpty()) "没有连接回执。" else receipts.joinToString("\n") {
                            "结果：${it.status}；数量：${it.response.getLong("count") ?: "—"}；说明：${it.response.getText("note") ?: "—"}"
                        }
                    } catch (cancelled: CancellationException) { throw cancelled }
                    catch (_: Exception) { pipeResult = "发送失败，请截图反馈。" }
                }
            }) { Text("发送测试数据") }
            if (pipeResult.isNotBlank()) Text(pipeResult)
        }
        if (showChild) Button(onClick = { screen.navigateTo(PluginRoute(screen.pluginId, "details_child")) }) { Text("打开联票内部页面") }
        if (key == "details_child") Button(onClick = { screen.navigateBack() }) { Text("返回上一页") }
    }
}
