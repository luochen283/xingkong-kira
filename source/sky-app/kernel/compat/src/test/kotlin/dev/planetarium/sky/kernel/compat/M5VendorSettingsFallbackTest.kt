package dev.planetarium.sky.kernel.compat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class M5VendorSettingsFallbackTest {

    private fun loadRealCatalogFromRepo(): VendorSettingsCatalog {
        val candidates = listOf(
            File("src/main/assets/compat/vendor_settings.json"),
            File("kernel/compat/src/main/assets/compat/vendor_settings.json"),
        )
        val jsonFile = candidates.firstOrNull { it.isFile }
            ?: error("Could not locate compat/vendor_settings.json from ${File(".").absolutePath}")
        return VendorSettingsNavigator.parseCatalog(jsonFile.readText())
    }

    @Test
    fun `vendor_settings json covers major OEMs and falls back to App Details when all vendor components do not exist`() {
        val catalog = loadRealCatalogFromRepo()
        assertTrue("Expected >= 6 OEM entries in vendor_settings.json", catalog.vendors.size >= 6)

        assertEquals("huawei", VendorSettingsNavigator.matchVendorEntry(catalog, "HUAWEI", "HUAWEI").vendorId)
        assertEquals("honor", VendorSettingsNavigator.matchVendorEntry(catalog, "HONOR", "HONOR").vendorId)
        assertEquals("xiaomi", VendorSettingsNavigator.matchVendorEntry(catalog, "Xiaomi", "Redmi").vendorId)
        assertEquals("oppo", VendorSettingsNavigator.matchVendorEntry(catalog, "OnePlus", "OnePlus").vendorId)
        assertEquals("vivo", VendorSettingsNavigator.matchVendorEntry(catalog, "vivo", "iQOO").vendorId)
        assertEquals("samsung", VendorSettingsNavigator.matchVendorEntry(catalog, "samsung", "samsung").vendorId)
        assertEquals("default", VendorSettingsNavigator.matchVendorEntry(catalog, "Google", "Pixel").vendorId)

        // M5 Acceptance Criterion 3:
        // Mutate EVERY vendor's intents to non-existent components and verify 100% fallback to App Details without crashing!
        val appPkg = "dev.planetarium.sky"
        for (entry in catalog.vendors) {
            val mutatedBogusEntry = entry.copy(
                intents = entry.intents.mapIndexed { idx, _ ->
                    VendorIntentSpec(
                        packageName = "com.nonexistent.oem.$idx",
                        className = "com.nonexistent.oem.$idx.MissingActivity",
                    )
                },
            )

            val attemptedTargets = mutableListOf<ResolvedIntentCandidate>()
            val outcome = VendorSettingsNavigator.launchEntryWithFallback(
                entry = mutatedBogusEntry,
                appPackageName = appPkg,
                launcher = { candidate ->
                    attemptedTargets += candidate
                    if (candidate.packageName?.startsWith("com.nonexistent.") == true) {
                        throw RuntimeException("ActivityNotFoundException: ${candidate.className}")
                    }
                    candidate.action == VendorSettingsNavigator.ACTION_APP_DETAILS &&
                        candidate.packageDataSchemeTarget == appPkg
                },
            )

            assertEquals(
                "Vendor '${entry.vendorId}' must fall back to App Details when components are missing",
                VendorJumpOutcome.FALLBACK_APP_DETAILS,
                outcome,
            )
            assertEquals(
                VendorSettingsNavigator.ACTION_APP_DETAILS,
                attemptedTargets.last().action,
            )
            assertEquals(appPkg, attemptedTargets.last().packageDataSchemeTarget)
        }

        // Verify even if App Details itself throws SecurityException, zero exception escapes
        val totalFailureOutcome = VendorSettingsNavigator.launchEntryWithFallback(
            entry = catalog.vendors.first(),
            appPackageName = appPkg,
            launcher = { throw SecurityException("Headless OS denied all settings intents") },
        )
        assertEquals(VendorJumpOutcome.FAILED_NO_CRASH, totalFailureOutcome)
    }

    @Test
    fun `battery optimization request runs only when background plugins exist and cascades fallbacks`() {
        var launches = 0
        val skipped = VendorSettingsNavigator.requestIgnoreBatteryOptimizations(
            appPackageName = "dev.planetarium.sky",
            anyPluginDeclaresBackground = false,
            alreadyIgnoring = false,
            launcher = {
                launches += 1
                true
            },
        )
        assertEquals(VendorJumpOutcome.OPENED_PRIMARY, skipped)
        assertEquals(0, launches)

        val fallbackOutcome = VendorSettingsNavigator.requestIgnoreBatteryOptimizations(
            appPackageName = "dev.planetarium.sky",
            anyPluginDeclaresBackground = true,
            alreadyIgnoring = false,
            launcher = { candidate ->
                launches += 1
                candidate.action == VendorSettingsNavigator.ACTION_APP_DETAILS
            },
        )
        assertEquals(VendorJumpOutcome.FALLBACK_APP_DETAILS, fallbackOutcome)
        assertEquals(3, launches)
    }
}
