package dev.planetarium.sky.pluginloader

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import dalvik.system.DexClassLoader
import dev.planetarium.sky.pluginapi.BackgroundPolicy
import dev.planetarium.sky.pluginapi.Permission
import dev.planetarium.sky.pluginapi.Plugin
import dev.planetarium.sky.pluginapi.PluginIndexEntry
import dev.planetarium.sky.pluginapi.PluginManifestMeta
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.io.File
import java.util.UUID

/**
 * External (`.skypkg`) plugin source. Owns the on-disk store (`filesDir/ext-plugins/`),
 * the boot-time scan that feeds the composition roots, and all import/delete operations.
 *
 * Trust model: **development-mode full trust** (see PLUGIN_IMPORT_PLAN §8.1). Packages in the
 * store are loaded with the app's full privileges after a restart. Release distribution must
 * gate this behind M4 (TOFU) first.
 *
 * Restart semantics: importing, replacing or deleting a package takes effect on the next process
 * start; the running process is never mutated.
 */
object ExternalPluginSource {

    private const val STORE_DIR = "ext-plugins"
    private const val OAT_DIR = ".oat"
    private const val CACHE_DIR = ".cache"
    private const val INSTALLED_INDEX = "installed-index.json"
    private const val LAST_SCAN = ".last-scan.json"
    const val MAX_PACKAGE_BYTES: Long = SkypkgVerifier.MAX_PACKAGE_BYTES

    private val lock = Any()
    private val lenientJson = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    // ── Persisted models ──────────────────────────────────────────────────

    @Serializable
    data class InstalledExternalPlugin(
        val id: String,
        val displayName: String,
        val versionName: String,
        val versionCode: Int,
        val apiVersion: Int,
        val dataVersion: Int,
        val sensitive: Boolean,
        val background: String,
        val permissions: List<String>,
        val fileName: String,
        val sha256: String,
        val sizeBytes: Long,
        val importedAtEpochMs: Long,
    )

    @Serializable
    data class ExternalPluginDiagnostic(
        val fileName: String,
        val stage: String,
        val message: String,
    )

    @Serializable
    internal data class InstalledIndexFile(
        val packages: List<InstalledExternalPlugin> = emptyList(),
        val dropFolders: List<String> = emptyList(),
    )

    @Serializable
    internal data class LastScanFile(
        val epochMs: Long = 0L,
        val acceptedIds: List<String> = emptyList(),
        val diagnostics: List<ExternalPluginDiagnostic> = emptyList(),
    )

    data class ScanResult(
        val entries: List<PluginIndexEntry>,
        val diagnostics: List<ExternalPluginDiagnostic>,
    )

    sealed interface ImportResult {
        data class Imported(
            val id: String,
            val displayName: String,
            val versionName: String,
            val versionCode: Int,
        ) : ImportResult

        data class Rejected(val reason: String) : ImportResult
    }

    data class FolderImportReport(
        val imported: List<ImportResult.Imported>,
        val rejected: List<Pair<String, String>>,
    )

    data class DeletionResult(
        val deletedFromStore: Int,
        val removedFromDropFolders: Int,
        val dropFolderRemovalFailures: Int,
    ) {
        val anyDeleted: Boolean get() = deletedFromStore > 0
    }

    /** Verified manifest + the file it came from (both inside the store after an import). */
    private data class LocatedInspection(
        val inspection: SkypkgVerifier.Inspection,
        val file: File,
    )

    // ── Paths ─────────────────────────────────────────────────────────────

    fun storeDir(context: Context): File =
        File(context.applicationContext.filesDir, STORE_DIR).apply { mkdirs() }

    private fun oatDir(store: File): File = File(store, OAT_DIR).apply { mkdirs() }
    private fun cacheDir(store: File): File = File(store, CACHE_DIR).apply { mkdirs() }
    private fun indexFile(store: File): File = File(store, INSTALLED_INDEX)
    private fun lastScanFile(store: File): File = File(store, LAST_SCAN)

    private fun canonicalName(id: String, versionCode: Int): String = "$id-$versionCode.skypkg"

    // ── Host environment ──────────────────────────────────────────────────

    private fun hostPermissions(context: Context): Set<String> =
        runCatching {
            context.packageManager.getPackageInfo(
                context.packageName,
                PackageManager.GET_PERMISSIONS,
            ).requestedPermissions?.toSet() ?: emptySet()
        }.getOrDefault(emptySet())

    private fun hostSdkInt(): Int = Build.VERSION.SDK_INT

    // ── Index persistence ─────────────────────────────────────────────────

    internal fun readIndex(store: File): InstalledIndexFile =
        runCatching {
            val f = indexFile(store)
            if (f.isFile) lenientJson.decodeFromString(InstalledIndexFile.serializer(), f.readText())
            else InstalledIndexFile()
        }.getOrDefault(InstalledIndexFile())

    private fun writeIndex(store: File, value: InstalledIndexFile) {
        runCatching {
            indexFile(store).writeText(lenientJson.encodeToString(InstalledIndexFile.serializer(), value))
        }
    }

    fun installedIndex(context: Context): List<InstalledExternalPlugin> =
        readIndex(storeDir(context)).packages

    /** Metadata snapshot for UI surfaces that previously only saw built-ins. */
    fun installedMeta(context: Context): List<PluginManifestMeta> =
        installedIndex(context).map { p ->
            val background = runCatching { BackgroundPolicy.valueOf(p.background) }
                .getOrDefault(BackgroundPolicy.None)
            val perms = p.permissions.mapNotNull { name ->
                Permission.entries.firstOrNull { it.name == name }
            }.toSet()
            PluginManifestMeta(
                id = p.id,
                displayName = p.displayName,
                packageName = p.id,
                dataVersion = p.dataVersion,
                sensitive = p.sensitive,
                background = background,
                permissions = perms,
                defaultEnabled = true,
            )
        }

    fun lastDiagnostics(context: Context): List<ExternalPluginDiagnostic> =
        runCatching {
            val f = lastScanFile(storeDir(context))
            if (f.isFile) lenientJson.decodeFromString(LastScanFile.serializer(), f.readText()).diagnostics
            else emptyList()
        }.getOrDefault(emptyList())

    fun dropFolders(context: Context): List<String> = readIndex(storeDir(context)).dropFolders

    private fun writeLastScan(store: File, acceptedIds: List<String>, diagnostics: List<ExternalPluginDiagnostic>) {
        runCatching {
            lastScanFile(store).writeText(
                lenientJson.encodeToString(
                    LastScanFile.serializer(),
                    LastScanFile(System.currentTimeMillis(), acceptedIds.sorted(), diagnostics),
                ),
            )
        }
    }

    private fun rebuildInstalledIndex(store: File, accepted: List<LocatedInspection>) {
        val prior = readIndex(store)
        val priorByKey = prior.packages.associateBy { it.fileName + "@" + it.versionCode }
        val packages = accepted.map { located ->
            val m = located.inspection.manifest
            val fileName = canonicalName(m.id, m.versionCode)
            val importedAt = priorByKey[fileName + "@" + m.versionCode]?.importedAtEpochMs
                ?: System.currentTimeMillis()
            InstalledExternalPlugin(
                id = m.id,
                displayName = m.displayName,
                versionName = m.versionName,
                versionCode = m.versionCode,
                apiVersion = m.apiVersion,
                dataVersion = m.dataVersion,
                sensitive = m.sensitive,
                background = m.background.name,
                permissions = m.permissions.map { it.name }.sorted(),
                fileName = fileName,
                sha256 = located.inspection.sha256,
                sizeBytes = located.inspection.sizeBytes,
                importedAtEpochMs = importedAt,
            )
        }.sortedBy { it.id }
        writeIndex(store, InstalledIndexFile(packages = packages, dropFolders = prior.dropFolders))
    }

    // ── Boot-time scan ─────────────────────────────────────────────────────

    /**
     * Merges external-files staging and remembered SAF drop-folders, verifies every stored
     * package, resolves id conflicts and dependency fixpoints, and returns the entries to append
     * to the composition-root list. Never loads plugin classes; dex tables are only *read*.
     */
    fun scan(context: Context, reservedIds: Set<String>): ScanResult = synchronized(lock) {
        val appContext = context.applicationContext
        val store = storeDir(appContext)
        val hostPerms = hostPermissions(appContext)
        val sdkInt = hostSdkInt()
        val diagnostics = mutableListOf<ExternalPluginDiagnostic>()

        mergeExternalFilesStaging(appContext, store, reservedIds, hostPerms, sdkInt, diagnostics)
        mergeDropFolders(appContext, store, reservedIds, hostPerms, sdkInt, diagnostics)

        scanStore(store, hostPerms, sdkInt, reservedIds, diagnostics) { dexPath, oatDir ->
            DexClassLoader(dexPath, oatDir.absolutePath, null, appContext.classLoader)
        }
    }

    /**
     * Store-only scan pipeline: verify → dedupe → dependency fixpoint → build entries. No android
     * Context involved, so JVM unit tests can drive it with a fake [loaderFactory].
     */
    internal fun scanStore(
        store: File,
        hostPermissions: Set<String>,
        sdkInt: Int,
        reservedIds: Set<String>,
        diagnostics: MutableList<ExternalPluginDiagnostic>,
        loaderFactory: (dexPath: String, oatDir: File) -> ClassLoader,
    ): ScanResult {
        val files = store.listFiles { f -> f.isFile && f.name.endsWith(".skypkg", ignoreCase = true) }
            ?.sortedBy { it.name }.orEmpty()
        val candidateIds = files.mapNotNull { quickManifestId(it) }.toSet()
        val availableIds = reservedIds + candidateIds

        // Verify everything
        val inspections = mutableListOf<LocatedInspection>()
        for (file in files) {
            when (val r = SkypkgVerifier.verifyFile(file, sdkInt, hostPermissions, reservedIds, availableIds)) {
                is SkypkgVerifier.Result.Ok -> inspections += LocatedInspection(r.inspection, file)
                is SkypkgVerifier.Result.Rejected ->
                    diagnostics += ExternalPluginDiagnostic(file.name, r.stage, r.reason)
            }
        }

        // Dedupe by id — keep the highest versionCode
        val deduped = mutableListOf<LocatedInspection>()
        for ((id, list) in inspections.groupBy { it.inspection.manifest.id }) {
            val winner = list.maxWithOrNull(
                compareBy({ it.inspection.manifest.versionCode }, { it.file.name }),
            )!!
            deduped += winner
            for (loser in list) {
                if (loser !== winner) {
                    diagnostics += ExternalPluginDiagnostic(
                        loser.file.name,
                        "conflict",
                        "与「${winner.file.name}」id 相同，已保留版本号更高的包",
                    )
                }
            }
        }

        // Dependency fixpoint (dependsOn = existence only)
        val pending = deduped.sortedBy { it.inspection.manifest.id }.toMutableList()
        val accepted = linkedMapOf<String, LocatedInspection>()
        var progress: Boolean
        do {
            progress = false
            val iterator = pending.iterator()
            while (iterator.hasNext()) {
                val pkg = iterator.next()
                val missing = pkg.inspection.manifest.dependsOn
                    .firstOrNull { dep -> dep !in reservedIds && accepted[dep] == null }
                if (missing == null) {
                    accepted[pkg.inspection.manifest.id] = pkg
                    iterator.remove()
                    progress = true
                }
            }
        } while (progress)
        for (pkg in pending) {
            val missing = pkg.inspection.manifest.dependsOn
                .firstOrNull { dep -> dep !in reservedIds && accepted[dep] == null }
            diagnostics += ExternalPluginDiagnostic(
                pkg.file.name,
                "dependsOn",
                "缺少依赖插件「${missing ?: "?"}」，包未加载（v1 不自动解决依赖）",
            )
        }

        // Build entries; the factory defers class loading until the kernel registers the plugin
        val entries = mutableListOf<PluginIndexEntry>()
        for ((id, located) in accepted.toSortedMap()) {
            val file = located.file
            val m = located.inspection.manifest
            val loader = runCatching {
                loaderFactory(file.absolutePath, oatDir(store))
            }.getOrElse { t ->
                diagnostics += ExternalPluginDiagnostic(
                    file.name,
                    "dex",
                    "DexClassLoader 初始化失败：${t.message.orEmpty().take(120)}",
                )
                null
            } ?: continue
            val meta = PluginManifestMeta(
                id = m.id,
                displayName = m.displayName,
                packageName = m.packageName,
                dataVersion = m.dataVersion,
                sensitive = m.sensitive,
                background = m.background,
                permissions = m.permissions,
                defaultEnabled = true,
            )
            entries += PluginIndexEntry(meta = meta) {
                val cls = loader.loadClass(m.entryClass)
                cls.getDeclaredConstructor().newInstance() as Plugin
            }
        }
        for (located in accepted.values) {
            for (note in located.inspection.manifest.coercionNotes) {
                diagnostics += ExternalPluginDiagnostic(located.file.name, "coerce", note)
            }
        }

        rebuildInstalledIndex(store, accepted.values.toList())
        writeLastScan(store, accepted.keys.toList(), diagnostics)

        return ScanResult(entries, diagnostics)
    }

    // ── Import ─────────────────────────────────────────────────────────────

    /** Imports a single `.skypkg` file that already exists on disk (e.g. a SAF-copied cache file). */
    fun importFromFile(context: Context, source: File, reservedIds: Set<String>): ImportResult =
        importFromFileInternal(context, source, reservedIds, rescan = true)

    private fun importFromFileInternal(
        context: Context,
        source: File,
        reservedIds: Set<String>,
        rescan: Boolean,
    ): ImportResult = synchronized(lock) {
        val appContext = context.applicationContext
        val store = storeDir(appContext)
        val hostPerms = hostPermissions(appContext)
        val sdkInt = hostSdkInt()
        if (!source.isFile) return ImportResult.Rejected("文件不存在")
        if (source.length() > MAX_PACKAGE_BYTES) {
            return ImportResult.Rejected("包体积超过 ${MAX_PACKAGE_BYTES / (1024 * 1024)} MB 上限")
        }
        val importId = quickManifestId(source)
            ?: return ImportResult.Rejected("manifest.json 缺失或无法解析")
        val availableIds = reservedIds + storeCandidateIds(store) + importId
        when (val r = SkypkgVerifier.verifyFile(source, sdkInt, hostPerms, reservedIds, availableIds)) {
            is SkypkgVerifier.Result.Rejected -> return ImportResult.Rejected("[${r.stage}] ${r.reason}")
            is SkypkgVerifier.Result.Ok -> {
                val m = r.inspection.manifest
                val existing = readIndex(store).packages.filter { it.id == m.id }
                val maxExisting = existing.maxOfOrNull { it.versionCode }
                if (maxExisting != null && m.versionCode < maxExisting) {
                    return ImportResult.Rejected("versionCode ${m.versionCode} 低于已安装的 $maxExisting，拒绝降级覆盖")
                }
                installIntoStore(store, source, r.inspection, existing)
                val canonical = File(store, canonicalName(m.id, m.versionCode))
                // Smoke check: the exact class the runtime factory will load
                val smoke = runCatching {
                    DexClassLoader(canonical.absolutePath, oatDir(store).absolutePath, null, appContext.classLoader)
                        .loadClass(m.entryClass)
                }
                if (smoke.isFailure) {
                    canonical.delete()
                    if (rescan) scan(appContext, reservedIds)
                    val msg = smoke.exceptionOrNull()?.message.orEmpty().take(160)
                    return ImportResult.Rejected("类加载校验失败（包已丢弃）：$msg")
                }
                if (rescan) scan(appContext, reservedIds)
                return ImportResult.Imported(m.id, m.displayName, m.versionName, m.versionCode)
            }
        }
    }

    // ── Pre-import preview (no install, no class loading) ──────────────────

    sealed interface PeekResult {
        /** Package verified clean enough to show in the preview card. Nothing is installed yet. */
        data class Peeked(
            val id: String,
            val displayName: String,
            val versionName: String,
            val versionCode: Int,
            val apiVersion: Int,
            val dataVersion: Int,
            val entryClass: String,
            val sensitive: Boolean,
            val background: String,
            val permissions: List<String>,
            val dependsOn: List<String>,
            val sizeBytes: Long,
            val sha256: String,
            /** Highest already-installed versionCode for this id, if any (downgrade warning). */
            val installedVersionCode: Int?,
            /** e.g. Exact→Deferrable coercion applied while parsing; worth surfacing verbatim. */
            val coercionNotes: List<String>,
        ) : PeekResult

        data class Rejected(val stage: String, val reason: String) : PeekResult
    }

    /**
     * Copies a SAF/content URI into a throwaway cache file and runs the static verifier on it.
     * Installs nothing, loads no classes, and leaves the store untouched — the caller shows the
     * preview card and calls [importFromUri] only after the user confirms.
     */
    fun peekPackage(context: Context, uri: android.net.Uri, reservedIds: Set<String>): PeekResult =
        synchronized(lock) {
            val appContext = context.applicationContext
            val store = storeDir(appContext)
            val sdkInt = hostSdkInt()
            val hostPerms = hostPermissions(appContext)
            val temp = File(cacheDir(store), "peek-${UUID.randomUUID()}.skypkg")
            return try {
                val copied = runCatching {
                    appContext.contentResolver.openInputStream(uri)?.use { input ->
                        temp.outputStream().use { out -> input.copyTo(out) }
                        true
                    } ?: false
                }.getOrDefault(false)
                if (!copied) return PeekResult.Rejected("file", "无法读取所选文件（权限或来源问题）")
                if (temp.length() > MAX_PACKAGE_BYTES) {
                    return PeekResult.Rejected("file", "包体积超过 ${MAX_PACKAGE_BYTES / (1024 * 1024)} MB 上限")
                }
                val peekId = quickManifestId(temp)
                    ?: return PeekResult.Rejected("manifest", "manifest.json 缺失或无法解析")
                val availableIds = reservedIds + storeCandidateIds(store) + peekId
                when (val r = SkypkgVerifier.verifyFile(temp, sdkInt, hostPerms, reservedIds, availableIds)) {
                    is SkypkgVerifier.Result.Rejected ->
                        PeekResult.Rejected(r.stage, "[${r.stage}] ${r.reason}")
                    is SkypkgVerifier.Result.Ok -> {
                        val m = r.inspection.manifest
                        PeekResult.Peeked(
                            id = m.id,
                            displayName = m.displayName,
                            versionName = m.versionName,
                            versionCode = m.versionCode,
                            apiVersion = m.apiVersion,
                            dataVersion = m.dataVersion,
                            entryClass = m.entryClass,
                            sensitive = m.sensitive,
                            background = m.background.name,
                            permissions = m.permissions.map { it.name }.sorted(),
                            dependsOn = m.dependsOn,
                            sizeBytes = r.inspection.sizeBytes,
                            sha256 = r.inspection.sha256,
                            installedVersionCode = readIndex(store).packages
                                .filter { it.id == m.id }
                                .maxOfOrNull { it.versionCode },
                            coercionNotes = m.coercionNotes,
                        )
                    }
                }
            } finally {
                runCatching { temp.delete() }
            }
        }

    /** Copies a SAF/content URI into cache and imports it. */
    fun importFromUri(context: Context, uri: android.net.Uri, reservedIds: Set<String>): ImportResult {
        val appContext = context.applicationContext
        val store = storeDir(appContext)
        val temp = File(cacheDir(store), "saf-${UUID.randomUUID()}.skypkg")
        return try {
            val copied = runCatching {
                appContext.contentResolver.openInputStream(uri)?.use { input ->
                    temp.outputStream().use { out -> input.copyTo(out) }
                    true
                } ?: false
            }.getOrDefault(false)
            if (!copied) ImportResult.Rejected("无法读取所选文件（权限或来源问题）")
            else importFromFile(appContext, temp, reservedIds)
        } finally {
            runCatching { temp.delete() }
        }
    }

    /**
     * Imports every `*.skypkg` directly inside the given SAF tree (non-recursive) and remembers
     * the folder as a drop-folder so boot-time scans pick up future packages automatically.
     */
    fun importFromDropFolder(context: Context, treeUri: android.net.Uri, reservedIds: Set<String>): FolderImportReport {
        val appContext = context.applicationContext
        val store = storeDir(appContext)
        recordDropFolder(store, treeUri.toString())
        persistTreeReadPermission(appContext, treeUri)

        val children = openTreeSkypkgChildren(appContext, treeUri).toList()
        val rejected = mutableListOf<Pair<String, String>>()
        val imported = mutableListOf<ImportResult.Imported>()
        var deferred = children
        // Two passes: a package whose dependsOn target is imported earlier in the same folder
        // must be retried once the target is in the store.
        repeat(2) { pass ->
            val stillPending = mutableListOf<TreeChild>()
            val retryable = mutableListOf<Pair<TreeChild, String>>()
            for (child in deferred) {
                when (val result = importTreeChild(appContext, store, child, reservedIds)) {
                    is ImportResult.Imported -> imported += result
                    is ImportResult.Rejected -> {
                        if (pass == 0 && "缺少依赖" in result.reason) {
                            stillPending += child
                        } else {
                            rejected += child.displayName to result.reason
                        }
                    }
                }
            }
            deferred = stillPending
            if (deferred.isEmpty()) return@repeat
            // last pass exhausted without progress -> all remaining are genuinely missing deps
            if (pass == 1) {
                for (child in stillPending) {
                    rejected += child.displayName to "缺少依赖插件（文件夹内与已安装包均不满足）"
                }
            }
            @Suppress("UNUSED_VARIABLE") val unused = retryable
        }
        scan(appContext, reservedIds)
        return FolderImportReport(imported, rejected)
    }

    /**
     * Deletes the stored package for [id]: removes the files from the store and best-effort
     * deletes matching package documents from every remembered drop-folder. Plugin **data** is
     * not touched here (the caller decides via the kernel's uninstall flow / wipeData switch).
     */
    fun deletePackage(context: Context, id: String, reservedIds: Set<String>): DeletionResult = synchronized(lock) {
        val appContext = context.applicationContext
        val store = storeDir(appContext)
        val index = readIndex(store)
        val victims = index.packages.filter { it.id == id }
        var deletedStore = 0
        for (v in victims) {
            if (File(store, v.fileName).delete()) deletedStore++
        }
        store.listFiles { f -> f.isFile && f.name.startsWith("$id-") && f.name.endsWith(".skypkg") }
            ?.forEach { if (it.delete()) deletedStore++ }

        var removedFromTrees = 0
        var treeFailures = 0
        for (uriString in index.dropFolders) {
            val treeUri = runCatching { android.net.Uri.parse(uriString) }.getOrNull() ?: continue
            for (child in openTreeSkypkgChildren(appContext, treeUri)) {
                if (child.displayName.startsWith("$id-")) {
                    val ok = runCatching {
                        val docUri = android.net.Uri.parse(child.documentUri)
                        android.provider.DocumentsContract.deleteDocument(appContext.contentResolver, docUri)
                    }.getOrDefault(false)
                    if (ok) removedFromTrees++ else treeFailures++
                }
            }
        }
        if (deletedStore > 0) scan(appContext, reservedIds)
        DeletionResult(deletedStore, removedFromTrees, treeFailures)
    }

    private fun importTreeChild(
        context: Context,
        store: File,
        child: TreeChild,
        reservedIds: Set<String>,
    ): ImportResult {
        val temp = File(cacheDir(store), "drop-${UUID.randomUUID()}.skypkg")
        return try {
            child.openStream().use { input -> temp.outputStream().use { out -> input.copyTo(out) } }
            importFromFileInternal(context, temp, reservedIds, rescan = false)
        } catch (e: Exception) {
            ImportResult.Rejected(e.message.orEmpty().take(160))
        } finally {
            runCatching { temp.delete() }
        }
    }

    // ── Staging merges (boot time) ────────────────────────────────────────

    // Merge Android/data/<pkg>/files/plugins/*.skypkg (adb push staging area).
    private fun mergeExternalFilesStaging(
        context: Context,
        store: File,
        reserved: Set<String>,
        hostPerms: Set<String>,
        sdkInt: Int,
        diagnostics: MutableList<ExternalPluginDiagnostic>,
    ) {
        val stagingDir = runCatching { context.getExternalFilesDir(null)?.let { File(it, "plugins") } }
            .getOrNull() ?: return
        if (!stagingDir.isDirectory) return
        val staged = stagingDir.listFiles { f -> f.isFile && f.name.endsWith(".skypkg", ignoreCase = true) }
            ?.sortedBy { it.name }.orEmpty()
        for (file in staged) {
            // installStaged consumes (moves) the staging file on success
            installStaged(context, store, file, reserved, hostPerms, sdkInt, diagnostics, file.name, deleteSource = true)
        }
    }

    /** Merge every remembered SAF drop-folder (non-recursive). */
    private fun mergeDropFolders(
        context: Context,
        store: File,
        reserved: Set<String>,
        hostPerms: Set<String>,
        sdkInt: Int,
        diagnostics: MutableList<ExternalPluginDiagnostic>,
    ) {
        val folders = readIndex(store).dropFolders
        if (folders.isEmpty()) return
        for (uriString in folders) {
            val uri = runCatching { android.net.Uri.parse(uriString) }.getOrNull() ?: continue
            val children = openTreeSkypkgChildren(context, uri).toList()
            if (children.isEmpty() && !hasTreeReadPermission(context, uri)) {
                diagnostics += ExternalPluginDiagnostic(
                    uriString.take(64),
                    "dropFolder",
                    "放置文件夹不可访问（权限被撤销，或文件夹内没有 .skypkg）",
                )
                continue
            }
            for (child in children) {
                val temp = File(cacheDir(store), "merge-${UUID.randomUUID()}.skypkg")
                try {
                    child.openStream().use { input -> temp.outputStream().use { out -> input.copyTo(out) } }
                    installStaged(context, store, temp, reserved, hostPerms, sdkInt, diagnostics, child.displayName)
                } catch (e: Exception) {
                    diagnostics += ExternalPluginDiagnostic(child.displayName, "dropFolder", e.message.orEmpty().take(160))
                } finally {
                    runCatching { temp.delete() }
                }
            }
        }
    }

    /** Verify + move into store (boot-time path; no smoke load — the kernel will register or quarantine). */
    private fun installStaged(
        context: Context,
        store: File,
        source: File,
        reserved: Set<String>,
        hostPerms: Set<String>,
        sdkInt: Int,
        diagnostics: MutableList<ExternalPluginDiagnostic>,
        displayName: String,
        deleteSource: Boolean = false,
    ): Boolean {
        val importId = quickManifestId(source)
        if (importId == null) {
            diagnostics += ExternalPluginDiagnostic(displayName, "manifest", "manifest.json 缺失或无法解析")
            return false
        }
        val availableIds = reserved + storeCandidateIds(store) + importId
        return when (val r = SkypkgVerifier.verifyFile(source, sdkInt, hostPerms, reserved, availableIds)) {
            is SkypkgVerifier.Result.Rejected -> {
                diagnostics += ExternalPluginDiagnostic(displayName, r.stage, r.reason)
                false
            }
            is SkypkgVerifier.Result.Ok -> {
                val existing = readIndex(store).packages.filter { it.id == r.inspection.manifest.id }
                val maxExisting = existing.maxOfOrNull { it.versionCode }
                if (maxExisting != null && r.inspection.manifest.versionCode < maxExisting) {
                    // Already have a newer build — silently skip the stale drop
                    if (deleteSource) runCatching { source.delete() }
                    return true
                }
                installIntoStore(store, source, r.inspection, existing)
                true
            }
        }
    }

    /** Moves [verifiedSource] into the store atomically as `<id>-<versionCode>.skypkg`. */
    /**
     * Moves [verifiedSource] into the store as `<id>-<versionCode>.skypkg`. The source file is
     * always consumed (deleted) by this call — callers must pass a throwaway copy/staging file.
     */
    private fun installIntoStore(
        store: File,
        verifiedSource: File,
        inspection: SkypkgVerifier.Inspection,
        existing: List<InstalledExternalPlugin>,
    ) {
        val m = inspection.manifest
        val canonical = File(store, canonicalName(m.id, m.versionCode))
        val tempTarget = File(store, canonical.name + ".tmp")
        verifiedSource.copyTo(tempTarget, overwrite = true)
        for (old in existing) {
            if (old.fileName != canonical.name) {
                runCatching { File(store, old.fileName).delete() }
            }
        }
        if (!tempTarget.renameTo(canonical)) {
            tempTarget.copyTo(canonical, overwrite = true)
            tempTarget.delete()
        }
        runCatching { verifiedSource.delete() }
    }

    // ── SAF / DocumentsContract helpers ───────────────────────────────────

    private data class TreeChild(
        val displayName: String,
        val documentId: String,
        val documentUri: String,
        val context: Context,
    ) {
        fun openStream(): java.io.InputStream {
            val uri = android.net.Uri.parse(documentUri)
            return context.contentResolver.openInputStream(uri)
                ?: throw java.io.IOException("无法打开「$displayName」")
        }
    }

    private fun openTreeSkypkgChildren(context: Context, treeUri: android.net.Uri): Sequence<TreeChild> = sequence {
        val resolver = context.applicationContext.contentResolver
        val treeDocId = runCatching { android.provider.DocumentsContract.getTreeDocumentId(treeUri) }
            .getOrNull() ?: return@sequence
        val childrenUri = android.provider.DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, treeDocId)
        val cursor = runCatching {
            resolver.query(
                childrenUri,
                arrayOf(
                    android.provider.DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                    android.provider.DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                    android.provider.DocumentsContract.Document.COLUMN_MIME_TYPE,
                ),
                null,
                null,
                null,
            )
        }.getOrNull() ?: return@sequence
        cursor.use { c ->
            val idIdx = c.getColumnIndex(android.provider.DocumentsContract.Document.COLUMN_DOCUMENT_ID)
            val nameIdx = c.getColumnIndex(android.provider.DocumentsContract.Document.COLUMN_DISPLAY_NAME)
            while (c.moveToNext()) {
                val name = if (nameIdx >= 0) c.getString(nameIdx) else null
                val docId = if (idIdx >= 0) c.getString(idIdx) else null
                if (name.isNullOrBlank() || docId == null) continue
                if (!name.endsWith(".skypkg", ignoreCase = true)) continue
                val docUri = android.provider.DocumentsContract.buildDocumentUriUsingTree(treeUri, docId)
                yield(TreeChild(name, docId, docUri.toString(), context.applicationContext))
            }
        }
    }

    private fun recordDropFolder(store: File, uriString: String) {
        val prior = readIndex(store)
        if (uriString in prior.dropFolders) return
        writeIndex(store, prior.copy(dropFolders = prior.dropFolders + uriString))
    }

    private fun persistTreeReadPermission(context: Context, treeUri: android.net.Uri) {
        runCatching {
            context.contentResolver.takePersistableUriPermission(
                treeUri,
                android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION or android.content.Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
            )
        }.recoverCatching {
            // Some providers grant read only
            context.contentResolver.takePersistableUriPermission(
                treeUri,
                android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION,
            )
        }
    }

    private fun hasTreeReadPermission(context: Context, treeUri: android.net.Uri): Boolean =
        context.contentResolver.persistedUriPermissions.any {
            it.uri == treeUri && it.isReadPermission
        }

    // ── Misc ──────────────────────────────────────────────────────────────

    private val ID_QUICK = Regex("^[a-z0-9][a-z0-9_-]{1,31}$")

    /** Reads only the manifest `id` from a package without full verification. */
    internal fun quickManifestId(file: File): String? = runCatching {
        java.util.zip.ZipFile(file).use { zip ->
            val entry = zip.getEntry("manifest.json") ?: return null
            if (entry.size > SkypkgManifestParser.MAX_MANIFEST_BYTES) return null
            val bytes = zip.getInputStream(entry).readBytes()
            val parsed = lenientJson.parseToJsonElement(bytes.decodeToString()) as? JsonObject
            (parsed?.get("id") as? JsonPrimitive)?.content?.trim()?.takeIf { ID_QUICK.matches(it) }
        }
    }.getOrNull()

    private fun storeCandidateIds(store: File): Set<String> =
        store.listFiles { f -> f.isFile && f.name.endsWith(".skypkg", ignoreCase = true) }
            ?.mapNotNull { quickManifestId(it) }?.toSet().orEmpty()
}
