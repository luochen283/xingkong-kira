package dev.planetarium.sky.kernel

import dev.planetarium.sky.pluginapi.BackgroundPolicy
import dev.planetarium.sky.pluginapi.BundledAsset
import dev.planetarium.sky.pluginapi.NotificationSendResult
import dev.planetarium.sky.pluginapi.Permission
import dev.planetarium.sky.pluginapi.PermissionGrantState
import dev.planetarium.sky.pluginapi.Plugin
import dev.planetarium.sky.pluginapi.PluginContext
import dev.planetarium.sky.pluginapi.PluginIndexEntry
import dev.planetarium.sky.pluginapi.PluginManifestMeta
import dev.planetarium.sky.pluginapi.PluginNotificationSpec
import dev.planetarium.sky.pluginapi.PluginRegistry
import dev.planetarium.sky.pluginapi.PluginState
import dev.planetarium.sky.pluginapi.SysAsset
import dev.planetarium.sky.pluginapi.testing.FakePluginContext
import dev.planetarium.sky.pluginapi.testing.FakePluginRegistry
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class M6PluginTemplateAndSelfContainedMigrationTest {

    @Test
    fun `FakePluginContext enforces manifest permissions background policy and asset ownership`() = runTest {
        val meta = PluginManifestMeta(
            id = "m6_harness",
            displayName = "测试夹具验证",
            packageName = "dev.planetarium.sky.plugin.m6_harness",
            dataVersion = 1,
            sensitive = false,
            background = BackgroundPolicy.Deferrable,
            permissions = setOf(Permission.POST_NOTIFICATIONS),
        )
        val context = FakePluginContext(
            manifest = meta,
            dispatcher = UnconfinedTestDispatcher(testScheduler),
        )

        // Undeclared permission must fail fast just like real PermissionGate
        assertThrows(IllegalStateException::class.java) {
            kotlinx.coroutines.runBlocking {
                context.permissions.request(Permission.CAMERA)
            }
        }

        // Declared permission supports 4-state transitions + Notifier check
        assertEquals(PermissionGrantState.DENIED, context.permissions.status(Permission.POST_NOTIFICATIONS))
        assertEquals(
            NotificationSendResult.PERMISSION_DENIED,
            context.notifications.notify(
                PluginNotificationSpec(
                    notificationId = 1,
                    title = "测试",
                    body = "权限未开启",
                ),
                requestPermissionIfNeeded = false,
            ),
        )
        context.permissions.setNextRequestOutcome(Permission.POST_NOTIFICATIONS, PermissionGrantState.GRANTED)
        assertEquals(
            NotificationSendResult.SENT,
            context.notifications.notify(
                PluginNotificationSpec(
                    notificationId = 1,
                    title = "测试",
                    body = "权限已开启",
                ),
                requestPermissionIfNeeded = true,
            ),
        )
        assertEquals(1, context.notifications.postedNotifications.size)

        // Asset ownership isolation
        val ownImg = BundledAsset.Image("m6_harness", "hero_card", "image/hero_card.png")
        assertEquals("bundled://m6_harness/image/hero_card.png", context.assets.bundled(ownImg).uri)
        assertEquals("sys://ill_empty", context.assets.sys(SysAsset.Illustration.Empty).uri)

        val foreignImg = BundledAsset.Image("other_plugin", "secret", "image/secret.png")
        assertThrows(IllegalStateException::class.java) {
            context.assets.bundled(foreignImg)
        }

        // Storage path traversal protection
        context.storage.writeAtomic("records/item_01.txt", "ok".encodeToByteArray())
        assertEquals("ok", context.storage.readBytes("records/item_01.txt")?.decodeToString())
        assertThrows(IllegalArgumentException::class.java) {
            kotlinx.coroutines.runBlocking {
                context.storage.readBytes("../escape.txt")
            }
        }

        context.shutdown()
        assertFalse(context.isScopeActive)
    }

    @Test
    fun `Plugin migrateData executes automatically on dataVersion upgrade without kernel edits`() = runTest {
        val migratedPairs = mutableListOf<Pair<Int, Int>>()
        val metaV2 = PluginManifestMeta(
            id = "self_mig",
            displayName = "自包含迁移模块",
            packageName = "dev.planetarium.sky.plugin.self_mig",
            dataVersion = 2,
            sensitive = false,
            background = BackgroundPolicy.None,
            permissions = emptySet(),
        )
        val entry = PluginIndexEntry(
            meta = metaV2,
            factory = {
                object : Plugin {
                    override val manifest: PluginManifestMeta = metaV2
                    override fun register(registry: PluginRegistry) {
                        registry.registerScreen("main") {}
                    }
                    override suspend fun migrateData(fromVersion: Int, toVersion: Int, context: PluginContext) {
                        migratedPairs += (fromVersion to toVersion)
                        context.kv.putString("migrated_tag", "v${fromVersion}_to_v${toVersion}")
                    }
                    override suspend fun activate(context: PluginContext) {
                        assertEquals("v1_to_v2", context.kv.getString("migrated_tag"))
                    }
                    override suspend fun deactivate() = Unit
                }
            },
        )

        val manager = PluginManager(
            entries = listOf(entry),
            storedDataVersions = mapOf("self_mig" to 1),
            pluginDispatcher = UnconfinedTestDispatcher(testScheduler),
        )
        manager.bootstrap()
        assertTrue(manager.activatePlugin("self_mig"))
        assertEquals(listOf(1 to 2), migratedPairs)
        assertEquals(PluginState.ACTIVE, manager.getState("self_mig"))

        val reg = FakePluginRegistry("self_mig")
        entry.factory().register(reg)
        assertTrue(reg.screenRoutes.contains("main"))
    }
}
