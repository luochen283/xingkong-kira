package dev.planetarium.sky.plugin.vocab.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import dev.planetarium.sky.plugin.vocab.VocabPlugin
import dev.planetarium.sky.plugin.vocab.core.DeckOverview
import dev.planetarium.sky.plugin.vocab.core.VocabService
import dev.planetarium.sky.pluginapi.PluginScreenContext
import kotlinx.coroutines.launch

/** 词书列表（附录 A）：词书卡片 + 新建 + 导入导出入口。 */
@Composable
internal fun DecksScreen(screen: PluginScreenContext, service: VocabService) {
    val scope = rememberCoroutineScope()
    var decks by remember { mutableStateOf<List<DeckOverview>?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var creating by remember { mutableStateOf(false) }
    var reloadKey by remember { mutableStateOf(0) }

    LaunchedEffect(service, reloadKey) {
        service.ensureSchema()
        decks = service.guarded({ error = it }) { deckOverviews() }
    }

    VocabPage("词书与导入", screen, subtitle = "管理词书、词条，粘贴文本导入，导出到 Anki 或备份。") {
        Message(error, isError = true)
        val list = decks
        when {
            list == null -> Loading()
            list.isEmpty() -> Text("还没有词书。新建一本后可以手动添加词条，或从文本导入。")
            else -> list.forEach { item -> DeckCard(screen, item) }
        }
        Row(modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = { creating = true }) { Text("新建词书") }
            OutlinedButton(onClick = { screen.go(VocabPlugin.ROUTE_IMPORT) }) { Text("文本导入") }
            OutlinedButton(onClick = { screen.go(VocabPlugin.ROUTE_EXPORT) }) { Text("导出 / 备份") }
            OutlinedButton(onClick = { screen.go(VocabPlugin.ROUTE_SEARCH) }) { Text("搜索全部") }
            OutlinedButton(onClick = { reloadKey++ }) { Text("刷新") }
        }
    }

    if (creating) {
        var name by remember { mutableStateOf("") }
        var description by remember { mutableStateOf("") }
        var dialogError by remember { mutableStateOf<String?>(null) }
        AlertDialog(
            onDismissRequest = { creating = false },
            title = { Text("新建词书") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(value = name, onValueChange = { if (it.length <= 64) name = it }, label = { Text("名称") }, singleLine = true)
                    OutlinedTextField(value = description, onValueChange = { if (it.length <= 200) description = it }, label = { Text("说明（可留空）") })
                    Message(dialogError, isError = true)
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    scope.launch {
                        val created = service.guarded({ dialogError = it }) { createDeck(name, description) }
                        if (created != null) {
                            creating = false
                            reloadKey++
                        }
                    }
                }) { Text("创建") }
            },
            dismissButton = { TextButton(onClick = { creating = false }) { Text("取消") } },
        )
    }
}

@Composable
private fun DeckCard(screen: PluginScreenContext, item: DeckOverview) {
    val deck = item.deck
    val c = item.counts
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(deck.name + if (deck.archived) "（已归档）" else "", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
            if (deck.description.isNotBlank()) Hint(deck.description)
            Text("词条 ${c.notes} · 新卡 ${c.newCards} · 学习中 ${c.learning} · 复习 ${c.review}" + if (c.suspended > 0) " · 暂停 ${c.suspended}" else "")
            Text(if (c.dueNow > 0) "现在可复习 ${c.dueNow} 张" else "没有到期卡片", color = MaterialTheme.colorScheme.primary)
            Row(modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = { screen.go(VocabPlugin.ROUTE_DECK, mapOf("id" to deck.id.toString())) }) { Text("打开") }
                OutlinedButton(onClick = { screen.go(VocabPlugin.ROUTE_LEARN, mapOf("deck" to deck.id.toString())) }, enabled = c.newCards > 0) { Text("学习") }
                OutlinedButton(onClick = { screen.go(VocabPlugin.ROUTE_REVIEW, mapOf("deck" to deck.id.toString())) }, enabled = c.dueNow > 0) { Text("复习") }
            }
        }
    }
}
