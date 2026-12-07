package dev.planetarium.sky.plugin.vocab.verification

import dev.planetarium.sky.pluginapi.BackgroundPolicy
import dev.planetarium.sky.pluginapi.Permission
import dev.planetarium.sky.pluginapi.PluginContext
import dev.planetarium.sky.pluginapi.PluginDatabase
import dev.planetarium.sky.pluginapi.PluginManifestMeta
import dev.planetarium.sky.pluginapi.testing.FakeDocumentPicker
import dev.planetarium.sky.pluginapi.testing.FakePluginContext
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers

/**
 * 【真实 SQLite 测试】其余能力全部委托给官方 [FakePluginContext]（kv / storage / clipboard / pipes / logger），
 * 只把 database 换成真实 SQLite，用来验证仓储 SQL 与事务边界。
 */
class SqlitePluginContext(
    val fake: FakePluginContext,
    val jdbc: JdbcPluginDatabase = JdbcPluginDatabase(),
) : PluginContext by fake {

    override val database: PluginDatabase get() = jdbc

    /** 文件选择替身（宿主契约 PluginContext.documents）：与 fake.documents 共享同一实例。 */
    override val documents: FakeDocumentPicker get() = fake.documents

    companion object {
        val MANIFEST = PluginManifestMeta(
            id = "vocab",
            displayName = "词卡学习",
            packageName = "dev.planetarium.sky.plugin.vocab",
            dataVersion = 1,
            sensitive = false,
            background = BackgroundPolicy.Deferrable,
            permissions = setOf(Permission.POST_NOTIFICATIONS),
            defaultEnabled = true,
        )

        fun create(dispatcher: CoroutineDispatcher = Dispatchers.Unconfined): SqlitePluginContext =
            SqlitePluginContext(FakePluginContext(manifest = MANIFEST, dispatcher = dispatcher))
    }
}
