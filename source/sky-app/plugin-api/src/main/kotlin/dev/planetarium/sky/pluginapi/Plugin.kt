package dev.planetarium.sky.pluginapi

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import kotlin.reflect.KClass

/**
 * 插件子入口在观星台壳层中的导航承载分类：
 * - [MAIN_TICKET]：偏向「交互服务性」（例如番茄钟倒计时控制、计时参数设置、自带星图联动），
 *   从侧边副券点击后回到主界面（主票毛玻璃面板或插件星图）直接交互。
 * - [SUB_TICKET]：偏向「功能性」（例如星辉代币银行账本、兑换商店、藏品档案），
 *   从侧边副券点击后展开通用联票页（Sub-Ticket）承载完整功能模块。
 */
enum class PluginSurfaceTarget {
    MAIN_TICKET,
    SUB_TICKET,
}

/**
 * Home-screen / drawer navigation entry contributed by a plugin during [Plugin.register].
 *
 * 交互规范：
 * 1. 每个声明了 [HomeEntrySpec] 的业务插件在侧边副券目录中独立占据一个一级项；
 * 2. 若插件包含多个子入口或子设置，点击一级项时直接在副券内原位展开二级选项列表；
 * 3. 点击具体二级子项时，按 [target] 自动路由至主票（[PluginSurfaceTarget.MAIN_TICKET]）或联票（[PluginSurfaceTarget.SUB_TICKET]）。
 */
data class HomeEntrySpec(
    val title: String,
    val subtitle: String = "",
    val routePath: String = "main",
    val badgeCode: String = "",
    val target: PluginSurfaceTarget = PluginSurfaceTarget.MAIN_TICKET,
    val iconSymbol: String = "#icon-starburst",
    val chartId: String? = null,
    val secCode: String = "",
)

/**
 * Scoped render context passed to a plugin's `@Composable` screen.
 * Exposes zero raw Android `Context` or Activity internals (PLAN.md Section 3).
 */
@Stable
interface PluginScreenContext {
    val pluginId: String
    val routePath: String
    val params: Map<String, String>
    val pluginContext: PluginContext

    fun navigateTo(route: PluginRoute): RouteResult
    fun navigateBack(): Boolean
}

/**
 * Lightweight registration collector invoked during cold start (`< 5ms` budget, PLAN.md 4.1).
 * Plugins register routes and home entries here without performing any I/O or initialization.
 */
interface PluginRegistry {
    fun registerHomeEntry(entry: HomeEntrySpec)
    fun registerScreen(routePath: String, content: @Composable (PluginScreenContext) -> Unit)
    fun <E : PluginEvent> subscribeEventType(eventType: KClass<E>)
    fun registerTaskHandler(taskType: String, handler: PluginBackgroundTaskHandler) {}
    fun registerOutputPort(spec: OutputPortSpec) {}
    fun registerInputPort(spec: InputPortSpec, handler: PluginPortHandler) {}
}

/**
 * Core plugin lifecycle contract (PLAN.md Section 4.1).
 *
 * - [register]: Runs synchronously during registration (`< 5ms`); declares routes and home entries only.
 * - [activate]: Runs lazily on first user entry or scheduled trigger; receives [PluginContext].
 * - [deactivate]: Runs when leaving active state, disabling, or quarantining; kernel cancels `pluginScope`.
 */
interface Plugin {
    val manifest: PluginManifestMeta

    fun register(registry: PluginRegistry)

    suspend fun activate(context: PluginContext)

    suspend fun deactivate()

    /**
     * Memory pressure forwarding hook (`PLAN.md` Section 8).
     * Invoked before or alongside automatic deactivation when the OS signals `onTrimMemory`.
     */
    fun onMemoryPressure(level: Int) {}

    /**
     * Self-contained plugin data migration hook (`PLAN.md` Section 6.4 & Section 12).
     * Invoked inside the kernel's pre-migration hot-snapshot + automatic rollback guard
     * whenever persisted `dataVersion < manifest.dataVersion` before [activate] runs.
     */
    suspend fun migrateData(fromVersion: Int, toVersion: Int, context: PluginContext) {}

    /**
     * 可选的壳层交互动作处理器：
     * 当插件在主票毛玻璃或联票页挂载了交互/功能视图时，可通过内核受控转发动作（如保存计时设置、发放或兑换代币），
     * 在插件自身的隔离 [PluginContext] 内读写加密 KV / SQLCipher 数据库并返回最新 JSON 快照。
     */
    suspend fun handleShellAction(
        action: String,
        payloadJson: String,
        context: PluginContext,
    ): String? = null
}
