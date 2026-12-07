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
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.yield
import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger

class VariableEffectDrainTest {
    @Test fun `session shutdown waits for a noncooperative effect and never submits its output`() = runBlocking {
        withTimeout(10000) {
            for (stoppedId in listOf("focus", "variables")) {
                val entered = CompletableDeferred<Unit>()
                val finish = CompletableDeferred<Unit>()
                val commits = AtomicInteger()
                val backend = object : VariableServiceBackend {
                    override suspend fun readFor(callerId: String, key: String) =
                        VariableResult.Success(VariableRecord(callerId, 1, VariableValue.Whole(1), 1), false)
                    override suspend fun dispatchFor(callerId: String, action: VariableAction) = readFor(callerId, action.key)
                    override suspend fun readSnapshotFor(callerId: String, keys: List<String>): VariableBatchResult =
                        VariableBatchResult.Success(1, mapOf("focus.a" to VariableRecord(callerId, 1, VariableValue.Whole(1), 1)), false)
                    override suspend fun dispatchBatchFor(callerId: String, actions: List<VariableAction>, expectedSnapshotRevision: Long?): VariableBatchResult {
                        commits.incrementAndGet()
                        return VariableBatchResult.Unavailable
                    }
                }
                val locator = KernelServiceLocator { PluginState.ACTIVE }
                val provider = locator.scopedTo("variables", isSessionValid = { true })
                val caller = locator.scopedTo("focus", isSessionValid = { true })
                provider.register(VariableServiceBackend::class, backend)
                val service = checkNotNull(caller.find(VariableService::class))
                val effect = async {
                    service.runEffect(listOf("focus.a")) {
                        withContext(NonCancellable) { entered.complete(Unit); finish.await() }
                        listOf(VariableAction.Set("focus.a", VariableValue.Whole(2)))
                    }
                }
                entered.await()
                val stop = async { locator.closeVariableSessionsAndDrain(stoppedId) }
                try {
                    withTimeout(5000) { while (service.read("focus.a") != VariableResult.Unavailable) yield() }
                    assertNull("$stoppedId released the provider before effect finished", withTimeoutOrNull(150) { stop.await() })
                    assertEquals(0, commits.get())
                } finally { finish.complete(Unit) }
                stop.await()
                assertEquals(VariableEffectResult.Stopped, effect.await())
                assertEquals(0, commits.get())
            }
        }
    }
}
