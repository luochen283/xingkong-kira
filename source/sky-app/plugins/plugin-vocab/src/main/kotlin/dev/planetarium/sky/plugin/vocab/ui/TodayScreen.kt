package dev.planetarium.sky.plugin.vocab.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import dev.planetarium.sky.plugin.vocab.VocabPlugin
import dev.planetarium.sky.plugin.vocab.core.DeckOverview
import dev.planetarium.sky.plugin.vocab.core.TodayOverview
import dev.planetarium.sky.plugin.vocab.core.VocabService
import dev.planetarium.sky.plugin.vocab.core.todayOverview
import dev.planetarium.sky.plugin.vocab.generated.PluginAssets
import dev.planetarium.sky.pluginapi.AssetRef
import dev.planetarium.sky.pluginapi.HtmlContent
import dev.planetarium.sky.pluginapi.HtmlMode
import dev.planetarium.sky.pluginapi.PluginScreenContext
import java.util.Locale

/**
 * 今日词卡（主票面板）。
 *
 * 票面本身由**受限制的前端模板**绘制：`plugin-assets/html/today/` 里的 `index.html` + `today.css`，
 * 经宿主 `HtmlContent(HtmlMode.Live)` 在沙箱 WebView 内渲染（无 JavaScript、无外网引用、无内联事件，
 * 由 `HtmlAndScriptStaticScanner` 在编译期强制）。数据通过 `{{参数}}` 占位符注入。
 *
 * 沙箱里 HTML 收不到点击（`shouldOverrideUrlLoading` 一律拦截、脚本全禁），所以两个操作按钮的
 * **点击热区由本文件的 Compose 图层压在票面底部**；热区几何与 `today.css` 中的
 * `.action-row`（高 92px、左右内边距 14px、列间距 10px）严格对应，改样式时两边必须同步。
 */
@Composable
internal fun TodayScreen(screen: PluginScreenContext, service: VocabService) {
    var overview by remember { mutableStateOf<TodayOverview?>(null) }
    var decks by remember { mutableStateOf<DeckTotals?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(service) {
        service.ensureSchema()
        overview = service.guarded({ error = it }) { todayOverview() }
        decks = service.guarded({ }) { deckOverviews() }?.let { DeckTotals.from(it) }
    }

    val ticketRef = remember(service) {
        runCatching { service.context.assets.bundled(PluginAssets.Html.today) }.getOrNull()
    }

    Box(
        modifier = Modifier.fillMaxSize(),
        contentAlignment = Alignment.TopCenter,
    ) {
        val o = overview
        when {
            error != null -> Message(error, isError = true)
            o == null -> Text("正在读取…", color = Ink, style = MaterialTheme.typography.bodyMedium)
            !o.hasDecks -> EmptyState(screen)
            ticketRef == null -> Text(
                "当前构建缺少主票模板（html/today），请重新安装。",
                color = Ink,
                style = MaterialTheme.typography.bodyMedium,
            )
            else -> TodayTicket(
                overview = o,
                decks = decks ?: DeckTotals(title = "词卡", code = "DECK", meta = "词书读取失败", total = 0, seen = 0),
                ticketRef = ticketRef,
                onLearn = { screen.go(VocabPlugin.ROUTE_LEARN) },
                onReview = { screen.go(VocabPlugin.ROUTE_REVIEW) },
            )
        }
    }
}

// ------------------------------------------------------------------
// 数据：把词书列表换算成票面需要的几个量（名字 / 编号 / 总词条 / 已点亮）
// ------------------------------------------------------------------

private data class DeckTotals(
    val title: String,
    val code: String,
    val meta: String,
    val total: Int,
    val seen: Int,
) {
    val percent: Int get() = if (total <= 0) 0 else (seen * 100 / total).coerceIn(0, 100)

    companion object {
        fun from(list: List<DeckOverview>): DeckTotals {
            val total = list.sumOf { it.counts.notes }
            val seen = (total - list.sumOf { it.counts.newCards }).coerceAtLeast(0)
            return if (list.size == 1) {
                val deck = list.first().deck
                DeckTotals(
                    title = deck.name,
                    code = "DECK-${deck.id.toString().padStart(2, '0')}",
                    meta = "DECK-${deck.id.toString().padStart(2, '0')} · $total 词条",
                    total = total,
                    seen = seen,
                )
            } else {
                DeckTotals(
                    title = "全部词书",
                    code = "ALL ×${list.size}",
                    meta = "ALL · ${list.size} 词书 · $total 词条",
                    total = total,
                    seen = seen,
                )
            }
        }
    }
}

// ------------------------------------------------------------------
// 票面：受限 HTML 模板 + 底部 Compose 点击热区
// ------------------------------------------------------------------

@Composable
private fun TodayTicket(
    overview: TodayOverview,
    decks: DeckTotals,
    ticketRef: AssetRef,
    onLearn: () -> Unit,
    onReview: () -> Unit,
) {
    val params = remember(overview, decks) {
        val percent = decks.percent
        mapOf(
            "code" to decks.code,
            "title" to decks.title,
            "meta" to decks.meta,
            "seen" to decks.seen.toString(),
            "total" to decks.total.toString(),
            "percent" to percent.toString(),
            "ly" to String.format(Locale.US, "%.1f", percent * 0.25f),
            "learnSub" to ((if (overview.hasActiveLearn) "继续 · NEW " else "NEW · ") + overview.toLearn),
            "reviewSub" to ((if (overview.hasActiveReview) "继续 · DUE " else "DUE · ") + overview.dueNow),
        )
    }

    Box(modifier = Modifier.fillMaxSize()) {
        HtmlContent(
            ref = ticketRef,
            mode = HtmlMode.Live,
            params = params,
            modifier = Modifier.fillMaxSize(),
        )
        // 与 today.css 的 .action-row 完全对齐：左右 14px、下 12px、高 92px、列间距 10px。
        Row(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .padding(start = 14.dp, end = 14.dp, bottom = 12.dp)
                .height(92.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            TicketHitArea(label = "学习", onClick = onLearn, modifier = Modifier.weight(1f))
            TicketHitArea(label = "复习", onClick = onReview, modifier = Modifier.weight(1f))
        }
    }
}

/** 透明热区：票面按钮的视觉在 HTML 里，点击语义（无障碍 + 涟漪关闭）留在 Compose。 */
@Composable
private fun TicketHitArea(
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val interaction = remember { MutableInteractionSource() }
    Box(
        modifier = modifier.clickable(
            interactionSource = interaction,
            indication = null,
            onClickLabel = label,
            role = Role.Button,
            onClick = onClick,
        ),
    )
}

// ------------------------------------------------------------------
// 兜底页面
// ------------------------------------------------------------------

@Composable
private fun EmptyState(screen: PluginScreenContext) {
    Column(
        modifier = Modifier.fillMaxSize(),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text("还没有词书。先创建词书并导入单词。", color = Ink)
        TextButton(onClick = { screen.go(VocabPlugin.ROUTE_DECKS) }) { Text("去「词书与导入」") }
    }
}

private val Ink = Color(0xFFF2F8F6)
