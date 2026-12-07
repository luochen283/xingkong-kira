package dev.planetarium.sky.plugin.vocab

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import dev.planetarium.sky.plugin.vocab.core.DailyReminder
import dev.planetarium.sky.plugin.vocab.core.VocabService
import dev.planetarium.sky.plugin.vocab.core.runDailyReminder
import dev.planetarium.sky.plugin.vocab.core.scheduleReminder
import dev.planetarium.sky.plugin.vocab.data.VocabSchema
import dev.planetarium.sky.plugin.vocab.data.VocabSettings
import dev.planetarium.sky.plugin.vocab.ext.VocabExtension
import dev.planetarium.sky.plugin.vocab.ui.CardInfoScreen
import dev.planetarium.sky.plugin.vocab.ui.DeckDetailScreen
import dev.planetarium.sky.plugin.vocab.ui.DecksScreen
import dev.planetarium.sky.plugin.vocab.ui.ExportScreen
import dev.planetarium.sky.plugin.vocab.ui.ImportScreen
import dev.planetarium.sky.plugin.vocab.ui.LearnScreen
import dev.planetarium.sky.plugin.vocab.ui.NoteEditScreen
import dev.planetarium.sky.plugin.vocab.ui.ReviewScreen
import dev.planetarium.sky.plugin.vocab.ui.SearchScreen
import dev.planetarium.sky.plugin.vocab.ui.SettingsScreen
import dev.planetarium.sky.plugin.vocab.ui.StatsScreen
import dev.planetarium.sky.plugin.vocab.ui.TodayScreen
import dev.planetarium.sky.pluginapi.HomeEntrySpec
import dev.planetarium.sky.pluginapi.Plugin
import dev.planetarium.sky.pluginapi.PluginContext
import dev.planetarium.sky.pluginapi.PluginManifestMeta
import dev.planetarium.sky.pluginapi.PluginRegistry
import dev.planetarium.sky.pluginapi.PluginScreenContext
import dev.planetarium.sky.pluginapi.PluginSurfaceTarget
import dev.planetarium.sky.pluginapi.TaskResult

/**
 * 词卡学习插件入口（计划第 3、8、9、10、13 节）。这里是本体与拓展区唯一的装配点：
 *
 * - 本体（core / data / session / compat / ui）：6 个入口、12 个路由、每日提醒后台任务、建表 / 迁移；只用宿主能力（PluginContext），
 *   不知道管道、连线与其他插件的存在；
 * - 拓展区（`ext/`）：端口声明与处理器、事件 → Event-Pipe v2 管道、发音 → `pronounce_out`（`BlobRef` 零堆拷贝句柄）。
 *   `newService` 把拓展区的两个出口实现注入本体；没有连线时它们是空操作，本体行为不变。
 * - activate()：建表并缓存会话级 Service；所有数据变更在发生当下落库（AGENTS.md 红线 7）。
 */
class VocabPlugin : Plugin {

    override val manifest: PluginManifestMeta = GeneratedManifest.META

    @Volatile
    private var active: VocabService? = null

    /** 页面与端口处理器共用的 Service：同一 PluginContext 复用，停用后不保留旧引用。 */
    internal fun serviceFor(context: PluginContext): VocabService {
        val current = active
        if (current != null && current.context === context) return current
        return newService(context).also { active = it }
    }

    private fun newService(context: PluginContext): VocabService = VocabService(
        context = context,
        events = VocabExtension.events(context),
        pronunciation = VocabExtension.pronunciation(context),
    )

    override fun register(registry: PluginRegistry) {
        // ---- 本体：入口与路由 ----
        registry.registerHomeEntry(HomeEntrySpec(title = "今日词卡", subtitle = "待学与待复习概览", routePath = ROUTE_TODAY, target = PluginSurfaceTarget.MAIN_TICKET))
        registry.registerHomeEntry(HomeEntrySpec(title = "开始学习", subtitle = "按每日额度学习新词", routePath = ROUTE_LEARN, target = PluginSurfaceTarget.SUB_TICKET))
        registry.registerHomeEntry(HomeEntrySpec(title = "开始复习", subtitle = "按记忆曲线复习到期词卡", routePath = ROUTE_REVIEW, target = PluginSurfaceTarget.SUB_TICKET))
        registry.registerHomeEntry(HomeEntrySpec(title = "词书与导入", subtitle = "管理词书、导入导出", routePath = ROUTE_DECKS, target = PluginSurfaceTarget.SUB_TICKET))
        registry.registerHomeEntry(HomeEntrySpec(title = "统计", subtitle = "进度、预测与保留率", routePath = ROUTE_STATS, target = PluginSurfaceTarget.SUB_TICKET))
        registry.registerHomeEntry(HomeEntrySpec(title = "设置", subtitle = "额度、保留率与算法参数", routePath = ROUTE_SETTINGS, target = PluginSurfaceTarget.SUB_TICKET))

        for (route in ALL_ROUTES) {
            registry.registerScreen(route) { screen -> RouteScreen(screen, route) }
        }

        // ---- 本体：每日提醒后台任务（计划第 9 节）。宿主到点会先 activate 再调这里，所以 active 已就绪 ----
        registry.registerTaskHandler(DailyReminder.TASK_TYPE) { _, params ->
            val service = active ?: return@registerTaskHandler TaskResult.FAILURE
            service.runDailyReminder(params[DailyReminder.PARAM_TARGET_MS]?.toLongOrNull())
        }

        // ---- 拓展区：端口（无连线时零影响） ----
        VocabExtension.register(registry) { ctx -> serviceFor(ctx) }
    }

    override suspend fun activate(context: PluginContext) {
        val service = newService(context)
        service.ensureSchema()
        active = service
        // 提醒开着就把下一次排上（按 taskId 覆盖，不会重复）；关着则确保没有残留任务
        service.scheduleReminder()
        context.logger.i("词卡学习 $VERSION 已激活，数据版本 ${VocabSchema.DATA_VERSION}")
    }

    override suspend fun deactivate() {
        active = null
    }

    override suspend fun migrateData(fromVersion: Int, toVersion: Int, context: PluginContext) {
        // V1 没有历史版本。后续只做 ADD COLUMN / 新建表 / 回填，禁止删列；每个迁移配 FakePluginDatabase 语句录制测试。
        require(fromVersion >= 1 && toVersion == VocabSchema.DATA_VERSION) { "不支持的数据迁移 $fromVersion -> $toVersion" }
    }

    // ------------------------------------------------------------------
    // 路由
    // ------------------------------------------------------------------

    @Composable
    private fun RouteScreen(screen: PluginScreenContext, route: String) {
        val service = serviceFor(screen.pluginContext)
        when (route) {
            ROUTE_TODAY -> TodayScreen(screen, service)
            ROUTE_LEARN -> LearnScreen(screen, service)
            ROUTE_REVIEW -> ReviewScreen(screen, service)
            ROUTE_DECKS -> DecksScreen(screen, service)
            ROUTE_DECK -> DeckDetailScreen(screen, service)
            ROUTE_NOTE -> NoteEditScreen(screen, service)
            ROUTE_IMPORT -> ImportScreen(screen, service)
            ROUTE_EXPORT -> ExportScreen(screen, service)
            ROUTE_STATS -> StatsScreen(screen, service)
            ROUTE_CARD_INFO -> CardInfoScreen(screen, service)
            ROUTE_SETTINGS -> SettingsScreen(screen, service)
            ROUTE_SEARCH -> SearchScreen(screen, service)
            else -> Column(modifier = Modifier.fillMaxWidth().padding(20.dp)) {
                Text("页面「$route」不存在。")
                OutlinedButton(onClick = { screen.navigateBack() }) { Text("返回") }
            }
        }
    }

    companion object {
        /** 发布版本（显示在设置页底部与激活日志里；与交付文档的迭代号无关）。 */
        const val VERSION = "0.8.0"

        const val ROUTE_TODAY = "today"
        const val ROUTE_LEARN = "learn"
        const val ROUTE_REVIEW = "review"
        const val ROUTE_DECKS = "decks"
        const val ROUTE_DECK = "deck"
        const val ROUTE_NOTE = "note"
        const val ROUTE_IMPORT = "import"
        const val ROUTE_EXPORT = "export"
        const val ROUTE_STATS = "stats"
        const val ROUTE_CARD_INFO = "card_info"
        const val ROUTE_SETTINGS = "settings"
        const val ROUTE_SEARCH = "search"
        val ALL_ROUTES = listOf(
            ROUTE_TODAY, ROUTE_LEARN, ROUTE_REVIEW, ROUTE_DECKS, ROUTE_DECK, ROUTE_NOTE,
            ROUTE_IMPORT, ROUTE_EXPORT, ROUTE_STATS, ROUTE_CARD_INFO, ROUTE_SETTINGS, ROUTE_SEARCH,
        )

        const val KV_NEW_PER_DAY = VocabSettings.KEY_NEW_PER_DAY
    }
}
