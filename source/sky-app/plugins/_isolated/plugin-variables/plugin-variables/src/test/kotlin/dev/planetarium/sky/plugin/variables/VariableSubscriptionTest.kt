package dev.planetarium.sky.plugin.variables

import dev.planetarium.sky.pluginapi.VariableAction
import dev.planetarium.sky.pluginapi.VariableBatchResult
import dev.planetarium.sky.pluginapi.VariableFailure
import dev.planetarium.sky.pluginapi.VariableValue
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class VariableSubscriptionTest {
    @Test fun `selector waits for registration and suppresses unrelated updates`() = runTest {
        val adapter = VariableServiceAdapter(VariableCommitCoordinator(StateSnapshot()) { })
        val seen = mutableListOf<VariableBatchResult>()
        val job = launch(UnconfinedTestDispatcher(testScheduler)) {
            adapter.observeSnapshotFor("focus", listOf("focus.a")).collect { seen.add(it) }
        }
        runCurrent()
        assertEquals(listOf(VariableBatchResult.Rejected(VariableFailure.UNREGISTERED, 0)), seen)
        adapter.dispatchFor("focus", VariableAction.Register("focus.a", VariableValue.Whole(0)))
        runCurrent()
        assertEquals(2, seen.size)
        assertEquals(VariableValue.Whole(0), (seen.last() as VariableBatchResult.Success).records.getValue("focus.a").value)
        adapter.dispatchFor("focus", VariableAction.Register("focus.b", VariableValue.Whole(7)))
        runCurrent()
        assertEquals(2, seen.size)
        adapter.dispatchFor("focus", VariableAction.Add("focus.a", VariableValue.Whole(1)))
        runCurrent()
        assertEquals(3, seen.size)
        assertEquals(VariableValue.Whole(1), (seen.last() as VariableBatchResult.Success).records.getValue("focus.a").value)
        job.cancelAndJoin()
    }

    @Test fun `commit failure emits unavailable and terminates without publishing candidate`() = runTest {
        var fail = false
        val core = VariableCommitCoordinator(StateSnapshot()) { if (fail) error("injected") }
        val adapter = VariableServiceAdapter(core)
        adapter.dispatchFor("focus", VariableAction.Register("focus.a", VariableValue.Whole(1)))
        val seen = mutableListOf<VariableBatchResult>()
        val job = launch(UnconfinedTestDispatcher(testScheduler)) {
            adapter.observeSnapshotFor("focus", listOf("focus.a")).collect { seen.add(it) }
        }
        runCurrent()
        fail = true
        adapter.dispatchFor("focus", VariableAction.Set("focus.a", VariableValue.Whole(2)))
        runCurrent()
        assertEquals(2, seen.size)
        assertEquals(VariableBatchResult.Unavailable, seen.last())
        assertTrue(job.isCompleted)
        assertEquals(StateValue.Whole(1), core.snapshots.value.entries.getValue("focus.a").value)
    }

    @Test fun `bad selections terminate with explicit errors`() = runTest {
        val adapter = VariableServiceAdapter(VariableCommitCoordinator(StateSnapshot()) { })
        val empty = mutableListOf<VariableBatchResult>()
        adapter.observeSnapshotFor("focus", emptyList()).collect { empty.add(it) }
        assertEquals(listOf(VariableBatchResult.Rejected(VariableFailure.INVALID_BATCH)), empty)
        val bad = mutableListOf<VariableBatchResult>()
        adapter.observeSnapshotFor("focus", listOf("other.a")).collect { bad.add(it) }
        assertEquals(listOf(VariableBatchResult.Rejected(VariableFailure.INVALID_KEY, 0)), bad)
    }
}
