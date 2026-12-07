package dev.planetarium.sky.buildlogic.assets

import com.android.ide.common.vectordrawable.Svg2Vector
import com.squareup.kotlinpoet.AnnotationSpec
import com.squareup.kotlinpoet.ClassName
import com.squareup.kotlinpoet.CodeBlock
import com.squareup.kotlinpoet.FileSpec
import com.squareup.kotlinpoet.ParameterizedTypeName.Companion.parameterizedBy
import com.squareup.kotlinpoet.PropertySpec
import com.squareup.kotlinpoet.TypeSpec
import com.squareup.kotlinpoet.asClassName
import dev.planetarium.sky.buildlogic.tasks.AssetYamlParser
import org.gradle.api.GradleException
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.charset.StandardCharsets
import java.util.Locale

data class ProcessedAssetRecord(
    val category: String,
    val kind: String,
    val stem: String,
    val relativePath: String,
    val totalBytes: Long,
    val widthPx: Int = 0,
    val heightPx: Int = 0,
    val drawableResName: String? = null,
    val fallbackSvgRelPath: String? = null,
    val companionDescriptorRelPath: String? = null,
    val spriteFrameWidth: Int = 0,
    val spriteFrameHeight: Int = 0,
    val spriteFps: Int = 0,
    val spriteAnimationNames: List<String> = emptyList(),
)

data class PipelineExecutionResult(
    val moduleId: String,
    val totalBytes: Long,
    val records: List<ProcessedAssetRecord>,
    val warnings: List<String>,
    val appliedRelaxations: List<String>,
)

/**
 * Handler abstraction for the M4 build-time asset pipeline (`PLAN.md` 7.5 & 11-M4).
 */
interface AssetTypeHandler {
    val directoryName: String

    fun processCategory(
        categoryDir: File,
        ctx: PipelineContext,
    ): List<ProcessedAssetRecord>
}

class PipelineContext(
    val moduleId: String,
    val isSystemDefault: Boolean,
    val assetNamespace: String,
    val resPrefix: String,
    val limits: EffectiveAssetLimits,
    val inputRoot: File,
    val stagedNamespaceAssetsDir: File,
    val outputResDir: File,
    val warnings: MutableList<String>,
) {
    fun validateStemName(stem: String, relPath: String) {
        if (!ASSET_NAME_REGEX.matches(stem)) {
            throw GradleException(
                "[M4 Asset Naming Error] Invalid asset name '$stem' at '$relPath'. " +
                    "Asset names may only contain [a-z0-9_] (PLAN.md 7.5)."
            )
        }
    }

    fun copyIntoNamespace(srcFile: File, targetRelPath: String) {
        val dst = File(stagedNamespaceAssetsDir, targetRelPath)
        dst.parentFile.mkdirs()
        srcFile.copyTo(dst, overwrite = true)
    }

    companion object {
        val ASSET_NAME_REGEX = Regex("^[a-z0-9_]+$")
    }
}

// ==============================================================================
// Built-in M4 AssetTypeHandlers + Registry (`PLAN.md` 7.1 & 7.5)
// ==============================================================================

private object VectorAssetHandler : AssetTypeHandler {
    override val directoryName: String = "vector"

    override fun processCategory(categoryDir: File, ctx: PipelineContext): List<ProcessedAssetRecord> {
        val files = categoryDir.listFiles()?.filter { it.isFile }?.sortedBy { it.name }.orEmpty()
        val drawableDir = File(ctx.outputResDir, "drawable")
        return files.map { file ->
            val relPath = "vector/${file.name}"
            if (file.extension.lowercase() != "svg") {
                throw GradleException(
                    "[M4 Asset Format Error] Only .svg files are allowed in vector/ (found '$relPath')."
                )
            }
            val stem = file.nameWithoutExtension
            ctx.validateStemName(stem, relPath)
            val (_, hasComplexFeatures) = MagicAndHeaderInspector.inspectSvg(file, relPath)

            val drawableName = "${ctx.resPrefix}$stem"
            var convertedOk = false
            if (!hasComplexFeatures) {
                val outBuf = ByteArrayOutputStream()
                val errLog = runCatching {
                    Svg2Vector.parseSvgToXml(file.toPath(), outBuf)
                }.getOrElse { ex -> "EXCEPTION: ${ex.message}" }
                val xmlText = outBuf.toString(StandardCharsets.UTF_8)
                val hasFatalError = errLog.contains("ERROR", ignoreCase = true) ||
                    errLog.contains("EXCEPTION", ignoreCase = true) ||
                    !xmlText.contains("<vector") ||
                    !xmlText.contains("<path")

                if (!hasFatalError) {
                    drawableDir.mkdirs()
                    File(drawableDir, "$drawableName.xml").writeText(xmlText, StandardCharsets.UTF_8)
                    convertedOk = true
                    if (errLog.isNotBlank()) {
                        ctx.warnings += "[Svg2Vector Info] '$relPath': ${errLog.trim()}"
                    }
                } else {
                    ctx.warnings += "[Svg2Vector Fallback] '$relPath' could not convert cleanly (${errLog.trim()}); keeping raw SVG for coil-svg."
                }
            } else {
                ctx.warnings += "[Svg2Vector Fallback] '$relPath' uses complex SVG filter/mask/text features; keeping raw SVG for coil-svg (PLAN.md 7.1)."
            }

            if (convertedOk) {
                ProcessedAssetRecord(
                    category = "vector",
                    kind = "VECTOR_DRAWABLE",
                    stem = stem,
                    relativePath = relPath,
                    totalBytes = file.length(),
                    drawableResName = drawableName,
                )
            } else {
                ctx.copyIntoNamespace(file, relPath)
                ProcessedAssetRecord(
                    category = "vector",
                    kind = "SVG_FALLBACK",
                    stem = stem,
                    relativePath = relPath,
                    totalBytes = file.length(),
                    fallbackSvgRelPath = relPath,
                )
            }
        }
    }
}

private object StaticImageAssetHandler : AssetTypeHandler {
    override val directoryName: String = "image"

    override fun processCategory(categoryDir: File, ctx: PipelineContext): List<ProcessedAssetRecord> {
        val files = categoryDir.listFiles()?.filter { it.isFile }?.sortedBy { it.name }.orEmpty()
        return files.map { file ->
            val relPath = "image/${file.name}"
            val stem = file.nameWithoutExtension
            ctx.validateStemName(stem, relPath)

            val meta = MagicAndHeaderInspector.inspectStaticImage(file, relPath)
            val byteSize = file.length()
            val maxEdge = maxOf(meta.widthPx, meta.heightPx)

            if (byteSize > ctx.limits.staticBitmapMaxBytes) {
                throw GradleException(
                    "[D-05 Asset Limit Exceeded] Static image '$relPath' is $byteSize bytes " +
                        "(limit: ${ctx.limits.staticBitmapMaxBytes} bytes from build-logic/asset-spec.toml). " +
                        "Compress the image or relax in plugins/plugin-${ctx.moduleId}/build.gradle.kts:\n" +
                        "  kernelPlugin {\n" +
                        "      assetLimits {\n" +
                        "          image(maxBytes = ${byteSize + 1024}, reason = \"Explain why a larger bitmap is needed\")\n" +
                        "      }\n" +
                        "  }"
                )
            }
            if (maxEdge > ctx.limits.staticBitmapMaxEdgePx) {
                throw GradleException(
                    "[D-05 Asset Limit Exceeded] Static image '$relPath' longest edge is ${maxEdge}px " +
                        "(limit: ${ctx.limits.staticBitmapMaxEdgePx}px from build-logic/asset-spec.toml). " +
                        "Resize the image or relax in plugins/plugin-${ctx.moduleId}/build.gradle.kts:\n" +
                        "  kernelPlugin {\n" +
                        "      assetLimits {\n" +
                        "          image(maxDimensionPx = $maxEdge, reason = \"Explain why high resolution is needed\")\n" +
                        "      }\n" +
                        "  }"
                )
            }

            ctx.copyIntoNamespace(file, relPath)
            ProcessedAssetRecord(
                category = "image",
                kind = "STATIC_BITMAP",
                stem = stem,
                relativePath = relPath,
                totalBytes = byteSize,
                widthPx = meta.widthPx,
                heightPx = meta.heightPx,
            )
        }
    }
}

private object AnimatedAssetHandler : AssetTypeHandler {
    override val directoryName: String = "anim"

    override fun processCategory(categoryDir: File, ctx: PipelineContext): List<ProcessedAssetRecord> {
        val files = categoryDir.listFiles()?.filter { it.isFile }?.sortedBy { it.name }.orEmpty()
        return files.map { file ->
            val relPath = "anim/${file.name}"
            val stem = file.nameWithoutExtension
            ctx.validateStemName(stem, relPath)

            val meta = MagicAndHeaderInspector.inspectAnimatedOrLottie(file, relPath)
            val byteSize = file.length()
            val isLottie = meta.format == "lottie"

            if (isLottie && byteSize > ctx.limits.lottieMaxBytes) {
                throw GradleException(
                    "[D-05 Asset Limit Exceeded] Lottie JSON '$relPath' is $byteSize bytes " +
                        "(limit: ${ctx.limits.lottieMaxBytes} bytes from build-logic/asset-spec.toml). " +
                        "Simplify the vector animation or relax in build.gradle.kts:\n" +
                        "  kernelPlugin {\n" +
                        "      assetLimits {\n" +
                        "          lottie(maxBytes = ${byteSize + 1024}, reason = \"Explain why this Lottie exceeds default cap\")\n" +
                        "      }\n" +
                        "  }"
                )
            }
            if (!isLottie && byteSize > ctx.limits.animatedImageMaxBytes) {
                throw GradleException(
                    "[D-05 Asset Limit Exceeded] Animated image '$relPath' is $byteSize bytes " +
                        "(limit: ${ctx.limits.animatedImageMaxBytes} bytes from build-logic/asset-spec.toml). " +
                        "Convert to Lottie or relax in build.gradle.kts:\n" +
                        "  kernelPlugin {\n" +
                        "      assetLimits {\n" +
                        "          animated(maxBytes = ${byteSize + 1024}, reason = \"Explain why animated bitmap exceeds cap\")\n" +
                        "      }\n" +
                        "  }"
                )
            }

            ctx.copyIntoNamespace(file, relPath)
            ProcessedAssetRecord(
                category = "anim",
                kind = if (isLottie) "LOTTIE" else "ANIMATED_IMAGE",
                stem = stem,
                relativePath = relPath,
                totalBytes = byteSize,
                widthPx = meta.widthPx,
                heightPx = meta.heightPx,
            )
        }
    }
}

private object SpriteAssetHandler : AssetTypeHandler {
    override val directoryName: String = "sprite"

    private val FRAME_W_RE = Regex(""""frameWidth"\s*:\s*(\d+)""")
    private val FRAME_H_RE = Regex(""""frameHeight"\s*:\s*(\d+)""")
    private val FPS_RE = Regex(""""fps"\s*:\s*(\d+)""")
    private val ANIM_BLOCK_RE = Regex(""""animations"\s*:\s*\{([^}]*)\}""")
    private val ANIM_KEY_RE = Regex(""""([A-Za-z0-9_]+)"\s*:\s*\[""")

    override fun processCategory(categoryDir: File, ctx: PipelineContext): List<ProcessedAssetRecord> {
        val allFiles = categoryDir.listFiles()?.filter { it.isFile }?.sortedBy { it.name }.orEmpty()
        val sheetImages = allFiles.filter { !it.name.endsWith(".sprite.json") }
        val jsonDescriptors = allFiles.filter { it.name.endsWith(".sprite.json") }.associateBy {
            it.name.removeSuffix(".sprite.json")
        }

        val usedDescriptorStems = mutableSetOf<String>()
        val results = sheetImages.map { imgFile ->
            val relImg = "sprite/${imgFile.name}"
            val ext = imgFile.extension.lowercase()
            if (ext !in setOf("png", "webp")) {
                throw GradleException(
                    "[M4 Sprite Format Error] Sprite sheet '$relImg' must be .png or .webp (PLAN.md 7.1)."
                )
            }
            val stem = imgFile.nameWithoutExtension
            ctx.validateStemName(stem, relImg)

            val meta = MagicAndHeaderInspector.inspectStaticImage(imgFile, relImg)
            val descFile = jsonDescriptors[stem]
                ?: throw GradleException(
                    "[M4 Sprite Error] Sprite sheet '$relImg' is missing companion descriptor 'sprite/$stem.sprite.json'."
                )
            usedDescriptorStems += stem

            val descText = descFile.readText(StandardCharsets.UTF_8)
            val fw = FRAME_W_RE.find(descText)?.groupValues?.get(1)?.toIntOrNull() ?: 0
            val fh = FRAME_H_RE.find(descText)?.groupValues?.get(1)?.toIntOrNull() ?: 0
            val fps = FPS_RE.find(descText)?.groupValues?.get(1)?.toIntOrNull() ?: 12
            if (fw <= 0 || fh <= 0 || fw > meta.widthPx || fh > meta.heightPx) {
                throw GradleException(
                    "[M4 Sprite Error] Invalid frame dimensions (${fw}x$fh) in 'sprite/$stem.sprite.json' for sheet (${meta.widthPx}x${meta.heightPx})."
                )
            }
            val animBlock = ANIM_BLOCK_RE.find(descText)?.groupValues?.get(1).orEmpty()
            val animNames = ANIM_KEY_RE.findAll(animBlock).map { it.groupValues[1] }.toList()
                .ifEmpty { listOf("default") }

            val totalPairBytes = imgFile.length() + descFile.length()
            if (imgFile.length() > ctx.limits.staticBitmapMaxBytes) {
                throw GradleException(
                    "[D-05 Asset Limit Exceeded] Sprite sheet '$relImg' exceeds static bitmap byte cap (${ctx.limits.staticBitmapMaxBytes}). " +
                        "Relax via kernelPlugin { assetLimits { image(maxBytes = ${imgFile.length() + 1024}, reason = \"...\") } }."
                )
            }

            val relDesc = "sprite/${descFile.name}"
            ctx.copyIntoNamespace(imgFile, relImg)
            ctx.copyIntoNamespace(descFile, relDesc)

            ProcessedAssetRecord(
                category = "sprite",
                kind = "SPRITE_SHEET",
                stem = stem,
                relativePath = relImg,
                totalBytes = totalPairBytes,
                widthPx = meta.widthPx,
                heightPx = meta.heightPx,
                companionDescriptorRelPath = relDesc,
                spriteFrameWidth = fw,
                spriteFrameHeight = fh,
                spriteFps = fps,
                spriteAnimationNames = animNames,
            )
        }

        val orphanDescriptors = jsonDescriptors.keys - usedDescriptorStems
        if (orphanDescriptors.isNotEmpty()) {
            throw GradleException(
                "[M4 Sprite Error] Orphan .sprite.json descriptor(s) without matching PNG/WebP sheet: $orphanDescriptors"
            )
        }
        return results
    }
}

private class WebTemplateAssetHandler(
    override val directoryName: String,
    private val allowJavaScript: Boolean,
    private val kindLabel: String,
) : AssetTypeHandler {
    override fun processCategory(categoryDir: File, ctx: PipelineContext): List<ProcessedAssetRecord> {
        val looseFiles = categoryDir.listFiles()?.filter { it.isFile }?.sortedBy { it.name }.orEmpty()
        if (looseFiles.isNotEmpty()) {
            throw GradleException(
                "[M4 ${directoryName.uppercase()} Structure Error] Each $directoryName asset must live in its own subdirectory " +
                    "'$directoryName/<name>/index.html' (found loose file '${looseFiles.first().name}')."
            )
        }
        val subDirs = categoryDir.listFiles()?.filter { it.isDirectory }?.sortedBy { it.name }.orEmpty()
        return subDirs.map { tplDir ->
            val stem = tplDir.name
            val logicalPrefix = "$directoryName/$stem"
            ctx.validateStemName(stem, logicalPrefix)

            HtmlAndScriptStaticScanner.scanTemplateDirectory(
                templateDir = tplDir,
                logicalPrefix = logicalPrefix,
                allowJavaScript = allowJavaScript,
            )

            var bytesSum = 0L
            tplDir.walkTopDown()
                .filter { it.isFile }
                .sortedBy { it.relativeTo(ctx.inputRoot).invariantSeparatorsPath }
                .forEach { f ->
                    val relInside = f.relativeTo(ctx.inputRoot).invariantSeparatorsPath
                    ctx.copyIntoNamespace(f, relInside)
                    bytesSum += f.length()
                }

            ProcessedAssetRecord(
                category = directoryName,
                kind = kindLabel,
                stem = stem,
                relativePath = "$logicalPrefix/index.html",
                totalBytes = bytesSum,
            )
        }
    }
}

private object AudioReservationHandler : AssetTypeHandler {
    override val directoryName: String = "audio"

    override fun processCategory(categoryDir: File, ctx: PipelineContext): List<ProcessedAssetRecord> {
        val files = categoryDir.listFiles()?.filter { it.isFile }?.sortedBy { it.name }.orEmpty()
        return files.map { file ->
            val relPath = "audio/${file.name}"
            val stem = file.nameWithoutExtension
            ctx.validateStemName(stem, relPath)
            MagicAndHeaderInspector.inspectAudio(file, relPath)
            ctx.copyIntoNamespace(file, relPath)
            ProcessedAssetRecord(
                category = "audio",
                kind = "AUDIO_RESERVED_D04",
                stem = stem,
                relativePath = relPath,
                totalBytes = file.length(),
            )
        }
    }
}

private object RawAssetHandler : AssetTypeHandler {
    override val directoryName: String = "raw"

    override fun processCategory(categoryDir: File, ctx: PipelineContext): List<ProcessedAssetRecord> {
        val files = categoryDir.listFiles()?.filter { it.isFile }?.sortedBy { it.name }.orEmpty()
        return files.map { file ->
            val relPath = "raw/${file.name}"
            val stem = file.nameWithoutExtension
            ctx.validateStemName(stem, relPath)
            val byteSize = file.length()
            if (byteSize > ctx.limits.rawSingleFileMaxBytes) {
                throw GradleException(
                    "[D-05 Asset Limit Exceeded] Raw file '$relPath' is $byteSize bytes " +
                        "(limit: ${ctx.limits.rawSingleFileMaxBytes} bytes from build-logic/asset-spec.toml). " +
                        "Relax in build.gradle.kts:\n" +
                        "  kernelPlugin {\n" +
                        "      assetLimits {\n" +
                        "          rawSingleFile(maxBytes = ${byteSize + 1024}, reason = \"Explain why this raw file exceeds 5 MB\")\n" +
                        "      }\n" +
                        "  }"
                )
            }
            // PLAN.md 7.5 Step 1: `raw/` intentionally skips format magic-byte validation
            ctx.copyIntoNamespace(file, relPath)
            ProcessedAssetRecord(
                category = "raw",
                kind = "RAW_STREAM_D05",
                stem = stem,
                relativePath = relPath,
                totalBytes = byteSize,
            )
        }
    }
}

object AssetTypeHandlerRegistry {
    private val handlers: Map<String, AssetTypeHandler> = listOf(
        VectorAssetHandler,
        StaticImageAssetHandler,
        AnimatedAssetHandler,
        SpriteAssetHandler,
        WebTemplateAssetHandler("html", allowJavaScript = false, kindLabel = "HTML_TEMPLATE"),
        WebTemplateAssetHandler("script", allowJavaScript = true, kindLabel = "JS_ANIMATION"),
        AudioReservationHandler,
        RawAssetHandler,
    ).associateBy { it.directoryName }

    fun handlerFor(dirName: String): AssetTypeHandler? = handlers[dirName]
    val allowedDirectories: Set<String> get() = handlers.keys
}

// ==============================================================================
// Main Build-Time Pipeline Orchestrator (`PLAN.md` 7.5 Steps 1–7)
// ==============================================================================

object AssetPipelineEngine {

    fun execute(
        moduleId: String,
        isSystemDefault: Boolean,
        moduleNamespacePackage: String,
        inputDir: File?,
        specLimits: AssetSpecLimits,
        relaxationEntries: List<String>,
        outputAssetsRoot: File,
        outputResRoot: File,
        outputKotlinRoot: File,
        rawSpecTomlToBundle: File? = null,
    ): PipelineExecutionResult {
        if (outputAssetsRoot.exists()) outputAssetsRoot.deleteRecursively()
        if (outputResRoot.exists()) outputResRoot.deleteRecursively()
        if (outputKotlinRoot.exists()) outputKotlinRoot.deleteRecursively()
        outputAssetsRoot.mkdirs()
        outputResRoot.mkdirs()
        outputKotlinRoot.mkdirs()

        val assetNamespace = if (isSystemDefault) "sys" else "plugins/$moduleId"
        val resPrefix = if (isSystemDefault) "sys_" else "p_${moduleId}_"
        val stagedNamespaceDir = File(outputAssetsRoot, assetNamespace).apply { mkdirs() }

        // Bundle `asset-spec.toml` inside `:default-assets` (`assets/sys/asset-spec.toml`) so runtime
        // `MediaStore.import` reads `import_single_max_bytes` from the single source of truth!
        if (isSystemDefault && rawSpecTomlToBundle != null && rawSpecTomlToBundle.isFile) {
            rawSpecTomlToBundle.copyTo(File(stagedNamespaceDir, "asset-spec.toml"), overwrite = true)
        }

        val effectiveLimits = EffectiveAssetLimits.resolve(specLimits, relaxationEntries)
        val warnings = mutableListOf<String>()
        val records = mutableListOf<ProcessedAssetRecord>()

        if (inputDir != null && inputDir.isDirectory) {
            val actualFiles = inputDir.walkTopDown()
                .filter { it.isFile && it.name != "assets.yaml" && it.name != ".gitkeep" }
                .map { it.relativeTo(inputDir).invariantSeparatorsPath }
                .sorted()
                .toList()

            if (actualFiles.isNotEmpty() || File(inputDir, "assets.yaml").isFile) {
                val yamlFile = File(inputDir, "assets.yaml")
                val declared = AssetYamlParser.parse(yamlFile)
                val missingFromYaml = actualFiles.filter { it !in declared }
                if (missingFromYaml.isNotEmpty()) {
                    throw GradleException(
                        "[D-02 License Coverage Error] Files in '${inputDir.path}' missing from assets.yaml: " +
                            missingFromYaml.joinToString(", ")
                    )
                }
                val staleInYaml = declared.keys.filter { !File(inputDir, it).isFile }
                if (staleInYaml.isNotEmpty()) {
                    throw GradleException(
                        "[D-02 License Coverage Error] Stale entries in '${yamlFile.path}' do not exist on disk: " +
                            staleInYaml.joinToString(", ")
                    )
                }
            }

            // Check top-level subdirectories against registered AssetTypeHandlers
            inputDir.listFiles()?.sortedBy { it.name }?.forEach { child ->
                if (child.isFile) {
                    if (child.name != "assets.yaml" && child.name != ".gitkeep") {
                        throw GradleException(
                            "[M4 Directory Error] Unexpected top-level file '${child.name}' in '${inputDir.path}'. " +
                                "Place assets inside one of ${AssetTypeHandlerRegistry.allowedDirectories}."
                        )
                    }
                    return@forEach
                }
                val handler = AssetTypeHandlerRegistry.handlerFor(child.name)
                    ?: throw GradleException(
                        "[M4 Directory Error] Unknown asset category directory '${child.name}' in '${inputDir.path}'. " +
                            "Supported categories: ${AssetTypeHandlerRegistry.allowedDirectories}."
                    )

                val ctx = PipelineContext(
                    moduleId = moduleId,
                    isSystemDefault = isSystemDefault,
                    assetNamespace = assetNamespace,
                    resPrefix = resPrefix,
                    limits = effectiveLimits,
                    inputRoot = inputDir,
                    stagedNamespaceAssetsDir = stagedNamespaceDir,
                    outputResDir = outputResRoot,
                    warnings = warnings,
                )
                records += handler.processCategory(child, ctx)
            }
        }

        val totalBytes = records.sumOf { it.totalBytes }
        if (!isSystemDefault && totalBytes > effectiveLimits.pluginTotalMaxBytes) {
            throw GradleException(
                "[D-05 Asset Limit Exceeded] Plugin '$moduleId' total bundled assets = $totalBytes bytes " +
                    "(limit: ${effectiveLimits.pluginTotalMaxBytes} bytes from build-logic/asset-spec.toml). " +
                    "Prune unused assets or relax in plugins/plugin-$moduleId/build.gradle.kts:\n" +
                    "  kernelPlugin {\n" +
                    "      assetLimits {\n" +
                    "          pluginTotal(maxBytes = ${totalBytes + 4096}, reason = \"Explain why plugin total exceeds 10 MB\")\n" +
                    "      }\n" +
                    "  }"
            )
        }

        // Emit R8 resource-shrinker keep rule if any VectorDrawables were generated
        if (records.any { it.drawableResName != null }) {
            val rawResDir = File(outputResRoot, "raw").apply { mkdirs() }
            File(rawResDir, "${resPrefix}keep.xml").writeText(
                """
                <?xml version="1.0" encoding="utf-8"?>
                <resources xmlns:tools="http://schemas.android.com/tools"
                    tools:keep="@drawable/${resPrefix}*" />
                """.trimIndent() + "\n",
                StandardCharsets.UTF_8,
            )
        }

        // Step 5: Emit index.json (`schemaVersion: 1`)
        val indexFile = File(stagedNamespaceDir, "index.json")
        indexFile.writeText(buildIndexJson(moduleId, totalBytes, records), StandardCharsets.UTF_8)

        // Step 4: Emit KotlinPoet typed accessor (`DefaultAssetsCatalog` or `PluginAssets`)
        if (isSystemDefault) {
            emitDefaultAssetsCatalogKotlin(
                moduleNamespacePackage = moduleNamespacePackage,
                records = records,
                outputKotlinRoot = outputKotlinRoot,
            )
        } else {
            emitPluginAssetsKotlin(
                pluginId = moduleId,
                moduleNamespacePackage = moduleNamespacePackage,
                records = records,
                outputKotlinRoot = outputKotlinRoot,
            )
        }

        return PipelineExecutionResult(
            moduleId = moduleId,
            totalBytes = totalBytes,
            records = records,
            warnings = warnings,
            appliedRelaxations = effectiveLimits.appliedRelaxations,
        )
    }

    private fun buildIndexJson(
        moduleId: String,
        totalBytes: Long,
        records: List<ProcessedAssetRecord>,
    ): String = buildString {
        appendLine("{")
        appendLine("  \"schemaVersion\": 1,")
        appendLine("  \"moduleId\": \"${escJson(moduleId)}\",")
        appendLine("  \"totalBytes\": $totalBytes,")
        appendLine("  \"assets\": [")
        records.forEachIndexed { idx, r ->
            val comma = if (idx < records.lastIndex) "," else ""
            appendLine("    {")
            appendLine("      \"name\": \"${escJson(r.stem)}\",")
            appendLine("      \"category\": \"${escJson(r.category)}\",")
            appendLine("      \"kind\": \"${escJson(r.kind)}\",")
            appendLine("      \"relativePath\": \"${escJson(r.relativePath)}\",")
            appendLine("      \"sizeBytes\": ${r.totalBytes},")
            appendLine("      \"widthPx\": ${r.widthPx},")
            appendLine("      \"heightPx\": ${r.heightPx},")
            appendLine("      \"drawableResName\": ${r.drawableResName?.let { "\"${escJson(it)}\"" } ?: "null"},")
            appendLine("      \"fallbackSvgRelPath\": ${r.fallbackSvgRelPath?.let { "\"${escJson(it)}\"" } ?: "null"},")
            if (r.category == "sprite") {
                val anims = r.spriteAnimationNames.joinToString(", ") { "\"${escJson(it)}\"" }
                appendLine("      \"sprite\": { \"frameWidth\": ${r.spriteFrameWidth}, \"frameHeight\": ${r.spriteFrameHeight}, \"fps\": ${r.spriteFps}, \"animations\": [$anims] }")
            } else {
                appendLine("      \"sprite\": null")
            }
            appendLine("    }$comma")
        }
        appendLine("  ]")
        appendLine("}")
    }

    private fun emitDefaultAssetsCatalogKotlin(
        moduleNamespacePackage: String,
        records: List<ProcessedAssetRecord>,
        outputKotlinRoot: File,
    ) {
        val rClass = ClassName(moduleNamespacePackage, "R")
        val stringClass = String::class.asClassName()
        val intClass = Int::class.asClassName()
        val mapDrawableType = Map::class.asClassName().parameterizedBy(stringClass, intClass)
        val mapPathType = Map::class.asClassName().parameterizedBy(stringClass, stringClass)

        val drawableInit = CodeBlock.builder().add("mapOf(\n").indent()
        records.filter { it.drawableResName != null }.forEach { rec ->
            drawableInit.add("%S to %T.drawable.%L,\n", rec.stem, rClass, rec.drawableResName!!)
        }
        drawableInit.unindent().add(")")

        val pathInit = CodeBlock.builder().add("mapOf(\n").indent()
        records.filter { it.drawableResName == null }.forEach { rec ->
            pathInit.add("%S to %S,\n", rec.stem, "sys/${rec.relativePath}")
        }
        pathInit.unindent().add(")")

        val catalogObj = TypeSpec.objectBuilder("DefaultAssetsCatalog")
            .addProperty(
                PropertySpec.builder("drawableResByKey", mapDrawableType)
                    .initializer(drawableInit.build())
                    .build()
            )
            .addProperty(
                PropertySpec.builder("assetPathByKey", mapPathType)
                    .initializer(pathInit.build())
                    .build()
            )
            .build()

        FileSpec.builder("$moduleNamespacePackage.generated", "DefaultAssetsCatalog")
            .addType(catalogObj)
            .build()
            .writeTo(outputKotlinRoot)
    }

    private fun emitPluginAssetsKotlin(
        pluginId: String,
        moduleNamespacePackage: String,
        records: List<ProcessedAssetRecord>,
        outputKotlinRoot: File,
    ) {
        val rClass = ClassName(moduleNamespacePackage, "R")
        val bundledBase = ClassName("dev.planetarium.sky.pluginapi", "BundledAsset")
        val deferredAnn = ClassName("dev.planetarium.sky.pluginapi", "Deferred")

        val byCategory = records.groupBy { it.category }

        fun buildCategoryObject(
            objectName: String,
            items: List<ProcessedAssetRecord>,
            propBuilder: (ProcessedAssetRecord, String) -> PropertySpec,
        ): TypeSpec {
            val obj = TypeSpec.objectBuilder(objectName)
            val usedIdentifiers = mutableSetOf<String>()
            items.forEach { rec ->
                var ident = snakeToCamelIdentifier(rec.stem)
                if (!usedIdentifiers.add(ident)) {
                    ident = "${ident}_${usedIdentifiers.size}"
                }
                obj.addProperty(propBuilder(rec, ident))
            }
            return obj.build()
        }

        val rootObj = TypeSpec.objectBuilder("PluginAssets")

        rootObj.addType(
            buildCategoryObject("Vector", byCategory["vector"].orEmpty()) { rec, ident ->
                val vecType = bundledBase.nestedClass("Vector")
                val init = if (rec.drawableResName != null) {
                    CodeBlock.of(
                        "%T(pluginId = %S, name = %S, drawableResId = %T.drawable.%L, fallbackSvgRelativePath = null)",
                        vecType, pluginId, rec.stem, rClass, rec.drawableResName,
                    )
                } else {
                    CodeBlock.of(
                        "%T(pluginId = %S, name = %S, drawableResId = 0, fallbackSvgRelativePath = %S)",
                        vecType, pluginId, rec.stem, rec.fallbackSvgRelPath,
                    )
                }
                PropertySpec.builder(ident, vecType).initializer(init).build()
            }
        )

        rootObj.addType(
            buildCategoryObject("Image", byCategory["image"].orEmpty()) { rec, ident ->
                val imgType = bundledBase.nestedClass("Image")
                PropertySpec.builder(ident, imgType)
                    .initializer("%T(%S, %S, %S)", imgType, pluginId, rec.stem, rec.relativePath)
                    .build()
            }
        )

        rootObj.addType(
            buildCategoryObject("Anim", byCategory["anim"].orEmpty()) { rec, ident ->
                val subType = if (rec.kind == "LOTTIE") {
                    bundledBase.nestedClass("Lottie")
                } else {
                    bundledBase.nestedClass("Animated")
                }
                PropertySpec.builder(ident, subType)
                    .initializer("%T(%S, %S, %S)", subType, pluginId, rec.stem, rec.relativePath)
                    .build()
            }
        )

        rootObj.addType(
            buildCategoryObject("Sprite", byCategory["sprite"].orEmpty()) { rec, ident ->
                val spType = bundledBase.nestedClass("Sprite")
                PropertySpec.builder(ident, spType)
                    .initializer(
                        "%T(%S, %S, %S, %S)",
                        spType,
                        pluginId,
                        rec.stem,
                        rec.relativePath,
                        rec.companionDescriptorRelPath ?: "",
                    )
                    .build()
            }
        )

        rootObj.addType(
            buildCategoryObject("Html", byCategory["html"].orEmpty()) { rec, ident ->
                val htmlType = bundledBase.nestedClass("Html")
                PropertySpec.builder(ident, htmlType)
                    .initializer("%T(%S, %S, %S)", htmlType, pluginId, rec.stem, rec.relativePath)
                    .build()
            }
        )

        rootObj.addType(
            buildCategoryObject("Script", byCategory["script"].orEmpty()) { rec, ident ->
                val scriptType = bundledBase.nestedClass("Script")
                PropertySpec.builder(ident, scriptType)
                    .initializer("%T(%S, %S, %S)", scriptType, pluginId, rec.stem, rec.relativePath)
                    .build()
            }
        )

        rootObj.addType(
            buildCategoryObject("Audio", byCategory["audio"].orEmpty()) { rec, ident ->
                val audioType = bundledBase.nestedClass("Audio")
                PropertySpec.builder(ident, audioType)
                    .addAnnotation(AnnotationSpec.builder(deferredAnn).addMember("%S", "D-04").build())
                    .initializer("%T(%S, %S, %S)", audioType, pluginId, rec.stem, rec.relativePath)
                    .build()
            }
        )

        rootObj.addType(
            buildCategoryObject("Raw", byCategory["raw"].orEmpty()) { rec, ident ->
                val rawType = bundledBase.nestedClass("Raw")
                PropertySpec.builder(ident, rawType)
                    .addAnnotation(AnnotationSpec.builder(deferredAnn).addMember("%S", "D-05").build())
                    .initializer("%T(%S, %S, %S)", rawType, pluginId, rec.stem, rec.relativePath)
                    .build()
            }
        )

        FileSpec.builder("$moduleNamespacePackage.generated", "PluginAssets")
            .addType(rootObj.build())
            .build()
            .writeTo(outputKotlinRoot)
    }

    private fun snakeToCamelIdentifier(stem: String): String {
        val parts = stem.split('_').filter { it.isNotEmpty() }
        if (parts.isEmpty()) return "assetItem"
        val raw = buildString {
            append(parts.first())
            parts.drop(1).forEach { part ->
                append(part.replaceFirstChar { ch ->
                    if (ch.isLowerCase()) ch.titlecase(Locale.ROOT) else ch.toString()
                })
            }
        }
        val safeStart = if (raw.first().isDigit()) "_$raw" else raw
        return if (safeStart in KOTLIN_KEYWORDS) "${safeStart}Asset" else safeStart
    }

    private fun escJson(s: String): String =
        s.replace("\\", "\\\\").replace("\"", "\\\"")

    private val KOTLIN_KEYWORDS = setOf(
        "as", "break", "class", "continue", "do", "else", "false", "for", "fun", "if",
        "in", "interface", "is", "null", "object", "package", "return", "super", "this",
        "throw", "true", "try", "typealias", "typeof", "val", "var", "when", "while",
    )
}
