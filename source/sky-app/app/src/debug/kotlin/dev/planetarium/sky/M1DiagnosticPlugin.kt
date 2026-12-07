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
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import dev.planetarium.sky.pluginapi.BackgroundPolicy
import dev.planetarium.sky.pluginapi.HomeEntrySpec
import dev.planetarium.sky.pluginapi.InputPortSpec
import dev.planetarium.sky.pluginapi.Plugin
import dev.planetarium.sky.pluginapi.PluginContext
import dev.planetarium.sky.pluginapi.PluginDatabase
import dev.planetarium.sky.pluginapi.PluginIndexEntry
import dev.planetarium.sky.pluginapi.PluginManifestMeta
import dev.planetarium.sky.pluginapi.PluginRegistry
import dev.planetarium.sky.pluginapi.PluginScreenContext
import dev.planetarium.sky.pluginapi.PluginSurfaceTarget
import dev.planetarium.sky.pluginapi.PortFieldSpec
import dev.planetarium.sky.pluginapi.PortFieldType
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

/** This plugin is registered only in the explicitly opted-in, separately installed M1 test APK. */
internal class M1DiagnosticPlugin : Plugin {
    override val manifest: PluginManifestMeta get() = meta

    override fun register(registry: PluginRegistry) {
        registry.registerHomeEntry(
            HomeEntrySpec(
                title = "Debug 测试脚本",
                subtitle = "验证事务回滚、旧变量输入关停与隔离存储",
                routePath = "main",
                target = PluginSurfaceTarget.SUB_TICKET,
                badgeCode = "测试",
                secCode = "测试",
            ),
        )
        registry.registerScreen("main") { DiagnosticScreen(it) }
        registry.registerInputPort(
            InputPortSpec(
                "test_in",
                "测试输入",
                fields = listOf(
                    PortFieldSpec("count", "数量", PortFieldType.INT, required = true),
                    PortFieldSpec("note", "说明", PortFieldType.TEXT, required = true),
                ),
            ),
        ) { _, packet -> packet.payload }
    }

    override suspend fun activate(context: PluginContext) = Unit
    override suspend fun deactivate() = Unit

    companion object {
        private val meta = PluginManifestMeta(
            id = "m1_debug",
            displayName = "Debug 测试脚本",
            packageName = "dev.planetarium.sky.plugin.m1_debug",
            dataVersion = 1,
            sensitive = false,
            background = BackgroundPolicy.None,
            permissions = emptySet(),
            defaultEnabled = true,
        )
        val entry = PluginIndexEntry(meta) { M1DiagnosticPlugin() }
    }
}

@Composable
private fun DiagnosticScreen(screen: PluginScreenContext) {
    val scope = rememberCoroutineScope()
    val context = screen.pluginContext
    var running by remember { mutableStateOf(false) }
    var report by remember { mutableStateOf("尚未运行。点击下方按钮开始。") }
    var copied by remember { mutableStateOf(false) }

    Column(
        modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(18.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text("Debug 隔离自检脚本", style = MaterialTheme.typography.headlineSmall)
        Text("验证私有 SQLCipher 事务原子回滚，以及旧版 plugin-variables 输入通道已按 D1 安全关停。")
        Button(
            enabled = !running,
            modifier = Modifier.fillMaxWidth(),
            onClick = {
                running = true
                copied = false
                report = "正在运行自检，请稍候……"
                scope.launch {
                    try {
                        report = runIsolationDiagnostic(context, context.database)
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (failure: Throwable) {
                        report = "M1 自检回执\n结果：未完成\n错误类型：${failure.javaClass.simpleName}"
                    } finally {
                        running = false
                    }
                }
            },
        ) { Text(if (running) "正在运行…" else "运行隔离与事务自检") }
        OutlinedButton(
            enabled = !running && report.startsWith("M1 自检回执"),
            modifier = Modifier.fillMaxWidth(),
            onClick = {
                context.clipboard.copyText("M1 自检回执", report, sensitive = false)
                copied = true
            },
        ) { Text(if (copied) "已复制回执" else "复制自检回执") }
        Text(report, style = MaterialTheme.typography.bodyMedium)
        OutlinedButton(onClick = { screen.navigateBack() }, modifier = Modifier.fillMaxWidth()) {
            Text("返回")
        }
    }
}

private suspend fun runIsolationDiagnostic(
    context: PluginContext,
    database: PluginDatabase,
): String {
    val lines = mutableListOf("M1 自检回执")
    check(context.services.findVariableService() == null) {
        "VariableService input should be disabled when plugin-variables is isolated"
    }
    lines += "通过：旧版变量插件输入已关停（findVariableService == null）"

    database.inTransaction {
        exec("CREATE TABLE IF NOT EXISTS m1_diag_rollback (id INTEGER PRIMARY KEY)")
        exec("DELETE FROM m1_diag_rollback")
    }
    var rolledBack = false
    try {
        database.inTransaction {
            exec("INSERT INTO m1_diag_rollback(id) VALUES(1)")
            error("M1 diagnostic rollback")
        }
    } catch (_: IllegalStateException) {
        rolledBack = true
    }
    check(rolledBack)
    val count = database.query("SELECT COUNT(*) AS n FROM m1_diag_rollback").single().long("n")
    check(count == 0L)
    lines += "通过：私有加密数据库异常回滚一致（残留行数 = 0）"
    lines += "结果：全部通过"
    return lines.joinToString("\n")
}
