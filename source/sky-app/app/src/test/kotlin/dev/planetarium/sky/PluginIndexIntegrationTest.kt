package dev.planetarium.sky

import dev.planetarium.sky.generated.PluginIndex
import dev.planetarium.sky.kernel.PluginManager
import dev.planetarium.sky.pluginapi.KernelBroadcastEvent
import dev.planetarium.sky.pluginapi.PluginRoute
import dev.planetarium.sky.pluginapi.PluginState
import dev.planetarium.sky.pluginapi.RouteResult
import dev.planetarium.sky.pluginapi.SkyDiagnosticService
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class PluginIndexIntegrationTest {

    @Test
    fun `generated PluginIndex discovers sample plugin and Safe Mode instantiates zero plugins`() {
        assertTrue("PluginIndex must include 'sample'", PluginIndex.entries.any { it.meta.id == "sample" })

        val safeManager = PluginManager(
            entries = PluginIndex.entries,
            safeMode = true,
        )
        safeManager.bootstrap()

        assertEquals(0, safeManager.instantiatedPluginCount)
        assertEquals(PluginIndex.entries.size, safeManager.snapshots.value.size)
    }

    @Test
    fun `SamplePlugin cold-start register is lazy and activate wires ServiceLocator and EventBus`() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val manager = PluginManager(
            entries = PluginIndex.entries,
            safeMode = false,
            pluginDispatcher = dispatcher,
        )
        manager.bootstrap()

        // Cold start MUST leave sample in REGISTERED state (never ACTIVE)
        assertEquals(PluginState.REGISTERED, manager.getState("sample"))
        assertNull(manager.serviceLocator.find(SkyDiagnosticService::class))

        // Navigate via kernel router -> activates sample lazily
        val navResult = manager.router.navigate(PluginRoute("sample", "main"))
        assertTrue(navResult is RouteResult.Navigated)
        assertEquals(PluginState.ACTIVE, manager.getState("sample"))

        val diag = manager.serviceLocator.find(SkyDiagnosticService::class)
        assertNotNull(diag)
        assertTrue(diag!!.pingSummary().contains("激活次数=1"))

        // Publish broadcast event
        manager.eventBus.publish(
            KernelBroadcastEvent(
                topic = "test.ping",
                senderPluginId = "sample",
            )
        )

        // Deactivate -> service automatically unregistered & state INACTIVE
        assertTrue(manager.deactivatePlugin("sample"))
        assertEquals(PluginState.INACTIVE, manager.getState("sample"))
        assertNull(manager.serviceLocator.find(SkyDiagnosticService::class))
    }
}
