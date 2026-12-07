package dev.planetarium.sky.kernel

import dev.planetarium.sky.pluginapi.PluginNavigator
import dev.planetarium.sky.pluginapi.PluginRoute
import dev.planetarium.sky.pluginapi.PluginState
import dev.planetarium.sky.pluginapi.RouteResult
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * PLAN.md Section 4.2 — Kernel-mediated Plugin Router.
 *
 * - Plugins navigate solely via `(pluginId, path, params)` and never touch another plugin's UI class.
 * - Intercepts navigation to [PluginState.DISABLED], [PluginState.QUARANTINED], or [PluginState.DATA_LOCKED]
 *   plugins and exposes [unavailableOverlay] so the host displays a unified fallback screen without crashing.
 */
class PluginRouter(
    private val stateResolver: (String) -> PluginState?,
    private val hasScreenResolver: (String, String) -> Boolean,
    private val onRouteActivated: (PluginRoute) -> Unit,
    private val isStoppingResolver: (String) -> Boolean = { false },
) : PluginNavigator {

    private val backStack = ArrayDeque<PluginRoute>()

    private val _currentRoute = MutableStateFlow<PluginRoute?>(null)
    override val currentRoute: StateFlow<PluginRoute?> = _currentRoute.asStateFlow()

    private val _unavailableOverlay = MutableStateFlow<RouteResult.TargetUnavailable?>(null)
    val unavailableOverlay: StateFlow<RouteResult.TargetUnavailable?> = _unavailableOverlay.asStateFlow()

    @Synchronized
    override fun navigate(route: PluginRoute): RouteResult {
        val state = stateResolver(route.pluginId)
            ?: return RouteResult.NotFound(route)
        if (isStoppingResolver(route.pluginId)) {
            val blocked = RouteResult.TargetUnavailable(
                route = route,
                state = PluginState.DATA_LOCKED,
                reason = "插件「${route.pluginId}」正在停止，请等待当前任务结束。",
            )
            _unavailableOverlay.value = blocked
            return blocked
        }

        when (state) {
            PluginState.DISABLED -> {
                val blocked = RouteResult.TargetUnavailable(
                    route = route,
                    state = state,
                    reason = "插件「${route.pluginId}」已被停用，可在系统设置或安全模式中开启。",
                )
                _unavailableOverlay.value = blocked
                return blocked
            }
            PluginState.UNINSTALLED -> {
                val blocked = RouteResult.TargetUnavailable(
                    route = route,
                    state = state,
                    reason = "插件「${route.pluginId}」已卸载，可在「隐私与高级设置 -> 高级设置 -> 插件管理」中重新安装。",
                )
                _unavailableOverlay.value = blocked
                return blocked
            }
            PluginState.QUARANTINED -> {
                val blocked = RouteResult.TargetUnavailable(
                    route = route,
                    state = state,
                    reason = "插件「${route.pluginId}」因连续异常已被内核自动隔离，主程序与其他模块不受影响。",
                )
                _unavailableOverlay.value = blocked
                return blocked
            }
            PluginState.DATA_LOCKED -> {
                val blocked = RouteResult.TargetUnavailable(
                    route = route,
                    state = state,
                    reason = "插件「${route.pluginId}」数据版本不兼容，已进入只读锁定保护状态以防数据损坏。",
                )
                _unavailableOverlay.value = blocked
                return blocked
            }
            PluginState.REGISTERED,
            PluginState.INACTIVE,
            PluginState.ACTIVE -> Unit
        }

        if (!hasScreenResolver(route.pluginId, route.path)) {
            return RouteResult.NotFound(route)
        }

        _unavailableOverlay.value = null
        if (backStack.lastOrNull() != route) {
            backStack.addLast(route)
        }
        _currentRoute.value = route
        onRouteActivated(route)
        return RouteResult.Navigated(route)
    }

    /** Host-only inspection of navigation history; callers cannot mutate the stack. */
    @Synchronized
    fun routeStackSnapshot(): List<PluginRoute> = backStack.toList()

    @Synchronized
    override fun navigateBack(): Boolean {
        if (_unavailableOverlay.value != null) {
            _unavailableOverlay.value = null
            return true
        }
        if (backStack.isEmpty()) {
            return false
        }
        backStack.removeLast()
        _currentRoute.value = backStack.lastOrNull()
        return true
    }

    @Synchronized
    fun evictRoutesForPlugin(pluginId: String) {
        val changed = backStack.removeAll { it.pluginId == pluginId }
        if (changed) {
            _currentRoute.value = backStack.lastOrNull()
        }
    }

    @Synchronized
    fun clearAll() {
        backStack.clear()
        _unavailableOverlay.value = null
        _currentRoute.value = null
    }
}
