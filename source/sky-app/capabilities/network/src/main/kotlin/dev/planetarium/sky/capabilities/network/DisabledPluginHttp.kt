package dev.planetarium.sky.capabilities.network

import dev.planetarium.sky.pluginapi.Deferred
import dev.planetarium.sky.pluginapi.DeferredFeatureException
import dev.planetarium.sky.pluginapi.PluginHttp

/**
 * PLAN.md D-01 `[延后·不可压缩]` — Network capability placeholder.
 */
@Deferred("D-01")
object DisabledPluginHttp : PluginHttp {
    @Deferred("D-01")
    override fun ensureAvailable(): Nothing =
        throw DeferredFeatureException("D-01", "网络能力 (D-01) 当前延后，尚未启用。")
}
