package dev.planetarium.sky

import dev.planetarium.sky.pluginapi.PluginContext
import dev.planetarium.sky.pluginapi.VariableAction
import dev.planetarium.sky.pluginapi.VariableFailure
import dev.planetarium.sky.pluginapi.VariableResult
import dev.planetarium.sky.pluginapi.VariableValue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope

/** Uses the real host-managed caller session and actual variables plugin, not a synthetic gateway. */
internal object M2DiagnosticRunner {
    suspend fun run(context: PluginContext): String {
        val lines = mutableListOf("M2 测试回执", "版本：M2 独立测试包 1", "范围：实际变量插件、宿主调用会话、测试安装包私有数据库")
        var step = "唤醒变量服务"
        try {
            val service = context.services.findVariableService() ?: error("变量服务不可用，检查模块是否被停用或隔离")
            lines += "通过：宿主按需唤醒变量服务"
            val key = "${context.pluginId}.m2_count"
            step = "读取先前记录"
            when (val previous = service.read(key)) {
                is VariableResult.Success -> {
                    val value = previous.record.value as? VariableValue.Whole ?: error("旧值类型不一致")
                    lines += "上次保存数值：${value.value}"
                }
                is VariableResult.Rejected -> {
                    check(previous.reason == VariableFailure.UNREGISTERED)
                    check(service.dispatch(VariableAction.Add(key, VariableValue.Whole(1))) ==
                        VariableResult.Rejected(VariableFailure.UNREGISTERED))
                    lines += "上次保存数值：首次运行（未注册）"
                    lines += "通过：未注册变量不能修改"
                }
                else -> error("读取不可用")
            }
            step = "注册和重置测试计数"
            check(service.dispatch(VariableAction.Register(key, VariableValue.Whole(0))) is VariableResult.Success)
            check(service.dispatch(VariableAction.Register(key, VariableValue.Text("conflict"))) ==
                VariableResult.Rejected(VariableFailure.REGISTRATION_CONFLICT))
            check(service.dispatch(VariableAction.Set(key, VariableValue.Whole(0))) is VariableResult.Success)
            lines += "通过：注册、冲突拒绝和写入"

            step = "并发写入"
            val writes = coroutineScope {
                (1..16).map { async { service.dispatch(VariableAction.Add(key, VariableValue.Whole(1))) } }.awaitAll()
            }
            check(writes.all { it is VariableResult.Success })
            val record = (service.read(key) as? VariableResult.Success)?.record ?: error("read")
            check(record.value == VariableValue.Whole(16))
            lines += "通过：16 次并发增量，结果 16"

            step = "权限和版本保护"
            check(service.read("other.m2_count") == VariableResult.Rejected(VariableFailure.FORBIDDEN))
            check(service.dispatch(VariableAction.Set(key, VariableValue.Whole(99), record.revision - 1)) ==
                VariableResult.Rejected(VariableFailure.STALE_REVISION))
            lines += "通过：越权和旧版本被拒绝"
            lines += "结果：全部通过"
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Throwable) {
            lines += "未通过：$step"
            lines += "错误类型：${failure.javaClass.simpleName}"
            lines += "结果：未全部通过，请连同操作现象反馈"
        }
        lines += "说明：实际变量插件接入测试；进程重启持久性需关闭应用后再次运行确认。"
        return lines.joinToString("\n")
    }
}
