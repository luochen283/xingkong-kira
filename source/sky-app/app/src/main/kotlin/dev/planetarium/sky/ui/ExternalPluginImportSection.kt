package dev.planetarium.sky.ui

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import dev.planetarium.sky.kernel.PluginManager
import dev.planetarium.sky.kernel.SkySecurityRuntime
import dev.planetarium.sky.pluginapi.SysAsset
import dev.planetarium.sky.pluginloader.ExternalPluginSource
import dev.planetarium.sky.reservedPluginIds
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 「导入插件（开发模式）」设置卡片。
 *
 * 开发模式全信任（PLUGIN_IMPORT_PLAN §8.1）：放入文件夹或 SAF 选择的包将以应用完整权限在
 * **下次启动** 时加载。删除插件同样需要重启生效；插件数据默认保留（可勾选同时清除）。
 */
@Composable
fun ExternalPluginImportSection(
    securityRuntime: SkySecurityRuntime,
    kernelManager: PluginManager?,
    snapshots: List<dev.planetarium.sky.kernel.PluginRuntimeSnapshot>,
) {
    val context = LocalContext.current
    val appContext = context.applicationContext
    val reservedIds = remember(appContext) { reservedPluginIds(appContext.packageName) }
    val scope = rememberCoroutineScope()

    var refreshTick by remember { mutableIntStateOf(0) }
    var needsRestart by remember { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf<ExternalPluginSource.InstalledExternalPlugin?>(null) }
    var peeked by remember { mutableStateOf<ExternalPluginSource.PeekResult.Peeked?>(null) }
    var pendingUri by remember { mutableStateOf<Uri?>(null) }
    var peeking by remember { mutableStateOf(false) }
    var wipeDataOnDelete by remember { mutableStateOf(false) }
    var outcomeText by remember { mutableStateOf<String?>(null) }
    var outcomeIsError by remember { mutableStateOf(false) }

    val installed = remember(refreshTick) { ExternalPluginSource.installedIndex(appContext) }
    val diagnostics = remember(refreshTick) { ExternalPluginSource.lastDiagnostics(appContext) }
    val activeIds = remember(snapshots) { snapshots.map { it.meta.id }.toSet() }
    val pendingRestart = remember(installed, activeIds) {
        installed.isNotEmpty() && installed.any { it.id !in activeIds }
    }
    val showRestartRow = needsRestart || pendingRestart

    fun handleImportResult(result: ExternalPluginSource.ImportResult) {
        when (result) {
            is ExternalPluginSource.ImportResult.Imported -> {
                needsRestart = true
                outcomeIsError = false
                outcomeText = "已导入「${result.displayName}」v${result.versionName}（${result.versionCode}），重启应用后生效"
            }
            is ExternalPluginSource.ImportResult.Rejected -> {
                outcomeIsError = true
                outcomeText = "导入失败：${result.reason}"
            }
        }
        refreshTick++
    }

    val fileLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
    ) { uri: Uri? ->
        if (uri == null) return@rememberLauncherForActivityResult
        pendingUri = uri
        peeking = true
        scope.launch {
            val result = withContext(Dispatchers.IO) {
                ExternalPluginSource.peekPackage(appContext, uri, reservedIds)
            }
            peeking = false
            when (result) {
                is ExternalPluginSource.PeekResult.Peeked -> peeked = result
                is ExternalPluginSource.PeekResult.Rejected -> {
                    pendingUri = null
                    outcomeIsError = true
                    outcomeText = "预检失败：${result.reason}"
                    refreshTick++
                }
            }
        }
    }

    val folderLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocumentTree(),
    ) { uri: Uri? ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            val report = withContext(Dispatchers.IO) {
                ExternalPluginSource.importFromDropFolder(appContext, uri, reservedIds)
            }
            val okCount = report.imported.size
            val failCount = report.rejected.size
            needsRestart = needsRestart || okCount > 0
            outcomeIsError = okCount == 0 && failCount > 0
            outcomeText = buildString {
                append("文件夹导入完成：成功 $okCount 个")
                if (failCount > 0) {
                    append("，失败 $failCount 个（")
                    append(report.rejected.take(2).joinToString("；") { "${it.first}：${it.second}" }.take(120))
                    append("）")
                }
                if (okCount > 0) append("，重启应用后生效")
            }
            refreshTick++
        }
    }

    if (peeked != null) {
        val p = peeked!!
        AlertDialog(
            onDismissRequest = { peeked = null; pendingUri = null },
            title = { Text("信任并导入该插件？") },
            text = {
                Column(
                    modifier = Modifier.verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        text = p.displayName,
                        style = MaterialTheme.typography.titleMedium,
                    )
                    val installedVc = p.installedVersionCode
                    if (installedVc != null) {
                        val downgrade = p.versionCode < installedVc
                        Text(
                            text = if (!downgrade) {
                                "已安装 v$installedVc，将覆盖为 v${p.versionCode}（数据保留）"
                            } else {
                                "⚠ 已安装 v$installedVc，包 v${p.versionCode} 更低——导入将被拒绝（versionCode 不降级）"
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = if (!downgrade) {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            } else {
                                MaterialTheme.colorScheme.error
                            },
                        )
                    }
                    PreviewRow("标识", p.id)
                    PreviewRow("版本", "${p.versionName}（${p.versionCode}）· apiVersion ${p.apiVersion} · dataVersion ${p.dataVersion}")
                    PreviewRow("入口类", p.entryClass)
                    PreviewRow("大小", "%.1f KB · SHA-256 ${p.sha256.take(16)}…".format(p.sizeBytes / 1024.0))
                    if (p.sensitive) PreviewRow("敏感插件", "启用时需生物识别")
                    if (p.background != "None") PreviewRow("后台策略", p.background)
                    if (p.dependsOn.isNotEmpty()) PreviewRow("依赖", p.dependsOn.joinToString(", "))
                    p.coercionNotes.forEach { note ->
                        Text(
                            text = "注：$note",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Text(
                        text = "请求权限（${p.permissions.size}）",
                        style = MaterialTheme.typography.labelMedium,
                    )
                    if (p.permissions.isEmpty()) {
                        Text(
                            text = "（无）",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    } else {
                        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            p.permissions.forEach { perm ->
                                Text(
                                    text = "• $perm",
                                    style = MaterialTheme.typography.bodySmall,
                                )
                            }
                        }
                    }
                    Text(
                        text = "开发模式：该包未经签名校验，导入后以应用完整权限在下次启动时运行。仅导入你信任的来源。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        val uri = pendingUri
                        peeked = null
                        pendingUri = null
                        if (uri == null) return@Button
                        scope.launch {
                            val result = withContext(Dispatchers.IO) {
                                ExternalPluginSource.importFromUri(appContext, uri, reservedIds)
                            }
                            handleImportResult(result)
                        }
                    },
                ) { Text("信任并导入") }
            },
            dismissButton = {
                TextButton(onClick = { peeked = null; pendingUri = null }) { Text("取消") }
            },
        )
    }

    if (confirmDelete != null) {
        val target = confirmDelete!!
        AlertDialog(
            onDismissRequest = { confirmDelete = null; wipeDataOnDelete = false },
            title = { Text("删除外部插件：${target.displayName}") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        text = "将从应用中移除该外部插件（重启后生效）。若该包仍留在你选择的放置文件夹中，下次启动会重新导入——请同时从文件夹中删除。",
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    Text(
                        text = "标识：${target.id} · v${target.versionName}（${target.versionCode}）",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Checkbox(
                            checked = wipeDataOnDelete,
                            onCheckedChange = { wipeDataOnDelete = it },
                        )
                        Text(
                            text = "同时清除该插件保存在本地的加密数据",
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        val wipe = wipeDataOnDelete
                        confirmDelete = null
                        wipeDataOnDelete = false
                        scope.launch {
                            kernelManager?.uninstallPlugin(target.id, wipeData = wipe)
                            val deletion = withContext(Dispatchers.IO) {
                                ExternalPluginSource.deletePackage(appContext, target.id, reservedIds)
                            }
                            needsRestart = true
                            outcomeIsError = false
                            outcomeText = buildString {
                                append("已删除「${target.displayName}」")
                                if (deletion.removedFromDropFolders > 0) append("（同时从放置文件夹移除）")
                                if (deletion.dropFolderRemovalFailures > 0) append("（放置文件夹中的副本删除失败，请手动删除）")
                                append("，重启应用后生效")
                            }
                            refreshTick++
                        }
                    },
                ) { Text("确认删除") }
            },
            dismissButton = {
                TextButton(onClick = { confirmDelete = null; wipeDataOnDelete = false }) { Text("取消") }
            },
        )
    }

    SettingsCategoryCard(
        icon = SysAsset.Icon.Download,
        title = "导入插件（开发模式）",
        securityRuntime = securityRuntime,
    ) {
        SettingsSubRow(
            label = "开发模式 · 未校验签名",
            caption = "文件夹 / 文件中的插件将以应用完整权限在下次启动时加载，仅用于自用。正式分发前必须完成 M4（TOFU 指纹）校验。",
            showBottomDivider = true,
        )

        if (showRestartRow) {
            SettingsSubRow(
                label = "需要重启生效",
                caption = "已导入或删除的插件将在下次启动时加载",
                showBottomDivider = true,
                trailingContent = {
                    OutlinedButton(
                        onClick = { ProcessRestartHelper.restartAppProcess(context) },
                    ) { Text("立即重启") }
                },
            )
        }

        SettingsSubRow(
            label = "选择 .skypkg 文件",
            caption = "从文件管理器中挑选单个插件包导入",
            showBottomDivider = true,
            trailingContent = {
                OutlinedButton(
                    enabled = !peeking,
                    onClick = { fileLauncher.launch(arrayOf("*/*")) },
                ) { Text(if (peeking) "校验中…" else "选择文件") }
            },
        )
        SettingsSubRow(
            label = "选择放置文件夹",
            caption = "导入文件夹内所有 .skypkg，并记住该文件夹——之后把插件放进去、重启应用即可自动导入",
            showBottomDivider = installed.isNotEmpty() || diagnostics.isNotEmpty() || outcomeText != null,
            trailingContent = {
                OutlinedButton(
                    onClick = { folderLauncher.launch(null) },
                ) { Text("选择文件夹") }
            },
        )

        if (outcomeText != null) {
            SettingsSubRow(
                label = if (outcomeIsError) "最近一次导入" else "导入结果",
                caption = outcomeText,
                showBottomDivider = installed.isNotEmpty() || diagnostics.isNotEmpty(),
            )
        }

        installed.forEachIndexed { idx, pkg ->
            val live = pkg.id in activeIds
            SettingsSubRow(
                label = "${pkg.displayName}（外部）",
                caption = buildString {
                    append("标识：${pkg.id} · v${pkg.versionName}（${pkg.versionCode}）· apiVersion ${pkg.apiVersion}")
                    append(" · ${pkg.sizeBytes / 1024} KB")
                    if (!live) append(" · 待重启生效")
                },
                showBottomDivider = idx < installed.lastIndex || diagnostics.isNotEmpty(),
                trailingContent = {
                    TextButton(
                        onClick = {
                            wipeDataOnDelete = false
                            confirmDelete = pkg
                        },
                    ) { Text("删除", style = MaterialTheme.typography.labelSmall) }
                },
            )
        }

        if (diagnostics.isNotEmpty()) {
            val summary = diagnostics.take(3).joinToString("；") { "${it.fileName}（${it.message}）" }
            SettingsSubRow(
                label = "上次扫描跳过 ${diagnostics.size} 个包",
                caption = summary.take(180),
                showBottomDivider = false,
            )
        }
    }
}


@Composable
private fun PreviewRow(label: String, value: String) {
    Column {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(
            text = value,
            style = MaterialTheme.typography.bodySmall,
        )
    }
}
