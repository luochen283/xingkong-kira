package dev.planetarium.sky

import dev.planetarium.sky.kernel.KernelServiceLocator
import dev.planetarium.sky.plugin.variables.M1DebugBackend
import dev.planetarium.sky.pluginapi.PluginDatabase
import dev.planetarium.sky.pluginapi.PluginState
import dev.planetarium.sky.pluginapi.VariableAction
import dev.planetarium.sky.pluginapi.VariableFailure
import dev.planetarium.sky.pluginapi.VariableResult
import dev.planetarium.sky.pluginapi.VariableService
import dev.planetarium.sky.pluginapi.VariableServiceBackend
import dev.planetarium.sky.pluginapi.VariableValue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope

/** Executes only precompiled diagnostics against the debug plugin's own database. */
internal object M1DiagnosticRunner {
    suspend fun run(database: PluginDatabase): String {
        val lines = mutableListOf("M1 测试回执", "版本：M1 独立测试包 1", "范围：隔离测试实例；测试模块私有加密数据库")
        var step = "初始化数据库"
        try {
            val state = mapOf("variables" to PluginState.ACTIVE, "m1_debug" to PluginState.ACTIVE)
            val locator = KernelServiceLocator { state[it] }
            val provider = locator.scopedTo("variables") { true }
            val caller = locator.scopedTo("m1_debug") { true }
            provider.register(VariableServiceBackend::class, M1DebugBackend.open(database))
            val client = checkNotNull(caller.find(VariableService::class))
            val key = "m1_debug.count"
            val previous = when (val result = client.read(key)) {
                is VariableResult.Success -> (result.record.value as? VariableValue.Whole)?.value?.toString() ?: "类型异常"
                is VariableResult.Rejected -> if (result.reason == VariableFailure.UNREGISTERED) "首次运行（未注册）" else "读取失败"
                else -> "服务不可用"
            }
            lines += "上次保存数值：$previous"
            lines += "通过：独立数据库与网关初始化"

            step = "注册与写入"
            check(client.dispatch(VariableAction.Register(key, VariableValue.Whole(0))) is VariableResult.Success)
            check(client.dispatch(VariableAction.Set(key, VariableValue.Whole(0))) is VariableResult.Success)
            lines += "通过：先注册、再写入"

            step = "并发增量"
            val results = coroutineScope {
                (1..16).map { async { client.dispatch(VariableAction.Add(key, VariableValue.Whole(1))) } }.awaitAll()
            }
            check(results.all { it is VariableResult.Success })
            val record = (client.read(key) as? VariableResult.Success)?.record ?: error("read")
            check(record.value == VariableValue.Whole(16))
            lines += "通过：16 次并发增量，结果 16"

            step = "旧版本与越权拒绝"
            check(client.dispatch(VariableAction.Set(key, VariableValue.Whole(99), record.revision - 1)) ==
                VariableResult.Rejected(VariableFailure.STALE_REVISION))
            check(client.read("other.count") == VariableResult.Rejected(VariableFailure.FORBIDDEN))
            check(caller.find(VariableServiceBackend::class) == null)
            var spoofRejected = false
            try {
                caller.register(VariableServiceBackend::class, M1DebugBackend.open(database))
            } catch (_: IllegalStateException) {
                spoofRejected = true
            }
            check(spoofRejected)
            lines += "通过：旧版本、越权及冒充提供者被拒绝"

            step = "数据库事务回滚"
            database.inTransaction {
                exec("CREATE TABLE IF NOT EXISTS m1_diag_rollback (id INTEGER PRIMARY KEY)")
                exec("DELETE FROM m1_diag_rollback")
            }
            var rolledBack = false
            try {
                database.inTransaction {
                    exec("INSERT INTO m1_diag_rollback(id) VALUES(1)")
                    error("M1 diagnostic rollback")
                }
            } catch (_: IllegalStateException) {
                rolledBack = true
            }
            check(rolledBack)
            val count = database.query("SELECT COUNT(*) AS n FROM m1_diag_rollback").single().long("n")
            check(count == 0L)
            lines += "通过：测试数据库事务失败后回滚"

            step = "重新加载已提交状态"
            provider.unregister(VariableServiceBackend::class)
            val reloaded = M1DebugBackend.open(database)
            provider.register(VariableServiceBackend::class, reloaded)
            val renewed = checkNotNull(caller.find(VariableService::class))
            check((renewed.read(key) as? VariableResult.Success)?.record?.value == VariableValue.Whole(16))
            check(client.read(key) == VariableResult.Unavailable)
            lines += "通过：重建后读取已提交值；旧引用失效"

            step = "在途调用与停用"
            provider.unregister(VariableServiceBackend::class)
            val entered = CompletableDeferred<Unit>()
            val release = CompletableDeferred<Unit>()
            provider.register(VariableServiceBackend::class, object : VariableServiceBackend {
                override suspend fun readFor(callerId: String, key: String): VariableResult {
                    entered.complete(Unit)
                    release.await()
                    return reloaded.readFor(callerId, key)
                }
                override suspend fun dispatchFor(callerId: String, action: VariableAction): VariableResult =
                    reloaded.dispatchFor(callerId, action)
            })
            val drainingClient = checkNotNull(caller.find(VariableService::class))
            coroutineScope {
                val active = async(start = CoroutineStart.UNDISPATCHED) { drainingClient.read(key) }
                entered.await()
                val stop = async(start = CoroutineStart.UNDISPATCHED) { locator.closeVariableSessionsAndDrain("variables") }
                try {
                    check(!stop.isCompleted)
                    check(drainingClient.read(key) == VariableResult.Unavailable)
                } finally {
                    release.complete(Unit)
                }
                check(active.await() is VariableResult.Success)
                stop.await()
            }
            lines += "通过：停用阻止新调用并等待在途调用"
            lines += "结果：全部通过"
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Throwable) {
            lines += "未通过：$step"
            lines += "错误类型：${failure.javaClass.simpleName}"
            lines += "结果：未全部通过，请连同操作现象反馈"
        }
        lines += "说明：这是隔离测试，不代表正式变量插件已接入。"
        return lines.joinToString("\n")
    }
}
