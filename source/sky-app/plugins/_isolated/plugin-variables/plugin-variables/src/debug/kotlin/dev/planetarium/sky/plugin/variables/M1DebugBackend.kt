package dev.planetarium.sky.plugin.variables

import dev.planetarium.sky.pluginapi.PluginDatabase
import dev.planetarium.sky.pluginapi.VariableServiceBackend

/** Debug-only entry for an isolated device diagnostic. Not registered as a production service. */
object M1DebugBackend {
    suspend fun open(database: PluginDatabase): VariableServiceBackend {
        val storage = VariableSnapshotDatabase(database)
        storage.initialize()
        return VariableServiceAdapter(VariableCommitCoordinator(storage.load(), storage::replace))
    }
}
