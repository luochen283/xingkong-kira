package dev.planetarium.sky

import dev.planetarium.sky.kernel.PluginManager
import dev.planetarium.sky.kernel.PluginRuntimeSnapshot
import dev.planetarium.sky.pluginapi.*
import dev.planetarium.sky.shell.MainTicketBounds
import dev.planetarium.sky.shell.parseMainTicketBounds
import dev.planetarium.sky.ui.subTicketEntryRoute
import dev.planetarium.sky.ui.mainTicketEntryRoute
import dev.planetarium.sky.ui.isSubTicketRoute
import dev.planetarium.sky.ui.isMainTicketRoute
import dev.planetarium.sky.ui.mainTicketChoices
import dev.planetarium.sky.ui.shouldShowMainTicketPanel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.*
import org.junit.Test

class M5MainTicketTest {
    private fun message(raw: String) = Json.parseToJsonElement(raw).jsonObject

    @Test fun `normalized slot geometry rejects out of bounds invalid and invisible messages`() {
        assertEquals(MainTicketBounds(.1f, .2f, .8f, .9f), parseMainTicketBounds(message("""{"visible":true,"left":0.1,"top":0.2,"right":0.8,"bottom":0.9}""")))
        listOf(
            """{"visible":false}""", """{"visible":true,"left":-1,"top":0,"right":1,"bottom":1}""",
            """{"visible":true,"left":0.8,"top":0,"right":0.2,"bottom":1}""",
            """{"visible":true,"left":0,"top":0,"right":1.1,"bottom":1}""",
            """{"visible":true,"left":{},"top":0,"right":1,"bottom":1}""",
            """{"visible":true,"left":0,"top":0,"right":1}"""
        ).forEach { assertNull(parseMainTicketBounds(message(it))) }
    }

    @Test fun `choices exclude headless full page and unavailable declarations`() {
        val meta = PluginManifestMeta("focus", "专注", "dev.planetarium.sky.plugin.focus", 1, false, BackgroundPolicy.None, emptySet())
        val entries = listOf(
            HomeEntrySpec("控制", routePath = "main", target = PluginSurfaceTarget.MAIN_TICKET),
            HomeEntrySpec("完整页面", routePath = "details", target = PluginSurfaceTarget.SUB_TICKET),
            HomeEntrySpec("没有屏幕", routePath = "missing", target = PluginSurfaceTarget.MAIN_TICKET),
        )
        val base = PluginRuntimeSnapshot(meta, PluginState.REGISTERED, entries, setOf("main", "details"), registerDurationMs = 0.0, slowRegisterWarning = false)
        assertEquals(listOf(PluginRoute("focus", "main")), mainTicketChoices(listOf(base)).map { it.route })
        assertTrue(isMainTicketRoute(PluginRoute("focus", "main"), listOf(base)))
        assertFalse(isMainTicketRoute(PluginRoute("focus", "details"), listOf(base)))
        assertTrue(isSubTicketRoute(PluginRoute("focus", "details"), listOf(base)))
        assertFalse(isSubTicketRoute(PluginRoute("focus", "main"), listOf(base)))
        assertFalse(isSubTicketRoute(PluginRoute("focus", "details"), listOf(base.copy(state = PluginState.DISABLED))))
        assertFalse(isSubTicketRoute(PluginRoute("focus", "details"), listOf(base.copy(isStopping = true))))
        assertFalse(isSubTicketRoute(PluginRoute("focus", "details"), listOf(base.copy(registeredRoutes = setOf("main")))))
        assertTrue(mainTicketChoices(listOf(base.copy(state = PluginState.DISABLED))).isEmpty())
        assertTrue(mainTicketChoices(listOf(base.copy(state = PluginState.UNINSTALLED))).isEmpty())
        assertTrue(mainTicketChoices(listOf(base.copy(isStopping = true))).isEmpty())
        assertTrue(mainTicketChoices(emptyList()).isEmpty())
    }

    @Test fun `main ticket remains untouched until a usable main entry is selected`() {
        val meta = PluginManifestMeta("focus", "专注", "dev.planetarium.sky.plugin.focus", 1, false, BackgroundPolicy.None, emptySet())
        val entries = listOf(
            HomeEntrySpec("控制", routePath = "main", target = PluginSurfaceTarget.MAIN_TICKET),
            HomeEntrySpec("完整页面", routePath = "details", target = PluginSurfaceTarget.SUB_TICKET),
        )
        val snapshot = PluginRuntimeSnapshot(meta, PluginState.ACTIVE, entries, setOf("main", "details"), registerDurationMs = 0.0, slowRegisterWarning = false)
        val main = PluginRoute("focus", "main")
        val full = PluginRoute("focus", "details")
        fun show(route: PluginRoute?, snap: PluginRuntimeSnapshot = snapshot, bounds: Boolean = true, native: Boolean = false, shell: Boolean = false) =
            shouldShowMainTicketPanel(route, listOf(snap), bounds, native, shell)
        assertFalse(show(null))
        assertFalse(show(full))
        assertTrue(show(main))
        assertFalse(show(main, bounds = false))
        assertFalse(show(main, native = true))
        assertFalse(show(main, shell = true))
        assertFalse(show(main, snap = snapshot.copy(state = PluginState.DISABLED)))
        assertFalse(show(main, snap = snapshot.copy(state = PluginState.UNINSTALLED)))
        assertFalse(show(main, snap = snapshot.copy(isStopping = true)))
        assertFalse(show(main, snap = snapshot.copy(registeredRoutes = setOf("details"))))
    }

    @Test fun `unlisted child screens inherit the nearest sub ticket entry without crossing plugins or main ticket`() {
        val meta = PluginManifestMeta("focus", "专注", "dev.planetarium.sky.plugin.focus", 1, false, BackgroundPolicy.None, emptySet())
        val entries = listOf(HomeEntrySpec("控制", routePath = "main", target = PluginSurfaceTarget.MAIN_TICKET), HomeEntrySpec("详情", routePath = "details", target = PluginSurfaceTarget.SUB_TICKET))
        val snap = PluginRuntimeSnapshot(meta, PluginState.ACTIVE, entries, setOf("main", "details", "child"), registerDurationMs = 0.0, slowRegisterWarning = false)
        val main = PluginRoute("focus", "main")
        val details = PluginRoute("focus", "details")
        val child = PluginRoute("focus", "child")
        val other = PluginRoute("other", "main")
        assertEquals(details, subTicketEntryRoute(child, listOf(snap), listOf(main, details, child)))
        assertNull(subTicketEntryRoute(child, listOf(snap), listOf(details, main, child)))
        assertNull(subTicketEntryRoute(child, listOf(snap), listOf(details, other, child)))
        assertNull(subTicketEntryRoute(child, listOf(snap), listOf(details, child, other)))
        assertNull(subTicketEntryRoute(child, listOf(snap.copy(state = PluginState.DISABLED)), listOf(details, child)))
        assertNull(subTicketEntryRoute(child, listOf(snap.copy(registeredRoutes = setOf("details"))), listOf(details, child)))

        // Symmetric mainTicketEntryRoute stack walking: unlisted child under `main` stays anchored on `main`
        assertEquals(main, mainTicketEntryRoute(child, listOf(snap), listOf(main, child)))
        assertTrue(shouldShowMainTicketPanel(child, listOf(snap), true, false, false, listOf(main, child)))
        assertNull(mainTicketEntryRoute(child, listOf(snap), listOf(main, details, child)))
        assertNull(mainTicketEntryRoute(child, listOf(snap), listOf(main, other, child)))
    }

    @Test fun `isolated diagnostic plugins expose the two ports used by manual connection testing`() = runBlocking {
        val ordinary = DebugPluginEntries.entries("dev.planetarium.sky")
        val isolated = DebugPluginEntries.entries("dev.planetarium.sky.m1test")
        val contrast = DebugPluginEntries.entries("dev.planetarium.sky.contrast.m1test")
        assertTrue(ordinary.isEmpty())
        assertEquals(isolated.map { it.meta.id }, contrast.map { it.meta.id })
        val manager = PluginManager(contrast)
        manager.bootstrap()
        val source = manager.snapshots.value.first { it.meta.id == "m5_debug" }
        val target = manager.snapshots.value.first { it.meta.id == "m1_debug" }
        assertEquals("test_out", source.outputPorts.single().portId)
        assertEquals("amount", source.outputPorts.single().fields.single().key)
        assertEquals("test_in", target.inputPorts.single().portId)
        assertEquals(setOf("count", "note"), target.inputPorts.single().fields.map { it.key }.toSet())
    }

    @Test fun `router stack exposes child context and swipe returns before the sub ticket chain`() = runBlocking {
        val manager = PluginManager(DebugPluginEntries.entries("dev.planetarium.sky.m1test"))
        manager.bootstrap()
        val main = PluginRoute("m5_debug", "first")
        val parent = PluginRoute("m5_debug", "details")
        val child = PluginRoute("m5_debug", "details_child")
        assertTrue(manager.router.navigate(main) is RouteResult.Navigated)
        assertTrue(manager.router.navigate(parent) is RouteResult.Navigated)
        assertTrue(manager.router.navigate(child) is RouteResult.Navigated)
        assertEquals(parent, subTicketEntryRoute(child, manager.snapshots.value, manager.router.routeStackSnapshot()))
        while (subTicketEntryRoute(manager.router.currentRoute.value, manager.snapshots.value, manager.router.routeStackSnapshot()) != null) {
            assertTrue(manager.router.navigateBack())
        }
        assertEquals(main, manager.router.currentRoute.value)
        assertEquals(listOf(main), manager.router.routeStackSnapshot())
    }

    @Test fun `actual debug only plugin routes switch back and are evicted on disable or uninstall`() = runBlocking {
        withTimeout(10000) {
            assertTrue(DebugPluginEntries.entries("dev.planetarium.sky").isEmpty())
            val fixture = DebugPluginEntries.entries("dev.planetarium.sky.m1test").first { it.meta.id == "m5_debug" }
            val otherMeta = PluginManifestMeta("other", "另一个模块", "dev.planetarium.sky.plugin.other", 1, false, BackgroundPolicy.None, emptySet())
            val other = PluginIndexEntry(otherMeta) {
                object : Plugin {
                    override val manifest = otherMeta
                    override fun register(registry: PluginRegistry) {
                        registry.registerHomeEntry(HomeEntrySpec("另一个控制", routePath = "main", target = PluginSurfaceTarget.MAIN_TICKET))
                        registry.registerScreen("main") { }
                    }
                    override suspend fun activate(context: PluginContext) = Unit
                    override suspend fun deactivate() = Unit
                }
            }
            val manager = PluginManager(listOf(fixture, other))
            manager.bootstrap()
            assertEquals(listOf("first", "second", "main"), mainTicketChoices(manager.snapshots.value).map { it.route.path })
            val first = PluginRoute("m5_debug", "first")
            val second = PluginRoute("m5_debug", "second")
            assertTrue(manager.router.navigate(first) is RouteResult.Navigated)
            manager.snapshots.first { list -> list.any { it.meta.id == "m5_debug" && it.state == PluginState.ACTIVE } }
            assertNotNull(manager.getScreenComposable(first.pluginId, first.path))
            assertNotNull(manager.buildScreenContext(first))
            val otherRoute = PluginRoute("other", "main")
            assertTrue(manager.router.navigate(otherRoute) is RouteResult.Navigated)
            manager.snapshots.first { list -> list.any { it.meta.id == "other" && it.state == PluginState.ACTIVE } }
            assertNotNull(manager.getScreenComposable("other", "main"))
            assertTrue(manager.router.navigateBack())
            assertEquals(first, manager.router.currentRoute.value)
            assertTrue(manager.router.navigate(second) is RouteResult.Navigated)
            assertEquals(second, manager.router.currentRoute.value)
            assertNotNull(manager.getScreenComposable(second.pluginId, second.path))
            assertTrue(manager.router.navigateBack())
            assertEquals(first, manager.router.currentRoute.value)
            manager.setPluginEnabled("m5_debug", false)
            assertNull(manager.router.currentRoute.value)
            assertNull(manager.buildScreenContext(first))
            assertEquals(listOf(otherRoute), mainTicketChoices(manager.snapshots.value).map { it.route })
            manager.setPluginEnabled("m5_debug", true)
            assertEquals(3, mainTicketChoices(manager.snapshots.value).size)
            assertTrue(manager.router.navigate(second) is RouteResult.Navigated)
            manager.snapshots.first { list -> list.any { it.meta.id == "m5_debug" && it.state == PluginState.ACTIVE } }
            assertTrue(manager.uninstallPlugin("m5_debug"))
            assertNull(manager.router.currentRoute.value)
            assertEquals(listOf(otherRoute), mainTicketChoices(manager.snapshots.value).map { it.route })
            assertTrue(manager.uninstallPlugin("other"))
            assertTrue(mainTicketChoices(manager.snapshots.value).isEmpty())
        }
    }
}
