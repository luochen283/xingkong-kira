package dev.planetarium.sky

import dev.planetarium.sky.pluginapi.PluginIndexEntry

/** Release builds never register device diagnostics. */
internal object DebugPluginEntries {
    fun entries(packageName: String): List<PluginIndexEntry> = emptyList()
}
