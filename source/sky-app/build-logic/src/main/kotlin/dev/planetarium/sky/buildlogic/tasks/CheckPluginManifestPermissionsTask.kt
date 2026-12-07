package dev.planetarium.sky.buildlogic.tasks

import org.gradle.api.DefaultTask
import org.gradle.api.GradleException
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.provider.ListProperty
import org.gradle.api.provider.Property
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.InputFile
import org.gradle.api.tasks.Optional
import org.gradle.api.tasks.OutputFile
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction
import org.w3c.dom.Element
import javax.xml.parsers.DocumentBuilderFactory

/**
 * PLAN.md Section 4.1, 8, & 10:
 * 1. Verifies plugin AndroidManifest.xml `<uses-permission>` matches `kernelPlugin.permissions` 1-to-1.
 * 2. Forbids plugins from declaring `<service>`, `<activity>`, `<receiver>`, or `<provider>` components.
 */
abstract class CheckPluginManifestPermissionsTask : DefaultTask() {

    private companion object {
        const val ANDROID_NS = "http://schemas.android.com/apk/res/android"
    }

    @get:Input
    abstract val pluginPath: Property<String>

    @get:Input
    abstract val backgroundPolicy: Property<String>

    @get:Input
    abstract val declaredAndroidPermissions: ListProperty<String>

    @get:InputFile
    @get:Optional
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val manifestFile: RegularFileProperty

    @get:OutputFile
    abstract val stampFile: RegularFileProperty

    @TaskAction
    fun check() {
        val expectedPerms = declaredAndroidPermissions.get().toMutableSet()
        val xmlFile = manifestFile.orNull?.asFile

        val actualPerms = linkedSetOf<String>()
        if (xmlFile != null && xmlFile.isFile) {
            val doc = DocumentBuilderFactory.newInstance().apply {
                isNamespaceAware = true
            }.newDocumentBuilder().parse(xmlFile)
            val root = doc.documentElement

            for (tag in listOf("uses-permission", "uses-permission-sdk-23")) {
                val nodes = root.getElementsByTagName(tag)
                for (i in 0 until nodes.length) {
                    val el = nodes.item(i) as? Element ?: continue
                    val name = el.getAttributeNS(ANDROID_NS, "name").trim()
                    if (name.isNotEmpty()) {
                        actualPerms += name
                    }
                }
            }

            // PLAN.md Section 5.4 & 8: Plugins cannot declare own Services, Activities, Receivers, or Providers
            for (compTag in listOf("service", "activity", "activity-alias", "receiver", "provider")) {
                val nodes = root.getElementsByTagName(compTag)
                if (nodes.length > 0) {
                    throw GradleException(
                        "[Sec 5.4 / Sec 8 Violation] Plugin '${pluginPath.get()}' declares forbidden Android " +
                            "<$compTag> in AndroidManifest.xml. All navigation, scheduling, and file sharing must go through PluginContext."
                    )
                }
            }
        }

        if (actualPerms != expectedPerms) {
            val missingInManifest = expectedPerms - actualPerms
            val undeclaredInDsl = actualPerms - expectedPerms
            throw GradleException(
                buildString {
                    append("[Sec 4.1 / Sec 10 Violation] Permission mismatch in '${pluginPath.get()}': ")
                    append("kernelPlugin.permissions and src/main/AndroidManifest.xml must match 1-to-1. ")
                    if (missingInManifest.isNotEmpty()) {
                        append("Missing in AndroidManifest.xml: ${missingInManifest.joinToString(", ")}. ")
                    }
                    if (undeclaredInDsl.isNotEmpty()) {
                        append("Undeclared in kernelPlugin {}: ${undeclaredInDsl.joinToString(", ")}.")
                    }
                }
            )
        }

        val out = stampFile.get().asFile
        out.parentFile.mkdirs()
        out.writeText("OK permissions=${expectedPerms.size}\n")
    }
}
