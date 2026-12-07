package dev.planetarium.sky.kernel

import dev.planetarium.sky.pluginapi.PluginState
import dev.planetarium.sky.pluginapi.VariableAction
import dev.planetarium.sky.pluginapi.VariableBatchResult
import dev.planetarium.sky.pluginapi.VariableEffectResult
import dev.planetarium.sky.pluginapi.VariableRecord
import dev.planetarium.sky.pluginapi.VariableResult
import dev.planetarium.sky.pluginapi.VariableService
import dev.planetarium.sky.pluginapi.VariableServiceBackend
import dev.planetarium.sky.pluginapi.VariableValue
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class VariableWriteRateLimitTest {
    private class Backend : VariableServiceBackend {
        var writes = 0
        override suspend fun readFor(callerId: String, key: String): VariableResult =
            VariableResult.Success(VariableRecord(callerId, 1, VariableValue.Whole(0), 1), false)
        override suspend fun dispatchFor(callerId: String, action: VariableAction): VariableResult {
            writes++
            return readFor(callerId, action.key)
        }
        override suspend fun readSnapshotFor(callerId: String, keys: List<String>): VariableBatchResult =
            VariableBatchResult.Success(1, keys.associateWith { VariableRecord(callerId, 1, VariableValue.Whole(0), 1) }, false)
        override suspend fun dispatchBatchFor(callerId: String, actions: List<VariableAction>, expectedSnapshotRevision: Long?): VariableBatchResult {
            writes++
            return VariableBatchResult.Success(2, emptyMap(), true)
        }
    }

    @Test fun `per caller write burst is bounded refills with monotonic time and does not block reads`() = runBlocking {
        var now = 0L
        val locator = KernelServiceLocator(monotonicNanos = { now }) { PluginState.ACTIVE }
        val backend = Backend()
        locator.scopedTo("variables", isSessionValid = { true }).register(VariableServiceBackend::class, backend)
        val service = checkNotNull(locator.scopedTo("focus", isSessionValid = { true }).find(VariableService::class))
        val action = VariableAction.Add("focus.a", VariableValue.Whole(1))
        repeat(256) { assertTrue(service.dispatch(action) is VariableResult.Success) }
        assertEquals(VariableResult.Busy, service.dispatch(action))
        assertTrue(service.read("focus.a") is VariableResult.Success)
        var effectRan = false
        assertEquals(VariableEffectResult.Finished(VariableBatchResult.Busy), service.runEffect(listOf("focus.a")) {
            effectRan = true
            listOf(action)
        })
        assertTrue(effectRan) // Busy here rejects only the feedback write, not the external work.
        assertEquals(256, backend.writes)
        now += 500_000_000L
        repeat(64) { assertTrue(service.dispatch(action) is VariableResult.Success) }
        assertEquals(VariableResult.Busy, service.dispatch(action))
        assertEquals(320, backend.writes)
    }

    @Test fun `provider aggregate budget bounds many callers without consuming refused caller tokens`() = runBlocking {
        var now = 0L
        val locator = KernelServiceLocator(monotonicNanos = { now }) { PluginState.ACTIVE }
        val backend = Backend()
        locator.scopedTo("variables", isSessionValid = { true }).register(VariableServiceBackend::class, backend)
        val services = (0..4).map { i ->
            checkNotNull(locator.scopedTo("owner$i", isSessionValid = { true }).find(VariableService::class))
        }
        repeat(4) { i ->
            repeat(256) { assertTrue(services[i].dispatch(VariableAction.Add("owner$i.a", VariableValue.Whole(1))) is VariableResult.Success) }
        }
        val fifth = VariableAction.Add("owner4.a", VariableValue.Whole(1))
        assertEquals(VariableResult.Busy, services[4].dispatch(fifth))
        assertEquals(1024, backend.writes)
        now += 1_000_000_000L
        repeat(256) { assertTrue(services[4].dispatch(fifth) is VariableResult.Success) }
        assertEquals(VariableResult.Busy, services[4].dispatch(fifth))
        assertEquals(1280, backend.writes)
    }
}
