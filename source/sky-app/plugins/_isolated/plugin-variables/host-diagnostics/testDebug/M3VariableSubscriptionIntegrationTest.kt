package dev.planetarium.sky

import dev.planetarium.sky.kernel.InMemoryTestCapabilityProvider
import dev.planetarium.sky.kernel.PluginCapabilityProvider
import dev.planetarium.sky.kernel.PluginManager
import dev.planetarium.sky.plugin.variables.VariablesPlugin
import dev.planetarium.sky.pluginapi.BackgroundPolicy
import dev.planetarium.sky.pluginapi.Plugin
import dev.planetarium.sky.pluginapi.PluginContext
import dev.planetarium.sky.pluginapi.PluginDatabase
import dev.planetarium.sky.pluginapi.PluginIndexEntry
import dev.planetarium.sky.pluginapi.PluginManifestMeta
import dev.planetarium.sky.pluginapi.PluginRegistry
import dev.planetarium.sky.pluginapi.VariableAction
import dev.planetarium.sky.pluginapi.VariableBatchResult
import dev.planetarium.sky.pluginapi.VariableFailure
import dev.planetarium.sky.pluginapi.VariableResult
import dev.planetarium.sky.pluginapi.VariableService
import dev.planetarium.sky.pluginapi.VariableValue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test

/** Real kernel and provider; transaction persistence is simulated, not SQLCipher. */
class M3VariableSubscriptionIntegrationTest {
    private class Harness {
        val db = DiagnosticMemoryDatabase()
        private val others = InMemoryTestCapabilityProvider()
        private val capability = object : PluginCapabilityProvider by others {
            override fun databaseFor(meta: PluginManifestMeta): PluginDatabase =
                if (meta.id == "variables") db else others.databaseFor(meta)
        }
        private val meta = PluginManifestMeta("focus", "focus", "dev.planetarium.sky.plugin.focus", 1, false, BackgroundPolicy.None, emptySet())
        lateinit var context: PluginContext
        val manager = PluginManager(entries = listOf(
            PluginIndexEntry(VariablesPlugin().manifest) { VariablesPlugin() },
            PluginIndexEntry(meta) {
                object : Plugin {
                    override val manifest = meta
                    override fun register(registry: PluginRegistry) = Unit
                    override suspend fun activate(context: PluginContext) { this@Harness.context = context }
                    override suspend fun deactivate() = Unit
                }
            },
        ), capabilityProvider = capability)
        suspend fun start(): VariableService {
            manager.bootstrap()
            check(manager.activatePlugin("focus"))
            return checkNotNull(context.services.findVariableService())
        }
    }

    @Test fun `subscription callback can dispatch later state without deadlock`() = runBlocking {
        withTimeout(10000) {
            val h = Harness()
            val service = h.start()
            assertTrue(service.dispatch(VariableAction.Register("focus.a", VariableValue.Whole(0))) is VariableResult.Success)
            val seen = Channel<VariableValue>(Channel.UNLIMITED)
            val callbackResult = CompletableDeferred<VariableResult>()
            val job = launch {
                service.observeSnapshot(listOf("focus.a")).collect { result ->
                    val value = (result as VariableBatchResult.Success).records.getValue("focus.a").value
                    seen.send(value)
                    if (value == VariableValue.Whole(0)) {
                        callbackResult.complete(service.dispatch(VariableAction.Add("focus.a", VariableValue.Whole(1))))
                    }
                }
            }
            assertEquals(VariableValue.Whole(0), seen.receive())
            assertTrue(callbackResult.await() is VariableResult.Success)
            assertEquals(VariableValue.Whole(1), seen.receive())
            job.cancelAndJoin()
            assertTrue(h.manager.deactivatePlugin("variables"))
            assertTrue(h.manager.deactivatePlugin("focus"))
        }
    }

    @Test fun `slow subscriber does not block commits and stops without draining consumer callback`() = runBlocking {
        withTimeout(10000) {
            val h = Harness()
            val service = h.start()
            service.dispatch(VariableAction.Register("focus.a", VariableValue.Whole(0)))
            val entered = CompletableDeferred<Unit>()
            val proceed = CompletableDeferred<Unit>()
            val seen = Channel<VariableValue>(Channel.UNLIMITED)
            val job = launch {
                service.observeSnapshot(listOf("focus.a")).collect { result ->
                    val value = (result as VariableBatchResult.Success).records.getValue("focus.a").value
                    seen.send(value)
                    if (value == VariableValue.Whole(0)) {
                        entered.complete(Unit)
                        proceed.await()
                    }
                }
            }
            entered.await()
            repeat(20) { assertTrue(service.dispatch(VariableAction.Add("focus.a", VariableValue.Whole(1))) is VariableResult.Success) }
            // Stopping does not wait for already-delivered consumer code, but does cancel provider collection.
            assertTrue(h.manager.deactivatePlugin("variables"))
            assertEquals(VariableResult.Unavailable, service.read("focus.a"))
            proceed.complete(Unit)
            job.join()
            assertEquals(VariableValue.Whole(0), seen.receive())
            // Conflation may leave an already-buffered committed value; no reliable per-event promise.
            job.cancelAndJoin()
            assertTrue(h.manager.deactivatePlugin("focus"))
        }
    }

    @Test fun `conflated slow subscriber eventually sees the coherent latest batch`() = runBlocking {
        withTimeout(10000) {
            val h = Harness()
            val service = h.start()
            service.dispatchBatch(listOf(
                VariableAction.Register("focus.a", VariableValue.Whole(0)),
                VariableAction.Register("focus.b", VariableValue.Whole(0)),
            ))
            val entered = CompletableDeferred<Unit>()
            val proceed = CompletableDeferred<Unit>()
            val seen = Channel<VariableBatchResult.Success>(Channel.UNLIMITED)
            val job = launch {
                service.observeSnapshot(listOf("focus.a", "focus.b")).collect { result ->
                    val snapshot = result as VariableBatchResult.Success
                    seen.send(snapshot)
                    if (snapshot.records.getValue("focus.a").value == VariableValue.Whole(0)) {
                        entered.complete(Unit)
                        proceed.await()
                    }
                }
            }
            entered.await()
            repeat(100) {
                assertTrue(service.dispatchBatch(listOf(
                    VariableAction.Add("focus.a", VariableValue.Whole(1)),
                    VariableAction.Add("focus.b", VariableValue.Whole(1)),
                )) is VariableBatchResult.Success)
            }
            proceed.complete(Unit)
            var last: VariableValue
            do {
                val snapshot = seen.receive()
                last = snapshot.records.getValue("focus.a").value
                assertEquals(last, snapshot.records.getValue("focus.b").value)
            } while (last != VariableValue.Whole(100))
            job.cancelAndJoin()
            assertTrue(h.manager.deactivatePlugin("variables"))
            assertTrue(h.manager.deactivatePlugin("focus"))
        }
    }

    @Test fun `consumer may stop its own session inside a callback`() = runBlocking {
        withTimeout(10000) {
            val h = Harness()
            val service = h.start()
            service.dispatch(VariableAction.Register("focus.a", VariableValue.Whole(0)))
            val result = CompletableDeferred<Boolean>()
            val job = launch {
                service.observeSnapshot(listOf("focus.a")).collect {
                    result.complete(h.manager.deactivatePlugin("focus"))
                }
            }
            assertTrue(result.await())
            job.join()
            assertEquals(VariableResult.Unavailable, service.read("focus.a"))
            assertTrue(h.manager.deactivatePlugin("variables"))
        }
    }

    @Test fun `failed storage ends live subscription as unavailable`() = runBlocking {
        withTimeout(10000) {
            val h = Harness()
            val service = h.start()
            service.dispatch(VariableAction.Register("focus.a", VariableValue.Whole(0)))
            val seen = Channel<VariableBatchResult>(Channel.UNLIMITED)
            val job = launch { service.observeSnapshot(listOf("focus.a")).collect { seen.send(it) } }
            assertTrue(seen.receive() is VariableBatchResult.Success)
            h.db.fail = true
            assertEquals(VariableResult.Unavailable, service.dispatch(VariableAction.Add("focus.a", VariableValue.Whole(1))))
            assertEquals(VariableBatchResult.Unavailable, seen.receive())
            job.join()
            assertEquals(VariableResult.Unavailable, service.read("focus.a"))
            h.db.fail = false
            assertTrue(h.manager.deactivatePlugin("variables"))
            assertTrue(h.manager.deactivatePlugin("focus"))
        }
    }

    @Test fun `gateway validates scope and bounds live subscriptions`() = runBlocking {
        withTimeout(20000) {
            val h = Harness()
            val service = h.start()
            service.dispatch(VariableAction.Register("focus.a", VariableValue.Whole(0)))
            assertEquals(VariableBatchResult.Rejected(VariableFailure.FORBIDDEN, 0), service.observeSnapshot(listOf("other.a")).first())
            assertEquals(VariableBatchResult.Rejected(VariableFailure.INVALID_BATCH), service.observeSnapshot(emptyList()).first())
            val ready = Channel<Unit>(Channel.UNLIMITED)
            val jobs = (1..64).map {
                launch { service.observeSnapshot(listOf("focus.a")).collect { ready.send(Unit) } }
            }
            repeat(64) { ready.receive() }
            assertEquals(VariableBatchResult.Busy, service.observeSnapshot(listOf("focus.a")).first())
            jobs.first().cancelAndJoin()
            assertTrue(service.observeSnapshot(listOf("focus.a")).first() is VariableBatchResult.Success)
            jobs.drop(1).forEach { it.cancelAndJoin() }
            assertTrue(h.manager.deactivatePlugin("variables"))
            assertEquals(VariableBatchResult.Unavailable, service.observeSnapshot(listOf("focus.a")).first())
            assertTrue(h.manager.deactivatePlugin("focus"))
        }
    }
}
