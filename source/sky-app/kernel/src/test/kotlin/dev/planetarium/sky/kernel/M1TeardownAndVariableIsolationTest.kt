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
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.atomic.AtomicLong

enum class IoLatencyProfile(val simulatedDelayNs: Long) {
    INSTANT(100_000L),
    FAST_NVME(1_500_000L),
    SLOW_EMMC(12_000_000L),
}

@OptIn(ExperimentalCoroutinesApi::class)
class M1TeardownAndVariableIsolationTest {

    private fun meta(id: String, dataVersion: Int = 1) = PluginManifestMeta(
        id = id,
        displayName = id,
        packageName = "dev.planetarium.sky.plugin.$id",
        dataVersion = dataVersion,
        sensitive = false,
        background = BackgroundPolicy.None,
        permissions = emptySet(),
    )

    @Test
    fun `teardown preserves open storage and active scope until deactivate finishes and records phase timings`() = runTest {
        for (profile in IoLatencyProfile.entries) {
            val fakeClock = AtomicLong(1_000_000L)
            val events = mutableListOf<String>()
            var capturedContext: PluginContext? = null

            val entry = PluginIndexEntry(meta("focus", dataVersion = 2)) {
                object : Plugin {
                    override val manifest = meta("focus", dataVersion = 2)
                    override fun register(registry: PluginRegistry) = Unit

                    override suspend fun migrateData(fromVersion: Int, toVersion: Int, context: PluginContext) {
                        events += "migrate:$fromVersion->$toVersion"
                        fakeClock.addAndGet(profile.simulatedDelayNs)
                    }

                    override suspend fun activate(context: PluginContext) {
                        capturedContext = context
                        context.storage.writeAtomic("session.bin", "live".encodeToByteArray())
                        events += "activate"
                        fakeClock.addAndGet(profile.simulatedDelayNs)
                    }

                    override suspend fun deactivate() {
                        val ctx = requireNotNull(capturedContext)
                        assertTrue("pluginScope must still be active inside deactivate()", ctx.pluginScope.coroutineContext[Job]?.isActive == true)
                        // Storage handle must still be open so deactivate() can flush final state
                        ctx.storage.writeAtomic("final_flush.bin", "flushed".encodeToByteArray())
                        events += "deactivate"
                        fakeClock.addAndGet(profile.simulatedDelayNs)
                    }
                }
            }

            val manager = PluginManager(
                entries = listOf(entry),
                storedDataVersions = mapOf("focus" to 1),
                pluginDispatcher = UnconfinedTestDispatcher(testScheduler),
                nanoClock = fakeClock::get,
                onPluginDeactivatedCleanup = { events += "host_cleanup" },
            )
            manager.bootstrap()
            assertTrue(manager.activatePlugin("focus"))
            assertTrue(manager.deactivatePlugin("focus"))

            assertEquals(listOf("migrate:1->2", "activate", "deactivate", "host_cleanup"), events)
            assertFalse("pluginScope must be cancelled after deactivate()", capturedContext?.pluginScope?.coroutineContext?.get(Job)?.isActive == true)

            val snap = manager.snapshots.value.single()
            assertEquals(PluginState.INACTIVE, snap.state)
            assertTrue(snap.lastMigrationDurationMs > 0.0)
            assertTrue(snap.lastActivateDurationMs > 0.0)
            assertTrue(snap.lastDeactivateDurationMs > 0.0)
        }
    }

    @Test
    fun `disabling variable service input blocks registration lookup and provider wake`() = runTest {
        var providerActivated = false
        var observedServiceInCaller: VariableService? = null

        val provider = PluginIndexEntry(meta("variables")) {
            object : Plugin {
                override val manifest = meta("variables")
                override fun register(registry: PluginRegistry) = Unit
                override suspend fun activate(context: PluginContext) {
                    providerActivated = true
                    context.services.register(
                        VariableServiceBackend::class,
                        object : VariableServiceBackend {
                            override suspend fun readFor(callerId: String, key: String): VariableResult =
                                VariableResult.Success(VariableRecord(callerId, 1, VariableValue.Whole(1), 1), false)
                            override suspend fun dispatchFor(callerId: String, action: VariableAction): VariableResult =
                                readFor(callerId, action.key)
                        },
                    )
                }
                override suspend fun deactivate() = Unit
            }
        }

        val caller = PluginIndexEntry(meta("vocab")) {
            object : Plugin {
                override val manifest = meta("vocab")
                override fun register(registry: PluginRegistry) = Unit
                override suspend fun activate(context: PluginContext) {
                    observedServiceInCaller = context.services.findVariableService()
                }
                override suspend fun deactivate() = Unit
            }
        }

        val manager = PluginManager(
            entries = listOf(provider, caller),
            pluginDispatcher = UnconfinedTestDispatcher(testScheduler),
            enableVariableServiceInput = false,
        )
        manager.bootstrap()
        assertTrue(manager.activatePlugin("vocab"))
        assertNull(observedServiceInCaller)
        assertNull(manager.serviceLocator.find(VariableService::class))
        assertFalse(providerActivated)

        assertTrue(manager.activatePlugin("variables"))
        assertNull("Even after activating variables, VariableService must stay null when disabled", manager.serviceLocator.find(VariableService::class))
    }
}
