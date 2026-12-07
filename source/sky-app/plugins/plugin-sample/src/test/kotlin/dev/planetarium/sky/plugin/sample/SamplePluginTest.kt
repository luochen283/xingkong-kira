package dev.planetarium.sky.plugin.sample

import dev.planetarium.sky.pluginapi.SkyDiagnosticService
import dev.planetarium.sky.pluginapi.TaskResult
import dev.planetarium.sky.pluginapi.find
import dev.planetarium.sky.pluginapi.testing.FakePluginContext
import dev.planetarium.sky.pluginapi.testing.FakePluginRegistry
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class SamplePluginTest {

    @Test
    fun `sample template registers route and task handler and persists activation counter`() = runTest {
        val plugin = SamplePlugin()
        val registry = FakePluginRegistry(plugin.manifest.id)
        plugin.register(registry)

        assertTrue(registry.homeEntries.isEmpty())
        assertTrue(registry.screenRoutes.contains("main"))
        assertTrue(registry.taskHandlers.containsKey("template_ping"))

        val (taskResult, retainedCheckpoint) = registry.executeTask("template_ping")
        assertEquals(TaskResult.SUCCESS, taskResult)
        assertNull(retainedCheckpoint)

        val context = FakePluginContext(
            manifest = plugin.manifest,
            dispatcher = UnconfinedTestDispatcher(testScheduler),
        )
        plugin.activate(context)
        assertEquals(1L, context.kv.getLong("activation_count"))

        val diag = context.services.find<SkyDiagnosticService>()
        assertNotNull(diag)
        assertTrue(diag!!.pingSummary().contains("激活次数=1"))

        context.shutdown(plugin)
        assertFalse(context.isScopeActive)
    }
}
