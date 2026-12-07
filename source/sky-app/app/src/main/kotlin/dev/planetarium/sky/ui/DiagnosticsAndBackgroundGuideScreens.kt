package dev.planetarium.sky.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.fragment.app.FragmentActivity
import dev.planetarium.sky.capabilities.security.LogRedactor
import dev.planetarium.sky.kernel.PluginManager
import dev.planetarium.sky.kernel.PluginRuntimeSnapshot
import dev.planetarium.sky.kernel.SkySecurityRuntime
import dev.planetarium.sky.kernel.compat.DeviceProbe
import dev.planetarium.sky.kernel.compat.DeviceProbeReport
import dev.planetarium.sky.kernel.compat.VendorJumpOutcome
import dev.planetarium.sky.kernel.compat.VendorSettingsNavigator
import dev.planetarium.sky.pluginapi.BackgroundPolicy
import dev.planetarium.sky.pluginapi.PermissionGrantState
import dev.planetarium.sky.pluginapi.PluginState
import dev.planetarium.sky.pluginapi.SysAsset
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/**
 * 构建脱敏的设备兼容性报告文本（`PLAN.md` 9.5：仅含环境、权限状态、能力检测与后台定时实测结果，不含任何业务数据）。
 */
fun buildSanitizedCompatibilityReport(
    probe: DeviceProbeReport,
    securityRuntime: SkySecurityRuntime,
    snapshots: List<PluginRuntimeSnapshot>,
): String {
    val caps = securityRuntime.deviceCapabilities()
    val raw = buildString {
        appendLine("# 设备兼容性报告")
        appendLine()
        appendLine("## 1. 适配记录行")
        appendLine("| 厂商 | 系统版本 | API 级别 | 是否有 GMS | WebView 包名和版本 | 密钥位置（StrongBox 或 TEE） | 后台任务实测 | 发现的问题 |")
        appendLine("|---|---|---|---|---|---|---|---|")
        appendLine(probe.markdownRow)
        appendLine()
        appendLine("## 2. 系统能力检测")
        appendLine("- 精确闹钟权限可用：${if (caps.supportsExactAlarm) "是" else "否"}")
        appendLine("- 系统通知已开启：${if (caps.areNotificationsEnabled) "是" else "否"}")
        appendLine("- 忽略电池优化：${if (caps.ignoringBatteryOptimizations) "已设为无限制" else "未豁免"}")
        appendLine("- 锁屏身份验证支持：${if (caps.hasSecureLockScreen) "是" else "未设置锁屏密码"}")
        appendLine("- 原生照片选择器：${if (caps.supportsPhotoPickerNative) "支持" else "使用系统文件选择器回退"}")
        appendLine("- 部分照片授权能力 (API 34+)：${if (caps.supportsPartialPhotoAccess) "支持" else "无"}")
        appendLine("- 网页渲染与快照能力：实时=${caps.supportsWebViewLive}，快照=${caps.supportsWebViewSnapshot}")
        appendLine()
        appendLine("## 3. 模块权限状态")
        if (snapshots.isEmpty()) {
            appendLine("- 无已登记扩展模块")
        } else {
            snapshots.forEach { snap ->
                val permsSummary = if (snap.meta.permissions.isEmpty()) {
                    "未申请系统权限"
                } else {
                    snap.meta.permissions.joinToString("，") { p ->
                        "${p.name}=${securityRuntime.permissionGateManager.computeEffectiveState(snap.meta, p)}"
                    }
                }
                appendLine("- ${snap.meta.displayName} (${snap.meta.id})：$permsSummary")
            }
        }
    }
    return LogRedactor.redact(raw)
}

/**
 * 后台运行设置引导二级页（仅在至少一个模块声明后台任务时对用户展示，`PLAN.md` 第 8 & 9.4 节）。
 */
@Composable
fun BackgroundKeepAliveGuideSubScreen(
    securityRuntime: SkySecurityRuntime,
    anyPluginDeclaresBackground: Boolean,
    activity: FragmentActivity?,
    onBack: () -> Unit,
) {
    BackHandler(onBack = onBack)

    var refreshTick by remember { mutableIntStateOf(0) }
    var jumpFeedback by remember { mutableStateOf<String?>(null) }

    val catalog = remember(activity) {
        if (activity != null) VendorSettingsNavigator.loadCatalog(activity.applicationContext)
        else null
    }
    val vendorEntry = remember(catalog) {
        catalog?.let { VendorSettingsNavigator.matchVendorEntry(it) }
    }
    val ignoringBattery = remember(activity, refreshTick) {
        if (activity != null) VendorSettingsNavigator.isIgnoringBatteryOptimizations(activity.applicationContext)
        else false
    }
    val notificationsOn = remember(refreshTick) {
        securityRuntime.notificationManager.areSystemNotificationsEnabled()
    }

    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        TextButton(onClick = onBack) {
            Text("‹ 返回高级设置")
        }
        Text(
            text = "后台运行设置引导",
            style = MaterialTheme.typography.titleSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }

    SettingsCategoryCard(
        icon = SysAsset.Icon.Tune,
        title = "自启动与后台活动",
        securityRuntime = securityRuntime,
    ) {
        SettingsSubRow(
            label = "当前系统类型",
            caption = vendorEntry?.guidePath ?: "系统设置 -> 应用 -> 应用详情",
            trailingText = vendorEntry?.displayName ?: "Android",
        )
        SettingsSubRow(
            label = "操作说明",
            caption = (vendorEntry?.guideSummary ?: "将后台电池限制调整为无限制。") +
                " 注意：若在系统设置中手动执行「强行停止」，系统会取消全部定时提醒，直到下次打开应用后自动恢复。",
        )
        SettingsSubRow(
            label = "前往后台管理设置",
            caption = jumpFeedback ?: "跳转当前系统对应的应用启动管理页；若路径不匹配将自动打开应用详情页",
            trailingText = "打开",
            showChevron = true,
            showBottomDivider = false,
            onClick = if (activity != null && vendorEntry != null) {
                {
                    val outcome = VendorSettingsNavigator.launchEntryWithFallback(
                        entry = vendorEntry,
                        appPackageName = activity.packageName,
                        launcher = VendorSettingsNavigator.androidContextLauncher(activity),
                    )
                    jumpFeedback = when (outcome) {
                        VendorJumpOutcome.OPENED_PRIMARY,
                        VendorJumpOutcome.OPENED_VENDOR_FALLBACK -> "已打开系统后台管理设置"
                        VendorJumpOutcome.FALLBACK_APP_DETAILS -> "已自动跳转至系统应用详情页"
                        VendorJumpOutcome.FAILED_NO_CRASH -> "当前设备不支持直接跳转，请按上方路径手动进入"
                    }
                    refreshTick++
                }
            } else null,
        )
    }

    SettingsCategoryCard(
        icon = SysAsset.Icon.Notifications,
        title = "省电豁免与通知开关",
        securityRuntime = securityRuntime,
    ) {
        SettingsSubRow(
            label = "忽略电池优化",
            caption = "减少息屏待机期间定时任务被系统延迟或挂起",
            trailingText = if (ignoringBattery) "已设为无限制" else "去设置",
            showChevron = !ignoringBattery,
            onClick = if (activity != null && !ignoringBattery) {
                {
                    VendorSettingsNavigator.requestIgnoreBatteryOptimizations(
                        appPackageName = activity.packageName,
                        anyPluginDeclaresBackground = anyPluginDeclaresBackground,
                        alreadyIgnoring = ignoringBattery,
                        launcher = VendorSettingsNavigator.androidContextLauncher(activity),
                    )
                    refreshTick++
                }
            } else null,
        )
        SettingsSubRow(
            label = "系统通知设置",
            caption = "部分系统对侧载安装的应用默认关闭通知，可在此按模块开启或关闭提醒渠道",
            trailingText = if (notificationsOn) "已开启" else "未开启",
            showChevron = true,
            showBottomDivider = false,
            onClick = {
                securityRuntime.notificationManager.openSystemNotificationSettings()
                securityRuntime.dismissBlockedNotificationGuide()
                refreshTick++
            },
        )
    }
}

/**
 * 运行诊断二级页：模块资源与配额统计、15 分钟后台定时测试、脱敏兼容性报告导出（`PLAN.md` 第 8 & 9.5 节）。
 */
@Composable
fun RuntimeDiagnosticsSubScreen(
    securityRuntime: SkySecurityRuntime,
    kernelManager: PluginManager?,
    snapshots: List<PluginRuntimeSnapshot>,
    activity: FragmentActivity?,
    onBack: () -> Unit,
) {
    BackHandler(onBack = onBack)

    val scope = rememberCoroutineScope()
    val selfTestState by securityRuntime.schedulerManager.selfTestFlow.collectAsState()
    val quotasMap by securityRuntime.schedulerManager.quotasFlow.collectAsState()
    val crashLedger = remember { securityRuntime.crashAttributionEngine.readRecentCrashLedger(limit = 50) }

    var storageBytesByPlugin by remember { mutableStateOf<Map<String, Long>>(emptyMap()) }
    var probeReport by remember { mutableStateOf<DeviceProbeReport?>(null) }
    var copiedReport by remember { mutableStateOf(false) }
    var shareReportNotice by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(activity, snapshots, selfTestState) {
        if (activity != null) {
            val bgNote = selfTestState.formatReportNote()
            probeReport = withContext(Dispatchers.Default) {
                runCatching { DeviceProbe.collect(activity.applicationContext, bgNote) }.getOrNull()
            }
            storageBytesByPlugin = withContext(Dispatchers.IO) {
                snapshots.associate { snap ->
                    val dir = File(activity.filesDir, "plugins/${snap.meta.id}")
                    val total = if (dir.isDirectory) {
                        dir.walkTopDown().filter { it.isFile }.sumOf { it.length() }
                    } else {
                        0L
                    }
                    snap.meta.id to total
                }
            }
        }
    }

    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        TextButton(onClick = onBack) {
            Text("‹ 返回高级设置")
        }
        Text(
            text = "运行诊断",
            style = MaterialTheme.typography.titleSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }

    // ── 1. 模块状态、存储、权限、异常与后台任务统计 ───────────────────────
    SettingsCategoryCard(
        icon = SysAsset.Icon.Inventory,
        title = "模块运行统计",
        securityRuntime = securityRuntime,
    ) {
        if (snapshots.isEmpty()) {
            SettingsSubRow(
                label = "暂无模块",
                caption = "当前未安装任何扩展模块",
                showBottomDivider = false,
            )
        } else {
            snapshots.forEachIndexed { idx, snap ->
                val pid = snap.meta.id
                val stateLabel = snap.state.toDisplayLabel()
                val grantedCount = snap.meta.permissions.count { perm ->
                    val st = securityRuntime.permissionGateManager.computeEffectiveState(snap.meta, perm)
                    st == PermissionGrantState.GRANTED || st == PermissionGrantState.PARTIAL
                }
                val diskBytes = storageBytesByPlugin[pid] ?: 0L
                val crashCount = crashLedger.count { it.attributedPluginId == pid }
                val quota = quotasMap[pid]
                val resSnap = kernelManager?.resourceLedger?.snapshotFor(pid)
                val bgPolicyLabel = when (snap.meta.background) {
                    BackgroundPolicy.None -> "无后台"
                    BackgroundPolicy.Deferrable -> "可延迟"
                    BackgroundPolicy.Exact -> "精确定时"
                    BackgroundPolicy.ShortForeground -> "前台预留"
                }

                val detailCaption = buildString {
                    append("权限：$grantedCount/${snap.meta.permissions.size} 项 · ")
                    append("存储：${formatBytesCompact(diskBytes)} · ")
                    append("异常：$crashCount 次\n")
                    append("后台策略：$bgPolicyLabel · ")
                    append("可延迟 ${quota?.deferrableRunCount ?: 0L} 次 / ")
                    append("精确定时 ${quota?.exactRunCount ?: 0L} 次")
                    append("（耗时 ${quota?.totalDurationMs ?: 0L} ms）")
                    if (resSnap != null) {
                        append("\n当前资源：协程 ${resSnap.activeChildCoroutines} · ")
                        append("订阅 ${resSnap.activeEventSubscriptions} · ")
                        append("文件流 ${resSnap.openFileHandles}")
                    }
                }

                SettingsSubRow(
                    label = snap.meta.displayName,
                    caption = detailCaption,
                    trailingText = stateLabel,
                    showBottomDivider = idx < snapshots.lastIndex,
                )
            }
        }
    }

    // ── 2. 后台定时测试（15 分钟可延迟任务 + 精确定时提醒） ────────────────
    SettingsCategoryCard(
        icon = SysAsset.Icon.History,
        title = "后台定时测试",
        securityRuntime = securityRuntime,
    ) {
        val isRunning = selfTestState.status == "RUNNING"
        SettingsSubRow(
            label = "当前测试结果",
            caption = selfTestState.formatReportNote(),
            trailingText = when (selfTestState.status) {
                "RUNNING" -> "等待触发"
                "COMPLETED" -> "已完成"
                else -> "未开始"
            },
        )
        SettingsSubRow(
            label = if (isRunning) "重新开始 15 分钟定时测试" else "开始 15 分钟定时测试",
            caption = "同时登记 15 分钟后的可延迟任务与精确定时提醒，完成后自动将实际触发偏差写入兼容性报告",
            showBottomDivider = isRunning,
            trailingContent = {
                OutlinedButton(
                    onClick = {
                        scope.launch {
                            securityRuntime.schedulerManager.startBackgroundSelfTest(delayMinutes = 15L)
                        }
                    },
                ) {
                    Text(if (isRunning) "重新计时" else "开始测试", style = MaterialTheme.typography.labelSmall)
                }
            },
        )
        if (isRunning) {
            SettingsSubRow(
                label = "取消当前定时测试",
                caption = "取消已登记的测试任务并清空等待状态",
                trailingText = "取消",
                showChevron = true,
                showBottomDivider = false,
                onClick = {
                    scope.launch {
                        securityRuntime.schedulerManager.cancelBackgroundSelfTest()
                    }
                },
            )
        }
    }

    // ── 3. 脱敏兼容性报告（复制或只读分享） ────────────────────────────────
    SettingsCategoryCard(
        icon = SysAsset.Icon.Share,
        title = "兼容性报告",
        securityRuntime = securityRuntime,
    ) {
        SettingsSubRow(
            label = "复制兼容性报告",
            caption = "复制脱敏后的机型、系统版本、权限状态与后台定时实测结果",
            trailingText = if (copiedReport) "已复制" else "复制",
            showChevron = true,
            onClick = if (activity != null && probeReport != null) {
                {
                    val text = buildSanitizedCompatibilityReport(probeReport!!, securityRuntime, snapshots)
                    copyPlainTextToSystemClipboard(activity, "CompatibilityReport", text)
                    copiedReport = true
                }
            } else null,
        )
        SettingsSubRow(
            label = "导出兼容性报告",
            caption = shareReportNotice ?: "生成脱敏的 Markdown 报告文件并通过系统分享发送",
            trailingText = "分享",
            showChevron = true,
            showBottomDivider = false,
            onClick = if (activity != null && probeReport != null) {
                {
                    scope.launch {
                        val msg = withContext(Dispatchers.IO) {
                            val text = buildSanitizedCompatibilityReport(probeReport!!, securityRuntime, snapshots)
                            val outFile = exportAndShareReadOnlyTextFile(
                                activity = activity,
                                fileName = "compatibility-report.md",
                                content = text,
                                mimeType = "text/markdown",
                                chooserTitle = "导出兼容性报告",
                            )
                            "已生成报告文件（${outFile.length()} 字节）"
                        }
                        shareReportNotice = msg
                    }
                }
            } else null,
        )
    }
}
