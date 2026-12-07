package dev.planetarium.sky.kernel

import dev.planetarium.sky.pluginapi.AssetService
import dev.planetarium.sky.pluginapi.AudioPlayer
import dev.planetarium.sky.pluginapi.DocumentPicker
import dev.planetarium.sky.pluginapi.MediaStore
import dev.planetarium.sky.pluginapi.Notifier
import dev.planetarium.sky.pluginapi.PermissionGate
import dev.planetarium.sky.pluginapi.PluginClipboard
import dev.planetarium.sky.pluginapi.PluginDatabase
import dev.planetarium.sky.pluginapi.PluginDeviceCapabilities
import dev.planetarium.sky.pluginapi.PluginFileShare
import dev.planetarium.sky.pluginapi.PluginKeyValueStore
import dev.planetarium.sky.pluginapi.PluginManifestMeta
import dev.planetarium.sky.pluginapi.PluginStorage
import dev.planetarium.sky.pluginapi.RawAssetReader
import dev.planetarium.sky.pluginapi.TaskScheduler
import dev.planetarium.sky.pluginapi.testing.FakeAssetService
import dev.planetarium.sky.pluginapi.testing.FakeAudioPlayer
import dev.planetarium.sky.pluginapi.testing.FakeClipboard
import dev.planetarium.sky.pluginapi.testing.FakeDocumentPicker
import dev.planetarium.sky.pluginapi.testing.FakeFileShare
import dev.planetarium.sky.pluginapi.testing.FakeKeyValueStore
import dev.planetarium.sky.pluginapi.testing.FakeMediaStore
import dev.planetarium.sky.pluginapi.testing.FakeNotifier
import dev.planetarium.sky.pluginapi.testing.FakePermissionGate
import dev.planetarium.sky.pluginapi.testing.FakePluginDatabase
import dev.planetarium.sky.pluginapi.testing.FakePluginStorage
import dev.planetarium.sky.pluginapi.testing.FakeTaskScheduler
import java.io.ByteArrayInputStream
import java.io.InputStream
import java.util.concurrent.ConcurrentHashMap

/**
 * Inversion-of-control boundary supplying isolated host capabilities to each activated plugin.
 * Concrete Android implementations are wired at the host composition root (`SkyKernelBootstrap`).
 */
interface PluginCapabilityProvider {
    fun storageFor(meta: PluginManifestMeta): PluginStorage
    fun kvFor(meta: PluginManifestMeta): PluginKeyValueStore
    fun databaseFor(meta: PluginManifestMeta): PluginDatabase
    fun permissionsFor(meta: PluginManifestMeta): PermissionGate
    fun clipboardFor(meta: PluginManifestMeta): PluginClipboard
    fun fileShareFor(meta: PluginManifestMeta): PluginFileShare
    fun documentsFor(meta: PluginManifestMeta): DocumentPicker = DocumentPicker.None
    fun assetsFor(meta: PluginManifestMeta): AssetService
    fun rawAssetsFor(meta: PluginManifestMeta): RawAssetReader
    fun mediaStoreFor(meta: PluginManifestMeta): MediaStore
    fun audioPlayerFor(meta: PluginManifestMeta): AudioPlayer = object : AudioPlayer {}
    fun schedulerFor(meta: PluginManifestMeta): TaskScheduler
    fun notifierFor(meta: PluginManifestMeta): Notifier
    fun deviceCapabilities(): PluginDeviceCapabilities
    suspend fun wipePluginData(pluginId: String) {}
}

/**
 * Pure-JVM capability provider used by kernel unit tests when Android `Context` is not attached.
 * Delegates directly to canonical `Fake*` doubles in `:plugin-api` to avoid duplicate mock logic,
 * while retaining zero references to `Plugin` or `PluginContext` instances across deactivations.
 */
class InMemoryTestCapabilityProvider : PluginCapabilityProvider {

    private val storages = ConcurrentHashMap<String, FakePluginStorage>()
    private val kvs = ConcurrentHashMap<String, FakeKeyValueStore>()
    private val databases = ConcurrentHashMap<String, FakePluginDatabase>()
    private val permissions = ConcurrentHashMap<String, FakePermissionGate>()
    private val mediaStores = ConcurrentHashMap<String, FakeMediaStore>()
    private val audioPlayers = ConcurrentHashMap<String, FakeAudioPlayer>()
    private val documentPickers = ConcurrentHashMap<String, FakeDocumentPicker>()
    private val schedulers = ConcurrentHashMap<String, FakeTaskScheduler>()
    private val notifiers = ConcurrentHashMap<String, FakeNotifier>()

    fun releaseDeactivateScopedTasks(pluginId: String) {
        schedulers[pluginId]?.releaseDeactivateScopedTasks()
    }

    fun cancelAllTasksForPlugin(pluginId: String) {
        schedulers[pluginId]?.clearAllSync()
        notifiers[pluginId]?.cancelAll()
    }

    fun activeTaskCountForPlugin(pluginId: String): Int =
        schedulers[pluginId]?.activeCount() ?: 0

    override suspend fun wipePluginData(pluginId: String) {
        storages.remove(pluginId)
        kvs.remove(pluginId)
        databases.remove(pluginId)
        mediaStores.remove(pluginId)
        documentPickers.remove(pluginId)
        cancelAllTasksForPlugin(pluginId)
    }

    override fun storageFor(meta: PluginManifestMeta): PluginStorage =
        storages.computeIfAbsent(meta.id) { FakePluginStorage() }

    override fun kvFor(meta: PluginManifestMeta): PluginKeyValueStore =
        kvs.computeIfAbsent(meta.id) { FakeKeyValueStore() }

    override fun databaseFor(meta: PluginManifestMeta): PluginDatabase =
        databases.computeIfAbsent(meta.id) { FakePluginDatabase() }

    override fun permissionsFor(meta: PluginManifestMeta): PermissionGate =
        permissions.computeIfAbsent(meta.id) { FakePermissionGate(declaredPermissions = meta.permissions) }

    override fun clipboardFor(meta: PluginManifestMeta): PluginClipboard = FakeClipboard()

    override fun fileShareFor(meta: PluginManifestMeta): PluginFileShare =
        FakeFileShare(storages.computeIfAbsent(meta.id) { FakePluginStorage() }, meta.id)

    override fun documentsFor(meta: PluginManifestMeta): DocumentPicker =
        documentPickers.computeIfAbsent(meta.id) {
            FakeDocumentPicker(storages.computeIfAbsent(meta.id) { FakePluginStorage() })
        }

    override fun assetsFor(meta: PluginManifestMeta): AssetService =
        FakeAssetService(ownerPluginId = meta.id)

    override fun rawAssetsFor(meta: PluginManifestMeta): RawAssetReader = object : RawAssetReader {
        override fun openRaw(key: String): InputStream = ByteArrayInputStream(ByteArray(0))
    }

    override fun mediaStoreFor(meta: PluginManifestMeta): MediaStore =
        mediaStores.computeIfAbsent(meta.id) { FakeMediaStore(pluginId = meta.id) }

    override fun audioPlayerFor(meta: PluginManifestMeta): AudioPlayer =
        audioPlayers.computeIfAbsent(meta.id) { FakeAudioPlayer() }

    override fun schedulerFor(meta: PluginManifestMeta): TaskScheduler =
        schedulers.computeIfAbsent(meta.id) { FakeTaskScheduler(manifest = meta) }

    override fun notifierFor(meta: PluginManifestMeta): Notifier =
        notifiers.computeIfAbsent(meta.id) {
            FakeNotifier(
                manifest = meta,
                permissionGate = permissionsFor(meta),
            )
        }

    override fun deviceCapabilities(): PluginDeviceCapabilities = PluginDeviceCapabilities()
}
