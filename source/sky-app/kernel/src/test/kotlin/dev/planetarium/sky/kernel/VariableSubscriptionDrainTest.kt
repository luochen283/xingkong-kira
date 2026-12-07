package dev.planetarium.sky.kernel

import dev.planetarium.sky.pluginapi.PluginState
import dev.planetarium.sky.pluginapi.VariableAction
import dev.planetarium.sky.pluginapi.VariableBatchResult
import dev.planetarium.sky.pluginapi.VariableRecord
import dev.planetarium.sky.pluginapi.VariableResult
import dev.planetarium.sky.pluginapi.VariableService
import dev.planetarium.sky.pluginapi.VariableServiceBackend
import dev.planetarium.sky.pluginapi.VariableValue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.yield
import org.junit.Assert.*
import org.junit.Test

class VariableSubscriptionDrainTest {
    @Test fun `cancelled subscription drains only after backend has actually stopped`() = runBlocking {
        withTimeout(10000) {
            for (stoppedId in listOf("focus", "variables")) {
                val entered = CompletableDeferred<Unit>()
                val finish = CompletableDeferred<Unit>()
                val backend = object : VariableServiceBackend {
                    override suspend fun readFor(callerId: String, key: String) =
                        VariableResult.Success(VariableRecord(callerId, 1, VariableValue.Whole(1), 1), false)
                    override suspend fun dispatchFor(callerId: String, action: VariableAction) = readFor(callerId, action.key)
                    override fun observeSnapshotFor(callerId: String, keys: List<String>): Flow<VariableBatchResult> = flow {
                        withContext(NonCancellable) {
                            entered.complete(Unit)
                            finish.await()
                        }
                    }
                }
                val locator = KernelServiceLocator { PluginState.ACTIVE }
                val provider = locator.scopedTo("variables", isSessionValid = { true })
                val caller = locator.scopedTo("focus", isSessionValid = { true })
                provider.register(VariableServiceBackend::class, backend)
                val service = checkNotNull(caller.find(VariableService::class))
                val observer = launch { service.observeSnapshot(listOf("focus.a")).collect { } }
                entered.await()
                observer.cancel()
                val stop = async { locator.closeVariableSessionsAndDrain(stoppedId) }
                try {
                    withTimeout(5000) {
                        while (service.read("focus.a") != VariableResult.Unavailable) yield()
                    }
                    assertNull("$stoppedId returned before backend collector finished", withTimeoutOrNull(150) { stop.await() })
                } finally {
                    finish.complete(Unit)
                }
                stop.await()
                observer.join()
            }
        }
    }
}
