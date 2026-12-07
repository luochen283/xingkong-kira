package dev.planetarium.sky.pluginloader

import dev.planetarium.sky.pluginapi.BackgroundPolicy
import dev.planetarium.sky.pluginapi.Permission
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SkypkgManifestTest {

    private val hostPerms = setOf(
        "android.permission.POST_NOTIFICATIONS",
        "android.permission.CAMERA",
    )

    private fun parse(
        raw: String,
        sdkInt: Int = 34,
        reserved: Set<String> = emptySet(),
        available: Set<String> = emptySet(),
        host: Set<String> = hostPerms,
    ): ManifestResult = SkypkgManifestParser.parse(raw.toByteArray(), sdkInt, host, reserved, available)

    @Test
    fun `valid manifest parses`() {
        val result = parse(
            TestSkypkg.manifestJson(
                id = "faketest",
                permissions = listOf("POST_NOTIFICATIONS"),
                background = "Deferrable",
            ),
        )
        val ok = result as ManifestResult.Ok
        assertEquals("faketest", ok.manifest.id)
        assertEquals(BackgroundPolicy.Deferrable, ok.manifest.background)
        assertEquals(setOf(Permission.POST_NOTIFICATIONS), ok.manifest.permissions)
        assertEquals(1, ok.manifest.apiVersion)
        assertTrue(ok.manifest.requiredFeatures.isEmpty())
    }

    @Test
    fun `schema 2 preserves API 1 and accepts a supported feature requirement`() {
        val result = parse(
            TestSkypkg.manifestJson(
                schemaVersion = 2,
                apiVersion = 1,
                requiredFeatures = listOf("structured-diagnostics-v1"),
            ),
        ) as ManifestResult.Ok

        assertEquals(1, result.manifest.apiVersion)
        assertEquals(setOf(SkypkgRequiredFeature.STRUCTURED_DIAGNOSTICS_V1), result.manifest.requiredFeatures)
    }

    @Test
    fun `schema 1 cannot declare features`() {
        val result = parse(
            TestSkypkg.manifestJson(requiredFeatures = listOf("structured-diagnostics-v1")),
        ) as ManifestResult.Rejected
        assertTrue(result.reason.contains("schemaVersion=1"))
    }

    @Test
    fun `unsupported required feature is rejected`() {
        val result = parse(
            TestSkypkg.manifestJson(schemaVersion = 2, requiredFeatures = listOf("future-feature")),
        ) as ManifestResult.Rejected
        assertTrue(result.reason.contains("requiredFeatures"))
    }

    @Test
    fun `duplicate required features are rejected`() {
        val result = parse(
            TestSkypkg.manifestJson(
                schemaVersion = 2,
                requiredFeatures = listOf("structured-diagnostics-v1", "structured-diagnostics-v1"),
            ),
        ) as ManifestResult.Rejected
        assertTrue(result.reason.contains("重复"))
    }

    @Test
    fun `unknown future schema is rejected`() {
        assertTrue(parse(TestSkypkg.manifestJson(schemaVersion = 3)) is ManifestResult.Rejected)
    }

    @Test
    fun `apiVersion mismatch is rejected with recompile hint`() {
        val result = parse(TestSkypkg.manifestJson(apiVersion = 99))
        val rejected = result as ManifestResult.Rejected
        assertTrue(rejected.reason.contains("apiVersion"))
    }

    @Test
    fun `reserved id collision is rejected`() {
        val result = parse(TestSkypkg.manifestJson(id = "vocab"), reserved = setOf("vocab"))
        assertTrue(result is ManifestResult.Rejected)
    }

    @Test
    fun `invalid id shapes are rejected`() {
        for (bad in listOf("UPPER", "x", "-leading", "with space", "", "a".repeat(33))) {
            val result = parse(TestSkypkg.manifestJson(id = bad))
            assertTrue("id=$bad should be rejected", result is ManifestResult.Rejected)
        }
    }

    @Test
    fun `unknown permission name is rejected`() {
        val result = parse(TestSkypkg.manifestJson(permissions = listOf("NOT_A_PERMISSION")))
        assertTrue(result is ManifestResult.Rejected)
    }

    @Test
    fun `permission outside host scope is rejected`() {
        // Host does not declare RECORD_AUDIO
        val result = parse(TestSkypkg.manifestJson(permissions = listOf("RECORD_AUDIO")))
        val rejected = result as ManifestResult.Rejected
        assertTrue(rejected.reason.contains("RECORD_AUDIO"))
    }

    @Test
    fun `unknown background enum is rejected`() {
        val result = parse(TestSkypkg.manifestJson(background = "Eventually"))
        assertTrue(result is ManifestResult.Rejected)
    }

    @Test
    fun `Exact background is coerced to Deferrable with a note`() {
        val result = parse(TestSkypkg.manifestJson(background = "Exact"))
        val ok = result as ManifestResult.Ok
        assertEquals(BackgroundPolicy.Deferrable, ok.manifest.background)
        assertTrue(ok.manifest.coercionNotes.isNotEmpty())
    }

    @Test
    fun `displayName over 32 chars is rejected`() {
        val result = parse(TestSkypkg.manifestJson(displayName = "x".repeat(33)))
        assertTrue(result is ManifestResult.Rejected)
    }

    @Test
    fun `dataVersion below 1 is rejected`() {
        val result = parse(TestSkypkg.manifestJson(dataVersion = 0))
        assertTrue(result is ManifestResult.Rejected)
    }

    @Test
    fun `minSdk newer than host is rejected`() {
        val result = parse(TestSkypkg.manifestJson(minSdk = 36), sdkInt = 34)
        assertTrue(result is ManifestResult.Rejected)
    }

    @Test
    fun `dependsOn missing from available set is rejected`() {
        val result = parse(TestSkypkg.manifestJson(dependsOn = listOf("connections")))
        val rejected = result as ManifestResult.Rejected
        assertTrue(rejected.reason.contains("connections"))
    }

    @Test
    fun `dependsOn present in available set is accepted`() {
        val result = parse(
            TestSkypkg.manifestJson(dependsOn = listOf("connections")),
            available = setOf("connections"),
        )
        assertTrue(result is ManifestResult.Ok)
    }

    @Test
    fun `invalid signerSha256 is rejected`() {
        val result = parse(TestSkypkg.manifestJson(signerSha256 = "not-a-hash"))
        assertTrue(result is ManifestResult.Rejected)
    }

    @Test
    fun `invalid sha256sums path is rejected`() {
        val result = parse(TestSkypkg.manifestJson(sha256sums = mapOf("../escape.dex" to "a".repeat(64))))
        assertTrue(result is ManifestResult.Rejected)
    }
}
