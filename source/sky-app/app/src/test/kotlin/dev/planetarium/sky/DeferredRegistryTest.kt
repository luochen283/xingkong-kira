package dev.planetarium.sky

import dev.planetarium.sky.pluginapi.AppUpdateChecker
import dev.planetarium.sky.pluginapi.AudioPlayer
import dev.planetarium.sky.pluginapi.Deferred
import dev.planetarium.sky.pluginapi.DeferredFeatureException
import dev.planetarium.sky.pluginapi.ForegroundTask
import dev.planetarium.sky.pluginapi.PluginHttp
import dev.planetarium.sky.pluginapi.RawAssetReader
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertThrows
import org.junit.Test
import java.io.File

/**
 * PLAN.md Section 2 & Section 10 — `DeferredRegistryTest`:
 * Enforces bidirectional consistency between `docs/PLAN.md` Section 2 ("未完工登记表")
 * and `@Deferred("D-XX")` markers across the source tree.
 */
class DeferredRegistryTest {

    @Test
    fun `bidirectional match between PLAN Section 2 incomplete entries and @Deferred code annotations`() {
        val repoRoot = generateSequence(File(System.getProperty("user.dir") ?: ".")) { it.parentFile }
            .firstOrNull { File(it, "docs/PLAN.md").isFile }
            ?: error("Could not locate repo root containing docs/PLAN.md")

        val planText = File(repoRoot, "docs/PLAN.md").readText()
        // Parse rows: | D-XX | 能力 | 状态 | ... |
        val tableRowRegex = Regex("""^\|\s*(D-\d{2})\s*\|\s*([^|]+)\|\s*([^|]+)\|""", RegexOption.MULTILINE)
        val allRows = tableRowRegex.findAll(planText).map { m ->
            Triple(m.groupValues[1].trim(), m.groupValues[2].trim(), m.groupValues[3].trim())
        }.toList()

        val allIds = allRows.map { it.first }.toSet()
        assertEquals(
            "Section 2 table must preserve all 6 registered items D-01..D-06",
            setOf("D-01", "D-02", "D-03", "D-04", "D-05", "D-06"),
            allIds,
        )

        // Incomplete rows (not marked 已完成 / 已启用)
        val incompleteRegistryIds = allRows
            .filter { (_, _, status) -> !status.contains("已完成") }
            .map { it.first }
            .toSet()

        val deferredAnnoRegex = Regex("""@Deferred\(\s*(?:id\s*=\s*)?"(D-\d{2})"\s*\)""")
        val annotatedIds = mutableSetOf<String>()

        repoRoot.walkTopDown()
            .onEnter { it.name !in setOf(".git", ".gradle", "build", "releases", ".kotlin") }
            .filter { it.isFile && it.extension == "kt" && !it.path.contains("/src/test/") }
            .forEach { ktFile ->
                deferredAnnoRegex.findAll(ktFile.readText()).forEach { m ->
                    annotatedIds += m.groupValues[1]
                }
            }

        assertEquals(
            "Bidirectional mismatch between PLAN.md Section 2 incomplete IDs and @Deferred annotations in code",
            incompleteRegistryIds,
            annotatedIds,
        )
    }

    @Test
    fun `runtime @Deferred contracts retain annotations and fail fast with DeferredFeatureException`() {
        assertEquals("D-01", PluginHttp::class.java.getAnnotation(Deferred::class.java)?.id)
        assertEquals("D-02", AppUpdateChecker::class.java.getAnnotation(Deferred::class.java)?.id)
        assertEquals("D-04", AudioPlayer::class.java.getAnnotation(Deferred::class.java)?.id)
        assertEquals("D-05", RawAssetReader::class.java.getAnnotation(Deferred::class.java)?.id)
        assertEquals("D-06", ForegroundTask::class.java.getAnnotation(Deferred::class.java)?.id)

        val d03Field = Class.forName("dev.planetarium.sky.pluginapi.SkyPluginContractVersion")
            .getDeclaredField("CONTRACT_SCHEMA_VERSION")
        assertNotNull(d03Field)

        val ex = assertThrows(DeferredFeatureException::class.java) {
            object : PluginHttp {}.ensureAvailable()
        }
        assertEquals("D-01", ex.deferredId)
    }
}
