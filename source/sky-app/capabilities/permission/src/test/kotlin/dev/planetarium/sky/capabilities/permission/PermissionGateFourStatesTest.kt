package dev.planetarium.sky.capabilities.permission

import android.Manifest
import com.google.crypto.tink.Aead
import com.google.crypto.tink.KeysetHandle
import com.google.crypto.tink.aead.AeadConfig
import com.google.crypto.tink.aead.PredefinedAeadParameters
import dev.planetarium.sky.pluginapi.BackgroundPolicy
import dev.planetarium.sky.pluginapi.Permission
import dev.planetarium.sky.pluginapi.PermissionGrantState
import dev.planetarium.sky.pluginapi.PluginManifestMeta
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.BeforeClass
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class PermissionGateFourStatesTest {

    companion object {
        @JvmStatic
        @BeforeClass
        fun initTink() {
            AeadConfig.register()
        }
    }

    @get:Rule
    val tempFolder = TemporaryFolder()

    private class FakeOsPermissionBridge(
        var currentSdkInt: Int = 34,
        val osGrants: MutableMap<String, Boolean> = mutableMapOf(),
        val rationaleMap: MutableMap<String, Boolean> = mutableMapOf(),
        var onPrompt: (Array<String>) -> Unit = {},
    ) : SystemPermissionBridge {
        override fun sdkInt(): Int = currentSdkInt
        override fun isOsPermissionGranted(androidPerm: String): Boolean = osGrants[androidPerm] == true
        override fun shouldShowRationale(androidPerm: String): Boolean = rationaleMap[androidPerm] == true
        override suspend fun launchOsPermissionPrompt(androidPerms: Array<String>): Map<String, Boolean> {
            onPrompt(androidPerms)
            return androidPerms.associateWith { osGrants[it] == true }
        }
    }

    private fun metaWith(id: String, perms: Set<Permission>) = PluginManifestMeta(
        id = id,
        displayName = id,
        packageName = "dev.planetarium.sky.plugin.$id",
        dataVersion = 1,
        sensitive = false,
        background = BackgroundPolicy.None,
        permissions = perms,
    )

    @Test
    fun `PermissionGate enforces manifest declaration, supports all 4 states including API 34 PARTIAL, and isolates per-plugin revocation`() = runTest {
        val dir = tempFolder.newFolder("perm_ledger")
        val ledgerFile = File(dir, "permission_ledger.enc")
        val aead = KeysetHandle.generateNew(PredefinedAeadParameters.AES256_GCM)
            .getPrimitive(Aead::class.java)

        val warnings = mutableListOf<String>()
        val bridge = FakeOsPermissionBridge(currentSdkInt = 34)
        val manager = KernelPermissionGateManager(
            ledgerFile = ledgerFile,
            aeadProvider = { aead },
            osBridge = bridge,
            onSecurityWarning = { warnings += it },
        )

        val alphaMeta = metaWith("alpha", setOf(Permission.READ_MEDIA_IMAGES, Permission.POST_NOTIFICATIONS))
        val betaMeta = metaWith("beta", setOf(Permission.POST_NOTIFICATIONS))
        val alphaGate = manager.gateForPlugin(alphaMeta)
        val betaGate = manager.gateForPlugin(betaMeta)

        // 1. Undeclared permission is blocked before any OS prompt (`PERMANENTLY_DENIED` + security warning)
        assertEquals(PermissionGrantState.PERMANENTLY_DENIED, alphaGate.status(Permission.CAMERA))
        assertEquals(PermissionGrantState.PERMANENTLY_DENIED, alphaGate.request(Permission.CAMERA))
        assertTrue(warnings.any { it.contains("CAMERA") && it.contains("alpha") })

        // 2. Initial unrequested -> DENIED
        assertEquals(PermissionGrantState.DENIED, alphaGate.status(Permission.READ_MEDIA_IMAGES))

        // 3. API 34+ Partial Photo Access: full READ_MEDIA_IMAGES denied, READ_MEDIA_VISUAL_USER_SELECTED granted -> PARTIAL!
        bridge.onPrompt = {
            bridge.osGrants[Manifest.permission.READ_MEDIA_IMAGES] = false
            bridge.osGrants["android.permission.READ_MEDIA_VISUAL_USER_SELECTED"] = true
        }
        assertEquals(PermissionGrantState.PARTIAL, alphaGate.request(Permission.READ_MEDIA_IMAGES))
        assertEquals(PermissionGrantState.PARTIAL, alphaGate.status(Permission.READ_MEDIA_IMAGES))

        // 4. Denied with shouldShowRationale=false -> PERMANENTLY_DENIED
        bridge.onPrompt = {
            bridge.osGrants[Manifest.permission.POST_NOTIFICATIONS] = false
            bridge.rationaleMap[Manifest.permission.POST_NOTIFICATIONS] = false
        }
        assertEquals(PermissionGrantState.PERMANENTLY_DENIED, alphaGate.request(Permission.POST_NOTIFICATIONS))

        // 5. Granted for both alpha and beta, then revoked ONLY for alpha in Settings
        bridge.onPrompt = {
            bridge.osGrants[Manifest.permission.POST_NOTIFICATIONS] = true
        }
        assertEquals(PermissionGrantState.GRANTED, alphaGate.request(Permission.POST_NOTIFICATIONS))
        assertEquals(PermissionGrantState.GRANTED, betaGate.request(Permission.POST_NOTIFICATIONS))

        manager.revokePluginPermission("alpha", Permission.POST_NOTIFICATIONS)
        assertEquals(
            "Revoking alpha in Settings must block alpha",
            PermissionGrantState.DENIED,
            alphaGate.status(Permission.POST_NOTIFICATIONS),
        )
        assertEquals(
            "Revoking alpha in Settings must NOT break beta",
            PermissionGrantState.GRANTED,
            betaGate.status(Permission.POST_NOTIFICATIONS),
        )

        // 6. Verify ledger file is Tink-encrypted on disk (no plaintext permission names)
        assertTrue(ledgerFile.isFile)
        assertFalse(ledgerFile.readBytes().decodeToString().contains("POST_NOTIFICATIONS"))
    }
}
