package dev.planetarium.sky.kernel

import dev.planetarium.sky.pluginapi.PipelineConfigResult
import dev.planetarium.sky.pluginapi.PipelineConfiguration
import dev.planetarium.sky.pluginapi.PipelineWire
import dev.planetarium.sky.pluginapi.PipelineWireDraft
import dev.planetarium.sky.pluginapi.PluginService
import dev.planetarium.sky.pluginapi.PluginState
import dev.planetarium.sky.pluginapi.ServiceLocator
import dev.planetarium.sky.pluginapi.VariableAction
import dev.planetarium.sky.pluginapi.VariableBatchResult
import dev.planetarium.sky.pluginapi.VariableChainCommit
import dev.planetarium.sky.pluginapi.VariableChainResult
import dev.planetarium.sky.pluginapi.VariableEffectStep
import dev.planetarium.sky.pluginapi.VariableEffect
import dev.planetarium.sky.pluginapi.VariableEffectResult
import dev.planetarium.sky.pluginapi.VariableFailure
import dev.planetarium.sky.pluginapi.VariableResult
import dev.planetarium.sky.pluginapi.VariableService
import dev.planetarium.sky.pluginapi.VariableServiceBackend
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.launch
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import kotlin.reflect.KClass

/**
 * Ordinary service lookups return raw instances and do not revoke previously obtained references.
 * Variables use a separate caller-scoped gateway with bounded admission and session draining.
 */
class KernelServiceLocator(
    private val monotonicNanos: () -> Long = System::nanoTime,
    private val variableInputEnabled: Boolean = true,
    private val ownerStateProvider: (String) -> PluginState?,
) {
    private class WriteBudget(private val capacity: Double, private val perSecond: Double) {
        var tokens = capacity
        private var lastNanos: Long? = null
        fun refill(now: Long) {
            val previous = lastNanos
            if (previous == null) {
                lastNanos = now
            } else if (now > previous) {
                tokens = (tokens + (now - previous).toDouble() / 1_000_000_000.0 * perSecond).coerceAtMost(capacity)
                lastNanos = now
            }
        }
    }

    private class VariableSession(val pluginId: String, val isValid: () -> Boolean) {
        val writeBudget = if (pluginId == VARIABLE_PROVIDER_ID) WriteBudget(1024.0, 512.0) else WriteBudget(256.0, 128.0)
        var closed = false
        var activeCalls = 0
        var activeSubscriptions = 0
        var activeChains = 0
        val closing = CompletableDeferred<Unit>()
        val drained = CompletableDeferred<Unit>()
    }

    private data class ProviderEntry(
        val ownerPluginId: String,
        val instance: PluginService,
        val variableSession: VariableSession? = null,
    )

    private sealed interface EffectComputation {
        data class Done(val actions: List<VariableAction>) : EffectComputation
        data object Failed : EffectComputation
        data object InvalidOutput : EffectComputation
        data object TimedOut : EffectComputation
        data object Stopped : EffectComputation
    }

    private class VariableInvocation(val caller: VariableSession, val provider: VariableSession) :
        AbstractCoroutineContextElement(Key) {
        companion object Key : CoroutineContext.Key<VariableInvocation>
    }

    private val providers = ConcurrentHashMap<KClass<out PluginService>, ProviderEntry>()
    // All session admission, closure and variable-provider changes are atomic under this short lock.
    private val variableLock = Any()
    private val variableSessions = mutableMapOf<String, MutableSet<VariableSession>>()

    private companion object {
        const val VARIABLE_PROVIDER_ID = "variables"
        const val MAX_VARIABLE_CALLS_PER_SESSION = 64
        const val MAX_VARIABLE_SUBSCRIPTIONS_PER_SESSION = 64
        const val MAX_VARIABLE_CHAINS_PER_SESSION = 16
        val VARIABLE_CHAIN_ID = Regex("^[a-z][a-z0-9_]{0,31}$")
    }

    fun scopedTo(
        ownerPluginId: String,
        activateVariables: suspend () -> Boolean = { false },
        pipelineConfiguration: PipelineConfiguration? = null,
        isSessionValid: () -> Boolean = { false },
    ): ServiceLocator {
        val session = VariableSession(ownerPluginId, isSessionValid)
        synchronized(variableLock) {
            variableSessions.getOrPut(ownerPluginId) { mutableSetOf() }.add(session)
        }
        return object : ServiceLocator {
            override suspend fun findVariableService(): VariableService? {
                if (!variableInputEnabled) return null
                // Never wake the provider from within a variable call or its own activation.
                if (currentCoroutineContext()[VariableInvocation] != null) return null
                find(VariableService::class)?.let { return it }
                val mayWake = synchronized(variableLock) {
                    val callerState = ownerStateProvider(ownerPluginId)
                    ownerPluginId != VARIABLE_PROVIDER_ID && !session.closed && session.isValid() &&
                        (callerState == PluginState.ACTIVE || callerState == PluginState.REGISTERED ||
                            callerState == PluginState.INACTIVE)
                }
                if (!mayWake || !activateVariables()) return null
                // Re-check after suspension: caller or provider may have stopped meanwhile.
                return find(VariableService::class)
            }

            override fun <S : PluginService> register(contract: KClass<S>, implementation: S) {
                if (contract == VariableService::class || contract == PipelineConfiguration::class) {
                    error("This client capability is host-managed")
                }
                if (contract == VariableServiceBackend::class) {
                    if (!variableInputEnabled) return
                    synchronized(variableLock) {
                        check(ownerPluginId == VARIABLE_PROVIDER_ID && !session.closed && session.isValid()) {
                            "Only the active variable provider may register its backend"
                        }
                        check(providers.putIfAbsent(contract, ProviderEntry(ownerPluginId, implementation, session)) == null) {
                            "Variable backend already registered"
                        }
                    }
                    return
                }
                providers[contract] = ProviderEntry(ownerPluginId = ownerPluginId, instance = implementation)
            }

            override fun <S : PluginService> unregister(contract: KClass<S>) {
                if (contract == VariableService::class || contract == PipelineConfiguration::class) return
                if (contract == VariableServiceBackend::class) {
                    synchronized(variableLock) {
                        val entry = providers[contract]
                        if (entry?.variableSession === session && !session.closed && session.isValid()) {
                            // Replacing a backend while calls are in flight could create multiple writers.
                            check(session.activeCalls == 0 && session.activeSubscriptions == 0 && session.activeChains == 0) {
                                "Variable backend has active calls, subscriptions or chains"
                            }
                            providers.remove(contract, entry)
                        }
                    }
                    return
                }
                providers.computeIfPresent(contract) { _, existing ->
                    if (existing.ownerPluginId == ownerPluginId) null else existing
                }
            }

            override fun <S : PluginService> find(contract: KClass<S>): S? {
                if (contract == PipelineConfiguration::class) {
                    if (ownerPluginId != "connections" || pipelineConfiguration == null) return null
                    synchronized(variableLock) { if (!canUseConfiguration(session)) return null }
                    val proxy = object : PipelineConfiguration {
                        override suspend fun inspect(): PipelineConfigResult = invokeConfiguration(session) { pipelineConfiguration.inspect() }
                        override suspend fun create(draft: PipelineWireDraft): PipelineConfigResult {
                            if (draft.fieldMapping.size > 64 || draft.staticBindings.size > 64) return PipelineConfigResult.Invalid("字段数量超出限制")
                            val copy = draft.copy(fieldMapping = draft.fieldMapping.toMap(), staticBindings = draft.staticBindings.toMap())
                            return invokeConfiguration(session) { pipelineConfiguration.create(copy) }
                        }
                        override suspend fun replace(expected: PipelineWire, draft: PipelineWireDraft): PipelineConfigResult {
                            if (draft.fieldMapping.size > 64 || draft.staticBindings.size > 64) return PipelineConfigResult.Invalid("字段数量超出限制")
                            val copy = draft.copy(fieldMapping = draft.fieldMapping.toMap(), staticBindings = draft.staticBindings.toMap())
                            val old = expected.safeCopy()
                            return invokeConfiguration(session) { pipelineConfiguration.replace(old, copy) }
                        }
                        override suspend fun setEnabled(expected: PipelineWire, enabled: Boolean): PipelineConfigResult {
                            val old = expected.safeCopy()
                            return invokeConfiguration(session) { pipelineConfiguration.setEnabled(old, enabled) }
                        }
                        override suspend fun delete(expected: PipelineWire): PipelineConfigResult {
                            val old = expected.safeCopy()
                            return invokeConfiguration(session) { pipelineConfiguration.delete(old) }
                        }
                    }
                    @Suppress("UNCHECKED_CAST")
                    return proxy as S
                }
                if (contract == VariableServiceBackend::class) return null
                if (contract == VariableService::class) {
                    if (!variableInputEnabled) return null
                    val entry = synchronized(variableLock) {
                        val candidate = providers[VariableServiceBackend::class] ?: return null
                        if (!canUseVariables(session, candidate)) return null
                        candidate
                    }
                    val backend = entry.instance as VariableServiceBackend
                    val proxy = object : VariableService {
                        override suspend fun read(key: String): VariableResult {
                            if (!key.startsWith("$ownerPluginId.")) return VariableResult.Rejected(VariableFailure.FORBIDDEN)
                            return invokeVariable(session, entry) { backend.readFor(ownerPluginId, key) }
                        }
                        override suspend fun dispatch(action: VariableAction): VariableResult {
                            if (!action.key.startsWith("$ownerPluginId.")) return VariableResult.Rejected(VariableFailure.FORBIDDEN)
                            return invokeVariable(session, entry, mutating = true) { backend.dispatchFor(ownerPluginId, action) }
                        }
                        override suspend fun readSnapshot(keys: List<String>): VariableBatchResult {
                            val copy = keys.toList()
                            if (copy.isEmpty() || copy.size > 64 || copy.toSet().size != copy.size)
                                return VariableBatchResult.Rejected(VariableFailure.INVALID_BATCH)
                            val forbidden = copy.indexOfFirst { !it.startsWith("$ownerPluginId.") }
                            if (forbidden >= 0) return VariableBatchResult.Rejected(VariableFailure.FORBIDDEN, forbidden)
                            return invokeVariableBatch(session, entry) { backend.readSnapshotFor(ownerPluginId, copy) }
                        }
                        override fun observeSnapshot(keys: List<String>): Flow<VariableBatchResult> {
                            // Copy immediately, not at collection time: callers may reuse a mutable list.
                            val copy = keys.toList()
                            return observeVariables(session, entry, ownerPluginId, copy, backend)
                        }
                        override suspend fun runEffect(
                            keys: List<String>,
                            timeoutMillis: Long,
                            effect: VariableEffect,
                        ): VariableEffectResult {
                            if (keys.size > 64) return VariableEffectResult.InputFailed(
                                VariableBatchResult.Rejected(VariableFailure.INVALID_BATCH),
                            )
                            return runVariableEffect(session, entry, ownerPluginId, keys.toList(), timeoutMillis, effect, backend)
                        }
                        override suspend fun runEffectChain(
                            startStage: String,
                            stages: List<VariableEffectStep>,
                            maxSteps: Int,
                            timeoutMillis: Long,
                        ): VariableChainResult {
                            if (stages.size > 32 || stages.any { it.keys.size > 64 }) return VariableChainResult.InvalidDefinition
                            return runVariableChain(
                                session, entry, ownerPluginId, startStage,
                                stages.map { it.copy(keys = it.keys.toList()) }, maxSteps, timeoutMillis, backend,
                            )
                        }
                        override suspend fun dispatchBatch(
                            actions: List<VariableAction>,
                            expectedSnapshotRevision: Long?,
                        ): VariableBatchResult {
                            val copy = actions.toList()
                            if (copy.isEmpty() || copy.size > 64 || copy.map { it.key }.toSet().size != copy.size)
                                return VariableBatchResult.Rejected(VariableFailure.INVALID_BATCH)
                            val forbidden = copy.indexOfFirst { !it.key.startsWith("$ownerPluginId.") }
                            if (forbidden >= 0) return VariableBatchResult.Rejected(VariableFailure.FORBIDDEN, forbidden)
                            return invokeVariableBatch(session, entry, mutating = true) {
                                backend.dispatchBatchFor(ownerPluginId, copy, expectedSnapshotRevision)
                            }
                        }
                    }
                    @Suppress("UNCHECKED_CAST")
                    return proxy as S
                }
                return this@KernelServiceLocator.find(contract)
            }
        }
    }

    private fun PipelineWire.safeCopy(): PipelineWire = copy(
        fieldMapping = fieldMapping.toMap(), staticBindings = staticBindings.toMap(),
    )

    /** Must be called while holding variableLock. */
    private fun canUseConfiguration(session: VariableSession): Boolean {
        val state = ownerStateProvider(session.pluginId)
        return session.pluginId == "connections" && !session.closed && session.isValid() &&
            (state == PluginState.ACTIVE || state == PluginState.REGISTERED || state == PluginState.INACTIVE)
    }

    private suspend fun invokeConfiguration(
        session: VariableSession,
        block: suspend () -> PipelineConfigResult,
    ): PipelineConfigResult {
        synchronized(variableLock) {
            if (!canUseConfiguration(session)) return PipelineConfigResult.Unavailable
            if (session.activeCalls >= MAX_VARIABLE_CALLS_PER_SESSION) return PipelineConfigResult.Busy
            session.activeCalls++
        }
        return try {
            // Once admitted a disk write must finish before session teardown, even if the
            // caller is cancelled; cancellation may leave the caller without an acknowledgement.
            withContext(NonCancellable + Dispatchers.IO) { block() }
        } finally {
            synchronized(variableLock) { releaseVariableCall(session) }
        }
    }

    /** Must be called while holding variableLock. */
    private fun canUseVariables(caller: VariableSession, entry: ProviderEntry): Boolean {
        val provider = entry.variableSession ?: return false
        val callerState = ownerStateProvider(caller.pluginId)
        return !caller.closed && !provider.closed && caller.isValid() && provider.isValid() &&
            // During activate(), the new session is live while state may still be REGISTERED or INACTIVE.
            (callerState == PluginState.ACTIVE || callerState == PluginState.REGISTERED || callerState == PluginState.INACTIVE) &&
            ownerStateProvider(VARIABLE_PROVIDER_ID) == PluginState.ACTIVE &&
            providers[VariableServiceBackend::class] === entry
    }

    private suspend fun runVariableChain(
        caller: VariableSession,
        entry: ProviderEntry,
        owner: String,
        startStage: String,
        stages: List<VariableEffectStep>,
        maxSteps: Int,
        timeoutMillis: Long,
        backend: VariableServiceBackend,
    ): VariableChainResult {
        if (stages.isEmpty() || stages.size > 32 || maxSteps !in 1..32 || timeoutMillis !in 1L..30_000L ||
            stages.any { stage ->
                !VARIABLE_CHAIN_ID.matches(stage.id) || stage.keys.isEmpty() || stage.keys.size > 64 ||
                    stage.keys.toSet().size != stage.keys.size || stage.keys.any { !it.startsWith("$owner.") }
            } || stages.map { it.id }.toSet().size != stages.size || stages.none { it.id == startStage }
        ) return VariableChainResult.InvalidDefinition
        if (currentCoroutineContext()[VariableInvocation] != null) return VariableChainResult.Reentrant
        val provider = entry.variableSession ?: return VariableChainResult.Stopped
        val admission = synchronized(variableLock) {
            when {
                !canUseVariables(caller, entry) -> VariableChainResult.Stopped
                caller.activeChains >= MAX_VARIABLE_CHAINS_PER_SESSION ||
                    provider.activeChains >= MAX_VARIABLE_CHAINS_PER_SESSION -> VariableChainResult.Busy
                else -> {
                    caller.activeChains++
                    if (provider !== caller) provider.activeChains++
                    null
                }
            }
        }
        if (admission != null) return admission
        try {
            val byId = stages.associateBy { it.id }
            val visited = mutableSetOf<String>()
            val commits = mutableListOf<VariableChainCommit>()
            var current = startStage
            while (true) {
                val stage = checkNotNull(byId[current])
                visited.add(current)
                var next: String? = null
                val result = runVariableEffect(caller, entry, owner, stage.keys, timeoutMillis, VariableEffect { input ->
                    val output = stage.effect.compute(input)
                    next = output.nextStage
                    output.actions
                }, backend)
                val success = (result as? VariableEffectResult.Finished)?.result as? VariableBatchResult.Success
                    ?: return VariableChainResult.StageFailed(current, commits.toList(), result)
                commits.add(VariableChainCommit(current, success.revision, success.changed))
                val target = next ?: return VariableChainResult.Completed(commits.toList())
                if (target in visited) return VariableChainResult.Cycle(target, commits.toList())
                if (target !in byId) return VariableChainResult.MissingStage(target, commits.toList())
                if (commits.size >= maxSteps) return VariableChainResult.BudgetExceeded(target, commits.toList())
                current = target
            }
        } finally {
            synchronized(variableLock) {
                releaseVariableChain(caller)
                if (provider !== caller) releaseVariableChain(provider)
            }
        }
    }

    private suspend fun runVariableEffect(
        caller: VariableSession,
        entry: ProviderEntry,
        owner: String,
        keys: List<String>,
        timeoutMillis: Long,
        effect: VariableEffect,
        backend: VariableServiceBackend,
    ): VariableEffectResult {
        if (timeoutMillis !in 1L..30_000L) return VariableEffectResult.InvalidTimeout
        if (keys.isEmpty() || keys.size > 64 || keys.toSet().size != keys.size) {
            return VariableEffectResult.InputFailed(VariableBatchResult.Rejected(VariableFailure.INVALID_BATCH))
        }
        val forbidden = keys.indexOfFirst { !it.startsWith("$owner.") }
        if (forbidden >= 0) {
            return VariableEffectResult.InputFailed(VariableBatchResult.Rejected(VariableFailure.FORBIDDEN, forbidden))
        }
        val provider = entry.variableSession ?: return VariableEffectResult.Stopped
        return invokeGuarded(caller, entry, VariableEffectResult.Stopped, VariableEffectResult.Busy, VariableEffectResult.Reentrant) {
            val input = try {
                backend.readSnapshotFor(owner, keys)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                VariableBatchResult.Unavailable
            }
            if (input !is VariableBatchResult.Success) return@invokeGuarded VariableEffectResult.InputFailed(input)
            if (!synchronized(variableLock) { canUseVariables(caller, entry) }) return@invokeGuarded VariableEffectResult.Stopped
            when (val computation = computeEffect(caller, provider, input, timeoutMillis, effect)) {
                EffectComputation.Stopped -> VariableEffectResult.Stopped
                EffectComputation.TimedOut -> VariableEffectResult.TimedOut
                EffectComputation.Failed -> VariableEffectResult.Failed
                EffectComputation.InvalidOutput -> VariableEffectResult.Finished(VariableBatchResult.Rejected(VariableFailure.INVALID_BATCH))
                is EffectComputation.Done -> {
                    val actions = computation.actions
                    if (actions.isEmpty() || actions.size > 64 || actions.map { it.key }.toSet().size != actions.size) {
                        return@invokeGuarded VariableEffectResult.Finished(VariableBatchResult.Rejected(VariableFailure.INVALID_BATCH))
                    }
                    val bad = actions.indexOfFirst { !it.key.startsWith("$owner.") }
                    if (bad >= 0) {
                        return@invokeGuarded VariableEffectResult.Finished(VariableBatchResult.Rejected(VariableFailure.FORBIDDEN, bad))
                    }
                    // An admitted result may commit after stop begins only if this check won
                    // the race; session drain keeps the provider alive until it finishes.
                    val writeAdmission = synchronized(variableLock) {
                        when {
                            !canUseVariables(caller, entry) -> VariableEffectResult.Stopped
                            !takeWritePermit(caller, provider) -> VariableEffectResult.Finished(VariableBatchResult.Busy)
                            else -> null
                        }
                    }
                    if (writeAdmission != null) return@invokeGuarded writeAdmission
                    val result = try {
                        backend.dispatchBatchFor(owner, actions, input.revision)
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        // A backend exception may follow a durable commit; do not assert rollback.
                        VariableBatchResult.Unavailable
                    }
                    VariableEffectResult.Finished(result)
                }
            }
        }
    }

    private suspend fun computeEffect(
        caller: VariableSession,
        provider: VariableSession,
        input: VariableBatchResult.Success,
        timeoutMillis: Long,
        effect: VariableEffect,
    ): EffectComputation = coroutineScope {
        val computation = async {
            try {
                withTimeoutOrNull(timeoutMillis) {
                    val output = effect.compute(input)
                    if (output.isEmpty() || output.size > 64) EffectComputation.InvalidOutput
                    else EffectComputation.Done(output.toList())
                } ?: EffectComputation.TimedOut
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                EffectComputation.Failed
            }
        }
        try {
            select {
                caller.closing.onAwait { EffectComputation.Stopped }
                provider.closing.onAwait { EffectComputation.Stopped }
                computation.onAwait { it }
            }
        } finally {
            // Don't release the session slot until a non-cooperative callback really ends.
            withContext(NonCancellable) { computation.cancelAndJoin() }
        }
    }

    private fun observeVariables(
        caller: VariableSession,
        entry: ProviderEntry,
        owner: String,
        keys: List<String>,
        backend: VariableServiceBackend,
    ): Flow<VariableBatchResult> = channelFlow {
        if (keys.isEmpty() || keys.size > 64 || keys.toSet().size != keys.size) {
            send(VariableBatchResult.Rejected(VariableFailure.INVALID_BATCH))
            return@channelFlow
        }
        val forbidden = keys.indexOfFirst { !it.startsWith("$owner.") }
        if (forbidden >= 0) {
            send(VariableBatchResult.Rejected(VariableFailure.FORBIDDEN, forbidden))
            return@channelFlow
        }
        if (currentCoroutineContext()[VariableInvocation] != null) {
            send(VariableBatchResult.Reentrant)
            return@channelFlow
        }
        val provider = entry.variableSession ?: run {
            send(VariableBatchResult.Unavailable)
            return@channelFlow
        }
        val admission = synchronized(variableLock) {
            when {
                !canUseVariables(caller, entry) -> VariableBatchResult.Unavailable
                caller.activeSubscriptions >= MAX_VARIABLE_SUBSCRIPTIONS_PER_SESSION ||
                    provider.activeSubscriptions >= MAX_VARIABLE_SUBSCRIPTIONS_PER_SESSION -> VariableBatchResult.Busy
                else -> {
                    caller.activeSubscriptions++
                    if (provider !== caller) provider.activeSubscriptions++
                    null
                }
            }
        }
        if (admission != null) {
            send(admission)
            return@channelFlow
        }
        // The backend is collected in a child. Consumer callbacks run downstream, outside
        // the invocation context and commit lock, so they may dispatch a later update.
        val producer = launch {
            try {
                withContext(VariableInvocation(caller, provider)) {
                    backend.observeSnapshotFor(owner, keys).collect { send(it) }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                send(VariableBatchResult.Unavailable)
            }
        }
        val stopWatcher = launch {
            select<Unit> {
                caller.closing.onAwait { }
                provider.closing.onAwait { }
            }
            producer.cancel()
        }
        try {
            producer.join()
        } finally {
            // The backend may defer cancellation. Never release its slot or let shutdown
            // release its resources until the backend collection has actually finished.
            withContext(NonCancellable) {
                producer.cancelAndJoin()
                stopWatcher.cancelAndJoin()
                synchronized(variableLock) {
                    releaseVariableSubscription(caller)
                    if (provider !== caller) releaseVariableSubscription(provider)
                }
            }
        }
    }.buffer(Channel.CONFLATED).flowOn(Dispatchers.Default)

    private suspend fun invokeVariable(
        caller: VariableSession,
        entry: ProviderEntry,
        mutating: Boolean = false,
        block: suspend () -> VariableResult,
    ): VariableResult = invokeGuarded(
        caller, entry, VariableResult.Unavailable, VariableResult.Busy, VariableResult.Reentrant, mutating, block,
    )

    private suspend fun invokeVariableBatch(
        caller: VariableSession,
        entry: ProviderEntry,
        mutating: Boolean = false,
        block: suspend () -> VariableBatchResult,
    ): VariableBatchResult = invokeGuarded(
        caller, entry, VariableBatchResult.Unavailable, VariableBatchResult.Busy, VariableBatchResult.Reentrant, mutating, block,
    )

    private suspend fun <T> invokeGuarded(
        caller: VariableSession,
        entry: ProviderEntry,
        unavailable: T,
        busy: T,
        reentrant: T,
        mutating: Boolean = false,
        block: suspend () -> T,
    ): T {
        // A backend callback into this gateway would otherwise create recursive effect chains.
        if (currentCoroutineContext()[VariableInvocation] != null) return reentrant
        val provider = entry.variableSession ?: return unavailable
        synchronized(variableLock) {
            if (!canUseVariables(caller, entry)) return unavailable
            if (caller.activeCalls >= MAX_VARIABLE_CALLS_PER_SESSION ||
                provider.activeCalls >= MAX_VARIABLE_CALLS_PER_SESSION) return busy
            if (mutating && !takeWritePermit(caller, provider)) return busy
            caller.activeCalls++
            if (provider !== caller) provider.activeCalls++
        }
        return try {
            withContext(VariableInvocation(caller, provider)) { block() }
        } finally {
            synchronized(variableLock) {
                releaseVariableCall(caller)
                if (provider !== caller) releaseVariableCall(provider)
            }
        }
    }

    /** Must be called while holding variableLock. Failed admission consumes no tokens. */
    private fun takeWritePermit(caller: VariableSession, provider: VariableSession): Boolean {
        val now = monotonicNanos()
        caller.writeBudget.refill(now)
        if (provider !== caller) provider.writeBudget.refill(now)
        if (caller.writeBudget.tokens < 1.0 || provider.writeBudget.tokens < 1.0) return false
        caller.writeBudget.tokens -= 1.0
        if (provider !== caller) provider.writeBudget.tokens -= 1.0
        return true
    }

    /** Must be called while holding variableLock. */
    private fun releaseVariableCall(session: VariableSession) {
        session.activeCalls--
        check(session.activeCalls >= 0)
        completeDrainIfIdle(session)
    }

    /** Must be called while holding variableLock. */
    private fun releaseVariableSubscription(session: VariableSession) {
        session.activeSubscriptions--
        check(session.activeSubscriptions >= 0)
        completeDrainIfIdle(session)
    }

    private fun releaseVariableChain(session: VariableSession) {
        session.activeChains--
        check(session.activeChains >= 0)
        completeDrainIfIdle(session)
    }

    private fun completeDrainIfIdle(session: VariableSession) {
        if (session.closed && session.activeCalls == 0 && session.activeSubscriptions == 0 && session.activeChains == 0) {
            session.drained.complete(Unit)
        }
    }

    /**
     * Stop admission before deactivation and wait for admitted calls before releasing plugin resources.
     * A non-cooperative backend may delay shutdown indefinitely; never start a replacement writer on timeout.
     */
    suspend fun requireOutsideVariableInvocation(pluginId: String) {
        val invocation = currentCoroutineContext()[VariableInvocation]
        check(invocation == null || (invocation.caller.pluginId != pluginId && invocation.provider.pluginId != pluginId)) {
            "Cannot synchronously stop a plugin from its own variable invocation"
        }
    }

    suspend fun closeVariableSessionsAndDrain(pluginId: String) {
        requireOutsideVariableInvocation(pluginId)
        val sessions = synchronized(variableLock) {
            variableSessions[pluginId]?.toList().orEmpty().also { list ->
                list.forEach { session ->
                    session.closed = true
                    session.closing.complete(Unit)
                    completeDrainIfIdle(session)
                }
            }
        }
        withContext(NonCancellable) {
            sessions.forEach { it.drained.await() }
            synchronized(variableLock) {
                variableSessions[pluginId]?.let { owned ->
                    owned.removeAll(sessions.toSet())
                    if (owned.isEmpty()) variableSessions.remove(pluginId)
                }
            }
        }
    }

    fun <S : PluginService> find(contract: KClass<S>): S? {
        if (contract == VariableServiceBackend::class || contract == VariableService::class || contract == PipelineConfiguration::class) return null
        val entry = providers[contract] ?: return null
        val ownerState = ownerStateProvider(entry.ownerPluginId)
        if (ownerState != PluginState.ACTIVE && ownerState != PluginState.REGISTERED) return null
        @Suppress("UNCHECKED_CAST")
        return entry.instance as? S
    }

    fun unregisterAllOwnedBy(ownerPluginId: String) {
        synchronized(variableLock) {
            providers.entries.removeIf { it.value.ownerPluginId == ownerPluginId }
        }
    }
}
