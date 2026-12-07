package dev.planetarium.sky.ui

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.core.content.pm.PackageInfoCompat
import androidx.fragment.app.FragmentActivity
import dev.planetarium.sky.MainActivity
import dev.planetarium.sky.capabilities.storage.HotSnapshotKind
import dev.planetarium.sky.generated.PluginIndex
import dev.planetarium.sky.kernel.PluginManager
import dev.planetarium.sky.kernel.PluginRuntimeSnapshot
import dev.planetarium.sky.kernel.SkySecurityRuntime
import dev.planetarium.sky.kernel.SkyStartupCrashShield
import dev.planetarium.sky.kernel.compat.DeviceProbe
import dev.planetarium.sky.kernel.compat.DeviceProbeReport
import dev.planetarium.sky.pluginapi.PluginState
import dev.planetarium.sky.pluginapi.SysAsset
import dev.planetarium.sky.pluginloader.ExternalPluginSource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter

object ProcessRestartHelper {
    fun restartAppProcess(context: Context) {
        val appCtx = context.applicationContext
        val launchIntent = Intent(appCtx, MainActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
        }
        appCtx.startActivity(launchIntent)
        if (context is FragmentActivity) {
            context.finishAffinity()
        }
        Runtime.getRuntime().exit(0)
    }
}

private enum class PendingColdAction {
    EXPORT_ALL,
    IMPORT_RESTORE,
}

/**
 * 加密备份文件导出与恢复卡片（标准名 + 功能简介）。
 */
@Composable
fun ColdBackupSafCard(
    securityRuntime: SkySecurityRuntime,
    kernelManager: PluginManager?,
    activity: FragmentActivity,
    allowExport: Boolean,
    modifier: Modifier = Modifier,
) {
    val scope = rememberCoroutineScope()
    val backupMgr = securityRuntime.storageCoordinator.backupManager

    var statusMsg by remember { mutableStateOf<String?>(null) }
    var isWorking by remember { mutableStateOf(false) }
    var passwordDialogAction by remember { mutableStateOf<PendingColdAction?>(null) }
    var passwordInput by remember { mutableStateOf("") }
    var cacheKeyForAutoExport by remember { mutableStateOf(false) }
    var pendingTargetPluginIds by remember { mutableStateOf<Set<String>?>(null) }
    var cachedPasswordChars by remember { mutableStateOf<CharArray?>(null) }

    val appVersions = remember(activity) {
        runCatching {
            val info = activity.packageManager.getPackageInfo(activity.packageName, 0)
            (info.versionName ?: "0.5.2-m4") to PackageInfoCompat.getLongVersionCode(info).toInt()
        }.getOrDefault("0.5.2-m4" to 8)
    }

    val createDocLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("application/octet-stream"),
    ) { uri: Uri? ->
        val pw = cachedPasswordChars
        val targets = pendingTargetPluginIds
        cachedPasswordChars = null
        pendingTargetPluginIds = null
        if (uri == null) {
            pw?.fill('\u0000')
            return@rememberLauncherForActivityResult
        }
        isWorking = true
        statusMsg = "正在加密打包备份文件，请稍候…"
        scope.launch {
            val msg = runCatching {
                withContext(Dispatchers.IO) {
                    val outStream = activity.contentResolver.openOutputStream(uri)
                        ?: error("无法写入所选文件位置")
                    outStream.use { os ->
                        if (pw != null) {
                            if (cacheKeyForAutoExport && !securityRuntime.envelopeKeyManager.isInRecoveryMode) {
                                backupMgr.cacheColdBackupKeyOnDevice(pw)
                            }
                            backupMgr.exportColdBackupToStream(
                                output = os,
                                passwordChars = pw,
                                appVersionName = appVersions.first,
                                appVersionCode = appVersions.second,
                                targetPluginIds = targets,
                            )
                        } else {
                            backupMgr.exportColdBackupUsingCachedKey(
                                output = os,
                                appVersionName = appVersions.first,
                                appVersionCode = appVersions.second,
                                targetPluginIds = targets,
                            )
                        }
                    }
                }
            }.fold(
                onSuccess = { header ->
                    "备份导出成功（共 ${header.entries.size} 项数据），请妥善保管备份密码。"
                },
                onFailure = { err ->
                    "导出失败：${err.message ?: err.javaClass.simpleName}"
                },
            )
            pw?.fill('\u0000')
            isWorking = false
            statusMsg = msg
        }
    }

    val openDocLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
    ) { uri: Uri? ->
        val pw = cachedPasswordChars
        cachedPasswordChars = null
        if (uri == null || pw == null) {
            pw?.fill('\u0000')
            return@rememberLauncherForActivityResult
        }
        isWorking = true
        statusMsg = "正在校验备份文件完整性并还原数据…"
        scope.launch {
            val outcome = runCatching {
                val codeVersions = PluginIndex.metadataOnly.associate { it.id to it.dataVersion } +
                    runCatching {
                        ExternalPluginSource.installedMeta(activity.applicationContext)
                            .associate { it.id to it.dataVersion }
                    }.getOrDefault(emptyMap())
                withContext(Dispatchers.IO) {
                    val inStream = activity.contentResolver.openInputStream(uri)
                        ?: error("无法读取所选备份文件")
                    inStream.use { ins ->
                        backupMgr.restoreColdBackupFromStream(
                            input = ins,
                            passwordChars = pw,
                            appPluginCodeVersions = codeVersions,
                            closeAllActiveHandles = {
                                kernelManager?.deactivateAllPlugins()
                                securityRuntime.storageCoordinator.closeAllBundles()
                            },
                        )
                    }
                }
            }
            pw.fill('\u0000')
            outcome.fold(
                onSuccess = { summary ->
                    statusMsg = "数据恢复完成（共 ${summary.restoredEntryCount} 项），即将重启应用生效…"
                    delay(850L)
                    ProcessRestartHelper.restartAppProcess(activity)
                },
                onFailure = { err ->
                    isWorking = false
                    statusMsg = "恢复已中止（本地原有数据未受影响）：${err.message ?: err.javaClass.simpleName}"
                },
            )
        }
    }

    val safTreeLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocumentTree(),
    ) { treeUri: Uri? ->
        if (treeUri != null) {
            runCatching {
                activity.contentResolver.takePersistableUriPermission(
                    treeUri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
                )
                backupMgr.updatePersistedSafDirectoryUri(treeUri.toString())
                statusMsg = "已更新默认备份目录"
            }.onFailure { err ->
                statusMsg = "目录设置未完成：${err.message}"
            }
        }
    }

    fun guardWithGlobalAppLock(onPassed: () -> Unit) {
        val globalLockOn = securityRuntime.appLockManager.config.value.globalLockEnabled
        if (globalLockOn && securityRuntime.appLockManager.hasDeviceSecureLockScreen()) {
            securityRuntime.appLockManager.promptUnlock(
                activity = activity,
                title = "身份验证",
                subtitle = "应用锁已开启，导出或恢复备份前请验证身份",
            ) { ok, msg ->
                if (ok) onPassed()
                else statusMsg = "未完成身份验证（${msg ?: "已取消"}）"
            }
        } else {
            onPassed()
        }
    }

    if (passwordDialogAction != null) {
        val isExport = passwordDialogAction == PendingColdAction.EXPORT_ALL
        AlertDialog(
            onDismissRequest = {
                passwordDialogAction = null
                passwordInput = ""
            },
            title = { Text(if (isExport) "设置备份密码" else "输入备份密码") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = if (isExport) {
                            "备份文件使用该密码加密，系统不会保存明文密码。忘记密码将无法还原备份文件。"
                        } else {
                            "验证备份文件完整性后将还原数据并自动重启应用。"
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = if (isExport) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    OutlinedTextField(
                        value = passwordInput,
                        onValueChange = { passwordInput = it },
                        label = { Text(if (isExport) "备份密码（至少 6 位）" else "备份密码") },
                        singleLine = true,
                        visualTransformation = PasswordVisualTransformation(),
                        modifier = Modifier.fillMaxWidth(),
                    )
                    if (isExport && !securityRuntime.envelopeKeyManager.isInRecoveryMode) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Checkbox(
                                checked = cacheKeyForAutoExport,
                                onCheckedChange = { cacheKeyForAutoExport = it },
                            )
                            Text(
                                text = "在本机记住派生密钥（方便后续免输密码快速导出）",
                                style = MaterialTheme.typography.bodySmall,
                            )
                        }
                    }
                }
            },
            confirmButton = {
                Button(
                    enabled = if (isExport) passwordInput.length >= 6 else passwordInput.isNotEmpty(),
                    onClick = {
                        val action = passwordDialogAction
                        val chars = passwordInput.toCharArray()
                        passwordInput = ""
                        passwordDialogAction = null
                        cachedPasswordChars = chars
                        if (action == PendingColdAction.EXPORT_ALL) {
                            val stamp = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss")
                                .withZone(ZoneOffset.UTC)
                                .format(Instant.now())
                            createDocLauncher.launch("planetarium-sky-$stamp.mkbak")
                        } else if (action == PendingColdAction.IMPORT_RESTORE) {
                            openDocLauncher.launch(arrayOf("*/*"))
                        }
                    },
                ) {
                    Text(if (isExport) "选择保存位置" else "选择备份文件")
                }
            },
            dismissButton = {
                TextButton(
                    onClick = {
                        passwordDialogAction = null
                        passwordInput = ""
                    },
                ) { Text("取消") }
            },
        )
    }

    Card(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(14.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.72f),
        ),
    ) {
        Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
            Text(
                text = "备份文件管理",
                style = MaterialTheme.typography.titleSmall,
                modifier = Modifier.padding(vertical = 8.dp),
            )
            HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.22f))

            if (allowExport) {
                SettingsSubRow(
                    label = "导出数据备份",
                    caption = "设置密码并将全部应用与插件数据加密导出为备份文件",
                    trailingText = if (isWorking) "处理中…" else "导出",
                    showChevron = true,
                    onClick = if (isWorking) null else ({
                        guardWithGlobalAppLock {
                            pendingTargetPluginIds = null
                            passwordDialogAction = PendingColdAction.EXPORT_ALL
                        }
                    }),
                )
            }

            if (allowExport && backupMgr.hasCachedColdBackupKey()) {
                SettingsSubRow(
                    label = "快速导出备份",
                    caption = "使用本机已保存的备份密钥直接生成最新备份文件",
                    trailingText = "导出",
                    showChevron = true,
                    onClick = if (isWorking) null else ({
                        guardWithGlobalAppLock {
                            cachedPasswordChars = null
                            pendingTargetPluginIds = null
                            val stamp = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss")
                                .withZone(ZoneOffset.UTC)
                                .format(Instant.now())
                            createDocLauncher.launch("planetarium-sky-quick-$stamp.mkbak")
                        }
                    }),
                )
                SettingsSubRow(
                    label = "默认保存目录",
                    caption = "设置备份文件的默认保存文件夹",
                    trailingText = "选择",
                    showChevron = true,
                    onClick = if (isWorking) null else ({ safTreeLauncher.launch(null) }),
                )
            }

            SettingsSubRow(
                label = "恢复数据备份",
                caption = statusMsg ?: "从已导出的加密备份文件还原数据，支持卸载重装与更换设备",
                trailingText = "导入",
                showChevron = true,
                showBottomDivider = false,
                onClick = if (isWorking) null else ({
                    guardWithGlobalAppLock {
                        passwordDialogAction = PendingColdAction.IMPORT_RESTORE
                    }
                }),
            )
        }
    }
}

/**
 * 「数据备份」分页内容：加密备份文件管理 + 本地自动快照。
 */
@Composable
fun M3BackupGroupedSection(
    securityRuntime: SkySecurityRuntime,
    kernelManager: PluginManager?,
    activity: FragmentActivity,
) {
    val scope = rememberCoroutineScope()
    val backupMgr = securityRuntime.storageCoordinator.backupManager
    var refreshTick by remember { mutableIntStateOf(0) }
    val localContext = LocalContext.current
    val externalMetas = remember(refreshTick) {
        runCatching { ExternalPluginSource.installedMeta(localContext.applicationContext) }.getOrDefault(emptyList())
    }
    val externalById = remember(externalMetas) { externalMetas.associateBy { it.id } }
    val registeredIds = remember(externalMetas) {
        PluginIndex.metadataOnly.map { it.id }.toSet() + externalMetas.map { it.id }
    }
    val anyPluginDeclaresBackground = remember(externalMetas) {
        PluginIndex.metadataOnly.any { it.background != dev.planetarium.sky.pluginapi.BackgroundPolicy.None } ||
            externalMetas.any { it.background != dev.planetarium.sky.pluginapi.BackgroundPolicy.None }
    }
    var hotStatusMsg by remember { mutableStateOf<String?>(null) }
    var snapshotListExpanded by remember { mutableStateOf(false) }

    val hotSnapshots = remember(refreshTick) { backupMgr.listHotSnapshots() }

    ColdBackupSafCard(
        securityRuntime = securityRuntime,
        kernelManager = kernelManager,
        activity = activity,
        allowExport = !securityRuntime.envelopeKeyManager.isInRecoveryMode,
    )

    SettingsCategoryCard(
        icon = SysAsset.Icon.History,
        title = "本地自动快照",
        securityRuntime = securityRuntime,
    ) {
        SettingsSubRow(
            label = "创建本地快照",
            caption = hotStatusMsg ?: "应用切入后台满 24 小时自动生成快照，最多保留最近 3 份",
            trailingText = "新建",
            showChevron = true,
            onClick = {
                scope.launch {
                    val mf = runCatching { backupMgr.createHotSnapshot(HotSnapshotKind.MANUAL) }.getOrNull()
                    hotStatusMsg = if (mf != null) {
                        "已创建快照 ${mf.snapshotId}"
                    } else {
                        "快照创建未完成"
                    }
                    refreshTick++
                }
            },
        )

        SettingsSubRow(
            label = "历史快照记录",
            caption = "查看已保存的本地快照或在数据异常时还原",
            trailingText = "${hotSnapshots.size} 份",
            showChevron = hotSnapshots.isNotEmpty(),
            showBottomDivider = snapshotListExpanded && hotSnapshots.isNotEmpty(),
            onClick = if (hotSnapshots.isNotEmpty()) ({ snapshotListExpanded = !snapshotListExpanded }) else null,
        )

        if (snapshotListExpanded && hotSnapshots.isNotEmpty()) {
            hotSnapshots.take(4).forEachIndexed { idx, snap ->
                val firstPid = snap.pluginDataVersions.keys.firstOrNull()
                SettingsSubRow(
                    label = snap.snapshotId,
                    caption = "大小：${snap.totalBytes} 字节 · 包含模块：${snap.pluginDataVersions.keys.joinToString()}",
                    showBottomDivider = idx < minOf(hotSnapshots.size, 4) - 1,
                    trailingContent = if (firstPid != null) {
                        {
                            TextButton(
                                onClick = {
                                    scope.launch {
                                        kernelManager?.deactivatePlugin(firstPid)
                                        val ok = backupMgr.restorePluginFromHotSnapshot(
                                            snapshotId = snap.snapshotId,
                                            pluginId = firstPid,
                                            closePluginHandles = { id ->
                                                securityRuntime.storageCoordinator.closePluginBundle(id)
                                            },
                                        )
                                        hotStatusMsg = if (ok) "已还原模块 $firstPid" else "还原未成功"
                                        refreshTick++
                                    }
                                },
                            ) { Text("还原") }
                        }
                    } else null,
                )
            }
        }
    }
}

/**
 * 「高级设置」分页内容：
 * - 插件管理（启用/停用、异常解除隔离）
 * - 设备信息（标准名展示机型、系统版本、WebView 版本与复制环境摘要）
 * - 故障排查与维护（释放运行内存、异常记录、残留清理、运行日志、安全模式）
 */
@Composable
fun M3ReliabilityAndDiagnosticsGroupedSection(
    securityRuntime: SkySecurityRuntime,
    kernelManager: PluginManager?,
    snapshots: List<PluginRuntimeSnapshot> = emptyList(),
    activity: FragmentActivity? = null,
    onEnterSafeMode: () -> Unit = {},
    logLineCount: Int,
    logDiskBytes: Long,
    logDrawerOpen: Boolean,
    onToggleLogDrawer: () -> Unit,
    onExportLogs: () -> Unit,
    logExportResult: String?,
    recentLogLines: List<String>,
) {
    val scope = rememberCoroutineScope()
    val backupMgr = securityRuntime.storageCoordinator.backupManager
    val blockedNotifyPluginId by securityRuntime.blockedNotificationGuidePluginFlow.collectAsState()

    var activeSubScreen by remember { mutableStateOf<String?>(null) } // "BG_GUIDE" | "DIAGNOSTICS"
    var refreshTick by remember { mutableIntStateOf(0) }
    val localContext = LocalContext.current
    val externalMetas = remember(refreshTick) {
        runCatching { ExternalPluginSource.installedMeta(localContext.applicationContext) }.getOrDefault(emptyList())
    }
    val externalById = remember(externalMetas) { externalMetas.associateBy { it.id } }
    val registeredIds = remember(externalMetas) {
        PluginIndex.metadataOnly.map { it.id }.toSet() + externalMetas.map { it.id }
    }
    val anyPluginDeclaresBackground = remember(externalMetas) {
        PluginIndex.metadataOnly.any { it.background != dev.planetarium.sky.pluginapi.BackgroundPolicy.None } ||
            externalMetas.any { it.background != dev.planetarium.sky.pluginapi.BackgroundPolicy.None }
    }
    var mediaPurgeNotice by remember { mutableStateOf<String?>(null) }
    var crashDrawerOpen by remember { mutableStateOf(false) }
    var confirmDeleteOrphanId by remember { mutableStateOf<String?>(null) }
    var deviceInfo by remember { mutableStateOf<DeviceProbeReport?>(null) }
    var copyDeviceHint by remember { mutableStateOf(false) }

    if (activeSubScreen == "BG_GUIDE") {
        BackgroundKeepAliveGuideSubScreen(
            securityRuntime = securityRuntime,
            anyPluginDeclaresBackground = anyPluginDeclaresBackground,
            activity = activity,
            onBack = { activeSubScreen = null },
        )
        return
    }

    if (activeSubScreen == "DIAGNOSTICS") {
        RuntimeDiagnosticsSubScreen(
            securityRuntime = securityRuntime,
            kernelManager = kernelManager,
            snapshots = snapshots,
            activity = activity,
            onBack = { activeSubScreen = null },
        )
        return
    }

    LaunchedEffect(activity) {
        if (activity != null) {
            deviceInfo = withContext(Dispatchers.Default) {
                runCatching { DeviceProbe.collect(activity.applicationContext) }.getOrNull()
            }
        }
    }

    val orphanEntries = remember(refreshTick) { backupMgr.listOrphanPluginData(registeredIds) }
    val crashLedger = remember(refreshTick) {
        securityRuntime.crashAttributionEngine.readRecentCrashLedger(limit = 8)
    }
    val recentExits = remember(refreshTick) { SkyStartupCrashShield.getRecentProcessExits() }

    if (confirmDeleteOrphanId != null) {
        val targetOrphan = confirmDeleteOrphanId!!
        AlertDialog(
            onDismissRequest = { confirmDeleteOrphanId = null },
            title = { Text("清理残留数据") },
            text = { Text("模块「$targetOrphan」已不在当前安装清单中，确认永久删除其遗留的本地加密文件吗？") },
            confirmButton = {
                Button(
                    onClick = {
                        confirmDeleteOrphanId = null
                        scope.launch {
                            backupMgr.deleteOrphanPluginDataConfirmed(targetOrphan, registeredIds)
                            refreshTick++
                        }
                    },
                ) { Text("删除") }
            },
            dismissButton = {
                TextButton(onClick = { confirmDeleteOrphanId = null }) { Text("取消") }
            },
        )
    }

    // ── 分类 1：插件管理（默认插件开启、可选插件关闭、支持随时卸载与重装） ───────
    if (kernelManager != null) {
        var pendingUninstallSnap by remember { mutableStateOf<PluginRuntimeSnapshot?>(null) }
        var wipeDataOnUninstall by remember { mutableStateOf(false) }

        if (pendingUninstallSnap != null) {
            val targetSnap = pendingUninstallSnap!!
            AlertDialog(
                onDismissRequest = {
                    pendingUninstallSnap = null
                    wipeDataOnUninstall = false
                },
                title = { Text("卸载模块：${targetSnap.meta.displayName}") },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text(
                            text = "卸载时会先等待正在进行的任务结束，再移除该模块的界面入口和后台任务。已有连接会保留，模块不可用时不会传递数据。内置默认模块也可卸载并重新安装。",
                            style = MaterialTheme.typography.bodyMedium,
                        )
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Checkbox(
                                checked = wipeDataOnUninstall,
                                onCheckedChange = { wipeDataOnUninstall = it },
                            )
                            Text(
                                text = "同时清除该模块保存在本地的加密数据",
                                style = MaterialTheme.typography.bodySmall,
                            )
                        }
                    }
                },
                confirmButton = {
                    Button(
                        onClick = {
                            val pid = targetSnap.meta.id
                            val shouldWipe = wipeDataOnUninstall
                            pendingUninstallSnap = null
                            wipeDataOnUninstall = false
                            scope.launch {
                                kernelManager.uninstallPlugin(pid, wipeData = shouldWipe)
                                refreshTick++
                            }
                        },
                    ) { Text("确认卸载") }
                },
                dismissButton = {
                    TextButton(
                        onClick = {
                            pendingUninstallSnap = null
                            wipeDataOnUninstall = false
                        },
                    ) { Text("取消") }
                },
            )
        }

        val installedSnapshots = remember(snapshots) {
            snapshots.filter { it.state != PluginState.UNINSTALLED }
        }
        val uninstalledSnapshots = remember(snapshots) {
            snapshots.filter { it.state == PluginState.UNINSTALLED }
        }

        SettingsCategoryCard(
            icon = SysAsset.Icon.Inventory,
            title = "插件管理",
            securityRuntime = securityRuntime,
        ) {
            if (installedSnapshots.isEmpty()) {
                SettingsSubRow(
                    label = "已安装模块",
                    caption = "当前暂无启用中的模块",
                    trailingText = "0 项",
                    showBottomDivider = uninstalledSnapshots.isNotEmpty(),
                )
            } else {
                installedSnapshots.forEachIndexed { idx, snap ->
                    val stateText = if (snap.isStopping) "正在停止，等待当前任务结束" else snap.state.toDisplayLabel()
                    val extMeta = externalById[snap.meta.id]
                    val kindTag = when {
                        extMeta != null -> "外部模块"
                        snap.meta.defaultEnabled -> "内置默认"
                        else -> "扩展模块"
                    }
                    SettingsSubRow(
                        label = snap.meta.displayName,
                        caption = if (!snap.lastError.isNullOrBlank()) {
                            "$kindTag · $stateText · ${snap.lastError}"
                        } else if (extMeta != null) {
                            "$kindTag · 标识：${snap.meta.id} · v${extMeta.dataVersion} · $stateText"
                        } else {
                            "$kindTag · 标识：${snap.meta.id} · v${snap.meta.dataVersion} · $stateText"
                        },
                        showBottomDivider = idx < installedSnapshots.lastIndex || uninstalledSnapshots.isNotEmpty(),
                        trailingContent = {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                if (snap.state == PluginState.QUARANTINED) {
                                    OutlinedButton(
                                        onClick = {
                                            scope.launch {
                                                securityRuntime.crashAttributionEngine.clearCountersForPlugin(snap.meta.id)
                                                kernelManager.unquarantinePlugin(snap.meta.id)
                                            }
                                        },
                                    ) {
                                        Text("恢复启用", style = MaterialTheme.typography.labelSmall)
                                    }
                                } else {
                                    Switch(
                                        checked = snap.state != PluginState.DISABLED,
                                        enabled = !snap.isStopping && snap.state != PluginState.DATA_LOCKED,
                                        onCheckedChange = { checked ->
                                            scope.launch {
                                                if (checked) {
                                                    securityRuntime.crashAttributionEngine.clearCountersForPlugin(snap.meta.id)
                                                }
                                                kernelManager.setPluginEnabled(snap.meta.id, checked)
                                            }
                                        },
                                    )
                                }
                                TextButton(
                                    enabled = !snap.isStopping && !snap.stopFailed,
                                    onClick = {
                                        wipeDataOnUninstall = false
                                        pendingUninstallSnap = snap
                                    },
                                ) {
                                    Text("卸载", style = MaterialTheme.typography.labelSmall)
                                }
                            }
                        },
                    )
                }
            }

            uninstalledSnapshots.forEachIndexed { idx, snap ->
                val isExternal = snap.meta.id in externalById
                val kindTag = when {
                    isExternal -> "外部模块"
                    snap.meta.defaultEnabled -> "内置默认"
                    else -> "扩展模块"
                }
                SettingsSubRow(
                    label = "${snap.meta.displayName}（已卸载）",
                    caption = if (isExternal) {
                        "$kindTag · 标识：${snap.meta.id} · 包已移除，如需恢复请重新导入"
                    } else {
                        "$kindTag · 标识：${snap.meta.id} · 点击可重新安装恢复使用"
                    },
                    showBottomDivider = idx < uninstalledSnapshots.lastIndex,
                    trailingContent = if (isExternal) {
                        null
                    } else {
                        {
                            OutlinedButton(
                                onClick = {
                                    scope.launch {
                                        kernelManager.reinstallPlugin(snap.meta.id)
                                        refreshTick++
                                    }
                                },
                            ) {
                                Text("重新安装", style = MaterialTheme.typography.labelSmall)
                            }
                        }
                    },
                )
            }
        }


    }

    // ── 外部插件导入（开发模式；PLUGIN_IMPORT_PLAN M2） ────────────────────
    ExternalPluginImportSection(
        securityRuntime = securityRuntime,
        kernelManager = kernelManager,
        snapshots = snapshots,
    )

    // ── 分类 2：设备信息（标准名称，无工程黑话） ────────────────────────────
    SettingsCategoryCard(
        icon = SysAsset.Icon.Explore,
        title = "设备信息",
        securityRuntime = securityRuntime,
    ) {
        val info = deviceInfo
        SettingsSubRow(
            label = "设备型号",
            caption = "当前设备品牌与硬件型号",
            trailingText = info?.vendorAndModel ?: "读取中…",
        )
        SettingsSubRow(
            label = "系统版本",
            caption = if (info != null) "API ${info.sdkInt} · 架构 ${info.supportedAbis}" else "操作系统版本与处理器架构",
            trailingText = info?.systemVersion ?: "—",
        )
        SettingsSubRow(
            label = "网页渲染组件",
            caption = info?.webViewPackageAndVersion ?: "系统 WebView 组件版本",
        )
        SettingsSubRow(
            label = "复制设备信息",
            caption = "复制机型、系统版本与密钥硬件类型摘要，便于反馈问题",
            trailingText = if (copyDeviceHint) "已复制" else "复制",
            showChevron = true,
            showBottomDivider = false,
            onClick = if (activity != null && info != null) {
                {
                    val summary = "设备型号：${info.vendorAndModel}\n" +
                        "系统版本：${info.systemVersion} (API ${info.sdkInt})\n" +
                        "密钥保护：${info.keystoreLocation}\n" +
                        "WebView：${info.webViewPackageAndVersion}"
                    copyPlainTextToSystemClipboard(activity, "DeviceInfo", summary)
                    copyDeviceHint = true
                }
            } else null,
        )
    }

    // ── 侧载通知关闭首次提示卡片（PLAN.md 9.4） ───────────────────────────
    if (blockedNotifyPluginId != null) {
        Card(
            modifier = Modifier.fillMaxWidth(),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer),
        ) {
            Column(
                modifier = Modifier.padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = "系统通知当前处于关闭状态",
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSecondaryContainer,
                )
                Text(
                    text = "检测到系统关闭了应用提醒权限，定时任务触发后可能无法收到通知提示。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSecondaryContainer,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(
                        onClick = {
                            securityRuntime.notificationManager.openSystemNotificationSettings()
                            securityRuntime.dismissBlockedNotificationGuide()
                        },
                    ) { Text("开启通知") }
                    TextButton(onClick = { securityRuntime.dismissBlockedNotificationGuide() }) {
                        Text("暂不开启")
                    }
                }
            }
        }
    }

    // ── 分类 3：故障排查与维护 ──────────────────────────────────────────────
    SettingsCategoryCard(
        icon = SysAsset.Icon.Healing,
        title = "故障排查与维护",
        securityRuntime = securityRuntime,
    ) {
        if (anyPluginDeclaresBackground) {
            SettingsSubRow(
                label = "后台运行设置引导",
                caption = "查看当前系统的自启动与省电设置路径，减少定时任务被后台清理",
                trailingText = "查看",
                showChevron = true,
                onClick = { activeSubScreen = "BG_GUIDE" },
            )
        }

        SettingsSubRow(
            label = "运行诊断",
            caption = "查看各模块存储与任务统计，导出兼容性报告或执行后台定时测试",
            trailingText = "查看",
            showChevron = true,
            onClick = { activeSubScreen = "DIAGNOSTICS" },
        )

        SettingsSubRow(
            label = "释放运行内存",
            caption = mediaPurgeNotice ?: "清理图片解码内存与后台网页渲染缓存（活跃沙箱 ${securityRuntime.mediaRuntime.webViewPool.activeInstanceCount}/2）",
            trailingText = "清理",
            showChevron = true,
            onClick = {
                securityRuntime.mediaRuntime.onTrimMemory()
                securityRuntime.mediaRuntime.webViewPool.renderCache.clearAll()
                mediaPurgeNotice = "已清理图片解码与渲染快照缓存"
                refreshTick++
            },
        )

        val topExitLabel = recentExits.firstOrNull()?.reasonLabel ?: "正常"
        SettingsSubRow(
            label = "异常退出记录",
            caption = if (crashLedger.isEmpty()) {
                "最近进程状态：$topExitLabel · 暂无未捕获异常"
            } else {
                "点击查看最近 ${crashLedger.size} 条异常记录"
            },
            trailingText = if (crashLedger.isEmpty()) "无异常" else "${crashLedger.size} 条",
            showChevron = crashLedger.isNotEmpty(),
            onClick = if (crashLedger.isNotEmpty()) ({ crashDrawerOpen = !crashDrawerOpen }) else null,
        )

        if (crashDrawerOpen && crashLedger.isNotEmpty()) {
            Column(
                modifier = Modifier.padding(vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                crashLedger.asReversed().forEach { rec ->
                    Text(
                        text = "• [${rec.attributedPluginId ?: "主程序"}] ${rec.exceptionType} — ${rec.redactedMessage}",
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            }
            HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.15f))
        }

        orphanEntries.forEach { orphan ->
            SettingsSubRow(
                label = "清理残留数据：${orphan.pluginId}",
                caption = "已移除插件遗留的 ${orphan.fileCount} 个本地文件（${orphan.totalBytes} 字节）",
                trailingContent = {
                    TextButton(onClick = { confirmDeleteOrphanId = orphan.pluginId }) {
                        Text("清理")
                    }
                },
            )
        }

        SettingsSubRow(
            label = "查看运行日志",
            caption = "查看最近运行日志明细（本地轮转占用 $logDiskBytes 字节）",
            trailingText = if (logDrawerOpen) "收起" else "$logLineCount 条",
            showChevron = true,
            onClick = onToggleLogDrawer,
        )
        if (logDrawerOpen && recentLogLines.isNotEmpty()) {
            Column(
                modifier = Modifier.padding(vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                recentLogLines.forEach { line ->
                    Text(text = line, style = MaterialTheme.typography.bodySmall)
                }
            }
            HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.15f))
        }

        SettingsSubRow(
            label = "导出运行日志",
            caption = logExportResult ?: "导出已过滤敏感信息的日志文件，用于问题排查",
            trailingText = "导出",
            showChevron = true,
            onClick = onExportLogs,
        )

        SettingsSubRow(
            label = "安全模式",
            caption = "临时停用所有扩展插件重新进入，用于排查插件引起的故障",
            trailingText = "进入",
            showChevron = true,
            showBottomDivider = false,
            onClick = onEnterSafeMode,
        )
    }
}
