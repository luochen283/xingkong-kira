package dev.planetarium.sky

import dev.planetarium.sky.pluginapi.PluginIndexEntry

/** M1 diagnostics exist only in the explicitly opted-in, separately installed test APK. */
internal object DebugPluginEntries {
    fun entries(packageName: String): List<PluginIndexEntry> =
        if (packageName.endsWith(".m1test")) listOf(M1DiagnosticPlugin.entry, M5TicketDiagnosticPlugin.entry) else emptyList()
}
