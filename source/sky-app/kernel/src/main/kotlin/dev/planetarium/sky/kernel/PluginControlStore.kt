package dev.planetarium.sky.kernel

import dev.planetarium.sky.capabilities.security.AtomicFileIo
import dev.planetarium.sky.pluginapi.PluginIndexEntry
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.nio.charset.StandardCharsets

@Serializable
data class PluginControlState(
    val disabledIds: Set<String> = emptySet(),
    val uninstalledIds: Set<String> = emptySet(),
    val initializedPluginIds: Set<String> = emptySet(),
    val quarantinedIds: Set<String> = emptySet(),
    val quarantineReasons: Map<String, String> = emptyMap(),
    val renderQualityMode: String = "ultra",
    val lastShellAssetVersionCode: Int = 0,
)

/**
 * Persists plugin enablement, uninstall status, crash-quarantine records, starfield clarity tier,
 * and WebView shell cache version across Safe Mode transitions and restarts (`PLAN.md` 4.3, 4.4, & 6.3).
 *
 * Stored atomically in `filesDir/kernel/plugin_control_state.json`.
 */
class PluginControlStore(
    private val stateFile: File,
) {
    companion object {
        private val json = Json {
            ignoreUnknownKeys = true
            encodeDefaults = true
        }

        fun normalizeRenderQualityMode(mode: String): String = when (mode.trim().lowercase()) {
            "fluent" -> "fluent"
            "extreme" -> "extreme"
            else -> "ultra"
        }
    }

    @Synchronized
    fun load(): PluginControlState {
        if (!stateFile.isFile) return PluginControlState()
        return runCatching {
            val raw = stateFile.readText(StandardCharsets.UTF_8)
            json.decodeFromString(PluginControlState.serializer(), raw)
        }.getOrDefault(PluginControlState())
    }

    /**
     * Seeds newly discovered non-default plugins (`meta.defaultEnabled == false`) into [PluginControlState.disabledIds]
     * exactly once on first discovery, while preserving all subsequent user enable/disable/uninstall choices.
     */
    @Synchronized
    fun loadAndInitializeDefaults(entries: List<PluginIndexEntry>): PluginControlState {
        val current = load()
        val newlyDiscovered = entries.filter { it.meta.id !in current.initializedPluginIds }
        if (newlyDiscovered.isEmpty()) return current

        val seededDisabled = current.disabledIds.toMutableSet()
        for (entry in newlyDiscovered) {
            if (!entry.meta.defaultEnabled && entry.meta.id !in current.uninstalledIds) {
                seededDisabled += entry.meta.id
            }
        }
        val updated = current.copy(
            disabledIds = seededDisabled,
            initializedPluginIds = current.initializedPluginIds + newlyDiscovered.map { it.meta.id },
        )
        saveState(updated)
        return load()
    }

    @Synchronized
    fun saveState(next: PluginControlState) {
        val normalized = next.copy(
            disabledIds = next.disabledIds.toSortedSet(),
            uninstalledIds = next.uninstalledIds.toSortedSet(),
            initializedPluginIds = next.initializedPluginIds.toSortedSet(),
            quarantinedIds = next.quarantinedIds.toSortedSet(),
            renderQualityMode = normalizeRenderQualityMode(next.renderQualityMode),
        )
        runCatching {
            val bytes = json.encodeToString(PluginControlState.serializer(), normalized)
                .toByteArray(StandardCharsets.UTF_8)
            AtomicFileIo.writeBytesAtomic(stateFile, bytes)
        }
    }

    @Synchronized
    fun save(
        disabledIds: Set<String>,
        quarantinedIds: Set<String>,
        quarantineReasons: Map<String, String> = load().quarantineReasons.filterKeys { it in quarantinedIds },
        uninstalledIds: Set<String>? = null,
    ) {
        val prev = load()
        saveState(
            prev.copy(
                disabledIds = disabledIds,
                uninstalledIds = uninstalledIds ?: prev.uninstalledIds,
                quarantinedIds = quarantinedIds,
                quarantineReasons = quarantineReasons.filterKeys { it in quarantinedIds },
            )
        )
    }

    @Synchronized
    fun updateRenderQualityMode(mode: String): String {
        val normalized = normalizeRenderQualityMode(mode)
        val prev = load()
        if (prev.renderQualityMode != normalized) {
            saveState(prev.copy(renderQualityMode = normalized))
        }
        return normalized
    }

    @Synchronized
    fun markShellAssetVersionVerified(versionCode: Int): Boolean {
        val prev = load()
        val changed = prev.lastShellAssetVersionCode != versionCode
        if (changed) {
            saveState(prev.copy(lastShellAssetVersionCode = versionCode))
        }
        return changed
    }
}
