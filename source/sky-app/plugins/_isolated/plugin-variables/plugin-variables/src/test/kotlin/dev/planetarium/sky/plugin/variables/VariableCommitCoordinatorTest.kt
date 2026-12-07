package dev.planetarium.sky.plugin.variables

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class VariableCommitCoordinatorTest {
    private val owner = "focus"
    private val key = "focus.count"

    @Test fun `successful commit completes before snapshot becomes visible`() = runTest {
        val order = mutableListOf<String>()
        lateinit var coordinator: VariableCommitCoordinator
        coordinator = VariableCommitCoordinator(StateSnapshot()) { next ->
            assertTrue(coordinator.snapshots.value.entries.isEmpty())
            assertEquals(StateValue.Whole(0), next.entries[key]?.value)
            order += "commit"
        }
        coordinator.dispatch(owner, StateAction.Register(key, StateValue.Whole(0)))
        order += "visible"
        assertEquals(listOf("commit", "visible"), order)
        assertEquals(1L, coordinator.snapshots.value.revision)
    }

    @Test fun `failed commit does not publish or advance state`() = runTest {
        val coordinator = VariableCommitCoordinator(StateSnapshot()) { error("disk failure") }
        var threw = false
        try {
            coordinator.dispatch(owner, StateAction.Register(key, StateValue.Whole(0)))
        } catch (_: IllegalStateException) {
            threw = true
        }
        assertTrue(threw)
        assertEquals(StateSnapshot(), coordinator.snapshots.value)
    }

    @Test fun `concurrent writes are serialized and rejected actions never commit`() = runTest {
        var durable = StateSnapshot()
        var writes = 0
        val coordinator = VariableCommitCoordinator(durable) { next -> delay(1); durable = next; writes++ }
        coordinator.dispatch(owner, StateAction.Register(key, StateValue.Whole(0)))
        (1..100).map { async { coordinator.dispatch(owner, StateAction.Add(key, StateValue.Whole(1))) } }.awaitAll()
        val rejected = coordinator.dispatch(owner, StateAction.Set("focus.missing", StateValue.Whole(0)))
        assertEquals(StateFailure.UNREGISTERED, (rejected as StateReduction.Rejected).reason)
        assertEquals(StateValue.Whole(100), durable.entries[key]?.value)
        assertEquals(101, writes)
        assertEquals(durable, coordinator.snapshots.value)
    }

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    @Test fun `cancellation while waiting for lock never commits queued action`() = runTest {
        val started = CompletableDeferred<Unit>()
        val finish = CompletableDeferred<Unit>()
        var writes = 0
        val coordinator = VariableCommitCoordinator(StateSnapshot()) {
            writes++
            started.complete(Unit)
            finish.await()
        }
        val first = launch { coordinator.dispatch(owner, StateAction.Register(key, StateValue.Whole(7))) }
        started.await()
        val waiting = launch { coordinator.dispatch(owner, StateAction.Add(key, StateValue.Whole(1))) }
        runCurrent()
        waiting.cancelAndJoin()
        finish.complete(Unit)
        first.join()
        assertEquals(1, writes)
        assertEquals(StateValue.Whole(7), coordinator.snapshots.value.entries[key]?.value)
    }

    @Test fun `ambiguous commit failure blocks further writes until reload`() = runTest {
        var durable = StateSnapshot()
        var calls = 0
        val coordinator = VariableCommitCoordinator(durable) { next ->
            calls++
            durable = next
            error("commit acknowledged ambiguously")
        }
        try {
            coordinator.dispatch(owner, StateAction.Register(key, StateValue.Whole(7)))
            throw AssertionError("commit must fail")
        } catch (_: IllegalStateException) { }
        assertEquals(0L, coordinator.snapshots.value.revision)
        try {
            coordinator.dispatch(owner, StateAction.Register(key, StateValue.Whole(9)))
            throw AssertionError("uncertain instance must reject further writes")
        } catch (failure: IllegalStateException) {
            assertTrue(failure.message!!.contains("reload"))
        }
        assertEquals(1, calls)
        val restored = VariableCommitCoordinator(durable) { next -> durable = next }
        restored.dispatch(owner, StateAction.Add(key, StateValue.Whole(2)))
        assertEquals(StateValue.Whole(9), durable.entries[key]?.value)
        assertEquals(2L, durable.revision)
    }

    @Test fun `cancellation after commit starts does not suppress publication`() = runTest {
        val started = CompletableDeferred<Unit>()
        val finish = CompletableDeferred<Unit>()
        var durable = StateSnapshot()
        val coordinator = VariableCommitCoordinator(durable) { next ->
            started.complete(Unit)
            finish.await()
            durable = next
        }
        val job = launch { coordinator.dispatch(owner, StateAction.Register(key, StateValue.Whole(7))) }
        started.await()
        job.cancel()
        finish.complete(Unit)
        job.cancelAndJoin()
        assertEquals(durable, coordinator.snapshots.value)
        assertEquals(1L, durable.revision)
    }

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    @Test fun `observer can dispatch again without deadlock and version decreases never occur`() = runTest {
        val coordinator = VariableCommitCoordinator(StateSnapshot()) { }
        val seenA = mutableListOf<Long>()
        val seenB = mutableListOf<Long>()
        val observerA = backgroundScope.launch {
            coordinator.snapshots.collect { snapshot ->
                seenA += snapshot.revision
                if (snapshot.revision == 1L) {
                    coordinator.dispatch(owner, StateAction.Add(key, StateValue.Whole(1)))
                }
            }
        }
        val observerB = backgroundScope.launch { coordinator.snapshots.collect { seenB += it.revision } }
        runCurrent()
        coordinator.dispatch(owner, StateAction.Register(key, StateValue.Whole(0)))
        runCurrent()
        assertEquals(2L, coordinator.snapshots.value.revision)
        assertEquals(seenA.sorted(), seenA)
        assertEquals(seenB.sorted(), seenB)
        assertEquals(2L, seenA.last())
        assertEquals(2L, seenB.last())
        observerA.cancel()
        observerB.cancel()
    }

    @Test fun `restored snapshot starts from committed state`() = runTest {
        var durable = StateSnapshot()
        val first = VariableCommitCoordinator(durable) { next -> durable = next }
        first.dispatch(owner, StateAction.Register(key, StateValue.Whole(7)))
        val restored = VariableCommitCoordinator(durable) { next -> durable = next }
        restored.dispatch(owner, StateAction.Add(key, StateValue.Whole(2)))
        assertEquals(StateValue.Whole(9), restored.snapshots.value.entries[key]?.value)
        assertEquals(2L, durable.revision)
    }
}
