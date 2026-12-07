package dev.planetarium.sky.plugin.variables

import dev.planetarium.sky.pluginapi.VariableAction
import dev.planetarium.sky.pluginapi.VariableBatchResult
import dev.planetarium.sky.pluginapi.VariableFailure
import dev.planetarium.sky.pluginapi.VariableRecord
import dev.planetarium.sky.pluginapi.VariableResult
import dev.planetarium.sky.pluginapi.VariableServiceBackend
import dev.planetarium.sky.pluginapi.VariableValue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onCompletion
import kotlinx.coroutines.flow.takeWhile

/** Experimental adapter. Caller identity must be supplied by the kernel, never from action data. */
internal class VariableServiceAdapter(private val coordinator: VariableCommitCoordinator) : VariableServiceBackend {
    private val ownerPattern = Regex("^[a-z][a-z0-9_]{2,31}$")
    private val localPattern = Regex("^[a-z][a-z0-9_]{0,63}$")

    override suspend fun readFor(callerId: String, key: String): VariableResult {
        if (!coordinator.isHealthy) return VariableResult.Unavailable
        if (!validKey(callerId, key)) return VariableResult.Rejected(VariableFailure.INVALID_KEY)
        val record = coordinator.snapshots.value.entries[key]
            ?: return VariableResult.Rejected(VariableFailure.UNREGISTERED)
        if (record.owner != callerId) return VariableResult.Rejected(VariableFailure.FORBIDDEN)
        if (!coordinator.isHealthy) return VariableResult.Unavailable
        return VariableResult.Success(record.toApi(), changed = false)
    }

    override suspend fun dispatchFor(callerId: String, action: VariableAction): VariableResult {
        if (!coordinator.isHealthy) return VariableResult.Unavailable
        return try {
            when (val result = coordinator.dispatch(callerId, action.toState())) {
                is StateReduction.Rejected -> VariableResult.Rejected(VariableFailure.valueOf(result.reason.name))
                is StateReduction.Success -> VariableResult.Success(
                    checkNotNull(result.state.entries[action.key]).toApi(), result.changed,
                )
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            // A failed commit can have an unknown durable outcome; never serve a stale snapshot.
            if (!coordinator.isHealthy) VariableResult.Unavailable else throw failure
        }
    }

    override suspend fun readSnapshotFor(callerId: String, keys: List<String>): VariableBatchResult {
        if (!coordinator.isHealthy) return VariableBatchResult.Unavailable
        val copy = keys.toList()
        if (copy.isEmpty() || copy.size > 64 || copy.toSet().size != copy.size) {
            return VariableBatchResult.Rejected(VariableFailure.INVALID_BATCH)
        }
        val snapshot = coordinator.snapshots.value
        val result = linkedMapOf<String, VariableRecord>()
        copy.forEachIndexed { index, key ->
            if (!validKey(callerId, key)) return VariableBatchResult.Rejected(VariableFailure.INVALID_KEY, index)
            val record = snapshot.entries[key] ?: return VariableBatchResult.Rejected(VariableFailure.UNREGISTERED, index)
            if (record.owner != callerId) return VariableBatchResult.Rejected(VariableFailure.FORBIDDEN, index)
            result[key] = record.toApi()
        }
        if (!coordinator.isHealthy) return VariableBatchResult.Unavailable
        return VariableBatchResult.Success(snapshot.revision, result.toMap(), changed = false)
    }

    override fun observeSnapshotFor(callerId: String, keys: List<String>): Flow<VariableBatchResult> {
        val copy = keys.toList()
        if (copy.isEmpty() || copy.size > 64 || copy.toSet().size != copy.size) {
            return flowOf(VariableBatchResult.Rejected(VariableFailure.INVALID_BATCH))
        }
        val invalid = copy.indexOfFirst { !validKey(callerId, it) }
        if (invalid >= 0) return flowOf(VariableBatchResult.Rejected(VariableFailure.INVALID_KEY, invalid))
        // Read the latest snapshot after each signal, never expose the mutable internal map.
        // The two conflated sources are only wakeups: readSnapshotFor rechecks health.
        return combine(coordinator.snapshots, coordinator.health) { _, _ -> Unit }
            .map { readSnapshotFor(callerId, copy) }
            .distinctUntilChanged { old, new ->
                if (old is VariableBatchResult.Success && new is VariableBatchResult.Success) {
                    old.records == new.records
                } else old == new
            }
            .takeWhile { it != VariableBatchResult.Unavailable }
            .onCompletion { cause -> if (cause == null) emit(VariableBatchResult.Unavailable) }
    }

    override suspend fun dispatchBatchFor(
        callerId: String,
        actions: List<VariableAction>,
        expectedSnapshotRevision: Long?,
    ): VariableBatchResult {
        if (!coordinator.isHealthy) return VariableBatchResult.Unavailable
        val copy = actions.toList()
        if (copy.isEmpty() || copy.size > 64 || copy.map { it.key }.toSet().size != copy.size) {
            return VariableBatchResult.Rejected(VariableFailure.INVALID_BATCH)
        }
        return try {
            when (val result = coordinator.dispatchBatch(callerId, copy.map { it.toState() }, expectedSnapshotRevision)) {
                is StateBatchReduction.Rejected -> VariableBatchResult.Rejected(
                    VariableFailure.valueOf(result.reason.name), result.index,
                )
                is StateBatchReduction.Success -> VariableBatchResult.Success(
                    result.state.revision,
                    copy.associate { it.key to checkNotNull(result.state.entries[it.key]).toApi() },
                    result.changed,
                )
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            if (!coordinator.isHealthy) VariableBatchResult.Unavailable else throw failure
        }
    }

    private fun validKey(owner: String, key: String): Boolean =
        ownerPattern.matches(owner) && key.startsWith("$owner.") && localPattern.matches(key.removePrefix("$owner."))
}

private fun VariableValue.toState(): StateValue = when (this) {
    is VariableValue.Whole -> StateValue.Whole(value)
    is VariableValue.Decimal -> StateValue.Decimal(value)
    is VariableValue.Flag -> StateValue.Flag(value)
    is VariableValue.Text -> StateValue.Text(value)
}

private fun StateValue.toApi(): VariableValue = when (this) {
    is StateValue.Whole -> VariableValue.Whole(value)
    is StateValue.Decimal -> VariableValue.Decimal(value)
    is StateValue.Flag -> VariableValue.Flag(value)
    is StateValue.Text -> VariableValue.Text(value)
}

private fun StateRecord.toApi() = VariableRecord(owner, typeVersion, value.toApi(), revision)

private fun VariableAction.toState(): StateAction = when (this) {
    is VariableAction.Register -> StateAction.Register(key, initial.toState(), typeVersion)
    is VariableAction.Set -> StateAction.Set(key, value.toState(), expectedRevision)
    is VariableAction.Add -> StateAction.Add(key, amount.toState(), expectedRevision)
}
