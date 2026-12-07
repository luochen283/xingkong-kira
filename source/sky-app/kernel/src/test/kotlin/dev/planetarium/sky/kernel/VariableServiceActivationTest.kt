package dev.planetarium.sky.kernel

import dev.planetarium.sky.pluginapi.BackgroundPolicy
import dev.planetarium.sky.pluginapi.Plugin
import dev.planetarium.sky.pluginapi.PluginContext
import dev.planetarium.sky.pluginapi.PluginIndexEntry
import dev.planetarium.sky.pluginapi.PluginManifestMeta
import dev.planetarium.sky.pluginapi.PluginRegistry
import dev.planetarium.sky.pluginapi.VariableAction
import dev.planetarium.sky.pluginapi.VariableRecord
import dev.planetarium.sky.pluginapi.VariableResult
import dev.planetarium.sky.pluginapi.VariableService
import dev.planetarium.sky.pluginapi.VariableServiceBackend
import dev.planetarium.sky.pluginapi.VariableValue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger

class VariableServiceActivationTest {
    private fun meta(id: String) = PluginManifestMeta(id, id, "dev.planetarium.sky.plugin.$id", 1, false, BackgroundPolicy.None, emptySet())
    private class Backend : VariableServiceBackend {
        override suspend fun readFor(callerId: String, key: String) =
            VariableResult.Success(VariableRecord(callerId, 1, VariableValue.Whole(3), 1), false)
        override suspend fun dispatchFor(callerId: String, action: VariableAction) = readFor(callerId, action.key)
    }
    private fun provider(activationCount: AtomicInteger, beforeRegister: suspend (PluginContext) -> Unit = {}): PluginIndexEntry =
        PluginIndexEntry(meta("variables")) {
            object : Plugin {
                override val manifest = meta("variables")
                override fun register(registry: PluginRegistry) = Unit
                override suspend fun activate(context: PluginContext) {
                    activationCount.incrementAndGet()
                    beforeRegister(context)
                    context.services.register(VariableServiceBackend::class, Backend())
                }
                override suspend fun deactivate() = Unit
            }
        }

    @Test fun `caller activation wakes headless provider and obsolete proxy stays revoked`() = runTest {
        val count = AtomicInteger()
        var context: PluginContext? = null
        val caller = PluginIndexEntry(meta("focus")) {
            object : Plugin {
                override val manifest = meta("focus")
                override fun register(registry: PluginRegistry) = Unit
                override suspend fun activate(ctx: PluginContext) { context = ctx }
                override suspend fun deactivate() = Unit
            }
        }
        val manager = PluginManager(entries = listOf(provider(count), caller))
        manager.bootstrap()
        assertTrue(manager.activatePlugin("focus"))
        assertNull(context!!.services.find(VariableService::class))
        val old = context!!.services.findVariableService()!!
        assertEquals(1, count.get())
        assertTrue(old.read("focus.count") is VariableResult.Success)
        assertTrue(manager.deactivatePlugin("variables"))
        assertEquals(VariableResult.Unavailable, old.read("focus.count"))
        val refreshed = context!!.services.findVariableService()!!
        assertEquals(2, count.get())
        assertTrue(refreshed.read("focus.count") is VariableResult.Success)
        assertTrue(manager.deactivatePlugin("focus"))
        assertNull(context!!.services.findVariableService())
        assertEquals(VariableResult.Unavailable, refreshed.read("focus.count"))
    }

    @Test fun `caller can acquire service during its own activation`() = runTest {
        val count = AtomicInteger()
        var client: VariableService? = null
        val caller = PluginIndexEntry(meta("focus")) {
            object : Plugin {
                override val manifest = meta("focus")
                override fun register(registry: PluginRegistry) = Unit
                override suspend fun activate(context: PluginContext) { client = context.services.findVariableService() }
                override suspend fun deactivate() = Unit
            }
        }
        val manager = PluginManager(entries = listOf(provider(count), caller))
        manager.bootstrap()
        assertTrue(manager.activatePlugin("focus"))
        assertTrue(client!!.read("focus.count") is VariableResult.Success)
        assertEquals(1, count.get())
    }

    @Test fun `disabled provider is not woken or silently enabled`() = runTest {
        val count = AtomicInteger()
        var callerContext: PluginContext? = null
        val caller = PluginIndexEntry(meta("focus")) {
            object : Plugin {
                override val manifest = meta("focus")
                override fun register(registry: PluginRegistry) = Unit
                override suspend fun activate(context: PluginContext) { callerContext = context }
                override suspend fun deactivate() = Unit
            }
        }
        val manager = PluginManager(entries = listOf(provider(count), caller), initialDisabledIds = setOf("variables"))
        manager.bootstrap()
        assertTrue(manager.activatePlugin("focus"))
        assertNull(callerContext!!.services.findVariableService())
        assertEquals(0, count.get())
    }

    @Test fun `caller stopped during provider activation receives no service`() = runTest {
        val entered = CompletableDeferred<Unit>()
        val proceed = CompletableDeferred<Unit>()
        var callerContext: PluginContext? = null
        val caller = PluginIndexEntry(meta("focus")) {
            object : Plugin {
                override val manifest = meta("focus")
                override fun register(registry: PluginRegistry) = Unit
                override suspend fun activate(context: PluginContext) { callerContext = context }
                override suspend fun deactivate() = Unit
            }
        }
        val manager = PluginManager(entries = listOf(provider(AtomicInteger()) {
            entered.complete(Unit)
            proceed.await()
        }, caller))
        manager.bootstrap()
        assertTrue(manager.activatePlugin("focus"))
        val waiting = async { callerContext!!.services.findVariableService() }
        entered.await()
        assertTrue(manager.deactivatePlugin("focus"))
        proceed.complete(Unit)
        assertNull(waiting.await())
    }

    @Test fun `cancelled caller wait does not cancel or quarantine initializing provider`() = runTest {
        val count = AtomicInteger()
        val entered = CompletableDeferred<Unit>()
        val proceed = CompletableDeferred<Unit>()
        var callerContext: PluginContext? = null
        val caller = PluginIndexEntry(meta("focus")) {
            object : Plugin {
                override val manifest = meta("focus")
                override fun register(registry: PluginRegistry) = Unit
                override suspend fun activate(context: PluginContext) { callerContext = context }
                override suspend fun deactivate() = Unit
            }
        }
        val manager = PluginManager(entries = listOf(provider(count) {
            entered.complete(Unit)
            proceed.await()
        }, caller))
        manager.bootstrap()
        assertTrue(manager.activatePlugin("focus"))
        val cancelled = async { callerContext!!.services.findVariableService() }
        entered.await()
        cancelled.cancelAndJoin()
        proceed.complete(Unit)
        val service = callerContext!!.services.findVariableService()
        assertNotNull(service)
        assertTrue(service!!.read("focus.count") is VariableResult.Success)
        assertEquals(1, count.get())
    }

    @Test fun `concurrent lookups share activation and provider cannot await itself`() = runTest {
        val count = AtomicInteger()
        val entered = CompletableDeferred<Unit>()
        val proceed = CompletableDeferred<Unit>()
        var selfLookup: VariableService? = null
        var callerContext: PluginContext? = null
        val caller = PluginIndexEntry(meta("focus")) {
            object : Plugin {
                override val manifest = meta("focus")
                override fun register(registry: PluginRegistry) = Unit
                override suspend fun activate(context: PluginContext) { callerContext = context }
                override suspend fun deactivate() = Unit
            }
        }
        val manager = PluginManager(entries = listOf(provider(count) {
            selfLookup = it.services.findVariableService()
            entered.complete(Unit)
            proceed.await()
        }, caller))
        manager.bootstrap()
        assertTrue(manager.activatePlugin("focus"))
        val calls = (1..8).map { async { callerContext!!.services.findVariableService() } }
        entered.await()
        proceed.complete(Unit)
        assertTrue(calls.awaitAll().all { it != null })
        assertNull(selfLookup)
        assertEquals(1, count.get())
    }
}
