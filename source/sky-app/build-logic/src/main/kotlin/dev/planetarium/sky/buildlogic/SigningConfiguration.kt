package dev.planetarium.sky.buildlogic

import com.android.build.api.dsl.ApplicationExtension
import org.gradle.api.GradleException
import org.gradle.api.Project
import java.io.File
import java.util.Properties

internal object SigningConfiguration {

    fun configureExternalReleaseSigning(project: Project, extension: ApplicationExtension) {
        val repoRoot = project.rootProject.projectDir.canonicalFile

        val envPropsPath = System.getenv("PLANETARIUM_SIGNING_PROPS")?.trim()?.takeIf { it.isNotEmpty() }
        val defaultPropsFile = File(System.getProperty("user.home"), ".planetarium-signing/signing.properties")
        val propsFile = if (envPropsPath != null) File(envPropsPath) else defaultPropsFile

        if (!propsFile.isFile) {
            project.logger.lifecycle(
                "[Signing][D-02] External signing.properties not found at '${propsFile.absolutePath}'. " +
                    "Release variant will build unsigned unless PLANETARIUM_SIGNING_PROPS or ~/.planetarium-signing/signing.properties is provided."
            )
            return
        }

        val propsCanonical = propsFile.canonicalFile
        assertOutsideRepository(propsCanonical, repoRoot, "signing.properties")

        val props = Properties().apply {
            propsCanonical.inputStream().use { load(it) }
        }

        val storePath = props.getProperty("storeFile")?.trim()
            ?: throw GradleException("[D-02] Missing 'storeFile' in ${propsCanonical.absolutePath}")
        val storePassword = props.getProperty("storePassword")?.trim()
            ?: throw GradleException("[D-02] Missing 'storePassword' in ${propsCanonical.absolutePath}")
        val keyAlias = props.getProperty("keyAlias")?.trim()
            ?: throw GradleException("[D-02] Missing 'keyAlias' in ${propsCanonical.absolutePath}")
        val keyPassword = props.getProperty("keyPassword")?.trim()
            ?: throw GradleException("[D-02] Missing 'keyPassword' in ${propsCanonical.absolutePath}")
        val profile = props.getProperty("signingProfile")?.trim() ?: "EXTERNAL"

        val storeFile = File(storePath).canonicalFile
        if (!storeFile.isFile) {
            throw GradleException("[D-02] Keystore file does not exist: ${storeFile.absolutePath}")
        }
        assertOutsideRepository(storeFile, repoRoot, "Keystore file")

        val releaseSigning = extension.signingConfigs.create("externalRelease") {
            this.storeFile = storeFile
            this.storePassword = storePassword
            this.keyAlias = keyAlias
            this.keyPassword = keyPassword
            enableV1Signing = true
            enableV2Signing = true
            enableV3Signing = true
        }

        extension.buildTypes.named("release") {
            signingConfig = releaseSigning
        }

        project.logger.lifecycle(
            "[Signing][D-02] Configured external release signing (profile=$profile, keystoreOutsideRepo=true)."
        )
    }

    private fun assertOutsideRepository(file: File, repoRoot: File, label: String) {
        val filePath = file.toPath().normalize()
        val repoPath = repoRoot.toPath().normalize()
        if (filePath.startsWith(repoPath)) {
            throw GradleException(
                "[D-02 Violation] $label MUST be stored outside the Git repository! " +
                    "Found '$filePath' inside repository '$repoPath'."
            )
        }
    }
}
