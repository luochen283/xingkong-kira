package dev.planetarium.sky.plugin.connections

import dev.planetarium.sky.pluginapi.PluginSurfaceTarget
import dev.planetarium.sky.pluginapi.testing.FakePluginContext
import dev.planetarium.sky.pluginapi.testing.FakePluginRegistry
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ConnectionsPluginTest {
    @Test fun `registers full configuration page and stops cleanly`() = runTest {
        val plugin = ConnectionsPlugin()
        val registry = FakePluginRegistry(plugin.manifest.id)
        plugin.register(registry)
        assertTrue(registry.screenRoutes.contains("main"))
        assertEquals(1, registry.homeEntries.size)
        assertEquals(PluginSurfaceTarget.SUB_TICKET, registry.homeEntries.single().target)
        val context = FakePluginContext(plugin.manifest, dispatcher = UnconfinedTestDispatcher(testScheduler))
        plugin.activate(context)
        context.shutdown(plugin)
        assertFalse(context.isScopeActive)
    }
}
