package dev.planetarium.sky.kernel

import androidx.compose.material3.Text
import dev.planetarium.sky.pluginapi.BackgroundPolicy
import dev.planetarium.sky.pluginapi.KernelBroadcastEvent
import dev.planetarium.sky.pluginapi.Plugin
import dev.planetarium.sky.pluginapi.PluginContext
import dev.planetarium.sky.pluginapi.PluginIndexEntry
import dev.planetarium.sky.pluginapi.PluginManifestMeta
import dev.planetarium.sky.pluginapi.PluginRegistry
import dev.planetarium.sky.pluginapi.PluginRoute
import dev.planetarium.sky.pluginapi.PluginState
import dev.planetarium.sky.pluginapi.SkyDiagnosticService
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.InputStream
import java.lang.ref.WeakReference
import java.util.concurrent.atomic.AtomicInteger

@OptIn(ExperimentalCoroutinesApi::class)
class M5ResourceLedgerMemoryAndLeakTest {

    private val testMeta = PluginManifestMeta(
        id = "leak_probe",
        displayName = "资源释放验证模块",
        packageName = "dev.planetarium.sky.plugin.leak_probe",
        dataVersion = 1,
        sensitive = false,
        background = BackgroundPolicy.Deferrable,
        permissions = emptySet(),
    )

    @Test
    fun `deactivating plugin releases coroutines, subscriptions, unclosed streams, tasks, and leaves zero retained references`() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val capProvider = InMemoryTestCapabilityProvider()
        val leakWatcherLabels = mutableListOf<String>()

        var weakPlugin: WeakReference<Plugin>? = null
        var weakContext: WeakReference<PluginContext>? = null
        val receivedBroadcasts = AtomicInteger(0)

        val entry = PluginIndexEntry(
            meta = testMeta,
            factory = {
                object : Plugin {
                    override val manifest: PluginManifestMeta = testMeta
                    // Retained field inside Plugin instance (tests closure & instance release!)
                    private val payloadBuffer = ByteArray(64 * 1024)
                    private var intentionallyUnclosedStream: InputStream? = null

                    override fun register(registry: PluginRegistry) {
                        registry.registerScreen("main") {
                            Text("Bytes=${payloadBuffer.size}")
                        }
                    }

                    override suspend fun activate(context: PluginContext) {
                        weakPlugin = WeakReference(this)
                        weakContext = WeakReference(context)

                        context.storage.writeAtomic("sample.bin", byteArrayOf(1, 2, 3, 4))
                        // Intentionally leave stream open to verify ResourceLedger force-closes it on deactivate!
                        intentionallyUnclosedStream = context.storage.openReadStream("sample.bin")

                        context.services.register(
                            SkyDiagnosticService::class,
                            object : SkyDiagnosticService {
                                override fun pingSummary(): String = "ok:${payloadBuffer.size}"
                            },
                        )

                        context.scheduler.scheduleOneOff(
                            taskId = "ephemeral_job",
                            taskType = "sync",
                            cancelOnDeactivate = true,
                        )
                        context.scheduler.schedulePeriodic(
                            taskId = "persistent_job",
                            taskType = "sync",
                            intervalMinutes = 15L,
                        )

                        context.pluginScope.launch {
                            context.eventBus.observe(KernelBroadcastEvent::class).collect {
                                receivedBroadcasts.incrementAndGet()
                            }
                        }
                        context.pluginScope.launch {
                            delay(60_000L)
                        }
                    }

                    override suspend fun deactivate() {
                        intentionallyUnclosedStream = null
                    }
                }
            },
        )

        val manager = PluginManager(
            entries = listOf(entry),
            capabilityProvider = capProvider,
            pluginDispatcher = dispatcher,
            deactivatedObjectLeakWatcher = { _, desc ->
                leakWatcherLabels += desc
            },
        )
        manager.bootstrap()

        manager.router.navigate(PluginRoute("leak_probe", "main"))
        assertEquals(PluginState.ACTIVE, manager.getState("leak_probe"))

        val activeLedger = manager.resourceLedger.snapshotFor("leak_probe")
        assertTrue(activeLedger.hasActiveScope)
        assertEquals(2, activeLedger.activeChildCoroutines)
        assertEquals(1, activeLedger.activeEventSubscriptions)
        assertEquals(1, activeLedger.openFileHandles)
        assertEquals(2, capProvider.activeTaskCountForPlugin("leak_probe"))

        manager.eventBus.publish(KernelBroadcastEvent("ping.1", "kernel"))
        assertEquals(1, receivedBroadcasts.get())

        // Navigate back & deactivate plugin
        manager.router.clearAll()
        assertTrue(manager.deactivatePlugin("leak_probe"))
        assertEquals(PluginState.INACTIVE, manager.getState("leak_probe"))

        // 1. Verify ResourceLedger released every coroutine, subscription, service, and unclosed stream
        val releasedLedger = manager.resourceLedger.snapshotFor("leak_probe")
        assertEquals(false, releasedLedger.hasActiveScope)
        assertEquals(0, releasedLedger.activeChildCoroutines)
        assertEquals(0, releasedLedger.activeEventSubscriptions)
        assertEquals(0, releasedLedger.openFileHandles)
        assertEquals(1, releasedLedger.forceClosedLeakedHandles)
        assertNull(manager.serviceLocator.find(SkyDiagnosticService::class))

        // 2. Session task cancelled while persistent periodic job remains until disabled
        assertEquals(1, capProvider.activeTaskCountForPlugin("leak_probe"))

        // 3. Subsequent broadcasts must NOT hit the deactivated collector
        manager.eventBus.publish(KernelBroadcastEvent("ping.2", "kernel"))
        assertEquals(1, receivedBroadcasts.get())

        // 4. LeakCanary watcher hook received both Plugin and PluginContext, and GC collects both!
        assertEquals(2, leakWatcherLabels.size)
        repeat(5) {
            System.gc()
            System.runFinalization()
            Thread.sleep(15)
        }
        assertNull("Deactivated Plugin instance must be garbage-collected (zero leak)", weakPlugin!!.get())
        assertNull("Deactivated PluginContext must be garbage-collected (zero leak)", weakContext!!.get())
    }

    @Test
    fun `leaving plugin screen auto-deactivates after 5 minutes and onTrimMemory forwards pressure`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val observedTrimLevels = mutableListOf<Int>()

        val entry = PluginIndexEntry(
            meta = testMeta,
            factory = {
                object : Plugin {
                    override val manifest: PluginManifestMeta = testMeta
                    override fun register(registry: PluginRegistry) {
                        registry.registerScreen("main") { Text("Main") }
                    }
                    override suspend fun activate(context: PluginContext) = Unit
                    override suspend fun deactivate() = Unit
                    override fun onMemoryPressure(level: Int) {
                        observedTrimLevels += level
                    }
                }
            },
        )

        val manager = PluginManager(
            entries = listOf(entry),
            pluginDispatcher = dispatcher,
            idleDeactivateTimeoutMs = 5L * 60_000L,
        )
        manager.bootstrap()

        // Navigate into plugin -> activates lazily
        manager.router.navigate(PluginRoute("leak_probe", "main"))
        runCurrent()
        assertEquals(PluginState.ACTIVE, manager.getState("leak_probe"))

        // Leave plugin screen -> 4m59s later still ACTIVE; at 5m00s auto-deactivates to INACTIVE
        manager.router.navigateBack()
        runCurrent()
        advanceTimeBy(4L * 60_000L + 59_000L)
        runCurrent()
        assertEquals(PluginState.ACTIVE, manager.getState("leak_probe"))

        advanceTimeBy(2_000L)
        runCurrent()
        assertEquals(PluginState.INACTIVE, manager.getState("leak_probe"))

        // Re-enter plugin and simulate OS onTrimMemory(TRIM_MEMORY_UI_HIDDEN = 20).
        // UI_HIDDEN 只表示进程 UI 不可见（系统文件选择器盖住宿主就是这一档），不是内存压力：
        // 当前可见插件必须保持 ACTIVE，否则 SAF 选文件 / .apkg 导入会被 pluginScope 取消而静默失败。
        manager.router.navigate(PluginRoute("leak_probe", "main"))
        runCurrent()
        assertEquals(PluginState.ACTIVE, manager.getState("leak_probe"))

        assertEquals(emptyList<String>(), manager.onTrimMemory(20))
        assertEquals(PluginState.ACTIVE, manager.getState("leak_probe"))
        assertEquals(20, manager.resourceLedger.currentTrimLevel)

        // 同样 UI_HIDDEN、但插件已不可见时，仍应回收它。
        manager.router.navigateBack()
        runCurrent()
        assertEquals(PluginState.ACTIVE, manager.getState("leak_probe"))
        assertEquals(listOf("leak_probe"), manager.onTrimMemory(20))
        assertEquals(PluginState.INACTIVE, manager.getState("leak_probe"))

        // 真正的内存压力（RUNNING_CRITICAL = 15）仍然要停用当前可见插件。
        manager.router.navigate(PluginRoute("leak_probe", "main"))
        runCurrent()
        assertEquals(PluginState.ACTIVE, manager.getState("leak_probe"))
        assertEquals(listOf("leak_probe"), manager.onTrimMemory(15))
        assertEquals(PluginState.INACTIVE, manager.getState("leak_probe"))

        assertEquals(listOf(20, 20, 15), observedTrimLevels)
    }
}
