package dev.planetarium.sky.plugin.vocab.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import dev.planetarium.sky.plugin.vocab.core.VocabException
import dev.planetarium.sky.plugin.vocab.core.VocabService
import dev.planetarium.sky.pluginapi.PluginRoute
import dev.planetarium.sky.pluginapi.PluginScreenContext
import kotlinx.coroutines.CancellationException

/*
 * 页面共用的小部件与约定（PLUGIN_DEV_GUIDE.md 第 3 节：清晰中文、窄屏大字体、不假设颜色、不拦截系统返回）。
 */

/** 把业务异常转成可展示文案；取消异常继续向上抛。 */
internal suspend fun <T> VocabService.guarded(onError: (String) -> Unit, block: suspend VocabService.() -> T): T? =
    try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (e: VocabException) {
        onError(e.message ?: "操作失败")
        null
    } catch (e: IllegalArgumentException) {
        onError(e.message ?: "数据格式错误")
        null
    } catch (e: IllegalStateException) {
        context.logger.w("词卡学习：${e.message}")
        onError("操作失败，请返回后重试")
        null
    } catch (e: OutOfMemoryError) {
        // 内存打满转成可展示文案；放任上抛会直接杀死宿主 Activity（表现为“弹回主界面”）。
        onError("内存不足：请关闭其他页面后重试，或改用更小的数据")
        null
    } catch (e: Exception) {
        // 兜底：非预期异常（解析器越界、SQL 运行时异常等）同样只提示、不掀翻宿主。
        context.logger.w("词卡学习：${e.javaClass.simpleName}: ${e.message}")
        onError("操作失败（${e.javaClass.simpleName}）：${e.message ?: "未知错误"}")
        null
    }

internal fun PluginScreenContext.go(path: String, params: Map<String, String> = emptyMap()) {
    navigateTo(PluginRoute(pluginId, path, params))
}

/** 统一页面骨架：标题 + 可滚动内容 + 底部返回。 */
@Composable
internal fun VocabPage(
    title: String,
    screen: PluginScreenContext,
    subtitle: String? = null,
    scrollable: Boolean = true,
    content: @Composable () -> Unit,
) {
    val base = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 16.dp)
    val modifier = if (scrollable) base.verticalScroll(rememberScrollState()) else base
    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(title, style = MaterialTheme.typography.headlineSmall)
        if (subtitle != null) Text(subtitle, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        content()
        HorizontalDivider()
        OutlinedButton(onClick = { screen.navigateBack() }) { Text("返回") }
    }
}

/**
 * 懒加载列表页骨架：标题/副标题 + LazyColumn。大数据集（词条、搜索结果等）必须用它，
 * 避免 Column + verticalScroll 在滚动时对整列做 eager measure/layout（掉帧主因）。
 * 头部尾栏作为 item 参与懒加载，底栏复用 VocabPage 的「返回」。
 */
@Composable
internal fun VocabListPage(
    title: String,
    screen: PluginScreenContext,
    subtitle: String? = null,
    content: LazyListScope.() -> Unit,
) {
    val base = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 16.dp)
    LazyColumn(modifier = base, verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item(key = "page-header") {
            Column {
                Text(title, style = MaterialTheme.typography.headlineSmall)
                if (subtitle != null) {
                    Text(subtitle, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
        content()
        item(key = "page-footer") {
            HorizontalDivider()
            OutlinedButton(onClick = { screen.navigateBack() }) { Text("返回") }
        }
    }
}

@Composable
internal fun SectionTitle(text: String) {
    Text(text, style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(top = 8.dp))
}

@Composable
internal fun Message(text: String?, isError: Boolean = false) {
    if (text.isNullOrBlank()) return
    Text(
        text,
        style = MaterialTheme.typography.bodyMedium,
        color = if (isError) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
    )
}

@Composable
internal fun Hint(text: String) {
    Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
internal fun Loading(text: String = "正在读取…") {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        CircularProgressIndicator()
        Text(text)
    }
}

@Composable
internal fun KeyValueRow(label: String, value: String) {
    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Text(label, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(value)
    }
}

/** 下拉选择（标签 + 当前值按钮 + 菜单）。 */
@Composable
internal fun <T> OptionPicker(
    label: String,
    options: List<T>,
    selected: T,
    display: (T) -> String,
    enabled: Boolean = true,
    onSelect: (T) -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    Column {
        Text(label, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Box {
            OutlinedButton(onClick = { expanded = true }, enabled = enabled && options.isNotEmpty()) { Text(display(selected) + " ▾") }
            DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
                options.forEach { option ->
                    DropdownMenuItem(
                        text = { Text(display(option)) },
                        onClick = {
                            expanded = false
                            onSelect(option)
                        },
                    )
                }
            }
        }
    }
}

/** 整数步进器。 */
@Composable
internal fun NumberStepper(label: String, value: Int, min: Int, max: Int, step: Int = 1, onChange: (Int) -> Unit) {
    Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
        Text(label)
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = { onChange((value - step).coerceAtLeast(min)) }, enabled = value > min) { Text("－") }
            Text(value.toString(), style = MaterialTheme.typography.titleMedium)
            OutlinedButton(onClick = { onChange((value + step).coerceAtMost(max)) }, enabled = value < max) { Text("＋") }
        }
    }
}

@Composable
internal fun LabeledSwitch(label: String, checked: Boolean, hint: String? = null, enabled: Boolean = true, onChange: (Boolean) -> Unit) {
    Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
        Column(modifier = Modifier.weight(1f)) {
            Text(label)
            if (hint != null) Hint(hint)
        }
        Switch(checked = checked, onCheckedChange = onChange, enabled = enabled)
    }
}

/** 二次确认对话框。 */
@Composable
internal fun ConfirmDialog(title: String, text: String, confirmLabel: String = "确定", onConfirm: () -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = { Text(text) },
        confirmButton = { TextButton(onClick = onConfirm) { Text(confirmLabel) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } },
    )
}
