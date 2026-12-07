package dev.planetarium.sky.pluginloader

import dev.planetarium.sky.pluginapi.BackgroundPolicy
import dev.planetarium.sky.pluginapi.Permission
import dev.planetarium.sky.pluginapi.PluginApi
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * Raw wire format of `manifest.json` inside a `.skypkg` package.
 * Schema 1 is the legacy format; schema 2 adds explicit required-feature negotiation.
 * Unknown top-level fields are ignored, but known fields are strictly validated by [SkypkgManifestParser.parse].
 */
@Serializable
internal data class SkypkgManifestJson(
    val schemaVersion: Int = -1,
    val id: String = "",
    val displayName: String = "",
    val versionName: String = "",
    val versionCode: Int = -1,
    val apiVersion: Int = -1,
    val dataVersion: Int = -1,
    val entryClass: String = "",
    val packageName: String = "",
    val sensitive: Boolean = false,
    val background: String = "None",
    val permissions: List<String> = emptyList(),
    val minSdk: Int = -1,
    val minDataVersion: Int? = null,
    val dependsOn: List<String> = emptyList(),
    val requiredFeatures: List<String> = emptyList(),
    val sha256sums: Map<String, String> = emptyMap(),
    val signerSha256: String? = null,
)

enum class SkypkgRequiredFeature(val wireCode: String) {
    STRUCTURED_DIAGNOSTICS_V1("structured-diagnostics-v1"),
}

/**
 * Validated, ready-to-consume external package manifest.
 * [background] is already coerced (`Exact` → `Deferrable` + [coercionNotes]) per the
 * development-mode trust model; [permissions] is the intersection subset the host can grant.
 */
data class SkypkgManifest(
    val id: String,
    val displayName: String,
    val versionName: String,
    val versionCode: Int,
    val apiVersion: Int,
    val dataVersion: Int,
    val entryClass: String,
    val packageName: String,
    val sensitive: Boolean,
    val background: BackgroundPolicy,
    val permissions: Set<Permission>,
    val minSdk: Int,
    val dependsOn: List<String>,
    val sha256sums: Map<String, String>,
    val signerSha256: String?,
    val coercionNotes: List<String>,
    val requiredFeatures: Set<SkypkgRequiredFeature> = emptySet(),
)

object SkypkgManifestParser {

    const val LEGACY_SCHEMA_VERSION: Int = 1
    const val SCHEMA_VERSION: Int = 2
    const val MAX_REQUIRED_FEATURES: Int = 16
    const val MAX_MANIFEST_BYTES: Long = 16L * 1024

    private val supportedFeatures = SkypkgRequiredFeature.entries.associateBy { it.wireCode }
    const val MAX_ID_LENGTH: Int = 32
    const val MAX_DISPLAY_NAME_LENGTH: Int = 32
    const val MAX_VERSION_NAME_LENGTH: Int = 64

    /** `[a-z0-9][a-z0-9_-]{1,31}` — 2..32 chars (PLAN-style plugin id). */
    private val ID_REGEX = Regex("^[a-z0-9][a-z0-9_-]{1,31}$")
    private val PACKAGE_REGEX = Regex("^[A-Za-z_$][A-Za-z0-9_$]*(\\.[A-Za-z_$][A-Za-z0-9_$]*)*$")
    private val CLASS_NAME_REGEX = PACKAGE_REGEX
    private val SHA256_REGEX = Regex("^[0-9a-f]{64}$")

    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = false
    }

    /**
     * Parses and validates raw manifest bytes.
     *
     * @param hostSdkInt        current device API level; packages requiring a newer platform are rejected.
     * @param hostPermissions   Android permission strings the host app merged into its manifest
     *                          (e.g. from `PackageManager.GET_PERMISSIONS`), intersected with [Permission].
     * @param reservedIds       built-in / already-loaded plugin ids; collisions are rejected.
     * @param availableIds      ids that will exist in the final merged table (built-in ∪ external); used for dependsOn.
     */
    fun parse(
        bytes: ByteArray,
        hostSdkInt: Int,
        hostPermissions: Set<String>,
        reservedIds: Set<String>,
        availableIds: Set<String>,
    ): ManifestResult {
        if (bytes.size > MAX_MANIFEST_BYTES) {
            return ManifestResult.Rejected("manifest.json 超过 ${MAX_MANIFEST_BYTES / 1024} KB 上限")
        }
        val raw = runCatching {
            json.decodeFromString(SkypkgManifestJson.serializer(), bytes.decodeToString())
        }.getOrElse { t ->
            return ManifestResult.Rejected("manifest.json 无法解析：${t.message.orEmpty().take(160)}")
        }

        if (raw.schemaVersion !in LEGACY_SCHEMA_VERSION..SCHEMA_VERSION) {
            return ManifestResult.Rejected(
                "schemaVersion=${raw.schemaVersion}，仅支持 $LEGACY_SCHEMA_VERSION..$SCHEMA_VERSION",
            )
        }
        if (raw.requiredFeatures.size > MAX_REQUIRED_FEATURES || raw.requiredFeatures.distinct().size != raw.requiredFeatures.size) {
            return ManifestResult.Rejected("requiredFeatures 数量超限或包含重复项")
        }
        if (raw.schemaVersion == LEGACY_SCHEMA_VERSION && raw.requiredFeatures.isNotEmpty()) {
            return ManifestResult.Rejected("schemaVersion=1 不允许声明 requiredFeatures")
        }
        val requiredFeatures = raw.requiredFeatures.map { featureCode ->
            supportedFeatures[featureCode]
                ?: return ManifestResult.Rejected("requiredFeatures 包含宿主不支持的能力")
        }.toSet()
        val id = raw.id.trim()
        if (!ID_REGEX.matches(id)) {
            return ManifestResult.Rejected("无效的 id「${raw.id.take(40)}」：需匹配 ${ID_REGEX.pattern}")
        }
        if (id in reservedIds) {
            return ManifestResult.Rejected("id「$id」与内置/已安装插件冲突")
        }
        val displayName = raw.displayName.trim()
        if (displayName.isEmpty() || displayName.length > MAX_DISPLAY_NAME_LENGTH) {
            return ManifestResult.Rejected("displayName 需为 1–$MAX_DISPLAY_NAME_LENGTH 字符")
        }
        val versionName = raw.versionName.trim()
        if (versionName.isEmpty() || versionName.length > MAX_VERSION_NAME_LENGTH) {
            return ManifestResult.Rejected("versionName 需为 1–$MAX_VERSION_NAME_LENGTH 字符")
        }
        if (raw.versionCode < 0) {
            return ManifestResult.Rejected("versionCode 必须 ≥ 0")
        }
        if (raw.apiVersion != PluginApi.ABI) {
            return ManifestResult.Rejected(
                "apiVersion=${raw.apiVersion}，宿主要求 ABI ${PluginApi.ABI}；请用相匹配的宿主重新编译插件",
            )
        }
        if (raw.dataVersion < 1) {
            return ManifestResult.Rejected("dataVersion 必须 ≥ 1")
        }
        val entryClass = raw.entryClass.trim()
        if (entryClass.length > 256 || !CLASS_NAME_REGEX.matches(entryClass)) {
            return ManifestResult.Rejected("entryClass 不是合法的全限定类名")
        }
        val packageName = raw.packageName.trim()
        if (packageName.isEmpty() || packageName.length > 128 || !PACKAGE_REGEX.matches(packageName)) {
            return ManifestResult.Rejected("packageName 不是合法的包名")
        }
        if (raw.minSdk < 1 || raw.minSdk > hostSdkInt) {
            return ManifestResult.Rejected("minSdk=${raw.minSdk}，本机 API $hostSdkInt 无法运行")
        }

        // background: unknown values are rejected; Exact is coerced to Deferrable (dev-mode policy).
        val coercionNotes = mutableListOf<String>()
        val background = when (raw.background.trim()) {
            "None" -> BackgroundPolicy.None
            "Deferrable" -> BackgroundPolicy.Deferrable
            "ShortForeground" -> BackgroundPolicy.ShortForeground
            "Exact" -> {
                coercionNotes += "background=Exact 在外部包中降级为 Deferrable（开发模式策略）"
                BackgroundPolicy.Deferrable
            }
            else -> return ManifestResult.Rejected("background「${raw.background.take(24)}」不是合法枚举值")
        }

        // permissions: unknown names rejected; must be a subset of host ∩ Permission enum.
        val hostPermissionSet = Permission.entries
            .map { it.androidPermission }
            .filterTo(HashSet()) { it in hostPermissions }
        val granted = LinkedHashSet<Permission>()
        for (name in raw.permissions.map { it.trim() }) {
            val match = Permission.entries.firstOrNull { it.name == name }
                ?: return ManifestResult.Rejected("permissions 包含未知项「${name.take(32)}」")
            if (match.androidPermission !in hostPermissionSet) {
                return ManifestResult.Rejected("权限 ${match.name} 超出宿主声明范围，拒载")
            }
            granted += match
        }

        // dependsOn: v1 does existence checking only (no topology); missing → reject.
        val depIds = raw.dependsOn.map { it.trim() }
        for (dep in depIds) {
            if (!ID_REGEX.matches(dep)) {
                return ManifestResult.Rejected("dependsOn 含非法 id「${dep.take(32)}」")
            }
            if (dep !in availableIds) {
                return ManifestResult.Rejected("缺少依赖插件「$dep」（v1 不自动解决依赖）")
            }
        }

        // sha256sums: keys must be relative safe paths; values lowercase hex sha256.
        val sums = LinkedHashMap<String, String>()
        for ((path, hash) in raw.sha256sums) {
            val clean = path.trim()
            if (clean.isEmpty() || clean.startsWith("/") || ".." in clean.split('/') || clean.contains('\\')) {
                return ManifestResult.Rejected("sha256sums 包含非法路径「${clean.take(64)}」")
            }
            val h = hash.trim().lowercase()
            if (!SHA256_REGEX.matches(h)) {
                return ManifestResult.Rejected("sha256sums[「${clean.take(64)}」] 不是 SHA-256 十六进制")
            }
            sums[clean] = h
        }

        val signer = raw.signerSha256?.trim()?.lowercase()?.takeIf { it.isNotEmpty() }
        if (signer != null && !SHA256_REGEX.matches(signer)) {
            return ManifestResult.Rejected("signerSha256 不是 SHA-256 十六进制")
        }

        return ManifestResult.Ok(
            SkypkgManifest(
                id = id,
                displayName = displayName,
                versionName = versionName,
                versionCode = raw.versionCode,
                apiVersion = raw.apiVersion,
                dataVersion = raw.dataVersion,
                entryClass = entryClass,
                packageName = packageName,
                sensitive = raw.sensitive,
                background = background,
                permissions = granted,
                minSdk = raw.minSdk,
                dependsOn = depIds,
                sha256sums = sums,
                signerSha256 = signer,
                coercionNotes = coercionNotes,
                requiredFeatures = requiredFeatures,
            ),
        )
    }
}

sealed interface ManifestResult {
    data class Ok(val manifest: SkypkgManifest) : ManifestResult
    data class Rejected(val reason: String) : ManifestResult
}
