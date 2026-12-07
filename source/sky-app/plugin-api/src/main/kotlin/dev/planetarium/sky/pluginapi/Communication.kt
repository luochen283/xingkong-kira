package dev.planetarium.sky.pluginapi

import kotlinx.coroutines.flow.Flow
import kotlin.reflect.KClass

/**
 * Base contract for typed events broadcast through [EventBus] (PLAN.md Section 4.3).
 * Event types shared across plugins MUST live in `:plugin-api`.
 */
interface PluginEvent {
    val topic: String
}

/**
 * Standard immutable key-value event defined in `:plugin-api` for loose broadcast notifications.
 */
data class KernelBroadcastEvent(
    override val topic: String,
    val senderPluginId: String,
    val payload: Map<String, String> = emptyMap(),
    val timestampEpochMs: Long = System.currentTimeMillis(),
) : PluginEvent

/**
 * Mechanism 1 of 2 for inter-plugin communication (PLAN.md Section 4.3):
 * Fire-and-forget typed EventBus. Publishers never depend on whether any subscriber exists.
 */
interface EventBus {
    fun publish(event: PluginEvent)
    fun <E : PluginEvent> observe(eventType: KClass<E>): Flow<E>
    fun observeTopic(topic: String): Flow<PluginEvent>
}

inline fun <reified E : PluginEvent> EventBus.observe(): Flow<E> = observe(E::class)

/**
 * Marker interface for service contracts registered in [ServiceLocator] (PLAN.md Section 4.3).
 * All service interfaces MUST be declared in `:plugin-api`; plugins never depend on each other.
 */
interface PluginService

/**
 * Built-in cross-plugin capability sample contract in `:plugin-api` for M1 verification.
 */
interface SkyDiagnosticService : PluginService {
    fun pingSummary(): String
}

/**
 * Mechanism 2 of 2 for inter-plugin communication (PLAN.md Section 4.3):
 * Nullable ServiceLocator. Callers ALWAYS receive `S?`; if the provider plugin is disabled,
 * quarantined, inactive, or absent, [find] returns `null` so the caller degrades gracefully.
 */
interface ServiceLocator {
    fun <S : PluginService> register(contract: KClass<S>, implementation: S)
    fun <S : PluginService> unregister(contract: KClass<S>)
    fun <S : PluginService> find(contract: KClass<S>): S?

    /**
     * Obtain the caller-scoped variable service, lazily activating its built-in provider if
     * necessary. Returns null when the caller session or provider is unavailable; a reference
     * can later become unavailable and must be reacquired. The host binds the caller identity.
     * Other services retain their existing non-activating lookup semantics.
     */
    suspend fun findVariableService(): VariableService? = find(VariableService::class)
}

inline fun <reified S : PluginService> ServiceLocator.find(): S? = find(S::class)
