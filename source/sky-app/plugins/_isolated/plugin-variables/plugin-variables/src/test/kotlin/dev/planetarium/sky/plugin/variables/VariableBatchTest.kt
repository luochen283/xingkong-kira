package dev.planetarium.sky.plugin.variables

import dev.planetarium.sky.pluginapi.VariableAction
import dev.planetarium.sky.pluginapi.VariableBatchResult
import dev.planetarium.sky.pluginapi.VariableFailure
import dev.planetarium.sky.pluginapi.VariableValue
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

class VariableBatchTest {
    @Test fun `batch publishes once after commit with one revision`() = runTest {
        val entered = CompletableDeferred<StateSnapshot>()
        val proceed = CompletableDeferred<Unit>()
        var commits = 0
        val core = VariableCommitCoordinator(StateSnapshot()) { next ->
            commits++
            entered.complete(next)
            proceed.await()
        }
        val adapter = VariableServiceAdapter(core)
        val actions = listOf(
            VariableAction.Register("focus.a", VariableValue.Whole(1)),
            VariableAction.Register("focus.b", VariableValue.Whole(2)),
        )
        val pending = async { adapter.dispatchBatchFor("focus", actions) }
        val candidate = entered.await()
        assertEquals(1, commits)
        assertEquals(0L, core.snapshots.value.revision)
        assertTrue(core.snapshots.value.entries.isEmpty())
        assertEquals(1L, candidate.revision)
        assertEquals(1L, candidate.entries.getValue("focus.a").revision)
        assertEquals(1L, candidate.entries.getValue("focus.b").revision)
        proceed.complete(Unit)
        val result = pending.await() as VariableBatchResult.Success
        assertEquals(1L, result.revision)
        assertEquals(setOf("focus.a", "focus.b"), result.records.keys)
        assertEquals(1L, core.snapshots.value.revision)
    }

    @Test fun `rejection aborts entire batch and invalid batches never reach storage`() = runTest {
        var commits = 0
        val core = VariableCommitCoordinator(StateSnapshot()) { commits++ }
        val adapter = VariableServiceAdapter(core)
        val rejected = adapter.dispatchBatchFor("focus", listOf(
            VariableAction.Register("focus.a", VariableValue.Whole(1)),
            VariableAction.Add("focus.missing", VariableValue.Whole(1)),
        ))
        assertEquals(VariableBatchResult.Rejected(VariableFailure.UNREGISTERED, 1), rejected)
        assertEquals(0, commits)
        assertTrue(core.snapshots.value.entries.isEmpty())
        assertEquals(VariableBatchResult.Rejected(VariableFailure.INVALID_BATCH), adapter.dispatchBatchFor("focus", emptyList()))
        val repeated = listOf(VariableAction.Register("focus.a", VariableValue.Whole(0)), VariableAction.Add("focus.a", VariableValue.Whole(1)))
        assertEquals(VariableBatchResult.Rejected(VariableFailure.INVALID_BATCH), adapter.dispatchBatchFor("focus", repeated))
        assertEquals(VariableBatchResult.Rejected(VariableFailure.INVALID_BATCH), adapter.readSnapshotFor("focus", List(65) { "focus.k$it" }))
        assertEquals(0, commits)
    }

    @Test fun `snapshot sees only whole batch and stale derived output is rejected`() = runTest {
        val core = VariableCommitCoordinator(StateSnapshot()) { }
        val adapter = VariableServiceAdapter(core)
        val initial = adapter.dispatchBatchFor("focus", listOf(
            VariableAction.Register("focus.b", VariableValue.Whole(1)),
            VariableAction.Register("focus.c", VariableValue.Whole(1)),
            VariableAction.Register("focus.d", VariableValue.Whole(2)),
        )) as VariableBatchResult.Success
        assertEquals(1L, initial.revision)
        val oldD = initial.records.getValue("focus.d")
        val update = adapter.dispatchBatchFor("focus", listOf(
            VariableAction.Set("focus.b", VariableValue.Whole(2)),
            VariableAction.Set("focus.c", VariableValue.Whole(2)),
            VariableAction.Set("focus.d", VariableValue.Whole(4), oldD.revision),
        )) as VariableBatchResult.Success
        assertEquals(2L, update.revision)
        assertTrue(update.records.values.all { it.revision == 2L })
        val snapshot = adapter.readSnapshotFor("focus", listOf("focus.b", "focus.c", "focus.d")) as VariableBatchResult.Success
        assertEquals(VariableValue.Whole(2), snapshot.records.getValue("focus.b").value)
        assertEquals(VariableValue.Whole(2), snapshot.records.getValue("focus.c").value)
        assertEquals(VariableValue.Whole(4), snapshot.records.getValue("focus.d").value)
        assertEquals(VariableBatchResult.Rejected(VariableFailure.STALE_REVISION, 0), adapter.dispatchBatchFor("focus", listOf(
            VariableAction.Set("focus.d", VariableValue.Whole(2), oldD.revision),
        )))
    }

    @Test fun `snapshot revision prevents late derived result even when target never changed`() = runTest {
        val adapter = VariableServiceAdapter(VariableCommitCoordinator(StateSnapshot()) { })
        val initial = adapter.dispatchBatchFor("focus", listOf(
            VariableAction.Register("focus.source", VariableValue.Whole(1)),
            VariableAction.Register("focus.derived", VariableValue.Whole(2)),
        )) as VariableBatchResult.Success
        assertTrue(adapter.dispatchFor("focus", VariableAction.Set("focus.source", VariableValue.Whole(3))) is dev.planetarium.sky.pluginapi.VariableResult.Success)
        val late = adapter.dispatchBatchFor(
            "focus", listOf(VariableAction.Set("focus.derived", VariableValue.Whole(2))), initial.revision,
        )
        assertEquals(VariableBatchResult.Rejected(VariableFailure.STALE_REVISION), late)
        val current = adapter.readSnapshotFor("focus", listOf("focus.source", "focus.derived")) as VariableBatchResult.Success
        assertEquals(VariableValue.Whole(3), current.records.getValue("focus.source").value)
        assertEquals(VariableValue.Whole(2), current.records.getValue("focus.derived").value)
    }

    @Test fun `concurrent batch increments have no lost updates`() = runTest {
        val adapter = VariableServiceAdapter(VariableCommitCoordinator(StateSnapshot()) { })
        assertTrue(adapter.dispatchBatchFor("focus", listOf(
            VariableAction.Register("focus.a", VariableValue.Whole(0)),
            VariableAction.Register("focus.b", VariableValue.Whole(0)),
        )) is VariableBatchResult.Success)
        val jobs = (1..64).map { async { adapter.dispatchBatchFor("focus", listOf(
            VariableAction.Add("focus.a", VariableValue.Whole(1)),
            VariableAction.Add("focus.b", VariableValue.Whole(1)),
        )) } }
        assertTrue(jobs.awaitAll().all { it is VariableBatchResult.Success })
        val snapshot = adapter.readSnapshotFor("focus", listOf("focus.a", "focus.b")) as VariableBatchResult.Success
        assertEquals(VariableValue.Whole(64), snapshot.records.getValue("focus.a").value)
        assertEquals(VariableValue.Whole(64), snapshot.records.getValue("focus.b").value)
        assertEquals(65L, snapshot.revision)
    }

    @Test fun `no-op batch preserves revision and does not commit`() = runTest {
        var commits = 0
        val adapter = VariableServiceAdapter(VariableCommitCoordinator(StateSnapshot()) { commits++ })
        val initial = adapter.dispatchBatchFor("focus", listOf(
            VariableAction.Register("focus.a", VariableValue.Whole(1)),
            VariableAction.Register("focus.b", VariableValue.Whole(2)),
        )) as VariableBatchResult.Success
        val noOp = adapter.dispatchBatchFor("focus", listOf(
            VariableAction.Set("focus.a", VariableValue.Whole(1)),
            VariableAction.Add("focus.b", VariableValue.Whole(0)),
        ), initial.revision) as VariableBatchResult.Success
        assertFalse(noOp.changed)
        assertEquals(initial.revision, noOp.revision)
        assertEquals(1, commits)
    }

    @Test fun `parallel writers and readers never observe a partial batch`() = runBlocking {
        val adapter = VariableServiceAdapter(VariableCommitCoordinator(StateSnapshot()) { })
        adapter.dispatchBatchFor("focus", listOf(
            VariableAction.Register("focus.a", VariableValue.Whole(0)),
            VariableAction.Register("focus.b", VariableValue.Whole(0)),
        ))
        val jobs = (1..8).map {
            async(Dispatchers.Default) {
                repeat(100) {
                    assertTrue(adapter.dispatchBatchFor("focus", listOf(
                        VariableAction.Add("focus.a", VariableValue.Whole(1)),
                        VariableAction.Add("focus.b", VariableValue.Whole(1)),
                    )) is VariableBatchResult.Success)
                    val snapshot = adapter.readSnapshotFor("focus", listOf("focus.a", "focus.b")) as VariableBatchResult.Success
                    assertEquals(snapshot.records.getValue("focus.a").value, snapshot.records.getValue("focus.b").value)
                }
            }
        }
        jobs.awaitAll()
        val final = adapter.readSnapshotFor("focus", listOf("focus.a", "focus.b")) as VariableBatchResult.Success
        assertEquals(VariableValue.Whole(800), final.records.getValue("focus.a").value)
        assertEquals(VariableValue.Whole(800), final.records.getValue("focus.b").value)
        assertEquals(801L, final.revision)
    }

    @Test fun `failed batch commit returns unavailable and publishes nothing`() = runTest {
        val core = VariableCommitCoordinator(StateSnapshot()) { error("failure") }
        val adapter = VariableServiceAdapter(core)
        assertEquals(VariableBatchResult.Unavailable, adapter.dispatchBatchFor("focus", listOf(
            VariableAction.Register("focus.a", VariableValue.Whole(1)),
            VariableAction.Register("focus.b", VariableValue.Whole(2)),
        )))
        assertEquals(0L, core.snapshots.value.revision)
        assertEquals(VariableBatchResult.Unavailable, adapter.readSnapshotFor("focus", listOf("focus.a")))
    }
}
