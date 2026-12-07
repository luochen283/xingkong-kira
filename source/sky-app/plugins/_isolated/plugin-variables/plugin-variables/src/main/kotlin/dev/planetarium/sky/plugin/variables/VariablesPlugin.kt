package dev.planetarium.sky.plugin.variables

import dev.planetarium.sky.pluginapi.Plugin
import dev.planetarium.sky.pluginapi.PluginContext
import dev.planetarium.sky.pluginapi.PluginManifestMeta
import dev.planetarium.sky.pluginapi.PluginRegistry
import dev.planetarium.sky.pluginapi.ServiceLocator
import dev.planetarium.sky.pluginapi.VariableServiceBackend

/** Internal, headless variable infrastructure. Business definitions belong to callers. */
class VariablesPlugin : Plugin {
    override val manifest: PluginManifestMeta = GeneratedManifest.META
    private var registeredServices: ServiceLocator? = null

    // No UI, bundled business assets, default variables or legacy business pipe ports.
    override fun register(registry: PluginRegistry) = Unit

    override suspend fun activate(context: PluginContext) {
        val database = VariableSnapshotDatabase(context.database)
        database.initialize()
        val coordinator = VariableCommitCoordinator(database.load(), database::replace)
        context.services.register(VariableServiceBackend::class, VariableServiceAdapter(coordinator))
        registeredServices = context.services
    }

    override suspend fun deactivate() {
        registeredServices?.unregister(VariableServiceBackend::class)
        registeredServices = null
    }

    override suspend fun migrateData(fromVersion: Int, toVersion: Int, context: PluginContext) {
        require(fromVersion == 1 && toVersion == 2) { "Unsupported variable data migration" }
        // Conservative v1 -> v2: leave old business tables, media, KV and wires untouched.
        // A distinct v2 store is initialized in activate(); no legacy business value is imported.
        // This is not deletion or conversion and can be retried without mutating old data.
    }
}
