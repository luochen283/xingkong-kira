package dev.planetarium.sky.buildlogic.assets

import org.gradle.api.GradleException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

class AssetPipelineEngineTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private val defaultSpec = AssetSpecLimits(
        schemaVersion = 1,
        staticBitmapMaxBytes = 1024L, // Small cap for fast unit test
        staticBitmapMaxEdgePx = 256,
        animatedImageMaxBytes = 2048L,
        lottieMaxBytes = 2048L,
        rawSingleFileMaxBytes = 4096L,
        pluginTotalMaxBytes = 8192L,
        importSingleMaxBytes = 20_971_520L,
    )

    private fun validPngBytes(width: Int = 16, height: Int = 16, extraPadBytes: Int = 0): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A))
        out.write(ByteBuffer.allocate(4).order(ByteOrder.BIG_ENDIAN).putInt(13).array())
        out.write("IHDR".toByteArray())
        out.write(
            ByteBuffer.allocate(13).order(ByteOrder.BIG_ENDIAN)
                .putInt(width)
                .putInt(height)
                .put(8)
                .put(6)
                .put(0)
                .put(0)
                .put(0)
                .array()
        )
        out.write(ByteArray(4)) // CRC placeholder
        if (extraPadBytes > 0) {
            out.write(ByteArray(extraPadBytes))
        }
        return out.toByteArray()
    }

    private fun writeAssetsYaml(inputDir: File, paths: List<String>) {
        val yaml = buildString {
            appendLine("schema_version: 1")
            appendLine("files:")
            paths.sorted().forEach { p ->
                appendLine("  - path: \"$p\"")
                appendLine("    source: \"Unit test fixture\"")
                appendLine("    license: \"Apache-2.0\"")
            }
        }
        File(inputDir, "assets.yaml").writeText(yaml)
    }

    @Test
    fun `happy path processes all M4 asset categories, Svg2Vector + fallback, index json, and KotlinPoet PluginAssets`() {
        val inDir = tmp.newFolder("plugin-assets")
        File(inDir, "vector").mkdirs()
        File(inDir, "image").mkdirs()
        File(inDir, "anim").mkdirs()
        File(inDir, "sprite").mkdirs()
        File(inDir, "html/card").mkdirs()
        File(inDir, "script/orbit").mkdirs()
        File(inDir, "audio").mkdirs()
        File(inDir, "raw").mkdirs()

        // 1. Clean SVG -> VectorDrawable
        File(inDir, "vector/star_pin.svg").writeText(
            """<svg xmlns="http://www.w3.org/2000/svg" width="24" height="24" viewBox="0 0 24 24"><path fill="#FFFFFF" d="M12 2L15 9L22 10L17 15L18 22L12 18L6 22L7 15L2 10L9 9Z"/></svg>"""
        )
        // 2. Complex filter SVG -> runtime coil-svg fallback + warning
        File(inDir, "vector/nebula_filter.svg").writeText(
            """<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 24 24"><defs><filter id="f"><feGaussianBlur stdDeviation="2"/></filter></defs><circle cx="12" cy="12" r="8" filter="url(#f)"/></svg>"""
        )
        // 3. Static PNG
        File(inDir, "image/sky_tile.png").writeBytes(validPngBytes(32, 32))
        // 4. Lottie JSON + GIF
        File(inDir, "anim/pulse_ok.json").writeText(
            """{"v":"5.7.4","fr":30,"ip":0,"op":30,"w":64,"h":64,"nm":"ok","layers":[]}"""
        )
        File(inDir, "anim/blink.gif").writeBytes(
            "GIF89a".toByteArray() + byteArrayOf(8, 0, 8, 0, 0, 0, 0, 0x3B)
        )
        // 5. Sprite sheet + companion .sprite.json
        File(inDir, "sprite/pulsar.png").writeBytes(validPngBytes(64, 16))
        File(inDir, "sprite/pulsar.sprite.json").writeText(
            """{"frameWidth":16,"frameHeight":16,"fps":12,"animations":{"default":[0,1,2,3]}}"""
        )
        // 6. HTML template with local CSS
        File(inDir, "html/card/style.css").writeText("body { color: var(--mk-on-surface, #fff); }")
        File(inDir, "html/card/index.html").writeText(
            """<!doctype html><html><head><link rel="stylesheet" href="style.css"></head><body><h1>M4</h1></body></html>"""
        )
        // 7. JS script animation
        File(inDir, "script/orbit/anim.js").writeText("const x = Math.PI * 2;")
        File(inDir, "script/orbit/index.html").writeText(
            """<!doctype html><html><body><canvas id="c"></canvas><script src="anim.js"></script></body></html>"""
        )
        // 8. Audio D-04 reservation
        File(inDir, "audio/chime.ogg").writeBytes("OggS".toByteArray() + ByteArray(16))
        // 9. Raw D-05 file (arbitrary custom binary/CSV)
        File(inDir, "raw/messier_catalog.csv").writeText("id,name\nM31,Andromeda\n")

        writeAssetsYaml(
            inDir,
            listOf(
                "vector/star_pin.svg",
                "vector/nebula_filter.svg",
                "image/sky_tile.png",
                "anim/pulse_ok.json",
                "anim/blink.gif",
                "sprite/pulsar.png",
                "sprite/pulsar.sprite.json",
                "html/card/style.css",
                "html/card/index.html",
                "script/orbit/anim.js",
                "script/orbit/index.html",
                "audio/chime.ogg",
                "raw/messier_catalog.csv",
            )
        )

        val outAssets = tmp.newFolder("out-assets")
        val outRes = tmp.newFolder("out-res")
        val outKt = tmp.newFolder("out-kt")

        val res = AssetPipelineEngine.execute(
            moduleId = "demo",
            isSystemDefault = false,
            moduleNamespacePackage = "dev.planetarium.sky.plugin.demo",
            inputDir = inDir,
            specLimits = defaultSpec,
            relaxationEntries = emptyList(),
            outputAssetsRoot = outAssets,
            outputResRoot = outRes,
            outputKotlinRoot = outKt,
        )

        assertEquals(10, res.records.size)
        assertTrue(File(outRes, "drawable/p_demo_star_pin.xml").isFile)
        assertFalse(File(outRes, "drawable/p_demo_nebula_filter.xml").isFile)
        assertTrue(File(outAssets, "plugins/demo/vector/nebula_filter.svg").isFile)
        assertTrue(res.warnings.any { it.contains("nebula_filter.svg") })

        val indexJson = File(outAssets, "plugins/demo/index.json").readText()
        assertTrue(indexJson.contains("\"schemaVersion\": 1"))
        assertTrue(indexJson.contains("\"frameWidth\": 16"))

        val generatedKt = File(
            outKt,
            "dev/planetarium/sky/plugin/demo/generated/PluginAssets.kt"
        ).readText()
        assertTrue(generatedKt.contains("object PluginAssets"))
        assertTrue(generatedKt.contains("val skyTile: BundledAsset.Image"))
        assertTrue(generatedKt.contains("val messierCatalog: BundledAsset.Raw"))
    }

    @Test
    fun `rejects spoofed magic bytes even when extension is png`() {
        val inDir = tmp.newFolder("spoofed")
        File(inDir, "image").mkdirs()
        File(inDir, "image/fake.png").writeText("not a real png image")
        writeAssetsYaml(inDir, listOf("image/fake.png"))

        try {
            AssetPipelineEngine.execute(
                moduleId = "demo",
                isSystemDefault = false,
                moduleNamespacePackage = "dev.planetarium.sky.plugin.demo",
                inputDir = inDir,
                specLimits = defaultSpec,
                relaxationEntries = emptyList(),
                outputAssetsRoot = tmp.newFolder(),
                outputResRoot = tmp.newFolder(),
                outputKotlinRoot = tmp.newFolder(),
            )
            fail("Expected GradleException for spoofed PNG magic bytes")
        } catch (e: GradleException) {
            assertTrue(e.message!!.contains("PNG magic-byte verification"))
        }
    }

    @Test
    fun `exceeding limit fails with actionable assetLimits hint and succeeds when relaxed with reason`() {
        val inDir = tmp.newFolder("oversized")
        File(inDir, "image").mkdirs()
        File(inDir, "image/big_map.png").writeBytes(validPngBytes(width = 512, height = 512, extraPadBytes = 1400))
        writeAssetsYaml(inDir, listOf("image/big_map.png"))

        try {
            AssetPipelineEngine.execute(
                moduleId = "demo",
                isSystemDefault = false,
                moduleNamespacePackage = "dev.planetarium.sky.plugin.demo",
                inputDir = inDir,
                specLimits = defaultSpec,
                relaxationEntries = emptyList(),
                outputAssetsRoot = tmp.newFolder(),
                outputResRoot = tmp.newFolder(),
                outputKotlinRoot = tmp.newFolder(),
            )
            fail("Expected limit failure")
        } catch (e: GradleException) {
            // PLAN.md 11-M4: Error message must clearly explain how to relax the limit
            assertTrue(e.message!!.contains("assetLimits"))
            assertTrue(e.message!!.contains("reason ="))
        }

        // Now relax following the error message instructions -> succeeds!
        val relaxedResult = AssetPipelineEngine.execute(
            moduleId = "demo",
            isSystemDefault = false,
            moduleNamespacePackage = "dev.planetarium.sky.plugin.demo",
            inputDir = inDir,
            specLimits = defaultSpec,
            relaxationEntries = listOf("image(maxBytes=4096, maxDimensionPx=1024) | reason=High-DPI sky atlas"),
            outputAssetsRoot = tmp.newFolder(),
            outputResRoot = tmp.newFolder(),
            outputKotlinRoot = tmp.newFolder(),
        )
        assertEquals(1, relaxedResult.records.size)
        assertEquals(1, relaxedResult.appliedRelaxations.size)
    }

    @Test
    fun `rejects external URLs, fetch API, and missing local files in html and script templates`() {
        // Case 1: External URL in HTML
        val extUrlDir = tmp.newFolder("html-ext")
        File(extUrlDir, "html/bad").mkdirs()
        File(extUrlDir, "html/bad/index.html").writeText(
            """<html><body><img src="https://evil.example.com/pic.png"></body></html>"""
        )
        writeAssetsYaml(extUrlDir, listOf("html/bad/index.html"))

        try {
            AssetPipelineEngine.execute(
                moduleId = "demo",
                isSystemDefault = false,
                moduleNamespacePackage = "dev.planetarium.sky.plugin.demo",
                inputDir = extUrlDir,
                specLimits = defaultSpec,
                relaxationEntries = emptyList(),
                outputAssetsRoot = tmp.newFolder(),
                outputResRoot = tmp.newFolder(),
                outputKotlinRoot = tmp.newFolder(),
            )
            fail("Expected failure on external URL in HTML")
        } catch (e: GradleException) {
            assertTrue(e.message!!.contains("External URL"))
        }

        // Case 2: Missing local stylesheet reference
        val missingLocalDir = tmp.newFolder("html-missing")
        File(missingLocalDir, "html/broken").mkdirs()
        File(missingLocalDir, "html/broken/index.html").writeText(
            """<html><head><link rel="stylesheet" href="missing.css"></head><body>Hi</body></html>"""
        )
        writeAssetsYaml(missingLocalDir, listOf("html/broken/index.html"))

        try {
            AssetPipelineEngine.execute(
                moduleId = "demo",
                isSystemDefault = false,
                moduleNamespacePackage = "dev.planetarium.sky.plugin.demo",
                inputDir = missingLocalDir,
                specLimits = defaultSpec,
                relaxationEntries = emptyList(),
                outputAssetsRoot = tmp.newFolder(),
                outputResRoot = tmp.newFolder(),
                outputKotlinRoot = tmp.newFolder(),
            )
            fail("Expected failure on missing local CSS file")
        } catch (e: GradleException) {
            assertTrue(e.message!!.contains("does not exist"))
        }

        // Case 3: fetch() inside script/
        val fetchScriptDir = tmp.newFolder("script-fetch")
        File(fetchScriptDir, "script/net").mkdirs()
        File(fetchScriptDir, "script/net/index.html").writeText(
            """<html><body><script>fetch('./local.json');</script></body></html>"""
        )
        writeAssetsYaml(fetchScriptDir, listOf("script/net/index.html"))

        try {
            AssetPipelineEngine.execute(
                moduleId = "demo",
                isSystemDefault = false,
                moduleNamespacePackage = "dev.planetarium.sky.plugin.demo",
                inputDir = fetchScriptDir,
                specLimits = defaultSpec,
                relaxationEntries = emptyList(),
                outputAssetsRoot = tmp.newFolder(),
                outputResRoot = tmp.newFolder(),
                outputKotlinRoot = tmp.newFolder(),
            )
            fail("Expected failure on fetch() inside script/")
        } catch (e: GradleException) {
            assertTrue(e.message!!.contains("fetch()"))
        }
    }
}
