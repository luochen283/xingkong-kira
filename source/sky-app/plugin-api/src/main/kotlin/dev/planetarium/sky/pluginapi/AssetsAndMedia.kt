package dev.planetarium.sky.pluginapi

import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.flow.Flow
import okio.Buffer
import okio.Source
import java.io.InputStream

/**
 * PLAN.md Section 7.1–7.4 — System Default Asset Kind.
 */
enum class SysAssetKind {
    ICON,
    ILLUSTRATION,
    PLACEHOLDER,
    FEEDBACK_LOTTIE,
    NOTIFICATION_SMALL,
}

/**
 * PLAN.md Section 7.3 & 7.4 — Compile-time typed catalog of `:default-assets` keys.
 *
 * Rules (PLAN.md 7.3):
 * 1. Typos fail at compile time (`SysAsset.Icon.Delete`).
 * 2. Published keys are never deleted — only marked `@Deprecated` if superseded.
 * 3. Plugins cannot override or mutate default assets.
 */
sealed interface SysAsset {
    val key: String
    val kind: SysAssetKind

    /**
     * 90 curated Material Symbols vector icons converted to VectorDrawables (`sys_icon_<stem>`).
     * Documented 1-to-1 in `docs/CATALOG.md`.
     */
    enum class Icon(override val key: String) : SysAsset {
        // 1. Navigation (12)
        Back("icon_back"),
        Close("icon_close"),
        Menu("icon_menu"),
        ChevronRight("icon_chevron_right"),
        ChevronDown("icon_chevron_down"),
        ExpandLess("icon_expand_less"),
        Home("icon_home"),
        ArrowUpward("icon_arrow_upward"),
        ArrowForward("icon_arrow_forward"),
        MoreVert("icon_more_vert"),
        MoreHoriz("icon_more_horiz"),
        OpenInNew("icon_open_in_new"),

        // 2. CRUD & Editing (12)
        Add("icon_add"),
        Edit("icon_edit"),
        Delete("icon_delete"),
        Save("icon_save"),
        Check("icon_check"),
        Cancel("icon_cancel"),
        Copy("icon_copy"),
        Paste("icon_paste"),
        Undo("icon_undo"),
        Redo("icon_redo"),
        Archive("icon_archive"),
        Unarchive("icon_unarchive"),

        // 3. Search, Sort & Filter (10)
        Search("icon_search"),
        Sort("icon_sort"),
        FilterList("icon_filter_list"),
        Tune("icon_tune"),
        GridView("icon_grid_view"),
        ViewList("icon_view_list"),
        Bookmark("icon_bookmark"),
        Star("icon_star"),
        Label("icon_label"),
        Pin("icon_pin"),

        // 4. Share & Transfer (8)
        Share("icon_share"),
        Download("icon_download"),
        Upload("icon_upload"),
        QrCode("icon_qr_code"),
        Link("icon_link"),
        Attachment("icon_attachment"),
        FolderOpen("icon_folder_open"),
        CloudOff("icon_cloud_off"),

        // 5. Settings, Security & Kernel (16)
        Settings("icon_settings"),
        Lock("icon_lock"),
        LockOpen("icon_lock_open"),
        Fingerprint("icon_fingerprint"),
        Shield("icon_shield"),
        Key("icon_key"),
        Visibility("icon_visibility"),
        VisibilityOff("icon_visibility_off"),
        Verified("icon_verified"),
        Restore("icon_restore"),
        Backup("icon_backup"),
        History("icon_history"),
        Memory("icon_memory"),
        Speed("icon_speed"),
        DarkMode("icon_dark_mode"),
        LightMode("icon_light_mode"),

        // 6. Status & Alerts (12)
        Info("icon_info"),
        Warning("icon_warning"),
        Error("icon_error"),
        CheckCircle("icon_check_circle"),
        Help("icon_help"),
        Notifications("icon_notifications"),
        NotificationsOff("icon_notifications_off"),
        Schedule("icon_schedule"),
        Alarm("icon_alarm"),
        Bolt("icon_bolt"),
        BugReport("icon_bug_report"),
        Healing("icon_healing"),

        // 7. File & Media Types (12)
        Description("icon_description"),
        Image("icon_image"),
        Movie("icon_movie"),
        AudioTrack("icon_audio_track"),
        Code("icon_code"),
        TableChart("icon_table_chart"),
        PictureAsPdf("icon_picture_as_pdf"),
        Folder("icon_folder"),
        Inventory("icon_inventory"),
        Camera("icon_camera"),
        PhotoLibrary("icon_photo_library"),
        Animation("icon_animation"),

        // 8. Observatory & General (8)
        Explore("icon_explore"),
        AutoAwesome("icon_auto_awesome"),
        Flare("icon_flare"),
        Timelapse("icon_timelapse"),
        CalendarToday("icon_calendar_today"),
        PersonOff("icon_person_off"),
        Layers("icon_layers"),
        Refresh("icon_refresh");

        override val kind: SysAssetKind get() = SysAssetKind.ICON
    }

    /**
     * 6 State Illustrations (`PLAN.md` 7.3: 空状态、加载失败、没有权限、没有数据、安全模式、离线 D-01 预留).
     */
    enum class Illustration(override val key: String) : SysAsset {
        Empty("ill_empty"),
        LoadFailed("ill_load_failed"),
        NoPermission("ill_no_permission"),
        NoData("ill_no_data"),
        SafeMode("ill_safe_mode"),
        @Deferred("D-01")
        Offline("ill_offline");

        override val kind: SysAssetKind get() = SysAssetKind.ILLUSTRATION
    }

    /**
     * 4 Standard Placeholders (`PLAN.md` 7.3: 图片加载中、图片加载失败、默认头像、插件默认图标).
     */
    enum class Placeholder(override val key: String) : SysAsset {
        ImageLoading("ph_image_loading"),
        ImageBroken("ph_image_broken"),
        AvatarDefault("ph_avatar_default"),
        PluginDefault("ph_plugin_default");

        override val kind: SysAssetKind get() = SysAssetKind.PLACEHOLDER
    }

    /**
     * 3 Feedback Animations using Lottie JSON (`PLAN.md` 7.3: 加载、成功、失败).
     */
    enum class Feedback(override val key: String) : SysAsset {
        Loading("anim_loading"),
        Success("anim_success"),
        Failure("anim_failure");

        override val kind: SysAssetKind get() = SysAssetKind.FEEDBACK_LOTTIE
    }

    /**
     * Monochrome small notification icon (`PLAN.md` 7.3).
     */
    enum class Notification(override val key: String) : SysAsset {
        SmallStatus("ic_stat_notify");

        override val kind: SysAssetKind get() = SysAssetKind.NOTIFICATION_SMALL
    }

    companion object {
        fun allEntries(): List<SysAsset> = buildList {
            addAll(Icon.entries)
            addAll(Illustration.entries)
            addAll(Placeholder.entries)
            addAll(Feedback.entries)
            addAll(Notification.entries)
        }
    }
}

/**
 * PLAN.md Section 7.4 & 7.5 — Compile-time typed bundled plugin asset descriptors
 * generated by `build-logic` (`PluginAssets.*`) from `src/main/plugin-assets/`.
 */
sealed interface BundledAsset {
    val pluginId: String
    val name: String
    val relativePath: String

    data class Vector(
        override val pluginId: String,
        override val name: String,
        val drawableResId: Int,
        val fallbackSvgRelativePath: String? = null,
    ) : BundledAsset {
        override val relativePath: String
            get() = fallbackSvgRelativePath ?: "vector/$name.svg"
    }

    data class Image(
        override val pluginId: String,
        override val name: String,
        override val relativePath: String,
    ) : BundledAsset

    data class Animated(
        override val pluginId: String,
        override val name: String,
        override val relativePath: String,
    ) : BundledAsset

    data class Lottie(
        override val pluginId: String,
        override val name: String,
        override val relativePath: String,
    ) : BundledAsset

    data class Sprite(
        override val pluginId: String,
        override val name: String,
        val imageRelativePath: String,
        val descriptorRelativePath: String,
    ) : BundledAsset {
        override val relativePath: String get() = imageRelativePath
    }

    data class Html(
        override val pluginId: String,
        override val name: String,
        val entryRelativePath: String,
    ) : BundledAsset {
        override val relativePath: String get() = entryRelativePath
    }

    data class Script(
        override val pluginId: String,
        override val name: String,
        val entryRelativePath: String,
    ) : BundledAsset {
        override val relativePath: String get() = entryRelativePath
    }

    @Deferred("D-04")
    data class Audio(
        override val pluginId: String,
        override val name: String,
        override val relativePath: String,
    ) : BundledAsset

    @Deferred("D-05")
    data class Raw(
        override val pluginId: String,
        override val name: String,
        override val relativePath: String,
    ) : BundledAsset
}

/**
 * PLAN.md Section 7.4 — Opaque typed asset reference resolved by [AssetService] or [MediaStore].
 * Enforces strict per-plugin namespace boundaries (`sys://`, `bundled://<id>/`, `media://<id>/`).
 */
sealed interface AssetRef {
    val uri: String

    data class Sys(
        val asset: SysAsset,
        val drawableResId: Int = 0,
        val fallbackAssetPath: String? = null,
    ) : AssetRef {
        override val uri: String get() = "sys://${asset.key}"
    }

    data class BundledVector(
        val ownerPluginId: String,
        val name: String,
        val drawableResId: Int,
        val fallbackSvgPath: String? = null,
    ) : AssetRef {
        override val uri: String get() = "bundled://$ownerPluginId/vector/$name"
    }

    data class BundledBitmap(
        val ownerPluginId: String,
        val relativePath: String,
    ) : AssetRef {
        override val uri: String get() = "bundled://$ownerPluginId/$relativePath"
    }

    data class BundledAnimated(
        val ownerPluginId: String,
        val relativePath: String,
    ) : AssetRef {
        override val uri: String get() = "bundled://$ownerPluginId/$relativePath"
    }

    data class BundledLottie(
        val ownerPluginId: String,
        val relativePath: String,
    ) : AssetRef {
        override val uri: String get() = "bundled://$ownerPluginId/$relativePath"
    }

    data class BundledSprite(
        val ownerPluginId: String,
        val name: String,
        val imageRelativePath: String,
        val descriptorRelativePath: String,
    ) : AssetRef {
        override val uri: String get() = "bundled://$ownerPluginId/$imageRelativePath"
    }

    data class BundledHtml(
        val ownerPluginId: String,
        val name: String,
        val entryRelativePath: String,
    ) : AssetRef {
        override val uri: String get() = "bundled://$ownerPluginId/$entryRelativePath"
    }

    data class BundledScript(
        val ownerPluginId: String,
        val name: String,
        val entryRelativePath: String,
    ) : AssetRef {
        override val uri: String get() = "bundled://$ownerPluginId/$entryRelativePath"
    }

    @Deferred("D-04")
    data class BundledAudio(
        val ownerPluginId: String,
        val relativePath: String,
    ) : AssetRef {
        override val uri: String get() = "bundled://$ownerPluginId/$relativePath"
    }
}

/**
 * PLAN.md Section 7.2 & 7.4 — Encrypted runtime media item stored at
 * `filesDir/plugins/<id>/media/<sha256>.<ext>` with metadata in the plugin's SQLCipher database.
 *
 * Implements [AssetRef] so it can be passed directly into [AssetImage].
 */
data class MediaRef(
    val pluginId: String,
    val sha256: String,
    val extension: String,
    val mime: String,
    val sizeBytes: Long,
    val widthPx: Int = 0,
    val heightPx: Int = 0,
    val createdAtEpochMs: Long = 0L,
) : AssetRef {
    val fileName: String get() = "$sha256.$extension"
    override val uri: String get() = "media://$pluginId/$fileName"
}

/**
 * PLAN.md Section 7.4 — Read-only bundled & system asset gateway for a plugin.
 */
interface AssetService {
    fun sys(key: SysAsset): AssetRef
    fun bundled(key: BundledAsset): AssetRef

    @Deferred("D-05")
    fun openRaw(key: BundledAsset.Raw): InputStream
}

/**
 * PLAN.md Section 7.4 — Per-plugin encrypted runtime media store (`media://<pluginId>/<sha256>.<ext>`).
 *
 * Supports Photo Picker with automatic fallback to `ACTION_OPEN_DOCUMENT` on non-GMS / AOSP devices.
 */
interface MediaStore {
    suspend fun import(uri: Uri): MediaRef
    suspend fun pickAndImportImage(): MediaRef?
    suspend fun put(source: Source, mime: String): MediaRef
    suspend fun putBytes(bytes: ByteArray, mime: String): MediaRef =
        put(Buffer().write(bytes), mime)
    suspend fun delete(ref: MediaRef)
    fun observe(): Flow<List<MediaRef>>
}

enum class HtmlMode {
    Snapshot,
    Live,
}

/**
 * Internal composition bridge implemented by `:capabilities:media` and supplied at the host root
 * so plugin modules never depend on Coil, Lottie, or `android.webkit.WebView`.
 */
interface KernelAssetRenderer {
    @Composable
    fun RenderAssetImage(
        ref: AssetRef,
        contentDescription: String?,
        modifier: Modifier,
        tint: Color?,
    )

    @Composable
    fun RenderSpriteImage(
        ref: AssetRef,
        animation: String,
        modifier: Modifier,
    )

    @Composable
    fun RenderLottieAsset(
        ref: AssetRef,
        modifier: Modifier,
        iterations: Int,
    )

    @Composable
    fun RenderHtmlContent(
        ref: AssetRef,
        mode: HtmlMode,
        params: Map<String, String>,
        modifier: Modifier,
    )

    @Composable
    fun RenderScriptAnimation(
        ref: AssetRef,
        modifier: Modifier,
    )
}

private object FallbackPreviewAssetRenderer : KernelAssetRenderer {
    @Composable
    override fun RenderAssetImage(
        ref: AssetRef,
        contentDescription: String?,
        modifier: Modifier,
        tint: Color?,
    ) {
        FallbackPlaceholderBox(label = contentDescription ?: ref.uri, modifier = modifier)
    }

    @Composable
    override fun RenderSpriteImage(ref: AssetRef, animation: String, modifier: Modifier) {
        FallbackPlaceholderBox(label = "Sprite:$animation", modifier = modifier)
    }

    @Composable
    override fun RenderLottieAsset(ref: AssetRef, modifier: Modifier, iterations: Int) {
        FallbackPlaceholderBox(label = "Lottie×$iterations", modifier = modifier)
    }

    @Composable
    override fun RenderHtmlContent(
        ref: AssetRef,
        mode: HtmlMode,
        params: Map<String, String>,
        modifier: Modifier,
    ) {
        FallbackPlaceholderBox(label = "HTML:${mode.name}", modifier = modifier)
    }

    @Composable
    override fun RenderScriptAnimation(ref: AssetRef, modifier: Modifier) {
        FallbackPlaceholderBox(label = "JS Anim", modifier = modifier)
    }

    @Composable
    private fun FallbackPlaceholderBox(label: String, modifier: Modifier) {
        Box(
            modifier = modifier
                .clip(RoundedCornerShape(8.dp))
                .background(MaterialTheme.colorScheme.surfaceVariant)
                .padding(6.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = label.take(18),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

val LocalKernelAssetRenderer = staticCompositionLocalOf<KernelAssetRenderer> {
    FallbackPreviewAssetRenderer
}

// ==============================================================================
// PLAN.md Section 7.4 — Official Plugin-Facing @Composable Asset Components
// ==============================================================================

@Composable
fun AssetImage(
    ref: AssetRef,
    contentDescription: String?,
    modifier: Modifier = Modifier,
    tint: Color? = null,
) {
    LocalKernelAssetRenderer.current.RenderAssetImage(
        ref = ref,
        contentDescription = contentDescription,
        modifier = modifier,
        tint = tint,
    )
}

@Composable
fun SpriteImage(
    ref: AssetRef,
    animation: String = "default",
    modifier: Modifier = Modifier,
) {
    LocalKernelAssetRenderer.current.RenderSpriteImage(
        ref = ref,
        animation = animation,
        modifier = modifier,
    )
}

@Composable
fun LottieAsset(
    ref: AssetRef,
    modifier: Modifier = Modifier,
    iterations: Int = 1,
) {
    LocalKernelAssetRenderer.current.RenderLottieAsset(
        ref = ref,
        modifier = modifier,
        iterations = iterations,
    )
}

@Composable
fun HtmlContent(
    ref: AssetRef,
    mode: HtmlMode = HtmlMode.Snapshot,
    params: Map<String, String> = emptyMap(),
    modifier: Modifier = Modifier,
) {
    LocalKernelAssetRenderer.current.RenderHtmlContent(
        ref = ref,
        mode = mode,
        params = params,
        modifier = modifier,
    )
}

@Composable
fun ScriptAnimation(
    ref: AssetRef,
    modifier: Modifier = Modifier,
) {
    LocalKernelAssetRenderer.current.RenderScriptAnimation(
        ref = ref,
        modifier = modifier,
    )
}

/**
 * PLAN.md Section 7.3 — Automatic first-character monogram icon when a plugin does not supply
 * its own custom icon (`插件没有提供自己的图标时，框架按插件名称的首字自动生成一个文字图标`).
 */
@Composable
fun PluginDefaultAvatar(
    displayName: String,
    iconRef: AssetRef? = null,
    modifier: Modifier = Modifier.size(38.dp),
) {
    if (iconRef != null) {
        AssetImage(
            ref = iconRef,
            contentDescription = displayName,
            modifier = modifier,
        )
    } else {
        val glyph = displayName.trim()
            .firstOrNull { !it.isWhitespace() }
            ?.uppercaseChar()
            ?.toString()
            ?: "✦"
        Box(
            modifier = modifier
                .clip(RoundedCornerShape(10.dp))
                .background(MaterialTheme.colorScheme.secondaryContainer)
                .border(
                    width = 1.dp,
                    color = MaterialTheme.colorScheme.outline.copy(alpha = 0.45f),
                    shape = RoundedCornerShape(10.dp),
                ),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = glyph,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSecondaryContainer,
            )
        }
    }
}
