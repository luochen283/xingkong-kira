package dev.planetarium.sky.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import dev.planetarium.sky.kernel.PluginManager
import dev.planetarium.sky.kernel.PluginRuntimeSnapshot
import dev.planetarium.sky.pluginapi.PluginRoute
import dev.planetarium.sky.pluginapi.PluginState
import dev.planetarium.sky.pluginapi.PluginSurfaceTarget

internal data class MainTicketChoice(val route: PluginRoute, val title: String, val subtitle: String)

internal fun mainTicketChoices(snapshots: List<PluginRuntimeSnapshot>): List<MainTicketChoice> =
    snapshots.asSequence()
        .filter { !it.isStopping && !it.stopFailed && it.state in setOf(PluginState.REGISTERED, PluginState.INACTIVE, PluginState.ACTIVE) }
        .flatMap { snap ->
            snap.homeEntries.asSequence().filter {
                it.target == PluginSurfaceTarget.MAIN_TICKET && it.routePath in snap.registeredRoutes
            }.map { entry ->
                MainTicketChoice(
                    PluginRoute(snap.meta.id, entry.routePath),
                    entry.title.ifBlank { snap.meta.displayName },
                    entry.subtitle,
                )
            }
        }
        .distinctBy { it.route.pluginId to it.route.path }
        .toList()

/**
 * Resolves the active `MAIN_TICKET` entry route by walking same-plugin ancestors in [stack],
 * symmetric to [subTicketEntryRoute] so internal sub-screen navigation inside a main-ticket
 * plugin stays docked inside the frosted main-ticket slot instead of escaping to full-screen overlay.
 */
internal fun mainTicketEntryRoute(
    route: PluginRoute?,
    snapshots: List<PluginRuntimeSnapshot>,
    stack: List<PluginRoute> = if (route != null) listOf(route) else emptyList(),
): PluginRoute? {
    if (route == null || stack.lastOrNull() != route) return null
    val snap = snapshots.firstOrNull { it.meta.id == route.pluginId } ?: return null
    if (snap.isStopping || snap.stopFailed ||
        snap.state !in setOf(PluginState.REGISTERED, PluginState.INACTIVE, PluginState.ACTIVE) ||
        route.path !in snap.registeredRoutes
    ) return null
    for (ancestor in stack.asReversed()) {
        if (ancestor.pluginId != route.pluginId) break
        val target = snap.homeEntries.firstOrNull {
            it.routePath == ancestor.path && it.routePath in snap.registeredRoutes
        }?.target
        if (target == PluginSurfaceTarget.SUB_TICKET) return null
        if (target == PluginSurfaceTarget.MAIN_TICKET) return ancestor
    }
    return null
}

/** Classification uses declarations, not caller-supplied Web messages. */
internal fun isMainTicketRoute(
    route: PluginRoute?,
    snapshots: List<PluginRuntimeSnapshot>,
    stack: List<PluginRoute> = if (route != null) listOf(route) else emptyList(),
): Boolean = mainTicketEntryRoute(route, snapshots, stack) != null

/** Only a selected, available main-ticket entry (or its same-plugin sub-screen) may cover the Web ticket. */
internal fun shouldShowMainTicketPanel(
    route: PluginRoute?,
    snapshots: List<PluginRuntimeSnapshot>,
    hasBounds: Boolean,
    hasNativeOverlay: Boolean,
    hasShellOverlay: Boolean,
    stack: List<PluginRoute> = if (route != null) listOf(route) else emptyList(),
): Boolean {
    if (!hasBounds || hasNativeOverlay || hasShellOverlay || route == null) return false
    val entry = mainTicketEntryRoute(route, snapshots, stack) ?: return false
    return mainTicketChoices(snapshots).any {
        it.route.pluginId == entry.pluginId && it.route.path == entry.path
    }
}

/** Internal screens inherit the nearest declared surface in their same-plugin stack. */
internal fun subTicketEntryRoute(
    route: PluginRoute?,
    snapshots: List<PluginRuntimeSnapshot>,
    stack: List<PluginRoute>,
): PluginRoute? {
    if (route == null || stack.lastOrNull() != route) return null
    val snap = snapshots.firstOrNull { it.meta.id == route.pluginId } ?: return null
    if (snap.isStopping || snap.stopFailed ||
        snap.state !in setOf(PluginState.REGISTERED, PluginState.INACTIVE, PluginState.ACTIVE) ||
        route.path !in snap.registeredRoutes
    ) return null
    for (ancestor in stack.asReversed()) {
        if (ancestor.pluginId != route.pluginId) break
        val target = snap.homeEntries.firstOrNull {
            it.routePath == ancestor.path && it.routePath in snap.registeredRoutes
        }?.target
        if (target == PluginSurfaceTarget.MAIN_TICKET) return null
        if (target == PluginSurfaceTarget.SUB_TICKET) return ancestor
    }
    return null
}

internal fun isSubTicketRoute(route: PluginRoute?, snapshots: List<PluginRuntimeSnapshot>): Boolean =
    route != null && subTicketEntryRoute(route, snapshots, listOf(route)) != null

/** Ticket slots have dark backing but are not Material Surfaces; establish their content color. */
@Composable
private fun TicketPluginContent(content: @Composable () -> Unit) {
    CompositionLocalProvider(LocalContentColor provides MaterialTheme.colorScheme.onSurface, content = content)
}

@Composable
internal fun SubTicketPanel(
    manager: PluginManager,
    snapshots: List<PluginRuntimeSnapshot>,
    route: PluginRoute,
    modifier: Modifier = Modifier,
) {
    val snap = snapshots.firstOrNull { it.meta.id == route.pluginId }
    val content = remember(route, snap?.state) { manager.getScreenComposable(route.pluginId, route.path) }
    val context = remember(route, snap?.state) { manager.buildScreenContext(route) }
    Box(modifier = modifier.clipToBounds()) {
        if (snap?.state == PluginState.ACTIVE && !snap.isStopping && !snap.stopFailed && content != null && context != null) {
            TicketPluginContent { key(context.pluginId, context.routePath, context.params) { content(context) } }
        } else {
            Text("正在打开模块…", color = Color.White, style = MaterialTheme.typography.bodyMedium)
        }
    }
}

/** Lives only inside the measured Web shell slot, never on top of the drawer or another page. */
@Composable
internal fun MainTicketPanel(
    manager: PluginManager,
    snapshots: List<PluginRuntimeSnapshot>,
    route: PluginRoute?,
    entryRoute: PluginRoute? = route,
    modifier: Modifier = Modifier,
) {
    // The side ticket owns selection. An empty or undeclared route must not
    // paint a selector or placeholder over the original main ticket.
    val current = route ?: return
    val entry = entryRoute ?: return
    if (mainTicketChoices(snapshots).none { it.route.pluginId == entry.pluginId && it.route.path == entry.path }) return
    val snap = snapshots.firstOrNull { it.meta.id == current.pluginId } ?: return
    if (current.path !in snap.registeredRoutes) return
    val content = remember(current, snap.state) { manager.getScreenComposable(current.pluginId, current.path) }
    val context = remember(current, snap.state) { manager.buildScreenContext(current) }
    // Transparent host container so WebView's frosted glass backdrop shines directly underneath!
    Box(modifier = modifier.fillMaxSize().clipToBounds().padding(horizontal = 8.dp, vertical = 4.dp)) {
        if (snap.state == PluginState.ACTIVE && !snap.isStopping && !snap.stopFailed && content != null && context != null) {
            TicketPluginContent { key(context.pluginId, context.routePath, context.params) { content(context) } }
        } else {
            Text("正在打开模块…", color = Color.White, style = MaterialTheme.typography.bodyMedium)
        }
    }
}
