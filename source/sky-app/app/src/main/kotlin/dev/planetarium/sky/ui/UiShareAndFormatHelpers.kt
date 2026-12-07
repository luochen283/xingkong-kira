package dev.planetarium.sky.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import androidx.core.content.FileProvider
import androidx.fragment.app.FragmentActivity
import dev.planetarium.sky.capabilities.security.AtomicFileIo
import dev.planetarium.sky.pluginapi.PluginState
import java.io.File

/**
 * Shared UI formatting, clipboard, and read-only `FileProvider` export utilities
 * consolidated across native settings, diagnostics, and crash recovery screens.
 */
internal fun PluginState.toDisplayLabel(): String = when (this) {
    PluginState.REGISTERED -> "已就绪"
    PluginState.ACTIVE -> "运行中"
    PluginState.INACTIVE -> "已挂起"
    PluginState.DISABLED -> "已停用"
    PluginState.UNINSTALLED -> "已卸载"
    PluginState.QUARANTINED -> "异常已隔离"
    PluginState.DATA_LOCKED -> "数据版本锁定"
}

internal fun copyPlainTextToSystemClipboard(
    context: Context,
    label: String,
    text: String,
) {
    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
    cm?.setPrimaryClip(ClipData.newPlainText(label, text))
}

internal fun exportAndShareReadOnlyTextFile(
    activity: FragmentActivity,
    fileName: String,
    content: String,
    mimeType: String,
    chooserTitle: String,
): File {
    val exportDir = File(activity.cacheDir, "log_exports").apply { mkdirs() }
    val outFile = File(exportDir, fileName)
    AtomicFileIo.writeBytesAtomic(outFile, content.encodeToByteArray())
    val uri = FileProvider.getUriForFile(
        activity,
        "${activity.packageName}.fileprovider",
        outFile,
    )
    runCatching {
        val shareIntent = Intent(Intent.ACTION_SEND).apply {
            type = mimeType
            putExtra(Intent.EXTRA_STREAM, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        activity.startActivity(Intent.createChooser(shareIntent, chooserTitle))
    }
    return outFile
}

internal fun formatBytesCompact(bytes: Long): String = when {
    bytes < 1024L -> "$bytes B"
    bytes < 1024L * 1024L -> "${"%.1f".format(bytes / 1024.0)} KB"
    else -> "${"%.2f".format(bytes / (1024.0 * 1024.0))} MB"
}
