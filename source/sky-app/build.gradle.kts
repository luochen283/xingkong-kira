import java.util.Locale

plugins {
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.android.library) apply false
    alias(libs.plugins.kotlin.compose) apply false
    alias(libs.plugins.kotlin.serialization) apply false
}

// ==============================================================================
// PLAN.md Section 2 — `./gradlew deferredReport`
// Scans source tree for @Deferred("D-XX") annotations and D-05 assetLimits relaxations
// ==============================================================================
abstract class DeferredReportTask : DefaultTask() {
    @get:InputFiles
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val scannedFiles: ConfigurableFileCollection

    @get:Internal
    abstract val rootDirProperty: DirectoryProperty

    @get:OutputFile
    abstract val reportFile: RegularFileProperty

    @TaskAction
    fun generate() {
        val root = rootDirProperty.get().asFile
        val deferredRegex = Regex("""@Deferred\(\s*(?:id\s*=\s*)?"(D-\d{2})"\s*\)""")
        val assetLimitsRegex = Regex("""\b(image|animated|lottie|rawSingleFile|pluginTotal)\s*\(([^)]*)\)""")
        val findings = mutableListOf<String>()
        val assetRelaxations = mutableListOf<String>()

        scannedFiles.files
            .filter { it.isFile }
            .sortedBy { it.relativeTo(root).invariantSeparatorsPath }
            .forEach { file ->
                val rel = file.relativeTo(root).invariantSeparatorsPath
                if (file.name != "build.gradle.kts") {
                    file.readLines().forEachIndexed { idx, line ->
                        deferredRegex.findAll(line).forEach { match ->
                            val id = match.groupValues[1]
                            findings += "- [$id] $rel:${idx + 1} -> ${line.trim()}"
                        }
                    }
                } else if (rel.startsWith("plugins/plugin-")) {
                    val text = file.readText()
                    if (text.contains("assetLimits")) {
                        assetLimitsRegex.findAll(text).forEach { m ->
                            assetRelaxations += "- [D-05] $rel -> ${m.value.replace(Regex("\\s+"), " ")}"
                        }
                    }
                }
            }

        // Scan per-plugin src/main/plugin-assets footprint for PLAN.md 7.5 Step 7
        val pluginAssetFootprints = mutableListOf<String>()
        val pluginsContainer = File(root, "plugins")
        if (pluginsContainer.isDirectory) {
            pluginsContainer.listFiles()
                ?.filter { it.isDirectory && it.name.startsWith("plugin-") }
                ?.sortedBy { it.name }
                ?.forEach { pluginDir ->
                    val paDir = File(pluginDir, "src/main/plugin-assets")
                    val files = if (paDir.isDirectory) {
                        paDir.walkTopDown()
                            .filter { it.isFile && it.name != "assets.yaml" && it.name != ".gitkeep" }
                            .toList()
                    } else {
                        emptyList()
                    }
                    val totalBytes = files.sumOf { it.length() }
                    val byCat = files.groupBy { f ->
                        f.relativeTo(paDir).invariantSeparatorsPath.substringBefore('/')
                    }.entries.sortedBy { it.key }.joinToString(", ") { (cat, list) ->
                        "$cat=${list.size} (${list.sumOf { it.length() }} B)"
                    }.ifEmpty { "0 bundled assets" }
                    pluginAssetFootprints += "- `${pluginDir.name}`: total=$totalBytes B [$byCat]"
                }
        }

        val summary = buildString {
            appendLine("# Deferred & Provisional Registry Report")
            appendLine()
            appendLine("## 1. @Deferred Markers (${findings.size})")
            appendLine()
            if (findings.isEmpty()) {
                appendLine("_(none)_")
            } else {
                findings.forEach { appendLine(it) }
            }
            appendLine()
            appendLine("## 2. D-05 Asset Limit Relaxations (${assetRelaxations.size})")
            appendLine()
            if (assetRelaxations.isEmpty()) {
                appendLine("_(none — all plugins conform to build-logic/asset-spec.toml defaults)_")
            } else {
                assetRelaxations.forEach { appendLine(it) }
            }
            appendLine()
            appendLine("## 3. Plugin Bundled Asset Footprint (${pluginAssetFootprints.size})")
            appendLine()
            if (pluginAssetFootprints.isEmpty()) {
                appendLine("_(no plugin modules)_")
            } else {
                pluginAssetFootprints.forEach { appendLine(it) }
            }
        }

        val out = reportFile.get().asFile
        out.parentFile.mkdirs()
        out.writeText(summary)
        logger.lifecycle(summary)
    }
}

tasks.register<DeferredReportTask>("deferredReport") {
    group = "verification"
    description = "Lists all @Deferred markers and D-05 asset limit relaxations (PLAN.md Section 2)."
    rootDirProperty.set(layout.projectDirectory)
    scannedFiles.from(
        fileTree(layout.projectDirectory) {
            include("**/src/main/**/*.kt", "plugins/*/build.gradle.kts")
            exclude("**/build/**", ".gradle/**", ".git/**", "releases/**", ".kotlin/**")
        }
    )
    reportFile.set(layout.buildDirectory.file("reports/deferred/deferred-report.md"))
}

// ==============================================================================
// PLAN.md Section 11 — `./gradlew newPlugin -Pid=xxx [-PdisplayName=...]`
// Generates a complete compile-time plugin skeleton under `plugins/plugin-<id>/`.
// Auto-discovered by `settings.gradle.kts` and `:app` with zero kernel/app edits.
// ==============================================================================
abstract class NewPluginScaffoldTask : DefaultTask() {

    @get:Input
    @get:Optional
    abstract val requestedId: Property<String>

    @get:Input
    @get:Optional
    abstract val requestedDisplayName: Property<String>

    @get:Internal
    abstract val rootProjectDir: DirectoryProperty

    @TaskAction
    fun scaffold() {
        val id = requestedId.orNull?.trim().orEmpty()
        val idRegex = Regex("^[a-z][a-z0-9_]{2,31}$")
        if (id.isEmpty()) {
            throw GradleException(
                "Missing required parameter `-Pid=<plugin_id>`. Usage: ./gradlew newPlugin -Pid=my_plugin"
            )
        }
        if (!idRegex.matches(id)) {
            throw GradleException(
                "Invalid plugin ID '$id'. Must match ${idRegex.pattern} (lowercase letters, digits, underscore, 3..32 chars)."
            )
        }

        val root = rootProjectDir.get().asFile
        val pluginDir = File(root, "plugins/plugin-$id")
        if (pluginDir.exists()) {
            throw GradleException("Plugin directory already exists: ${pluginDir.relativeTo(root).invariantSeparatorsPath}")
        }

        val pascal = id.split('_')
            .filter { it.isNotEmpty() }
            .joinToString("") { part ->
                part.replaceFirstChar { ch ->
                    if (ch.isLowerCase()) ch.titlecase(Locale.ROOT) else ch.toString()
                }
            }
        val className = "${pascal}Plugin"
        val displayName = requestedDisplayName.orNull?.trim()?.takeIf { it.isNotEmpty() } ?: pascal
        val pkgPath = "dev/planetarium/sky/plugin/$id"

        File(pluginDir, "src/main/kotlin/$pkgPath").mkdirs()
        File(pluginDir, "src/main/plugin-assets").mkdirs()
        File(pluginDir, "src/test/kotlin/$pkgPath").mkdirs()

        File(pluginDir, "build.gradle.kts").writeText(
            """
            plugins {
                id("mk.plugin")
            }

            kernelPlugin {
                id.set("$id")
                displayName.set("$displayName")
                dataVersion.set(1)
                sensitive.set(false)
                defaultEnabled.set(false) // 仅内置默认插件设为 true，普通插件默认关闭并支持随时卸载
                background.set(BackgroundPolicy.None)
                // 如需系统权限，在此处与 src/main/AndroidManifest.xml 同步声明：
                // permissions(Permission.POST_NOTIFICATIONS)
            }
            """.trimIndent() + "\n"
        )

        File(pluginDir, "src/main/AndroidManifest.xml").writeText(
            """
            <?xml version="1.0" encoding="utf-8"?>
            <manifest />
            """.trimIndent() + "\n"
        )

        File(pluginDir, "src/main/plugin-assets/assets.yaml").writeText(
            """
            schema_version: 1
            files: []
            """.trimIndent() + "\n"
        )

        File(pluginDir, "src/main/kotlin/$pkgPath/$className.kt").writeText(
            """
            package dev.planetarium.sky.plugin.$id

            import androidx.compose.foundation.layout.Arrangement
            import androidx.compose.foundation.layout.Column
            import androidx.compose.foundation.layout.Row
            import androidx.compose.foundation.layout.fillMaxWidth
            import androidx.compose.foundation.layout.padding
            import androidx.compose.foundation.layout.size
            import androidx.compose.material3.Card
            import androidx.compose.material3.MaterialTheme
            import androidx.compose.material3.OutlinedButton
            import androidx.compose.material3.Text
            import androidx.compose.ui.Alignment
            import androidx.compose.ui.Modifier
            import androidx.compose.ui.unit.dp
            import dev.planetarium.sky.pluginapi.AssetImage
            import dev.planetarium.sky.pluginapi.HomeEntrySpec
            import dev.planetarium.sky.pluginapi.Plugin
            import dev.planetarium.sky.pluginapi.PluginContext
            import dev.planetarium.sky.pluginapi.PluginDefaultAvatar
            import dev.planetarium.sky.pluginapi.PluginManifestMeta
            import dev.planetarium.sky.pluginapi.PluginRegistry
            import dev.planetarium.sky.pluginapi.SysAsset

            class $className : Plugin {

                override val manifest: PluginManifestMeta = GeneratedManifest.META

                override fun register(registry: PluginRegistry) {
                    registry.registerHomeEntry(
                        HomeEntrySpec(
                            title = GeneratedManifest.DISPLAY_NAME,
                            subtitle = "点击打开功能页面",
                            routePath = "main",
                        )
                    )
                    registry.registerScreen("main") { screenCtx ->
                        val ctx = screenCtx.pluginContext
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(20.dp),
                            verticalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            Card(modifier = Modifier.fillMaxWidth()) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(16.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                                ) {
                                    PluginDefaultAvatar(
                                        displayName = manifest.displayName,
                                        modifier = Modifier.size(40.dp),
                                    )
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = manifest.displayName,
                                            style = MaterialTheme.typography.titleMedium,
                                        )
                                        Text(
                                            text = "模块运行正常，可在此继续实现业务界面",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    }
                                    AssetImage(
                                        ref = ctx.assets.sys(SysAsset.Illustration.Empty),
                                        contentDescription = null,
                                        modifier = Modifier.size(44.dp),
                                    )
                                }
                            }
                            OutlinedButton(onClick = { screenCtx.navigateBack() }) {
                                Text(text = "返回主页")
                            }
                        }
                    }
                }

                override suspend fun activate(context: PluginContext) {
                    val count = (context.kv.getLong("activation_count") ?: 0L) + 1L
                    context.kv.putLong("activation_count", count)
                }

                override suspend fun deactivate() = Unit
            }
            """.trimIndent() + "\n"
        )

        File(pluginDir, "src/test/kotlin/$pkgPath/${className}Test.kt").writeText(
            """
            package dev.planetarium.sky.plugin.$id

            import dev.planetarium.sky.pluginapi.testing.FakePluginContext
            import dev.planetarium.sky.pluginapi.testing.FakePluginRegistry
            import kotlinx.coroutines.ExperimentalCoroutinesApi
            import kotlinx.coroutines.test.UnconfinedTestDispatcher
            import kotlinx.coroutines.test.runTest
            import org.junit.Assert.assertEquals
            import org.junit.Assert.assertFalse
            import org.junit.Assert.assertTrue
            import org.junit.Test

            @OptIn(ExperimentalCoroutinesApi::class)
            class ${className}Test {

                @Test
                fun `register and activate persist visit count cleanly`() = runTest {
                    val plugin = $className()
                    val registry = FakePluginRegistry(plugin.manifest.id)
                    plugin.register(registry)

                    assertTrue(registry.screenRoutes.contains("main"))
                    assertEquals(1, registry.homeEntries.size)

                    val context = FakePluginContext(
                        manifest = plugin.manifest,
                        dispatcher = UnconfinedTestDispatcher(testScheduler),
                    )
                    plugin.activate(context)
                    assertEquals(1L, context.kv.getLong("activation_count"))

                    context.shutdown(plugin)
                    assertFalse(context.isScopeActive)
                }
            }
            """.trimIndent() + "\n"
        )

        logger.lifecycle(
            "[newPlugin] Created plugin skeleton ':plugins:plugin-$id' ($className) at plugins/plugin-$id"
        )
    }
}

tasks.register<NewPluginScaffoldTask>("newPlugin") {
    group = "plugin"
    description = "Generates a new compile-time plugin skeleton (`./gradlew newPlugin -Pid=xxx`)."
    requestedId.set(providers.gradleProperty("id"))
    requestedDisplayName.set(providers.gradleProperty("displayName"))
    rootProjectDir.set(layout.projectDirectory)
}
