package dev.planetarium.sky.pluginloader

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * Exercises the store scan pipeline (verify → dedupe → dependency fixpoint → index rebuild)
 * with an in-memory temp store and a no-op class-loader factory. Never loads plugin classes.
 */
class ScanStoreTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private val hostPerms = setOf("android.permission.POST_NOTIFICATIONS")

    private fun storeWith(vararg packages: Pair<String, ByteArray>): File {
        val store = tmp.newFolder("ext-plugins")
        for ((name, bytes) in packages) {
            File(store, name).writeBytes(bytes)
        }
        return store
    }

    private fun scan(
        store: File,
        reserved: Set<String> = emptySet(),
        diagnostics: MutableList<ExternalPluginSource.ExternalPluginDiagnostic> = mutableListOf(),
    ): ExternalPluginSource.ScanResult =
        ExternalPluginSource.scanStore(
            store = store,
            hostPermissions = hostPerms,
            sdkInt = 34,
            reservedIds = reserved,
            diagnostics = diagnostics,
            loaderFactory = { _, _ -> object : ClassLoader() {} },
        )

    @Test
    fun `single valid package is scanned and indexed`() {
        val store = storeWith("faketest-1.skypkg" to TestSkypkg.validSkypkgBytes())
        val result = scan(store)
        assertEquals(1, result.entries.size)
        assertEquals("faketest", result.entries[0].meta.id)
        assertEquals(true, result.entries[0].meta.defaultEnabled)
        val installed = ExternalPluginSource.readIndex(store).packages
        assertEquals(listOf("faketest"), installed.map { it.id })
        assertEquals("0.1.0", installed[0].versionName)
    }

    @Test
    fun `builtin id collision is rejected and reported`() {
        val store = storeWith("faketest-1.skypkg" to TestSkypkg.validSkypkgBytes(id = "vocab"))
        val diagnostics = mutableListOf<ExternalPluginSource.ExternalPluginDiagnostic>()
        val result = scan(store, reserved = setOf("vocab"), diagnostics = diagnostics)
        assertTrue(result.entries.isEmpty())
        assertTrue(diagnostics.any { it.stage == "manifest" && it.message.contains("冲突") })
    }

    @Test
    fun `higher versionCode wins when two files declare the same id`() {
        val store = storeWith(
            "a-1.skypkg" to TestSkypkg.validSkypkgBytes(id = "faketest", versionCode = 1),
            "b-2.skypkg" to TestSkypkg.validSkypkgBytes(id = "faketest", versionCode = 2),
        )
        val diagnostics = mutableListOf<ExternalPluginSource.ExternalPluginDiagnostic>()
        val result = scan(store, diagnostics = diagnostics)
        assertEquals(1, result.entries.size)
        assertTrue(diagnostics.any { it.stage == "conflict" })
        val installed = ExternalPluginSource.readIndex(store).packages
        assertEquals(2, installed.single().versionCode)
    }

    @Test
    fun `missing dependency rejects dependent but keeps provider`() {
        val store = storeWith(
            "fakea-1.skypkg" to TestSkypkg.validSkypkgBytes(id = "fakea", entryClass = "dev.planetarium.sky.plugin.fakea.APlugin", packageName = "dev.planetarium.sky.plugin.fakea"),
            "fakeb-1.skypkg" to TestSkypkg.validSkypkgBytes(
                id = "fakeb",
                entryClass = "dev.planetarium.sky.plugin.fakeb.BPlugin",
                packageName = "dev.planetarium.sky.plugin.fakeb",
                dependsOn = listOf("definitely-missing"),
            ),
        )
        val result = scan(store)
        assertEquals(listOf("fakea"), result.entries.map { it.meta.id })
        assertTrue(result.diagnostics.any { it.message.contains("definitely-missing") })
    }

    @Test
    fun `dependency on external sibling is resolved regardless of order`() {
        val store = storeWith(
            // b sorts first by filename? No: a sorts first; flip to prove order-independence
            "fakeb-1.skypkg" to TestSkypkg.validSkypkgBytes(
                id = "fakeb",
                entryClass = "dev.planetarium.sky.plugin.fakeb.BPlugin",
                packageName = "dev.planetarium.sky.plugin.fakeb",
                dependsOn = listOf("fakea"),
            ),
            "fakea-1.skypkg" to TestSkypkg.validSkypkgBytes(
                id = "fakea",
                entryClass = "dev.planetarium.sky.plugin.fakea.APlugin",
                packageName = "dev.planetarium.sky.plugin.fakea",
            ),
        )
        val result = scan(store)
        assertEquals(setOf("fakea", "fakeb"), result.entries.map { it.meta.id }.toSet())
    }

    @Test
    fun `dependency on built-in id is accepted`() {
        val store = storeWith(
            "fakeb-1.skypkg" to TestSkypkg.validSkypkgBytes(
                id = "fakeb",
                entryClass = "dev.planetarium.sky.plugin.fakeb.BPlugin",
                packageName = "dev.planetarium.sky.plugin.fakeb",
                dependsOn = listOf("vocab"),
            ),
        )
        val result = scan(store, reserved = setOf("vocab"))
        assertEquals(listOf("fakeb"), result.entries.map { it.meta.id })
    }

    @Test
    fun `corrupt package produces diagnostic and is skipped`() {
        val store = storeWith("broken-1.skypkg" to byteArrayOf(1, 2, 3, 4, 5))
        val result = scan(store)
        assertTrue(result.entries.isEmpty())
        assertTrue(result.diagnostics.any { it.fileName == "broken-1.skypkg" })
    }
}
