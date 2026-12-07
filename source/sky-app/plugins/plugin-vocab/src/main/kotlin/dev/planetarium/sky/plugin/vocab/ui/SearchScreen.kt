package dev.planetarium.sky.plugin.vocab.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.Card
import androidx.compose.material3.HorizontalDivider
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import dev.planetarium.sky.plugin.vocab.VocabPlugin
import dev.planetarium.sky.plugin.vocab.core.VocabService
import dev.planetarium.sky.plugin.vocab.data.Note
import dev.planetarium.sky.pluginapi.PluginScreenContext
import kotlinx.coroutines.launch

/**
 * 跨词书搜索（route `search`，第 3.4 节）：单词 / 释义 / 读音 / 标签模糊匹配；另有"重复的单词"清理。
 */
@Composable
internal fun SearchScreen(screen: PluginScreenContext, service: VocabService) {
    val scope = rememberCoroutineScope()
    var query by remember { mutableStateOf(screen.params["q"].orEmpty()) }
    var results by remember { mutableStateOf<List<Note>>(emptyList()) }
    var searched by remember { mutableStateOf(false) }
    var deckNames by remember { mutableStateOf<Map<Long, String>>(emptyMap()) }
    var groups by remember { mutableStateOf<List<List<Note>>?>(null) }
    var pendingDedupe by remember { mutableStateOf<List<Note>?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var message by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }

    LaunchedEffect(service) {
        service.ensureSchema()
        deckNames = service.guarded({ error = it }) { listDecks().associate { it.id to it.name } } ?: emptyMap()
        if (query.isNotBlank()) {
            results = service.guarded({ error = it }) { searchAllNotes(query) } ?: emptyList()
            searched = true
            screen.pluginContext.logger.i("跨词书搜索「$query」返回 ${results.size} 条")
        }
    }

    fun act(block: suspend VocabService.() -> String?) {
        if (busy) return
        busy = true
        scope.launch {
            try {
                val r = service.guarded({ error = it }) { block() }
                if (r != null) message = r
            } finally {
                busy = false
            }
        }
    }

    VocabListPage("搜索全部词书", screen, subtitle = "跨词书查找单词 / 释义 / 读音 / 标签；也可以找出重复的单词。") {
        item(key = "messages") {
            Column {
                Message(error, isError = true)
                Message(message)
            }
        }
        item(key = "search-row") {
        Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(value = query, onValueChange = { query = it }, label = { Text("关键词") }, singleLine = true, modifier = Modifier.weight(1f))
            OutlinedButton(onClick = {
                act {
                    error = null
                    results = searchAllNotes(query)
                    searched = true
                    screen.pluginContext.logger.i("跨词书搜索「$query」返回 ${results.size} 条")
                    null
                }
            }, enabled = !busy && query.isNotBlank()) { Text("搜索") }
        }
        }
        if (searched) {
            item(key = "search-count") {
                Text("找到 ${results.size} 条" + if (results.size >= SEARCH_LIMIT) "（只显示前 $SEARCH_LIMIT 条，请换更具体的关键词）" else "", style = MaterialTheme.typography.bodySmall)
            }
            itemsIndexed(results, key = { _, n -> n.id }) { _, n ->
                Column {
                    SearchResultRow(n, deckNames[n.deckId]) { screen.go(VocabPlugin.ROUTE_NOTE, mapOf("id" to n.id.toString())) }
                    HorizontalDivider()
                }
            }
        }

        item(key = "divider-dupes") { HorizontalDivider() }
        item(key = "dup-title") { SectionTitle("重复的单词（跨词书）") }
        item(key = "dup-hint") { Hint("同一个单词出现在多条词条里（忽略大小写与首尾空白）。「保留最早」会删除同组其余词条，连同它们的卡片与复习记录。") }
        item(key = "dup-button") { OutlinedButton(onClick = { act { groups = duplicateWordGroups(); null } }, enabled = !busy) { Text(if (groups == null) "查找重复词" else "重新查找") } }
        groups?.let { gs ->
            if (gs.isEmpty()) {
                item(key = "dup-empty") { Text("没有重复的单词。") }
            } else {
                item(key = "dup-count") { Text("共 ${gs.size} 组", style = MaterialTheme.typography.bodySmall) }
                itemsIndexed(gs, key = { _, g -> g.first().id }) { _, g ->
                    Card(modifier = Modifier.fillMaxWidth()) {
                        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(g.first().word, style = MaterialTheme.typography.titleMedium)
                            g.forEach { n ->
                                Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text((deckNames[n.deckId] ?: "？") + " · " + Format.shortDateTime(n.createdAtMs), style = MaterialTheme.typography.bodyMedium)
                                        Text(n.meaning.lineSequence().firstOrNull().orEmpty().ifBlank { "（无释义）" }, style = MaterialTheme.typography.bodySmall, maxLines = 1)
                                    }
                                    TextButton(onClick = { screen.go(VocabPlugin.ROUTE_NOTE, mapOf("id" to n.id.toString())) }) { Text("打开") }
                                }
                            }
                            OutlinedButton(onClick = { pendingDedupe = g }, enabled = !busy) { Text("保留最早的一条，删除其余 ${g.size - 1} 条") }
                        }
                    }
                }
            }
        }
    }

    pendingDedupe?.let { g ->
        ConfirmDialog(
            title = "删除「${g.first().word}」的 ${g.size - 1} 条重复词条？",
            text = "保留 ${Format.shortDateTime(g.minOf { it.createdAtMs })} 创建的那条；其余词条的卡片与复习记录一起删除，无法恢复。",
            confirmLabel = "删除",
            onConfirm = {
                pendingDedupe = null
                act {
                    val removed = dedupeKeepOldest(g.map { it.id })
                    groups = duplicateWordGroups()
                    "已删除 $removed 条"
                }
            },
            onDismiss = { pendingDedupe = null },
        )
    }
}

@Composable
private fun SearchResultRow(note: Note, deckName: String?, onOpen: () -> Unit) {
    Column(modifier = Modifier.fillMaxWidth().clickable { onOpen() }.padding(vertical = 8.dp)) {
        Text(note.word + if (note.reading.isNotBlank()) "  ${note.reading}" else "", style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium)
        Text(note.meaning.lineSequence().firstOrNull().orEmpty(), style = MaterialTheme.typography.bodyMedium, maxLines = 1)
        Hint((deckName ?: "？") + if (note.tagList.isNotEmpty()) " · ${note.tagList.joinToString(" ")}" else "")
    }
}

private const val SEARCH_LIMIT = 200
