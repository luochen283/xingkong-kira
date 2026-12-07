package dev.planetarium.sky.pluginloader

import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class SkypkgVerifierTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private val hostPerms = setOf("android.permission.POST_NOTIFICATIONS")

    private fun verify(
        bytes: ByteArray,
        name: String = "pkg.skypkg",
        reserved: Set<String> = emptySet(),
        available: Set<String> = emptySet(),
        sdkInt: Int = 34,
    ): SkypkgVerifier.Result {
        val file = tmp.newFile(name.removeSuffix(".skypkg") + "-" + System.nanoTime() + ".skypkg").apply { writeBytes(bytes) }
        return SkypkgVerifier.verifyFile(file, sdkInt, hostPerms, reserved, available)
    }

    @Test
    fun `valid package passes all checks`() {
        val result = verify(TestSkypkg.validSkypkgBytes())
        assertTrue(result is SkypkgVerifier.Result.Ok)
        result as SkypkgVerifier.Result.Ok
        org.junit.Assert.assertEquals("faketest", result.inspection.manifest.id)
        org.junit.Assert.assertEquals(listOf("classes.dex"), result.inspection.dexNames)
    }

    @Test
    fun `path traversal entry is rejected`() {
        val bytes = TestSkypkg.zipOf(
            listOf(
                "manifest.json" to TestSkypkg.manifestJson().toByteArray(),
                "classes.dex" to TestSkypkg.validDex(),
                "../evil.txt" to byteArrayOf(1, 2, 3),
            ),
        )
        val result = verify(bytes)
        assertTrue(result is SkypkgVerifier.Result.Rejected)
        assertTrue((result as SkypkgVerifier.Result.Rejected).reason.contains("非法路径") || result.reason.contains(".."))
    }

    @Test
    fun `res directory is rejected`() {
        val bytes = TestSkypkg.zipOf(
            listOf(
                "manifest.json" to TestSkypkg.manifestJson().toByteArray(),
                "classes.dex" to TestSkypkg.validDex(),
                "res/drawable/icon.png" to byteArrayOf(1),
            ),
        )
        assertTrue(verify(bytes) is SkypkgVerifier.Result.Rejected)
    }

    @Test
    fun `AndroidManifest xml is rejected`() {
        val bytes = TestSkypkg.zipOf(
            listOf(
                "manifest.json" to TestSkypkg.manifestJson().toByteArray(),
                "classes.dex" to TestSkypkg.validDex(),
                "AndroidManifest.xml" to "<manifest/>".toByteArray(),
            ),
        )
        assertTrue(verify(bytes) is SkypkgVerifier.Result.Rejected)
    }

    @Test
    fun `native library is rejected`() {
        val bytes = TestSkypkg.zipOf(
            listOf(
                "manifest.json" to TestSkypkg.manifestJson().toByteArray(),
                "classes.dex" to TestSkypkg.validDex(),
                "lib/arm64-v8a/libfoo.so" to byteArrayOf(1),
            ),
        )
        assertTrue(verify(bytes) is SkypkgVerifier.Result.Rejected)
    }

    @Test
    fun `missing classes dex is rejected`() {
        val bytes = TestSkypkg.zipOf(
            listOf("manifest.json" to TestSkypkg.manifestJson().toByteArray()),
        )
        val result = verify(bytes)
        assertTrue(result is SkypkgVerifier.Result.Rejected)
        assertTrue((result as SkypkgVerifier.Result.Rejected).reason.contains("classes.dex"))
    }

    @Test
    fun `missing manifest is rejected`() {
        val bytes = TestSkypkg.zipOf(
            listOf("classes.dex" to TestSkypkg.validDex()),
        )
        assertTrue(verify(bytes) is SkypkgVerifier.Result.Rejected)
    }

    @Test
    fun `apiVersion mismatch is rejected at manifest stage`() {
        val bytes = TestSkypkg.validSkypkgBytes(apiVersion = 42)
        val result = verify(bytes)
        assertTrue(result is SkypkgVerifier.Result.Rejected)
        assertTrue((result as SkypkgVerifier.Result.Rejected).reason.contains("apiVersion"))
    }

    @Test
    fun `schema 2 feature gate is validated before dex loading`() {
        val supported = verify(
            TestSkypkg.validSkypkgBytes(
                schemaVersion = 2,
                requiredFeatures = listOf("structured-diagnostics-v1"),
                referencedTypeDescriptors = listOf(
                    "Ldev/planetarium/sky/pluginapi/DiagnosticsKt;",
                    "Ldev/planetarium/sky/pluginapi/DiagnosticEvent;",
                ),
            ),
        )
        assertTrue(supported is SkypkgVerifier.Result.Ok)

        val undeclared = verify(
            TestSkypkg.validSkypkgBytes(
                referencedTypeDescriptors = listOf("Ldev/planetarium/sky/pluginapi/DiagnosticEvent;"),
            ),
        )
        assertTrue(undeclared is SkypkgVerifier.Result.Rejected)
        assertTrue((undeclared as SkypkgVerifier.Result.Rejected).reason.contains("未声明"))

        val unsupported = verify(
            TestSkypkg.validSkypkgBytes(
                schemaVersion = 2,
                requiredFeatures = listOf("unknown-feature"),
            ),
        )
        assertTrue(unsupported is SkypkgVerifier.Result.Rejected)
        assertTrue((unsupported as SkypkgVerifier.Result.Rejected).reason.contains("requiredFeatures"))
    }

    @Test
    fun `dex defining kotlin stdlib classes is rejected`() {
        val bytes = TestSkypkg.zipOf(
            listOf(
                "manifest.json" to TestSkypkg.manifestJson().toByteArray(),
                "classes.dex" to TestDex.build(
                    listOf(
                        TestSkypkg.VALID_CLASS_DESCRIPTOR,
                        "Lkotlin/collections/Map;",
                    ),
                ),
            ),
        )
        val result = verify(bytes)
        assertTrue(result is SkypkgVerifier.Result.Rejected)
        assertTrue((result as SkypkgVerifier.Result.Rejected).reason.contains("Lkotlin/collections/Map;"))
    }

    @Test
    fun `sha256sums are enforced when present`() {
        val dex = TestSkypkg.validDex()
        val good = TestSkypkg.zipOf(
            listOf(
                "manifest.json" to TestSkypkg.manifestJson(
                    sha256sums = mapOf("classes.dex" to TestSkypkg.sha256Hex(dex)),
                ).toByteArray(),
                "classes.dex" to dex,
            ),
        )
        assertTrue(verify(good) is SkypkgVerifier.Result.Ok)

        val bad = TestSkypkg.zipOf(
            listOf(
                "manifest.json" to TestSkypkg.manifestJson(
                    sha256sums = mapOf("classes.dex" to "0".repeat(64)),
                ).toByteArray(),
                "classes.dex" to dex,
            ),
        )
        val result = verify(bad)
        assertTrue(result is SkypkgVerifier.Result.Rejected)
        assertTrue((result as SkypkgVerifier.Result.Rejected).reason.contains("校验失败"))
    }

    @Test
    fun `reserved id is rejected`() {
        val result = verify(TestSkypkg.validSkypkgBytes(id = "vocab"), reserved = setOf("vocab"))
        assertTrue(result is SkypkgVerifier.Result.Rejected)
    }

    @Test
    fun `multi-dex package with clean classes passes`() {
        val bytes = TestSkypkg.zipOf(
            listOf(
                "manifest.json" to TestSkypkg.manifestJson().toByteArray(),
                "classes.dex" to TestDex.build(listOf(TestSkypkg.VALID_CLASS_DESCRIPTOR)),
                "classes2.dex" to TestDex.build(listOf("Ldev/planetarium/sky/plugin/faketest/Helper;")),
            ),
        )
        assertTrue(verify(bytes) is SkypkgVerifier.Result.Ok)
    }
}
