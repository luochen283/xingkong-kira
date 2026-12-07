package dev.planetarium.sky.kernel

import dev.planetarium.sky.pluginapi.BackgroundPolicy
import dev.planetarium.sky.pluginapi.Plugin
import dev.planetarium.sky.pluginapi.PluginContext
import dev.planetarium.sky.pluginapi.PluginIndexEntry
import dev.planetarium.sky.pluginapi.PluginManifestMeta
import dev.planetarium.sky.pluginapi.PluginRegistry
import dev.planetarium.sky.pluginapi.PluginState
import dev.planetarium.sky.pluginapi.VariableAction
import dev.planetarium.sky.pluginapi.VariableRecord
import dev.planetarium.sky.pluginapi.VariableResult
import dev.planetarium.sky.pluginapi.VariableService
import dev.planetarium.sky.pluginapi.VariableServiceBackend
import dev.planetarium.sky.pluginapi.VariableValue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

@OptIn(ExperimentalCoroutinesApi::class)
class VariableSessionDrainTest {
    private fun meta(id: String) = PluginManifestMeta(id, id, "dev.planetarium.sky.plugin.$id", 1, false, BackgroundPolicy.None, emptySet())

    @Test fun `stopping caller or provider closes admissions and waits for in flight call`() = runTest {
        for (stoppedId in listOf("focus", "variables")) {
            val started = CompletableDeferred<Unit>()
            val finish = CompletableDeferred<Unit>()
            val backend = object : VariableServiceBackend {
                override suspend fun readFor(callerId: String, key: String): VariableResult {
                    started.complete(Unit)
                    finish.await()
                    return VariableResult.Success(VariableRecord(callerId, 1, VariableValue.Whole(7), 1), false)
                }
                override suspend fun dispatchFor(callerId: String, action: VariableAction) = readFor(callerId, action.key)
            }
            var deactivated = false
            var client: VariableService? = null
            val provider = PluginIndexEntry(meta("variables")) {
                object : Plugin {
                    override val manifest = meta("variables")
                    override fun register(registry: PluginRegistry) = Unit
                    override suspend fun activate(context: PluginContext) = context.services.register(VariableServiceBackend::class, backend)
                    override suspend fun deactivate() { if (stoppedId == "variables") deactivated = true }
                }
            }
            val caller = PluginIndexEntry(meta("focus")) {
                object : Plugin {
                    override val manifest = meta("focus")
                    override fun register(registry: PluginRegistry) = Unit
                    override suspend fun activate(context: PluginContext) { client = context.services.find(VariableService::class) }
                    override suspend fun deactivate() { if (stoppedId == "focus") deactivated = true }
                }
            }
            val manager = PluginManager(entries = listOf(provider, caller), pluginDispatcher = StandardTestDispatcher(testScheduler))
            manager.bootstrap()
            assertTrue(manager.activatePlugin("variables"))
            assertTrue(manager.activatePlugin("focus"))
            val old = client!!
            val inFlight = async { old.read("focus.count") }
            started.await()
            val stop = async { manager.deactivatePlugin(stoppedId) }
            runCurrent()
            assertFalse("$stoppedId must not stop before admitted call finishes", stop.isCompleted)
            assertFalse(deactivated)
            assertEquals(VariableResult.Unavailable, old.read("focus.count"))
            finish.complete(Unit)
            assertTrue(inFlight.await() is VariableResult.Success)
            assertTrue(stop.await())
            assertTrue(deactivated)
            assertEquals(VariableResult.Unavailable, old.read("focus.count"))
        }
    }

    @Test fun `disable quarantine data lock and uninstall drain in flight provider calls`() = runTest {
        for ((mode, expected) in listOf(
            "disable" to PluginState.DISABLED,
            "quarantine" to PluginState.QUARANTINED,
            "lock" to PluginState.DATA_LOCKED,
            "uninstall" to PluginState.UNINSTALLED,
        )) {
            val started = CompletableDeferred<Unit>()
            val finish = CompletableDeferred<Unit>()
            val backend = object : VariableServiceBackend {
                override suspend fun readFor(callerId: String, key: String): VariableResult {
                    started.complete(Unit)
                    finish.await()
                    return VariableResult.Unavailable
                }
                override suspend fun dispatchFor(callerId: String, action: VariableAction) = readFor(callerId, action.key)
            }
            var client: VariableService? = null
            var providerDeactivated = false
            val provider = PluginIndexEntry(meta("variables")) {
                object : Plugin {
                    override val manifest = meta("variables")
                    override fun register(registry: PluginRegistry) = Unit
                    override suspend fun activate(context: PluginContext) = context.services.register(VariableServiceBackend::class, backend)
                    override suspend fun deactivate() { providerDeactivated = true }
                }
            }
            val caller = PluginIndexEntry(meta("focus")) {
                object : Plugin {
                    override val manifest = meta("focus")
                    override fun register(registry: PluginRegistry) = Unit
                    override suspend fun activate(context: PluginContext) { client = context.services.find(VariableService::class) }
                    override suspend fun deactivate() = Unit
                }
            }
            val manager = PluginManager(entries = listOf(provider, caller), pluginDispatcher = StandardTestDispatcher(testScheduler))
            manager.bootstrap()
            assertTrue(manager.activatePlugin("variables"))
            assertTrue(manager.activatePlugin("focus"))
            val old = client!!
            val call = async { old.read("focus.count") }
            started.await()
            val stop = async {
                when (mode) {
                    "disable" -> manager.setPluginEnabled("variables", false)
                    "quarantine" -> manager.quarantinePlugin("variables", "test")
                    "lock" -> manager.lockPluginData("variables", "test")
                    "uninstall" -> manager.uninstallPlugin("variables", wipeData = false)
                }
            }
            runCurrent()
            assertFalse("$mode must wait for admitted calls", stop.isCompleted)
            assertFalse(providerDeactivated)
            assertEquals(VariableResult.Unavailable, old.read("focus.count"))
            finish.complete(Unit)
            call.await()
            stop.await()
            assertTrue(providerDeactivated)
            assertEquals(expected, manager.getState("variables"))
        }
    }

    @Test fun `slow stop returns pending keeps writer isolated and applies queued quarantine`() = runTest {
        val started = CompletableDeferred<Unit>()
        val finish = CompletableDeferred<Unit>()
        val backend = object : VariableServiceBackend {
            override suspend fun readFor(callerId: String, key: String): VariableResult {
                started.complete(Unit)
                withContext(NonCancellable) { finish.await() }
                return VariableResult.Unavailable
            }
            override suspend fun dispatchFor(callerId: String, action: VariableAction) = readFor(callerId, action.key)
        }
        var client: VariableService? = null
        var activations = 0
        val provider = PluginIndexEntry(meta("variables")) {
            object : Plugin {
                override val manifest = meta("variables")
                override fun register(registry: PluginRegistry) = Unit
                override suspend fun activate(context: PluginContext) {
                    activations++
                    context.services.register(VariableServiceBackend::class, backend)
                }
                override suspend fun deactivate() = Unit
            }
        }
        val caller = PluginIndexEntry(meta("focus")) {
            object : Plugin {
                override val manifest = meta("focus")
                override fun register(registry: PluginRegistry) = Unit
                override suspend fun activate(context: PluginContext) { client = context.services.find(VariableService::class) }
                override suspend fun deactivate() = Unit
            }
        }
        var persistedQuarantine = emptySet<String>()
        val manager = PluginManager(
            entries = listOf(provider, caller),
            stopWaitTimeoutMs = 50,
            pluginDispatcher = StandardTestDispatcher(testScheduler),
            onControlStateChanged = { _, quarantined -> persistedQuarantine = quarantined },
        )
        manager.bootstrap()
        assertTrue(manager.activatePlugin("variables"))
        manager.setPluginEnabled("variables", true)
        assertTrue(manager.activatePlugin("variables"))
        assertEquals(1, activations)
        assertTrue(manager.activatePlugin("focus"))
        val old = client!!
        val call = async { old.read("focus.count") }
        started.await()
        val stop = async { manager.deactivatePlugin("variables") }
        runCurrent()
        advanceTimeBy(51)
        runCurrent()
        assertFalse(stop.await())
        assertTrue(manager.snapshots.value.single { it.meta.id == "variables" }.isStopping)
        assertEquals(VariableResult.Unavailable, old.read("focus.count"))
        assertFalse(manager.activatePlugin("variables"))
        manager.setPluginEnabled("variables", true)
        assertFalse(manager.reinstallPlugin("variables"))
        assertEquals(1, activations)
        assertEquals(null, manager.getContextIfActive("variables"))
        call.cancel()
        runCurrent()
        assertTrue(manager.snapshots.value.single { it.meta.id == "variables" }.isStopping)
        val quarantine = async { manager.quarantinePlugin("variables", "test") }
        runCurrent()
        assertTrue("quarantine intent must be persisted before the stuck call ends", "variables" in persistedQuarantine)
        advanceTimeBy(51)
        runCurrent()
        quarantine.await()
        assertTrue(manager.snapshots.value.single { it.meta.id == "variables" }.isStopping)
        finish.complete(Unit)
        call.join()
        runCurrent()
        assertFalse(manager.snapshots.value.single { it.meta.id == "variables" }.isStopping)
        assertEquals(PluginState.QUARANTINED, manager.getState("variables"))
        assertFalse(manager.activatePlugin("variables"))
        assertEquals(1, activations)
    }

    @Test fun `cancelling stop request does not leave closed session marked active`() = runTest {
        val started = CompletableDeferred<Unit>()
        val finish = CompletableDeferred<Unit>()
        val backend = object : VariableServiceBackend {
            override suspend fun readFor(callerId: String, key: String): VariableResult {
                started.complete(Unit)
                finish.await()
                return VariableResult.Unavailable
            }
            override suspend fun dispatchFor(callerId: String, action: VariableAction) = readFor(callerId, action.key)
        }
        var client: VariableService? = null
        val provider = PluginIndexEntry(meta("variables")) {
            object : Plugin {
                override val manifest = meta("variables")
                override fun register(registry: PluginRegistry) = Unit
                override suspend fun activate(context: PluginContext) = context.services.register(VariableServiceBackend::class, backend)
                override suspend fun deactivate() = Unit
            }
        }
        val caller = PluginIndexEntry(meta("focus")) {
            object : Plugin {
                override val manifest = meta("focus")
                override fun register(registry: PluginRegistry) = Unit
                override suspend fun activate(context: PluginContext) { client = context.services.find(VariableService::class) }
                override suspend fun deactivate() = Unit
            }
        }
        val manager = PluginManager(entries = listOf(provider, caller), pluginDispatcher = StandardTestDispatcher(testScheduler))
        manager.bootstrap()
        assertTrue(manager.activatePlugin("variables"))
        assertTrue(manager.activatePlugin("focus"))
        val activeCall = async { client!!.read("focus.count") }
        started.await()
        val stop = launch { manager.deactivatePlugin("variables") }
        runCurrent()
        stop.cancel()
        finish.complete(Unit)
        activeCall.await()
        stop.join()
        runCurrent() // the detached kernel stop continues after its caller is cancelled
        assertEquals(PluginState.INACTIVE, manager.getState("variables"))
        assertTrue(manager.activatePlugin("variables"))
    }

    @Test fun `cancelled admitted call releases lease and allows stop`() = runTest {
        val states = mapOf("variables" to PluginState.ACTIVE, "focus" to PluginState.ACTIVE)
        val locator = KernelServiceLocator { states[it] }
        val started = CompletableDeferred<Unit>()
        val never = CompletableDeferred<Unit>()
        val provider = locator.scopedTo("variables") { true }
        provider.register(VariableServiceBackend::class, object : VariableServiceBackend {
            override suspend fun readFor(callerId: String, key: String): VariableResult {
                started.complete(Unit)
                never.await()
                return VariableResult.Unavailable
            }
            override suspend fun dispatchFor(callerId: String, action: VariableAction) = readFor(callerId, action.key)
        })
        val client = locator.scopedTo("focus") { true }.find(VariableService::class)!!
        val call = launch { client.read("focus.count") }
        started.await()
        val stop = async { locator.closeVariableSessionsAndDrain("variables") }
        runCurrent()
        assertFalse(stop.isCompleted)
        call.cancelAndJoin()
        stop.await()
        assertEquals(VariableResult.Unavailable, client.read("focus.count"))
    }

    @Test fun `bounded admission rejects excess calls and backend cannot be replaced while busy`() = runTest {
        val states = mapOf("variables" to PluginState.ACTIVE, "focus" to PluginState.ACTIVE)
        val locator = KernelServiceLocator { states[it] }
        val finish = CompletableDeferred<Unit>()
        val provider = locator.scopedTo("variables") { true }
        provider.register(VariableServiceBackend::class, object : VariableServiceBackend {
            override suspend fun readFor(callerId: String, key: String): VariableResult {
                finish.await()
                return VariableResult.Unavailable
            }
            override suspend fun dispatchFor(callerId: String, action: VariableAction) = readFor(callerId, action.key)
        })
        val client = locator.scopedTo("focus") { true }.find(VariableService::class)!!
        val active = (1..64).map { async { client.read("focus.count") } }
        runCurrent()
        assertEquals(VariableResult.Busy, client.read("focus.count"))
        try {
            provider.unregister(VariableServiceBackend::class)
            throw AssertionError("backend removal with in-flight calls must fail")
        } catch (_: IllegalStateException) { }
        finish.complete(Unit)
        active.awaitAll()
        provider.unregister(VariableServiceBackend::class)
        assertEquals(VariableResult.Unavailable, client.read("focus.count"))
    }

    @Test fun `parallel callers cannot enter backend after drain completes`() = runTest {
        repeat(20) {
            val states = mapOf("variables" to PluginState.ACTIVE, "focus" to PluginState.ACTIVE)
            val locator = KernelServiceLocator { states[it] }
            val closed = AtomicBoolean(false)
            val enteredAfterClose = AtomicInteger(0)
            val firstCall = CompletableDeferred<Unit>()
            locator.scopedTo("variables") { true }.register(VariableServiceBackend::class, object : VariableServiceBackend {
                override suspend fun readFor(callerId: String, key: String): VariableResult {
                    if (closed.get()) enteredAfterClose.incrementAndGet()
                    firstCall.complete(Unit)
                    return VariableResult.Unavailable
                }
                override suspend fun dispatchFor(callerId: String, action: VariableAction) = readFor(callerId, action.key)
            })
            val client = locator.scopedTo("focus") { true }.find(VariableService::class)!!
            val workers = (1..8).map { async(Dispatchers.Default) { repeat(100) { client.read("focus.count") } } }
            firstCall.await()
            val closing = async(Dispatchers.Default) {
                locator.closeVariableSessionsAndDrain("variables")
                closed.set(true)
            }
            workers.awaitAll()
            closing.await()
            assertEquals(0, enteredAfterClose.get())
            assertEquals(VariableResult.Unavailable, client.read("focus.count"))
        }
    }

    @Test fun `backend exception releases lease and stopping from invocation is rejected`() = runTest {
        val states = mapOf("variables" to PluginState.ACTIVE, "focus" to PluginState.ACTIVE)
        val locator = KernelServiceLocator { states[it] }
        val provider = locator.scopedTo("variables") { true }
        provider.register(VariableServiceBackend::class, object : VariableServiceBackend {
            override suspend fun readFor(callerId: String, key: String): VariableResult {
                try {
                    locator.closeVariableSessionsAndDrain("variables")
                    throw AssertionError("self stop must not block inside its own lease")
                } catch (_: IllegalStateException) { }
                error("injected backend failure")
            }
            override suspend fun dispatchFor(callerId: String, action: VariableAction) = readFor(callerId, action.key)
        })
        val client = locator.scopedTo("focus") { true }.find(VariableService::class)!!
        try {
            client.read("focus.count")
            throw AssertionError("backend error must propagate")
        } catch (failure: IllegalStateException) {
            assertEquals("injected backend failure", failure.message)
        }
        locator.closeVariableSessionsAndDrain("variables")
        assertEquals(VariableResult.Unavailable, client.read("focus.count"))
    }

    @Test fun `recursive gateway invocation is rejected without deadlock`() = runTest {
        val states = mapOf("variables" to PluginState.ACTIVE, "focus" to PluginState.ACTIVE)
        val locator = KernelServiceLocator { states[it] }
        lateinit var client: VariableService
        val provider = locator.scopedTo("variables") { true }
        provider.register(VariableServiceBackend::class, object : VariableServiceBackend {
            override suspend fun readFor(callerId: String, key: String): VariableResult = client.read(key)
            override suspend fun dispatchFor(callerId: String, action: VariableAction) = readFor(callerId, action.key)
        })
        client = locator.scopedTo("focus") { true }.find(VariableService::class)!!
        assertEquals(VariableResult.Reentrant, client.read("focus.count"))
        locator.closeVariableSessionsAndDrain("variables")
    }
}
