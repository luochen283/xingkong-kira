package dev.planetarium.sky

import android.content.Context
import dev.planetarium.sky.generated.PluginIndex
import dev.planetarium.sky.pluginapi.PluginIndexEntry
import dev.planetarium.sky.pluginloader.ExternalPluginSource

/** Plugin ids reserved by the host itself (built-in compile-time plugins + debug diagnostics). */
fun reservedPluginIds(packageName: String): Set<String> =
    (PluginIndex.entries + DebugPluginEntries.entries(packageName))
        .mapTo(HashSet()) { it.meta.id }

/**
 * Boot-time external (`.skypkg`) plugin scan. Never throws — a broken store directory must not
 * block startup; diagnostics are persisted by the scanner for the settings UI to surface.
 */
fun externalPluginEntries(context: Context): List<PluginIndexEntry> =
    runCatching {
        ExternalPluginSource.scan(context, reservedPluginIds(context.packageName)).entries
    }.getOrDefault(emptyList())
