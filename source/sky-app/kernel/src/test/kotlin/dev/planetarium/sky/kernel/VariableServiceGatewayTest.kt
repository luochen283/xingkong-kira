package dev.planetarium.sky.kernel

import dev.planetarium.sky.pluginapi.BackgroundPolicy
import dev.planetarium.sky.pluginapi.Plugin
import dev.planetarium.sky.pluginapi.PluginContext
import dev.planetarium.sky.pluginapi.PluginIndexEntry
import dev.planetarium.sky.pluginapi.PluginManifestMeta
import dev.planetarium.sky.pluginapi.PluginRegistry
import dev.planetarium.sky.pluginapi.PluginState
import dev.planetarium.sky.pluginapi.VariableAction
import dev.planetarium.sky.pluginapi.VariableFailure
import dev.planetarium.sky.pluginapi.VariableRecord
import dev.planetarium.sky.pluginapi.VariableResult
import dev.planetarium.sky.pluginapi.VariableService
import dev.planetarium.sky.pluginapi.VariableServiceBackend
import dev.planetarium.sky.pluginapi.VariableValue
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VariableServiceGatewayTest {
    private class Backend : VariableServiceBackend {
        var lastCaller: String? = null
        var calls = 0
        override suspend fun readFor(callerId: String, key: String): VariableResult {
            lastCaller = callerId
            calls++
            return VariableResult.Success(VariableRecord(callerId, 1, VariableValue.Whole(4), 1), false)
        }
        override suspend fun dispatchFor(callerId: String, action: VariableAction): VariableResult = readFor(callerId, action.key)
    }

    @Test fun `host binds caller and forbids cross namespace access`() = runTest {
        val states = mutableMapOf("variables" to PluginState.ACTIVE, "focus" to PluginState.ACTIVE)
        val locator = KernelServiceLocator { states[it] }
        val backend = Backend()
        locator.scopedTo("variables") { true }.register(VariableServiceBackend::class, backend)
        assertNull(locator.scopedTo("focus").find(VariableService::class))
        val caller = locator.scopedTo("focus") { true }.find(VariableService::class)!!
        assertTrue(caller.read("focus.count") is VariableResult.Success)
        assertEquals("focus", backend.lastCaller)
        assertEquals(VariableResult.Rejected(VariableFailure.FORBIDDEN), caller.read("other.count"))
        assertEquals(VariableResult.Rejected(VariableFailure.FORBIDDEN), caller.dispatch(VariableAction.Register("other.count", VariableValue.Whole(1))))
        assertEquals(1, backend.calls)
        assertNull(locator.scopedTo("focus") { true }.find(VariableServiceBackend::class))
        assertNull(locator.find(VariableServiceBackend::class))
        assertNull(locator.find(VariableService::class))
    }

    @Test fun `only designated provider may register and duplicates cannot replace it`() = runTest {
        val states = mutableMapOf("variables" to PluginState.ACTIVE, "focus" to PluginState.ACTIVE)
        val locator = KernelServiceLocator { states[it] }
        val backend = Backend()
        try {
            locator.scopedTo("variables").register(VariableServiceBackend::class, Backend())
            throw AssertionError("unbound session registration succeeded")
        } catch (_: IllegalStateException) { }
        try {
            locator.scopedTo("focus") { true }.register(VariableServiceBackend::class, Backend())
            throw AssertionError("unauthorized registration succeeded")
        } catch (_: IllegalStateException) { }
        locator.scopedTo("variables") { true }.register(VariableServiceBackend::class, backend)
        try {
            locator.scopedTo("variables") { true }.register(VariableServiceBackend::class, Backend())
            throw AssertionError("duplicate registration succeeded")
        } catch (_: IllegalStateException) { }
        locator.scopedTo("focus") { true }.unregister(VariableServiceBackend::class)
        assertTrue(locator.scopedTo("focus") { true }.find(VariableService::class)!!.read("focus.count") is VariableResult.Success)
        assertEquals(1, backend.calls)
    }

    @Test fun `plugin manager binds proxy to actual session across deactivate and reactivation`() = runTest {
        fun meta(id: String) = PluginManifestMeta(id, id, "dev.planetarium.sky.plugin.$id", 1, false, BackgroundPolicy.None, emptySet())
        val backend = Backend()
        val variableEntry = PluginIndexEntry(meta("variables")) {
            object : Plugin {
                override val manifest = meta("variables")
                override fun register(registry: PluginRegistry) = Unit
                override suspend fun activate(context: PluginContext) {
                    context.services.register(VariableServiceBackend::class, backend)
                }
                override suspend fun deactivate() = Unit
            }
        }
        var current: VariableService? = null
        val callerEntry = PluginIndexEntry(meta("focus")) {
            object : Plugin {
                override val manifest = meta("focus")
                override fun register(registry: PluginRegistry) = Unit
                override suspend fun activate(context: PluginContext) {
                    current = context.services.find(VariableService::class)
                }
                override suspend fun deactivate() = Unit
            }
        }
        val manager = PluginManager(entries = listOf(variableEntry, callerEntry))
        manager.bootstrap()
        assertTrue(manager.activatePlugin("variables"))
        assertTrue(manager.activatePlugin("focus"))
        val old = current!!
        assertTrue(old.read("focus.count") is VariableResult.Success)
        assertTrue(manager.deactivatePlugin("focus"))
        assertEquals(VariableResult.Unavailable, old.read("focus.count"))
        assertTrue(manager.activatePlugin("focus"))
        assertEquals(VariableResult.Unavailable, old.read("focus.count"))
        assertTrue(current!!.read("focus.count") is VariableResult.Success)
        assertTrue(manager.deactivatePlugin("variables"))
        assertEquals(VariableResult.Unavailable, current!!.read("focus.count"))
    }

    @Test fun `provider session invalidation blocks old references even before state changes`() = runTest {
        val states = mutableMapOf("variables" to PluginState.ACTIVE, "focus" to PluginState.ACTIVE)
        val locator = KernelServiceLocator { states[it] }
        var providerSessionValid = true
        locator.scopedTo("variables") { providerSessionValid }.register(VariableServiceBackend::class, Backend())
        val client = locator.scopedTo("focus") { true }.find(VariableService::class)!!
        providerSessionValid = false
        assertEquals(VariableResult.Unavailable, client.read("focus.count"))
        assertNull(locator.scopedTo("focus") { true }.find(VariableService::class))
    }

    @Test fun `old references fail after session cancellation provider removal or replacement`() = runTest {
        val states = mutableMapOf("variables" to PluginState.ACTIVE, "focus" to PluginState.ACTIVE)
        val locator = KernelServiceLocator { states[it] }
        val provider = locator.scopedTo("variables") { true }
        provider.register(VariableServiceBackend::class, Backend())
        var sessionValid = true
        val client = locator.scopedTo("focus") { sessionValid }
        val old = client.find(VariableService::class)!!
        sessionValid = false
        assertEquals(VariableResult.Unavailable, old.read("focus.count"))
        sessionValid = true
        states["focus"] = PluginState.DISABLED
        assertEquals(VariableResult.Unavailable, old.read("focus.count"))
        states["focus"] = PluginState.ACTIVE
        states["variables"] = PluginState.INACTIVE
        assertEquals(VariableResult.Unavailable, old.read("focus.count"))
        states["variables"] = PluginState.ACTIVE
        provider.unregister(VariableServiceBackend::class)
        provider.register(VariableServiceBackend::class, Backend())
        assertEquals(VariableResult.Unavailable, old.read("focus.count"))
        assertTrue(client.find(VariableService::class)!!.read("focus.count") is VariableResult.Success)
    }
}
