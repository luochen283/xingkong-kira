package dev.planetarium.sky.pluginapi

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf

/** Values deliberately contain no presentation or business-specific information. */
sealed interface VariableValue {
    data class Whole(val value: Long) : VariableValue
    data class Decimal(val value: Double) : VariableValue
    data class Flag(val value: Boolean) : VariableValue
    data class Text(val value: String) : VariableValue
}

data class VariableRecord(
    val owner: String,
    val typeVersion: Int,
    val value: VariableValue,
    val revision: Long,
)

sealed interface VariableAction {
    val key: String
    data class Register(override val key: String, val initial: VariableValue, val typeVersion: Int = 1) : VariableAction
    data class Set(override val key: String, val value: VariableValue, val expectedRevision: Long? = null) : VariableAction
    data class Add(override val key: String, val amount: VariableValue, val expectedRevision: Long? = null) : VariableAction
}

enum class VariableFailure {
    INVALID_KEY, INVALID_VALUE, UNREGISTERED, FORBIDDEN, REGISTRATION_CONFLICT,
    TYPE_MISMATCH, STALE_REVISION, OVERFLOW, INVALID_BATCH,
}

sealed interface VariableResult {
    data class Success(val record: VariableRecord, val changed: Boolean) : VariableResult
    data class Rejected(val reason: VariableFailure) : VariableResult
    /** Provider, caller session or durable state is not available. */
    data object Unavailable : VariableResult
    /** Gateway concurrency or write-rate limit reached. This operation was not started. */
    data object Busy : VariableResult
    /** Nested invocation in the same coroutine was rejected before reaching the backend. */
    data object Reentrant : VariableResult
}

/** Result for one atomic multi-key snapshot or transaction. index identifies a rejected action. */
sealed interface VariableBatchResult {
    data class Success(val revision: Long, val records: Map<String, VariableRecord>, val changed: Boolean) : VariableBatchResult
    data class Rejected(val reason: VariableFailure, val index: Int? = null) : VariableBatchResult
    data object Unavailable : VariableBatchResult
    data object Busy : VariableBatchResult
    data object Reentrant : VariableBatchResult
}

/** Computation runs outside the state commit; it returns actions rather than mutating the store. */
fun interface VariableEffect {
    suspend fun compute(input: VariableBatchResult.Success): List<VariableAction>
}

sealed interface VariableEffectResult {
    /** Input validation/read failed, before the effect was invoked. */
    data class InputFailed(val result: VariableBatchResult) : VariableEffectResult
    /** Effect finished; the returned result can be committed, rejected, or unavailable. */
    data class Finished(val result: VariableBatchResult) : VariableEffectResult
    data object Failed : VariableEffectResult
    data object TimedOut : VariableEffectResult
    data object Stopped : VariableEffectResult
    data object Busy : VariableEffectResult
    data object Reentrant : VariableEffectResult
    data object InvalidTimeout : VariableEffectResult
}

/** A named effect stage emits one atomic batch and optionally chooses a next stage. */
fun interface VariableEffectStage {
    suspend fun compute(input: VariableBatchResult.Success): VariableEffectOutput
}

data class VariableEffectOutput(val actions: List<VariableAction>, val nextStage: String? = null)
data class VariableEffectStep(val id: String, val keys: List<String>, val effect: VariableEffectStage)
data class VariableChainCommit(val stageId: String, val revision: Long, val changed: Boolean)

sealed interface VariableChainResult {
    data class Completed(val commits: List<VariableChainCommit>) : VariableChainResult
    data class StageFailed(val stageId: String, val commits: List<VariableChainCommit>, val result: VariableEffectResult) : VariableChainResult
    data class Cycle(val nextStage: String, val commits: List<VariableChainCommit>) : VariableChainResult
    data class MissingStage(val nextStage: String, val commits: List<VariableChainCommit>) : VariableChainResult
    data class BudgetExceeded(val nextStage: String, val commits: List<VariableChainCommit>) : VariableChainResult
    data object InvalidDefinition : VariableChainResult
    data object Busy : VariableChainResult
    data object Stopped : VariableChainResult
    data object Reentrant : VariableChainResult
}

/**
 * Caller-scoped capability. A caller does not supply its own identity.
 * The initial contract intentionally permits only access to the caller's namespace;
 * cross-plugin access requires a separately designed authorization path.
 * This is a latest-value API, not a reliable change-event stream. Write attempts are
 * subject to bounded admission and per-session/aggregate rate limits; Busy means the
 * write was not started, and callers should apply explicit backoff rather than spin.
 */
interface VariableService : PluginService {
    suspend fun read(key: String): VariableResult
    suspend fun dispatch(action: VariableAction): VariableResult

    /** A coherent committed snapshot of 1–64 distinct, registered keys in this namespace. */
    suspend fun readSnapshot(keys: List<String>): VariableBatchResult = VariableBatchResult.Unavailable

    /**
     * Cold latest-state subscription for 1–64 distinct keys. The first result reflects the
     * current committed state; later results are emitted only when selected records change
     * or the service becomes unavailable. Intermediate states may be conflated, so this is
     * not an event log. An unregistered key is reported until it becomes registered.
     * A slow collector cannot block commits. Cancel collection to release its bounded slot.
     * Provider/caller shutdown ends the stream; already delivered or buffered values may
     * still be observed. A result's global revision can become stale even if no selected
     * record changed; re-read before an optimistic write if necessary.
     */
    fun observeSnapshot(keys: List<String>): Flow<VariableBatchResult> = flowOf(VariableBatchResult.Unavailable)

    /**
     * Commit 1–64 distinct-key actions atomically, or commit none if any action is rejected.
     * All changed records share one new global revision; no partial state is published.
     * Optionally compare the whole snapshot revision under the commit lock; this protects a
     * derived/async result that depends on multiple inputs, even if its target did not change.
     */
    suspend fun dispatchBatch(
        actions: List<VariableAction>,
        expectedSnapshotRevision: Long? = null,
    ): VariableBatchResult = VariableBatchResult.Unavailable

    /**
     * Read one coherent snapshot, compute outside the commit lock, then submit returned
     * actions atomically only if the global snapshot revision is still current.
     * Effect callbacks cannot synchronously reenter this variable gateway. Timeout applies
     * only to computation (1–30,000 ms), is cooperative, and does not roll back external
     * side effects. No automatic retry, persistence or exactly-once guarantee is provided.
     * Caller cancellation propagates; cancellation or failure after commit starts does not
     * imply rollback, so reconcile by reading again. Session shutdown cancels computation
     * and returns Stopped after it actually ends; a non-cooperative effect can delay shutdown.
     */
    suspend fun runEffect(
        keys: List<String>,
        timeoutMillis: Long = 5_000,
        effect: VariableEffect,
    ): VariableEffectResult = VariableEffectResult.InputFailed(VariableBatchResult.Unavailable)

    /**
     * Explicit bounded effect chain, not an automatic dependency graph. Stage IDs may not
     * repeat in a run; the host stops on cycles, missing stages, budget or first failure.
     * Each successful stage is a separate durable commit; returned commits report the
     * completed prefix and are never rolled back automatically. External effects may have
     * happened even when a stage fails. No automatic retries or exactly-once guarantee.
     * Stage definitions are limited to 32; maxSteps must be 1–32. Per-stage timeout applies
     * to cooperative computation only. Ordinary independent dispatches or subscriptions
     * are outside this chain's cycle budget.
     */
    suspend fun runEffectChain(
        startStage: String,
        stages: List<VariableEffectStep>,
        maxSteps: Int = 16,
        timeoutMillis: Long = 5_000,
    ): VariableChainResult = VariableChainResult.Stopped
}

/**
 * Provider-side contract, exposed only to the host's variable gateway, never to consumers.
 * The host binds callerId to the actual plugin session before invoking the provider.
 */
interface VariableServiceBackend : PluginService {
    suspend fun readFor(callerId: String, key: String): VariableResult
    suspend fun dispatchFor(callerId: String, action: VariableAction): VariableResult
    suspend fun readSnapshotFor(callerId: String, keys: List<String>): VariableBatchResult = VariableBatchResult.Unavailable
    fun observeSnapshotFor(callerId: String, keys: List<String>): Flow<VariableBatchResult> = flowOf(VariableBatchResult.Unavailable)
    suspend fun dispatchBatchFor(
        callerId: String,
        actions: List<VariableAction>,
        expectedSnapshotRevision: Long? = null,
    ): VariableBatchResult = VariableBatchResult.Unavailable
}
