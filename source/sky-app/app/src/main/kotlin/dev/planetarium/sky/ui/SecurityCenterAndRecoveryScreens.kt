package dev.planetarium.sky.ui

import android.content.Context
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.fragment.app.FragmentActivity
import dev.planetarium.sky.capabilities.security.KeystoreHealthState
import dev.planetarium.sky.kernel.PluginManager
import dev.planetarium.sky.kernel.PluginRuntimeSnapshot
import dev.planetarium.sky.kernel.SkySecurityRuntime
import dev.planetarium.sky.kernel.StartupCrashReport
import dev.planetarium.sky.pluginapi.AssetImage
import dev.planetarium.sky.pluginapi.SysAsset
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 通用分类设置卡片组件（顶栏图标 + 标准分类标题，内部使用细分割线排列子项）。
 */
@Composable
fun SettingsCategoryCard(
    icon: SysAsset.Icon,
    title: String,
    securityRuntime: SkySecurityRuntime,
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit,
) {
    val iconRef = remember(icon) { securityRuntime.mediaRuntime.assetServiceFor("sys").sys(icon) }
    Card(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(14.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.72f),
        ),
    ) {
        Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp)) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                AssetImage(
                    ref = iconRef,
                    contentDescription = title,
                    modifier = Modifier.size(18.dp),
                    tint = MaterialTheme.colorScheme.primary,
                )
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurface,
                )
            }
            HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.22f))
            content()
        }
    }
}

/**
 * 标准设置行组件：统一采用「标准名称 (label) + 功能简介 (caption)」展示结构。
 */
@Composable
fun SettingsSubRow(
    label: String,
    caption: String? = null,
    trailingText: String? = null,
    showChevron: Boolean = false,
    showBottomDivider: Boolean = true,
    onClick: (() -> Unit)? = null,
    trailingContent: (@Composable () -> Unit)? = null,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .let { base -> if (onClick != null) base.clickable(onClick = onClick) else base },
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = 11.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(
                modifier = Modifier.weight(1f).padding(end = 12.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(
                    text = label,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                if (!caption.isNullOrBlank()) {
                    Text(
                        text = caption,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            if (trailingContent != null) {
                trailingContent()
            } else {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    if (!trailingText.isNullOrBlank()) {
                        Text(
                            text = trailingText,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.primary,
                        )
                    }
                    if (showChevron) {
                        Text(
                            text = "›",
                            style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }
        if (showBottomDivider) {
            HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.15f))
        }
    }
}

/**
 * 应用锁验证拦截页（支持生物识别与锁屏密码）。
 */
@Composable
fun AppLockGateScreen(
    title: String,
    subtitle: String,
    errorMessage: String?,
    onRequestAuthenticate: () -> Unit,
    onCancelOrBack: (() -> Unit)?,
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier = modifier.fillMaxSize(),
        color = MaterialTheme.colorScheme.background,
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .widthIn(max = 560.dp)
                .verticalScroll(rememberScrollState())
                .padding(24.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterVertically),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.surfaceVariant,
                ),
            ) {
                Column(
                    modifier = Modifier.padding(20.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Text(text = title, style = MaterialTheme.typography.headlineSmall)
                    Text(
                        text = subtitle,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    if (!errorMessage.isNullOrBlank()) {
                        Text(
                            text = "提示：$errorMessage",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                    Button(modifier = Modifier.fillMaxWidth(), onClick = onRequestAuthenticate) {
                        Text(text = "验证身份以解锁")
                    }
                    if (onCancelOrBack != null) {
                        OutlinedButton(modifier = Modifier.fillMaxWidth(), onClick = onCancelOrBack) {
                            Text(text = "返回上一页")
                        }
                    }
                }
            }
        }
    }
}

/**
 * 密钥异常恢复保护页（仅在设备硬件密钥发生真实异常时自动触发保护）。
 */
@Composable
fun RecoveryModeScreen(
    recoveryState: KeystoreHealthState.RecoveryMode,
    securityRuntime: SkySecurityRuntime,
    activity: FragmentActivity,
    onExitDrill: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var showLogs by remember { mutableStateOf(false) }
    val recentLogs by securityRuntime.logStore.recentEntries.collectAsState()

    Surface(
        modifier = modifier.fillMaxSize(),
        color = MaterialTheme.colorScheme.background,
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .widthIn(max = 640.dp)
                .verticalScroll(rememberScrollState())
                .padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.errorContainer,
                ),
            ) {
                Column(
                    modifier = Modifier.padding(18.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        text = "数据恢复保护模式",
                        style = MaterialTheme.typography.headlineSmall,
                        color = MaterialTheme.colorScheme.onErrorContainer,
                    )
                    Text(
                        text = recoveryState.reason,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onErrorContainer,
                    )
                    Text(
                        text = "系统已自动锁定保护现有加密数据（共 ${recoveryState.preservedFileCount} 个文件），未覆盖或删除任何原有内容。你可在此从备份文件恢复数据。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onErrorContainer,
                    )
                }
            }

            ColdBackupSafCard(
                securityRuntime = securityRuntime,
                kernelManager = null,
                activity = activity,
                allowExport = recoveryState.isDrillSimulation,
            )

            OutlinedButton(
                modifier = Modifier.fillMaxWidth(),
                onClick = { showLogs = !showLogs },
            ) {
                Text(text = if (showLogs) "收起运行日志" else "查看运行日志 (${recentLogs.size})")
            }

            if (showLogs) {
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
                ) {
                    Column(
                        modifier = Modifier.padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        recentLogs.takeLast(20).forEach { entry ->
                            Text(text = entry.formatLine(), style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
            }

            if (recoveryState.isDrillSimulation) {
                Button(modifier = Modifier.fillMaxWidth(), onClick = onExitDrill) {
                    Text(text = "返回正常模式")
                }
            }
        }
    }
}

/**
 * 启动异常提示横幅（仅在上次启动意外中断时出现）。
 */
@Composable
fun StartupCrashDiagnosticBanner(
    report: StartupCrashReport,
    context: Context,
    onEnterSafeMode: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var copiedHint by remember { mutableStateOf(false) }

    Card(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 14.dp, vertical = 10.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer),
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = "检测到上次启动异常中断",
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onErrorContainer,
            )
            Text(
                text = "${report.exceptionType}: ${report.redactedMessage}",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onErrorContainer,
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Button(
                    modifier = Modifier.weight(1f),
                    onClick = {
                        copyPlainTextToSystemClipboard(context, "CrashReport", report.toPlainReportText())
                        copiedHint = true
                    },
                ) {
                    Text(if (copiedHint) "已复制" else "复制异常信息")
                }
                OutlinedButton(modifier = Modifier.weight(1f), onClick = onEnterSafeMode) {
                    Text("进入安全模式")
                }
                TextButton(onClick = onDismiss) {
                    Text("忽略")
                }
            }
        }
    }
}

/**
 * 独立的「隐私与高级设置」页（隐私页）：
 * - `SECURITY`（隐私与安全）：应用锁、插件权限管理、本地加密保护说明
 * - `BACKUP`（数据备份）：加密备份文件导出/恢复、本地自动快照
 * - `RELIABILITY`（高级设置）：插件管理、设备信息、运行日志与安全模式
 *
 * 已移除所有 M0–M4 阶段性测试按钮（如验证本机解锁弹窗、恢复演练、实验室入口与自检按钮）。
 */
@Composable
fun SecurityCenterScreen(
    securityRuntime: SkySecurityRuntime,
    kernelManager: PluginManager? = null,
    snapshots: List<PluginRuntimeSnapshot>,
    activity: FragmentActivity,
    initialSection: String = "SECURITY",
    onEnterSafeMode: () -> Unit = {},
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val scope = rememberCoroutineScope()
    var activeTab by remember { mutableStateOf(initialSection.uppercase()) }
    LaunchedEffect(initialSection) {
        activeTab = initialSection.uppercase()
    }

    val appLockConfig by securityRuntime.appLockManager.config.collectAsState()
    val permLedger by securityRuntime.permissionGateManager.ledger.collectAsState()
    val recentLogs by securityRuntime.logStore.recentEntries.collectAsState()
    val hasSecureLock = remember { securityRuntime.appLockManager.hasDeviceSecureLockScreen() }

    var timeoutDrawerOpen by remember { mutableStateOf(false) }
    var logDrawerOpen by remember { mutableStateOf(false) }
    var confirmExportLogsDialog by remember { mutableStateOf(false) }
    var logExportResult by remember { mutableStateOf<String?>(null) }

    if (confirmExportLogsDialog) {
        AlertDialog(
            onDismissRequest = { confirmExportLogsDialog = false },
            title = { Text("导出运行日志") },
            text = {
                Text("日志仅保存在本地，且已自动过滤手机号、邮箱与密钥等敏感字段。确认后将生成只读日志文件供分享或保存。")
            },
            confirmButton = {
                Button(
                    onClick = {
                        confirmExportLogsDialog = false
                        scope.launch {
                            val resultMsg = withContext(Dispatchers.IO) {
                                val text = securityRuntime.logStore.exportAllScrubbedText()
                                    .ifBlank { "暂无运行日志记录\n" }
                                val outFile = exportAndShareReadOnlyTextFile(
                                    activity = activity,
                                    fileName = "kira.log",
                                    content = text,
                                    mimeType = "text/plain",
                                    chooserTitle = "导出运行日志",
                                )
                                "已生成日志文件（${outFile.length()} 字节）"
                            }
                            logExportResult = resultMsg
                        }
                    },
                ) { Text("导出") }
            },
            dismissButton = {
                TextButton(onClick = { confirmExportLogsDialog = false }) { Text("取消") }
            },
        )
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            listOf(
                "SECURITY" to "隐私与安全",
                "BACKUP" to "数据备份",
                "RELIABILITY" to "高级设置",
            ).forEach { (tabId, label) ->
                FilterChip(
                    selected = activeTab == tabId,
                    onClick = { activeTab = tabId },
                    label = { Text(label) },
                    modifier = Modifier.weight(1f),
                )
            }
        }

        when (activeTab) {
            "BACKUP" -> {
                M3BackupGroupedSection(
                    securityRuntime = securityRuntime,
                    kernelManager = kernelManager,
                    activity = activity,
                )
            }

            "RELIABILITY" -> {
                M3ReliabilityAndDiagnosticsGroupedSection(
                    securityRuntime = securityRuntime,
                    kernelManager = kernelManager,
                    snapshots = snapshots,
                    activity = activity,
                    onEnterSafeMode = onEnterSafeMode,
                    logLineCount = recentLogs.size,
                    logDiskBytes = securityRuntime.logStore.totalDiskBytes(),
                    logDrawerOpen = logDrawerOpen,
                    onToggleLogDrawer = { logDrawerOpen = !logDrawerOpen },
                    onExportLogs = { confirmExportLogsDialog = true },
                    logExportResult = logExportResult,
                    recentLogLines = recentLogs.takeLast(10).map { it.formatLine() },
                )
            }

            else -> {
                val sensitivePlugins = snapshots.filter { it.meta.sensitive }

                // ── 分类 1：应用锁 ──────────────────────────────────────────────
                SettingsCategoryCard(
                    icon = SysAsset.Icon.Lock,
                    title = "应用锁",
                    securityRuntime = securityRuntime,
                ) {
                    SettingsSubRow(
                        label = "应用锁",
                        caption = if (hasSecureLock) {
                            "启动应用或切入后台超时后，需验证指纹、人脸或锁屏密码"
                        } else {
                            "当前设备尚未设置系统锁屏密码，设置后即可启用"
                        },
                        trailingContent = {
                            Switch(
                                checked = appLockConfig.globalLockEnabled && hasSecureLock,
                                enabled = hasSecureLock,
                                onCheckedChange = { securityRuntime.appLockManager.setGlobalLockEnabled(it) },
                            )
                        },
                    )

                    val timeoutLabel = when (val sec = appLockConfig.relockTimeoutMs / 1000) {
                        0L -> "立即"
                        in 1L..59L -> "${sec} 秒"
                        else -> "${sec / 60} 分钟"
                    }
                    SettingsSubRow(
                        label = "自动锁定时间",
                        caption = "切入后台后重新要求身份验证的等待时间",
                        trailingText = timeoutLabel,
                        showChevron = true,
                        showBottomDivider = timeoutDrawerOpen || sensitivePlugins.isNotEmpty(),
                        onClick = { timeoutDrawerOpen = !timeoutDrawerOpen },
                    )

                    if (timeoutDrawerOpen) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 8.dp),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            listOf("立即" to 0L, "30 秒" to 30_000L, "2 分钟" to 120_000L, "5 分钟" to 300_000L)
                                .forEach { (lbl, ms) ->
                                    OutlinedButton(
                                        modifier = Modifier.weight(1f),
                                        onClick = {
                                            securityRuntime.appLockManager.setRelockTimeoutMs(ms)
                                            timeoutDrawerOpen = false
                                        },
                                    ) { Text(lbl, style = MaterialTheme.typography.labelSmall) }
                                }
                        }
                        if (sensitivePlugins.isNotEmpty()) {
                            HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.15f))
                        }
                    }

                    sensitivePlugins.forEachIndexed { idx, snap ->
                        val pluginLocked = securityRuntime.appLockManager.isSensitivePluginLockEnabled(snap.meta.id)
                        SettingsSubRow(
                            label = "独立加锁：${snap.meta.displayName}",
                            caption = "打开该模块前验证身份，并自动禁止截屏录屏",
                            showBottomDivider = idx < sensitivePlugins.lastIndex,
                            trailingContent = {
                                Switch(
                                    checked = pluginLocked,
                                    onCheckedChange = {
                                        securityRuntime.appLockManager.setSensitivePluginLockEnabled(snap.meta.id, it)
                                    },
                                )
                            },
                        )
                    }
                }

                // ── 分类 2：权限与数据保护 ──────────────────────────────────────
                SettingsCategoryCard(
                    icon = SysAsset.Icon.Shield,
                    title = "权限与数据保护",
                    securityRuntime = securityRuntime,
                ) {
                    val pluginsWithPerms = snapshots.filter { it.meta.permissions.isNotEmpty() }
                    if (pluginsWithPerms.isEmpty()) {
                        SettingsSubRow(
                            label = "插件系统权限",
                            caption = "查看或收回扩展插件申请的系统权限",
                            trailingText = "暂无申请",
                        )
                    } else {
                        pluginsWithPerms.forEach { snap ->
                            snap.meta.permissions.forEach { perm ->
                                val state = securityRuntime.permissionGateManager.computeEffectiveState(snap.meta, perm)
                                val recorded = permLedger[snap.meta.id]?.get(perm.name)
                                SettingsSubRow(
                                    label = "${snap.meta.displayName} · ${perm.name}",
                                    caption = "授权状态：$state${if (recorded?.revokedInSettings == true) "（已收回）" else ""}",
                                    trailingContent = {
                                        TextButton(
                                            onClick = {
                                                securityRuntime.permissionGateManager.revokePluginPermission(snap.meta.id, perm)
                                            },
                                        ) { Text("收回") }
                                    },
                                )
                            }
                        }
                    }

                    SettingsSubRow(
                        label = "本地数据加密",
                        caption = "所有数据库与本地文件均由设备硬件密钥加密保护（已保护 ${securityRuntime.envelopeKeyManager.countExistingProtectedFiles()} 项）",
                        trailingText = securityRuntime.envelopeKeyManager.currentBackendLabel,
                        showBottomDivider = false,
                    )
                }
            }
        }
    }
}
