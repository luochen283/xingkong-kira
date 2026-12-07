package dev.planetarium.sky.pluginapi

import kotlinx.coroutines.flow.StateFlow

/**
 * Kernel-mediated route targeting a plugin screen (PLAN.md Section 4.2).
 * Plugins never reference another plugin's Composable or class directly.
 */
data class PluginRoute(
    val pluginId: String,
    val path: String = "main",
    val params: Map<String, String> = emptyMap(),
) {
    fun toUriString(): String {
        val query = if (params.isEmpty()) {
            ""
        } else {
            "?" + params.entries.joinToString("&") { (k, v) -> "$k=$v" }
        }
        return "sky://plugin/$pluginId/$path$query"
    }

    companion object {
        private val ID_REGEX = Regex("^[a-z][a-z0-9_]{2,31}$")
        private val SAFE_PATH_REGEX = Regex("^[A-Za-z0-9_./-]{1,64}$")

        /**
         * Parses `sky://plugin/<id>/<path>?k=v` or `<id>/<path>`.
         * Rejects external schemes (`http://`, `https://`, `intent://`, `javascript:`) and path traversal (`..`).
         */
        fun parse(raw: String): PluginRoute? {
            val trimmed = raw.trim()
            if (trimmed.isEmpty()) return null
            val withoutScheme = when {
                trimmed.startsWith("sky://plugin/") -> trimmed.removePrefix("sky://plugin/")
                trimmed.contains("://") || trimmed.startsWith("javascript:", ignoreCase = true) -> return null
                else -> trimmed.trimStart('/')
            }

            val pathPart = withoutScheme.substringBefore('?')
            val queryPart = withoutScheme.substringAfter('?', missingDelimiterValue = "")
            val segments = pathPart.split('/').filter { it.isNotEmpty() }
            if (segments.isEmpty()) return null

            val id = segments[0]
            if (!ID_REGEX.matches(id)) return null

            val subPath = if (segments.size == 1) "main" else segments.drop(1).joinToString("/")
            if (subPath.contains("..") || !SAFE_PATH_REGEX.matches(subPath)) return null

            val parsedParams = linkedMapOf<String, String>()
            if (queryPart.isNotEmpty()) {
                queryPart.split('&').filter { it.isNotEmpty() }.forEach { pair ->
                    val k = pair.substringBefore('=').trim()
                    val v = pair.substringAfter('=', missingDelimiterValue = "").trim()
                    if (k.isNotEmpty()) {
                        parsedParams[k] = v
                    }
                }
            }
            return PluginRoute(pluginId = id, path = subPath, params = parsedParams)
        }
    }
}

/**
 * Outcome of a kernel navigation request (PLAN.md Section 4.2).
 * When the target plugin is [PluginState.DISABLED], [PluginState.QUARANTINED], or [PluginState.DATA_LOCKED],
 * kernel intercepts and renders a unified unavailable placeholder screen instead of crashing.
 */
sealed interface RouteResult {
    data class Navigated(val route: PluginRoute) : RouteResult
    data class TargetUnavailable(
        val route: PluginRoute,
        val state: PluginState,
        val reason: String,
    ) : RouteResult
    data class NotFound(val route: PluginRoute) : RouteResult
}

/**
 * Navigation controller exposed to plugins via [PluginContext.navigator].
 */
interface PluginNavigator {
    val currentRoute: StateFlow<PluginRoute?>
    fun navigate(route: PluginRoute): RouteResult
    fun navigateBack(): Boolean
}
