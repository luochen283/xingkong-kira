package dev.planetarium.sky.kernel

import dev.planetarium.sky.pluginapi.BackgroundPolicy
import dev.planetarium.sky.pluginapi.HomeEntrySpec
import dev.planetarium.sky.pluginapi.KernelBroadcastEvent
import dev.planetarium.sky.pluginapi.Plugin
import dev.planetarium.sky.pluginapi.PluginContext
import dev.planetarium.sky.pluginapi.PluginIndexEntry
import dev.planetarium.sky.pluginapi.PluginManifestMeta
import dev.planetarium.sky.pluginapi.PluginRegistry
import dev.planetarium.sky.pluginapi.PluginRoute
import dev.planetarium.sky.pluginapi.PluginState
import dev.planetarium.sky.pluginapi.RouteResult
import dev.planetarium.sky.pluginapi.SkyDiagnosticService
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class PluginManagerAndRoutingTest {

    private fun testMeta(id: String, dataVersion: Int = 1) = PluginManifestMeta(
        id = id,
        displayName = "Plugin $id",
        packageName = "dev.planetarium.sky.plugin.$id",
        dataVersion = dataVersion,
        sensitive = false,
        background = BackgroundPolicy.None,
        permissions = emptySet(),
    )

    @Test
    fun `register exceeding 5ms emits startup warning and never calls activate on cold start`() {
        var nowNs = 0L
        var activateCalled = false

        val slowEntry = PluginIndexEntry(
            meta = testMeta("alpha"),
            factory = {
                object : Plugin {
                    override val manifest = testMeta("alpha")
                    override fun register(registry: PluginRegistry) {
                        nowNs += 7_500_000L // Simulate 7.5ms registration
                        registry.registerHomeEntry(HomeEntrySpec("Alpha"))
                        registry.registerScreen("main") {}
                    }
                    override suspend fun activate(context: PluginContext) {
                        activateCalled = true
                    }
                    override suspend fun deactivate() = Unit
                }
            },
        )

        val manager = PluginManager(
            entries = listOf(slowEntry),
            nanoClock = { nowNs },
        )
        manager.bootstrap()

        assertFalse("Cold start must never call activate()", activateCalled)
        assertEquals(PluginState.REGISTERED, manager.getState("alpha"))
        assertEquals(1, manager.slowRegistrationWarnings.size)
        assertTrue(manager.slowRegistrationWarnings.first().contains("alpha"))
    }

    @Test
    fun `deactivate cancels plugin SupervisorJob coroutines and ServiceLocator returns null when disabled`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        var childJob: Job? = null

        val entry = PluginIndexEntry(
            meta = testMeta("beta"),
            factory = {
                object : Plugin {
                    override val manifest = testMeta("beta")
                    override fun register(registry: PluginRegistry) {
                        registry.registerScreen("main") {}
                    }
                    override suspend fun activate(context: PluginContext) {
                        context.services.register(
                            SkyDiagnosticService::class,
                            object : SkyDiagnosticService {
                                override fun pingSummary(): String = "beta-alive"
                            },
                        )
                        childJob = context.pluginScope.launch {
                            while (true) {
                                delay(1_000L)
                            }
                        }
                    }
                    override suspend fun deactivate() = Unit
                }
            },
        )

        val manager = PluginManager(
            entries = listOf(entry),
            pluginDispatcher = dispatcher,
        )
        manager.bootstrap()

        assertTrue(manager.activatePlugin("beta"))
        assertEquals(PluginState.ACTIVE, manager.getState("beta"))
        val capturedJob = childJob
        assertNotNull(capturedJob)
        assertTrue(capturedJob!!.isActive)
        assertEquals("beta-alive", manager.serviceLocator.find(SkyDiagnosticService::class)?.pingSummary())

        // Disable plugin -> tears down active scope, cancels job, unregisters service
        manager.setPluginEnabled("beta", enabled = false)
        assertEquals(PluginState.DISABLED, manager.getState("beta"))
        assertTrue("pluginScope child job must be cancelled on deactivate/disable", capturedJob.isCancelled)
        assertNull("ServiceLocator must return null when provider is DISABLED", manager.serviceLocator.find(SkyDiagnosticService::class))

        // Navigating to DISABLED plugin returns TargetUnavailable instead of crashing
        val res = manager.router.navigate(PluginRoute("beta", "main"))
        assertTrue(res is RouteResult.TargetUnavailable)
        assertEquals(PluginState.DISABLED, (res as RouteResult.TargetUnavailable).state)
        assertNotNull(manager.router.unavailableOverlay.value)
    }

    @Test
    fun `six lifecycle states cover QUARANTINED on crash and DATA_LOCKED on version downgrade`() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)

        val crashingEntry = PluginIndexEntry(
            meta = testMeta("crashy"),
            factory = {
                object : Plugin {
                    override val manifest = testMeta("crashy")
                    override fun register(registry: PluginRegistry) {
                        registry.registerScreen("main") {}
                    }
                    override suspend fun activate(context: PluginContext) {
                        throw IllegalStateException("Simulated boom")
                    }
                    override suspend fun deactivate() = Unit
                }
            },
        )

        val lockedEntry = PluginIndexEntry(
            meta = testMeta("locked_mod", dataVersion = 2),
            factory = {
                error("DATA_LOCKED plugin must not be instantiated on cold start!")
            },
        )

        val manager = PluginManager(
            entries = listOf(crashingEntry, lockedEntry),
            storedDataVersions = mapOf("locked_mod" to 5), // Stored v5 > code v2 -> DATA_LOCKED
            pluginDispatcher = dispatcher,
        )
        manager.bootstrap()

        assertEquals(PluginState.REGISTERED, manager.getState("crashy"))
        assertEquals(PluginState.DATA_LOCKED, manager.getState("locked_mod"))

        // Navigating to DATA_LOCKED plugin intercepts cleanly
        val lockNav = manager.router.navigate(PluginRoute("locked_mod", "main"))
        assertTrue(lockNav is RouteResult.TargetUnavailable)
        assertEquals(PluginState.DATA_LOCKED, (lockNav as RouteResult.TargetUnavailable).state)

        // Activating crashing plugin quarantines it without crashing host
        assertFalse(manager.activatePlugin("crashy"))
        assertEquals(PluginState.QUARANTINED, manager.getState("crashy"))

        val qNav = manager.router.navigate(PluginRoute("crashy", "main"))
        assertTrue(qNav is RouteResult.TargetUnavailable)
        assertEquals(PluginState.QUARANTINED, (qNav as RouteResult.TargetUnavailable).state)
    }

    @Test
    fun `EventBus wakes sleeping subscriber and PluginRoute parser blocks external schemes`() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        var activatedByEvent = false

        val listenerEntry = PluginIndexEntry(
            meta = testMeta("listener"),
            factory = {
                object : Plugin {
                    override val manifest = testMeta("listener")
                    override fun register(registry: PluginRegistry) {
                        registry.subscribeEventType(KernelBroadcastEvent::class)
                    }
                    override suspend fun activate(context: PluginContext) {
                        activatedByEvent = true
                    }
                    override suspend fun deactivate() = Unit
                }
            },
        )

        val manager = PluginManager(
            entries = listOf(listenerEntry),
            pluginDispatcher = dispatcher,
        )
        manager.bootstrap()
        assertEquals(PluginState.REGISTERED, manager.getState("listener"))

        manager.eventBus.publish(KernelBroadcastEvent(topic = "wake.now", senderPluginId = "kernel"))
        assertTrue(activatedByEvent)
        assertEquals(PluginState.ACTIVE, manager.getState("listener"))

        // Route parser security checks
        assertNull(PluginRoute.parse("https://evil.example.com/sample/main"))
        assertNull(PluginRoute.parse("javascript:alert(1)"))
        assertNull(PluginRoute.parse("sky://plugin/sample/../secret"))
        val valid = PluginRoute.parse("sky://plugin/sample/detail?tab=2")
        assertNotNull(valid)
        assertEquals("sample", valid!!.pluginId)
        assertEquals("detail", valid.path)
        assertEquals("2", valid.params["tab"])
    }
}
