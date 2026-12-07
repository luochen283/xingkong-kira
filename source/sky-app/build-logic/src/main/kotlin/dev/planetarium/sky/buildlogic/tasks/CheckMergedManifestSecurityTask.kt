package dev.planetarium.sky.buildlogic.tasks

import org.gradle.api.DefaultTask
import org.gradle.api.GradleException
import org.gradle.api.file.ConfigurableFileCollection
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.provider.Property
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.InputFile
import org.gradle.api.tasks.InputFiles
import org.gradle.api.tasks.OutputFile
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction
import org.w3c.dom.Element
import java.util.Properties
import javax.xml.parsers.DocumentBuilderFactory

abstract class CheckMergedManifestSecurityTask : DefaultTask() {

    private companion object {
        const val ANDROID_NS = "http://schemas.android.com/apk/res/android"
        const val LAUNCHER_ACTIVITY = "dev.planetarium.sky.MainActivity"
        val EXACT_ALARM_PERMISSIONS = setOf(
            "android.permission.USE_EXACT_ALARM",
            "android.permission.SCHEDULE_EXACT_ALARM",
        )
    }

    @get:InputFile
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val mergedManifest: RegularFileProperty

    @get:InputFile
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val exportedAllowlistFile: RegularFileProperty

    @get:InputFiles
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val pluginDescriptorFiles: ConfigurableFileCollection

    @get:Input
    abstract val variantName: Property<String>

    @get:OutputFile
    abstract val stampFile: RegularFileProperty

    @TaskAction
    fun verify() {
        val manifestFile = mergedManifest.get().asFile
        if (!manifestFile.isFile) {
            throw GradleException("Merged manifest not found: ${manifestFile.absolutePath}")
        }

        val policies = pluginDescriptorFiles.files
            .filter { it.isFile }
            .map { file ->
                val props = Properties()
                file.inputStream().use { props.load(it) }
                props.getProperty("background")?.trim().orEmpty()
            }
        val anyPluginDeclaresExact = policies.any { it == "Exact" }
        val anyPluginDeclaresBackground = policies.any { it == "Deferrable" || it == "Exact" }

        // Map of FQCN -> required android:permission (null allowed ONLY for MainActivity)
        val allowlist = linkedMapOf<String, String?>()
        exportedAllowlistFile.get().asFile.readLines()
            .map { it.substringBefore('#').trim() }
            .filter { it.isNotEmpty() }
            .forEach { entry ->
                val parts = entry.split('|', limit = 2).map { it.trim() }
                val fqcn = parts[0]
                val requiredPerm = parts.getOrNull(1)?.takeIf { it.isNotEmpty() }
                if (fqcn != LAUNCHER_ACTIVITY && requiredPerm == null) {
                    throw GradleException(
                        "[Sec 5.4 Violation] Non-launcher allowlist entry '$fqcn' in exported-allowlist.txt " +
                            "MUST bind a protecting permission ('<fqcn>|<permission>')."
                    )
                }
                allowlist[fqcn] = requiredPerm
            }

        val doc = DocumentBuilderFactory.newInstance().apply {
            isNamespaceAware = true
        }.newDocumentBuilder().parse(manifestFile)

        val root = doc.documentElement
        val manifestPkg = root.getAttribute("package").trim()

        // 1. D-01 & Sec 8/9.4/10: Block INTERNET always; gate Exact Alarm & Battery Optimization permissions
        val declaredPerms = linkedMapOf<String, Element>()
        val permissionTags = listOf("uses-permission", "uses-permission-sdk-23")
        for (tag in permissionTags) {
            val nodes = root.getElementsByTagName(tag)
            for (i in 0 until nodes.length) {
                val el = nodes.item(i) as? Element ?: continue
                val permName = el.getAttributeNS(ANDROID_NS, "name").trim()
                if (permName.isNotEmpty()) declaredPerms[permName] = el
                if (permName == "android.permission.INTERNET") {
                    throw GradleException(
                        "[D-01 Violation][${variantName.get()}] Merged AndroidManifest contains forbidden " +
                            "'android.permission.INTERNET'. Remove the dependency or strip it via tools:node=\"remove\"."
                    )
                }
                if (!anyPluginDeclaresExact && permName in EXACT_ALARM_PERMISSIONS) {
                    throw GradleException(
                        "[Sec 8 / Sec 10 Violation][${variantName.get()}] Merged AndroidManifest contains '$permName', " +
                            "but zero plugins declare BackgroundPolicy.Exact."
                    )
                }
                if (!anyPluginDeclaresBackground && permName == "android.permission.REQUEST_IGNORE_BATTERY_OPTIMIZATIONS") {
                    throw GradleException(
                        "[Sec 9.4 Violation][${variantName.get()}] Merged AndroidManifest contains " +
                            "'REQUEST_IGNORE_BATTERY_OPTIMIZATIONS', but zero plugins declare background tasks."
                    )
                }
            }
        }
        if (anyPluginDeclaresExact) {
            if ("android.permission.USE_EXACT_ALARM" !in declaredPerms ||
                "android.permission.SCHEDULE_EXACT_ALARM" !in declaredPerms
            ) {
                throw GradleException(
                    "[Sec 8 Violation][${variantName.get()}] At least one plugin declared BackgroundPolicy.Exact, " +
                        "but merged AndroidManifest is missing USE_EXACT_ALARM or SCHEDULE_EXACT_ALARM."
                )
            }
            val scheduleEl = declaredPerms.getValue("android.permission.SCHEDULE_EXACT_ALARM")
            val maxSdk = scheduleEl.getAttributeNS(ANDROID_NS, "maxSdkVersion").trim()
            if (maxSdk != "32") {
                throw GradleException(
                    "[Sec 8 Violation][${variantName.get()}] SCHEDULE_EXACT_ALARM must specify " +
                        "android:maxSdkVersion=\"32\" (found '$maxSdk')."
                )
            }
        }

        // 2. Section 5.7: Verify allowBackup="false" and dataExtractionRules on <application>
        val appNodes = root.getElementsByTagName("application")
        if (appNodes.length == 0) {
            throw GradleException("[Manifest Check] Missing <application> element in merged manifest.")
        }
        val appEl = appNodes.item(0) as Element
        val allowBackup = appEl.getAttributeNS(ANDROID_NS, "allowBackup")
        if (allowBackup != "false") {
            throw GradleException(
                "[Sec 5.7 Violation][${variantName.get()}] <application android:allowBackup> must be 'false', found '$allowBackup'."
            )
        }
        val dataExtractionRules = appEl.getAttributeNS(ANDROID_NS, "dataExtractionRules")
        if (dataExtractionRules.isBlank()) {
            throw GradleException(
                "[Sec 5.7 Violation][${variantName.get()}] <application android:dataExtractionRules> must be configured."
            )
        }

        // 3. Section 5.4 & 10: Check all android:exported="true" components against exported-allowlist.txt
        //    AND enforce dual-bound protecting android:permission!
        val componentTags = listOf("activity", "activity-alias", "service", "receiver", "provider")
        val violations = mutableListOf<String>()

        for (tag in componentTags) {
            val nodes = appEl.getElementsByTagName(tag)
            for (i in 0 until nodes.length) {
                val el = nodes.item(i) as? Element ?: continue
                val exported = el.getAttributeNS(ANDROID_NS, "exported")
                if (exported != "true") continue

                val rawName = el.getAttributeNS(ANDROID_NS, "name")
                val fqcn = when {
                    rawName.startsWith(".") -> "$manifestPkg$rawName"
                    !rawName.contains(".") && manifestPkg.isNotEmpty() -> "$manifestPkg.$rawName"
                    else -> rawName
                }

                if (!allowlist.containsKey(fqcn)) {
                    violations += "unauthorized exported component '$tag:$fqcn'"
                    continue
                }

                val expectedPerm = allowlist[fqcn]
                if (expectedPerm != null) {
                    val actualPerm = el.getAttributeNS(ANDROID_NS, "permission").trim()
                    if (actualPerm != expectedPerm) {
                        violations += "component '$tag:$fqcn' requires android:permission=\"$expectedPerm\" but found '$actualPerm'"
                    }
                }
            }
        }

        if (violations.isNotEmpty()) {
            throw GradleException(
                "[Sec 5.4 Violation][${variantName.get()}] Exported component check failed: " +
                    "${violations.joinToString("; ")}. Review build-logic/exported-allowlist.txt."
            )
        }

        val out = stampFile.get().asFile
        out.parentFile.mkdirs()
        out.writeText("OK variant=${variantName.get()} allowlist=${allowlist.size} exactAlarm=$anyPluginDeclaresExact\n")
    }
}
