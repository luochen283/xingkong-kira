package dev.planetarium.sky.kernel

import dev.planetarium.sky.pluginapi.EventBus
import dev.planetarium.sky.pluginapi.PluginEvent
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.mapNotNull
import kotlin.reflect.KClass

/**
 * PLAN.md Section 4.3 — Mechanism 1: In-process typed EventBus.
 *
 * Publishers never block and never depend on whether subscribers exist.
 * Plugins collect flows inside their `PluginContext.pluginScope`, which is automatically
 * cancelled upon `deactivate()` so sleeping/disabled plugins retain zero listeners.
 */
class KernelEventBus(
    private val onEventPublished: ((PluginEvent) -> Unit)? = null,
) : EventBus {

    private val stream = MutableSharedFlow<PluginEvent>(
        replay = 0,
        extraBufferCapacity = 64,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )

    override fun publish(event: PluginEvent) {
        stream.tryEmit(event)
        onEventPublished?.invoke(event)
    }

    override fun <E : PluginEvent> observe(eventType: KClass<E>): Flow<E> {
        return stream.mapNotNull { event ->
            if (eventType.isInstance(event)) {
                @Suppress("UNCHECKED_CAST")
                event as E
            } else {
                null
            }
        }
    }

    override fun observeTopic(topic: String): Flow<PluginEvent> {
        return stream.filter { it.topic == topic }
    }
}
