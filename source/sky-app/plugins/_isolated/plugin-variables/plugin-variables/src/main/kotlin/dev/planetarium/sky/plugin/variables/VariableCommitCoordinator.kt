package dev.planetarium.sky.plugin.variables

import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Commit-before-publish core used by the headless variable plugin.
 * The commit implementation must atomically replace the snapshot. If it throws, its durable
 * outcome may be unknown: this instance stops accepting writes until recreated from storage.
 * Its last published snapshot may then be stale; the adapter rejects reads and terminates
 * subscriptions after failure. A non-terminating commit can hold the lock indefinitely.
 * Effects and authorization are outside this coordinator.
 */
internal class VariableCommitCoordinator(
    initial: StateSnapshot,
    private val commit: suspend (StateSnapshot) -> Unit,
) {
    private val mutex = Mutex()
    // Failure is observable by readers and subscriptions as well as the writer.
    private val mutableHealthy = MutableStateFlow(true)
    val health: StateFlow<Boolean> = mutableHealthy.asStateFlow()
    val isHealthy: Boolean get() = mutableHealthy.value
    private val mutableSnapshots = MutableStateFlow(initial)
    val snapshots: StateFlow<StateSnapshot> = mutableSnapshots.asStateFlow()

    /** StateFlow is a conflated latest-state stream, not an audit/event delivery queue. */
    fun select(key: String): Flow<StateRecord?> = snapshots.map { it.entries[key] }.distinctUntilChanged()

    /**
     * A cancellation after commit begins cannot leave a durable write unpublished in this process.
     * If the process dies, the next activation must load the committed snapshot from storage.
     */
    suspend fun dispatch(owner: String, action: StateAction): StateReduction = mutex.withLock {
        check(isHealthy) { "Commit outcome unknown; reload from storage before writing" }
        val result = VariableStateReducer.reduce(mutableSnapshots.value, owner, action)
        if (result is StateReduction.Success && result.changed) commitAndPublish(result.state)
        result
    }

    suspend fun dispatchBatch(
        owner: String,
        actions: List<StateAction>,
        expectedSnapshotRevision: Long? = null,
    ): StateBatchReduction = mutex.withLock {
        check(isHealthy) { "Commit outcome unknown; reload from storage before writing" }
        if (expectedSnapshotRevision != null && expectedSnapshotRevision != mutableSnapshots.value.revision) {
            return@withLock StateBatchReduction.Rejected(StateFailure.STALE_REVISION)
        }
        val result = VariableStateReducer.reduceBatch(mutableSnapshots.value, owner, actions)
        if (result is StateBatchReduction.Success && result.changed) commitAndPublish(result.state)
        result
    }

    // Always called under the one writer mutex; publication happens only after durable commit.
    private suspend fun commitAndPublish(next: StateSnapshot) = withContext(NonCancellable) {
        try {
            commit(next)
        } catch (failure: Throwable) {
            mutableHealthy.value = false
            throw failure
        }
        mutableSnapshots.value = next
    }
}
