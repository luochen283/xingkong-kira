package dev.planetarium.sky.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.windowsizeclass.WindowSizeClass
import androidx.compose.material3.windowsizeclass.WindowWidthSizeClass
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.fragment.app.FragmentActivity
import dev.planetarium.sky.kernel.PluginManager
import dev.planetarium.sky.kernel.SkySecurityRuntime
import dev.planetarium.sky.pluginapi.PluginRoute
import dev.planetarium.sky.pluginapi.PluginState
import dev.planetarium.sky.pluginapi.RouteResult
import kotlinx.coroutines.launch

/**
 * 原生覆盖层容器：
 * 承载「隐私与高级设置」页（含数据备份）、插件页面、安全模式及模块不可用提示页。
 * 所有界面标题与提示文案统一采用「标准名称 + 功能简介」，不暴露内部里程碑代号。
 */
@Composable
fun PluginHostOverlay(
    kernelManager: PluginManager,
    securityRuntime: SkySecurityRuntime?,
    activity: FragmentActivity,
    activeRoute: PluginRoute?,
    unavailableOverlay: RouteResult.TargetUnavailable?,
    safeModeActive: Boolean,
    securityCenterActive: Boolean,
    securityCenterSection: String = "SECURITY",
    darkTheme: Boolean,
    onToggleTheme: () -> Unit,
    onEnterSafeMode: () -> Unit = {},
    onExitSafeMode: () -> Unit,
    onOpenSecurityCenter: () -> Unit,
    onCloseSecurityCenter: () -> Unit,
    windowSizeClass: WindowSizeClass,
    modifier: Modifier = Modifier,
) {
    val snapshots by kernelManager.snapshots.collectAsState()
    val scope = rememberCoroutineScope()
    val isExpandedLayout = windowSizeClass.widthSizeClass != WindowWidthSizeClass.Compact
    val activePluginTitle = remember(snapshots, activeRoute) {
        snapshots.firstOrNull { it.meta.id == activeRoute?.pluginId }?.meta?.displayName
            ?: activeRoute?.pluginId
            ?: "扩展模块"
    }

    Surface(
        modifier = modifier.fillMaxSize(),
        color = MaterialTheme.colorScheme.background,
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(MaterialTheme.colorScheme.background),
            contentAlignment = Alignment.TopCenter,
        ) {
            if (isExpandedLayout) {
                Row(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(horizontal = 24.dp, vertical = 16.dp),
                    horizontalArrangement = Arrangement.spacedBy(20.dp),
                ) {
                    Card(
                        modifier = Modifier
                            .weight(0.36f)
                            .fillMaxHeight(),
                        colors = CardDefaults.cardColors(
                            containerColor = MaterialTheme.colorScheme.surface,
                        ),
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxSize()
                                .verticalScroll(rememberScrollState())
                                .padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Text(
                                text = when {
                                    securityCenterActive -> "隐私与高级设置"
                                    safeModeActive -> "安全模式"
                                    else -> activePluginTitle
                                },
                                style = MaterialTheme.typography.titleMedium,
                            )
                            Text(
                                text = "宽屏分栏视图 · 已安装模块 ${snapshots.size} 项",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            HorizontalDivider()
                            if (!securityCenterActive && securityRuntime != null) {
                                OutlinedButton(
                                    modifier = Modifier.fillMaxWidth(),
                                    onClick = onOpenSecurityCenter,
                                ) {
                                    Text(text = "隐私与高级设置")
                                }
                            }
                            OutlinedButton(
                                modifier = Modifier.fillMaxWidth(),
                                onClick = onToggleTheme,
                            ) {
                                Text(text = if (darkTheme) "切换浅色外观" else "切换深色外观")
                            }
                            OutlinedButton(
                                modifier = Modifier.fillMaxWidth(),
                                onClick = {
                                    when {
                                        securityCenterActive -> onCloseSecurityCenter()
                                        safeModeActive -> onExitSafeMode()
                                        else -> kernelManager.router.clearAll()
                                    }
                                },
                            ) {
                                Text(text = "返回主页")
                            }
                        }
                    }

                    Box(
                        modifier = Modifier
                            .weight(0.64f)
                            .fillMaxHeight(),
                    ) {
                        OverlayMainPane(
                            kernelManager = kernelManager,
                            securityRuntime = securityRuntime,
                            activity = activity,
                            snapshotsCount = snapshots.size,
                            activeRoute = activeRoute,
                            unavailableOverlay = unavailableOverlay,
                            safeModeActive = safeModeActive,
                            securityCenterActive = securityCenterActive,
                            securityCenterSection = securityCenterSection,
                            onEnterSafeMode = onEnterSafeMode,
                            onExitSafeMode = onExitSafeMode,
                            onOpenSecurityCenter = onOpenSecurityCenter,
                            onCloseSecurityCenter = onCloseSecurityCenter,
                            onEnablePlugin = { id, enabled ->
                                scope.launch { kernelManager.setPluginEnabled(id, enabled) }
                            },
                        )
                    }
                }
            } else {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .widthIn(max = 640.dp),
                ) {
                    PluginHostTopBar(
                        title = when {
                            securityCenterActive -> "隐私与高级设置"
                            safeModeActive -> "安全模式"
                            unavailableOverlay != null -> "模块暂不可用"
                            activeRoute != null -> activePluginTitle
                            else -> "应用设置"
                        },
                        darkTheme = darkTheme,
                        onToggleTheme = onToggleTheme,
                        onBack = {
                            when {
                                securityCenterActive -> onCloseSecurityCenter()
                                safeModeActive -> onExitSafeMode()
                                else -> kernelManager.router.navigateBack()
                            }
                        },
                    )
                    HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.4f))
                    Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
                        OverlayMainPane(
                            kernelManager = kernelManager,
                            securityRuntime = securityRuntime,
                            activity = activity,
                            snapshotsCount = snapshots.size,
                            activeRoute = activeRoute,
                            unavailableOverlay = unavailableOverlay,
                            safeModeActive = safeModeActive,
                            securityCenterActive = securityCenterActive,
                            securityCenterSection = securityCenterSection,
                            onEnterSafeMode = onEnterSafeMode,
                            onExitSafeMode = onExitSafeMode,
                            onOpenSecurityCenter = onOpenSecurityCenter,
                            onCloseSecurityCenter = onCloseSecurityCenter,
                            onEnablePlugin = { id, enabled ->
                                scope.launch { kernelManager.setPluginEnabled(id, enabled) }
                            },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun PluginHostTopBar(
    title: String,
    darkTheme: Boolean,
    onToggleTheme: () -> Unit,
    onBack: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        TextButton(onClick = onBack) {
            Text(text = "← 返回")
        }
        Text(
            text = title,
            style = MaterialTheme.typography.titleMedium,
            modifier = Modifier.weight(1f).padding(horizontal = 8.dp),
        )
        TextButton(onClick = onToggleTheme) {
            Text(text = if (darkTheme) "浅色" else "深色")
        }
    }
}

@Composable
private fun OverlayMainPane(
    kernelManager: PluginManager,
    securityRuntime: SkySecurityRuntime?,
    activity: FragmentActivity,
    snapshotsCount: Int,
    activeRoute: PluginRoute?,
    unavailableOverlay: RouteResult.TargetUnavailable?,
    safeModeActive: Boolean,
    securityCenterActive: Boolean,
    securityCenterSection: String = "SECURITY",
    onEnterSafeMode: () -> Unit,
    onExitSafeMode: () -> Unit,
    onOpenSecurityCenter: () -> Unit,
    onCloseSecurityCenter: () -> Unit,
    onEnablePlugin: (String, Boolean) -> Unit,
) {
    val snapshots by kernelManager.snapshots.collectAsState()

    when {
        securityCenterActive && securityRuntime != null -> {
            SecurityCenterScreen(
                securityRuntime = securityRuntime,
                kernelManager = kernelManager,
                snapshots = snapshots,
                activity = activity,
                initialSection = securityCenterSection,
                onEnterSafeMode = onEnterSafeMode,
                onClose = onCloseSecurityCenter,
            )
        }

        safeModeActive -> {
            val crashRecords = remember(securityRuntime) {
                securityRuntime?.crashAttributionEngine?.readRecentCrashLedger(limit = 6).orEmpty()
            }
            val recentLogs = securityRuntime?.logStore?.recentEntries?.collectAsState()?.value.orEmpty()

            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .verticalScroll(rememberScrollState())
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(
                    text = "安全模式",
                    style = MaterialTheme.typography.headlineSmall,
                )
                Text(
                    text = "当前已临时停用所有扩展插件的加载，可在此管理插件开关、导出数据备份或查看异常日志。",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )

                snapshots
                    .filter { it.state != PluginState.UNINSTALLED }
                    .forEach { snap ->
                    Card(
                        modifier = Modifier.fillMaxWidth(),
                        colors = CardDefaults.cardColors(
                            containerColor = MaterialTheme.colorScheme.surfaceVariant,
                        ),
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(14.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(
                                modifier = Modifier.weight(1f).padding(end = 12.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                Text(
                                    text = snap.meta.displayName,
                                    style = MaterialTheme.typography.titleMedium,
                                )
                                Text(
                                    text = "标识：${snap.meta.id} · 数据版本 v${snap.meta.dataVersion}",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                if (!snap.lastError.isNullOrBlank()) {
                                    Text(
                                        text = "异常原因：${snap.lastError}",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.error,
                                    )
                                }
                            }
                            Switch(
                                checked = snap.state != PluginState.DISABLED && snap.state != PluginState.QUARANTINED,
                                enabled = snap.state != PluginState.DATA_LOCKED,
                                onCheckedChange = { checked ->
                                    if (checked) {
                                        securityRuntime?.crashAttributionEngine?.clearCountersForPlugin(snap.meta.id)
                                    }
                                    onEnablePlugin(snap.meta.id, checked)
                                },
                            )
                        }
                    }
                }

                if (securityRuntime != null) {
                    ColdBackupSafCard(
                        securityRuntime = securityRuntime,
                        kernelManager = kernelManager,
                        activity = activity,
                        allowExport = !securityRuntime.envelopeKeyManager.isInRecoveryMode,
                    )
                }

                Card(
                    modifier = Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.surfaceVariant,
                    ),
                ) {
                    Column(
                        modifier = Modifier.padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Text(
                            text = "异常记录与最近日志",
                            style = MaterialTheme.typography.titleSmall,
                        )
                        if (crashRecords.isEmpty()) {
                            Text("暂无异常退出记录", style = MaterialTheme.typography.bodySmall)
                        } else {
                            crashRecords.asReversed().forEach { rec ->
                                Text(
                                    text = "• [${rec.attributedPluginId ?: "主程序"}] ${rec.exceptionType}: ${rec.redactedMessage}",
                                    style = MaterialTheme.typography.bodySmall,
                                )
                            }
                        }
                        if (recentLogs.isNotEmpty()) {
                            HorizontalDivider()
                            recentLogs.takeLast(8).forEach { line ->
                                Text(text = line.formatLine(), style = MaterialTheme.typography.bodySmall)
                            }
                        }
                    }
                }

                if (securityRuntime != null) {
                    OutlinedButton(
                        modifier = Modifier.fillMaxWidth(),
                        onClick = onOpenSecurityCenter,
                    ) {
                        Text(text = "隐私与高级设置")
                    }
                }

                Button(
                    modifier = Modifier.fillMaxWidth(),
                    onClick = onExitSafeMode,
                ) {
                    Text(text = "退出安全模式并返回主页")
                }
            }
        }

        unavailableOverlay != null -> {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .verticalScroll(rememberScrollState()),
            ) {
                Card(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(16.dp),
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.surfaceVariant,
                    ),
                ) {
                    Column(
                        modifier = Modifier.padding(18.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Text(
                            text = "模块暂不可用",
                            style = MaterialTheme.typography.headlineSmall,
                        )
                        Text(
                            text = unavailableOverlay.reason,
                            style = MaterialTheme.typography.bodyMedium,
                        )
                        if (unavailableOverlay.state == PluginState.DISABLED) {
                            Button(
                                modifier = Modifier.fillMaxWidth(),
                                onClick = {
                                    onEnablePlugin(unavailableOverlay.route.pluginId, true)
                                    kernelManager.router.navigateBack()
                                },
                            ) {
                                Text(text = "重新启用该模块")
                            }
                        } else if (unavailableOverlay.state == PluginState.UNINSTALLED) {
                            val reinstallScope = rememberCoroutineScope()
                            Button(
                                modifier = Modifier.fillMaxWidth(),
                                onClick = {
                                    reinstallScope.launch {
                                        kernelManager.reinstallPlugin(unavailableOverlay.route.pluginId)
                                        kernelManager.router.navigateBack()
                                    }
                                },
                            ) {
                                Text(text = "重新安装该模块")
                            }
                        }
                        OutlinedButton(
                            modifier = Modifier.fillMaxWidth(),
                            onClick = { kernelManager.router.navigateBack() },
                        ) {
                            Text(text = "返回上一页")
                        }
                    }
                }
            }
        }

        activeRoute != null -> {
            val targetSnap = snapshots.firstOrNull { it.meta.id == activeRoute.pluginId }
            val screenComposable = remember(activeRoute, targetSnap?.state) {
                kernelManager.getScreenComposable(activeRoute.pluginId, activeRoute.path)
            }
            val screenCtx = remember(activeRoute, targetSnap?.state) {
                kernelManager.buildScreenContext(activeRoute)
            }

            if (targetSnap?.state == PluginState.ACTIVE && screenComposable != null && screenCtx != null) {
                screenComposable(screenCtx)
            } else if (targetSnap?.state == PluginState.QUARANTINED) {
                Column(
                    modifier = Modifier.fillMaxWidth().padding(20.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Text(
                        text = "模块异常已自动停用",
                        style = MaterialTheme.typography.headlineSmall,
                    )
                    Text(
                        text = targetSnap.lastError ?: "运行异常",
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    OutlinedButton(onClick = { kernelManager.router.navigateBack() }) {
                        Text(text = "返回主页")
                    }
                }
            } else {
                Column(
                    modifier = Modifier.fillMaxWidth().padding(24.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        text = "正在加载模块…",
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    Text(
                        text = "已注册模块数：$snapshotsCount",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}
