package dev.planetarium.sky.plugin.sample

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import dev.planetarium.sky.pluginapi.AssetImage
import dev.planetarium.sky.pluginapi.KernelBroadcastEvent
import dev.planetarium.sky.pluginapi.Plugin
import dev.planetarium.sky.pluginapi.PluginContext
import dev.planetarium.sky.pluginapi.PluginDefaultAvatar
import dev.planetarium.sky.pluginapi.PluginManifestMeta
import dev.planetarium.sky.pluginapi.PluginRegistry
import dev.planetarium.sky.pluginapi.PluginScreenContext
import dev.planetarium.sky.pluginapi.SkyDiagnosticService
import dev.planetarium.sky.pluginapi.SysAsset
import dev.planetarium.sky.pluginapi.TaskResult
import kotlinx.coroutines.launch

/**
 * 框架编译期插件最小参考模板（`PLAN.md` 第 3 节、第 7.3 节 & 第 8 节）：
 * - 不携带任何自带资源文件（`0 B`），直接复用 `:default-assets` 默认图标与空状态插画；
 * - 冷启动仅执行轻量 `register()`，真正导航或后台唤醒时才惰性执行 `activate()`；
 * - 停用时由内核自动取消协程、释放事件订阅并清空实例引用，无内存驻留泄漏。
 */
class SamplePlugin : Plugin {

    override val manifest: PluginManifestMeta = GeneratedManifest.META

    override fun register(registry: PluginRegistry) {
        registry.registerScreen("main") { screenCtx ->
            SampleTemplateScreen(screenCtx)
        }
        registry.registerTaskHandler("template_ping") { execCtx, _ ->
            val prev = execCtx.readCheckpoint()
            if (prev == null) {
                execCtx.saveCheckpoint("checked")
            }
            TaskResult.SUCCESS
        }
    }

    override suspend fun activate(context: PluginContext) {
        val nextCount = (context.kv.getLong("activation_count") ?: 0L) + 1L
        context.kv.putLong("activation_count", nextCount)

        // 注册最小服务示例（停用插件时由内核自动注销）
        context.services.register(
            SkyDiagnosticService::class,
            object : SkyDiagnosticService {
                override fun pingSummary(): String =
                    "示例模块运行正常 · 激活次数=$nextCount"
            },
        )

        // 订阅全局事件总线（通过内核资源账本跟踪，停用时自动释放）
        context.pluginScope.launch {
            context.eventBus.observe(KernelBroadcastEvent::class).collect {
                /* 最小模板：按需处理广播事件 */
            }
        }
    }

    override suspend fun deactivate() = Unit

    @Composable
    private fun SampleTemplateScreen(screenCtx: PluginScreenContext) {
        val ctx = screenCtx.pluginContext
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Card(modifier = Modifier.fillMaxWidth()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    PluginDefaultAvatar(
                        displayName = manifest.displayName,
                        modifier = Modifier.size(40.dp),
                    )
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = manifest.displayName,
                            style = MaterialTheme.typography.titleMedium,
                        )
                        Text(
                            text = "用于插件结构参考与编译期接入校验的最小模板",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    AssetImage(
                        ref = ctx.assets.sys(SysAsset.Illustration.Empty),
                        contentDescription = null,
                        modifier = Modifier.size(44.dp),
                    )
                }
            }
        }
    }
}
