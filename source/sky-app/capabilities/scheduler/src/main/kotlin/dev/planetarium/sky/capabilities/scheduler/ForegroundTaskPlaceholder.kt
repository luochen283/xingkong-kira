package dev.planetarium.sky.capabilities.scheduler

import dev.planetarium.sky.pluginapi.Deferred
import dev.planetarium.sky.pluginapi.DeferredFeatureException
import dev.planetarium.sky.pluginapi.ForegroundTask

@Deferred("D-06")
object ForegroundTaskPlaceholder {
    @Deferred("D-06")
    fun submit(@Suppress("UNUSED_PARAMETER") task: ForegroundTask): Nothing =
        throw DeferredFeatureException("D-06")
}
