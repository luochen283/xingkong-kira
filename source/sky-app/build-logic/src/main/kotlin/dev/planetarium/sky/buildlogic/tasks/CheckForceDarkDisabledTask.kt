package dev.planetarium.sky.buildlogic.tasks

import org.gradle.api.DefaultTask
import org.gradle.api.GradleException
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.tasks.InputDirectory
import org.gradle.api.tasks.OutputFile
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction
import org.w3c.dom.Element
import javax.xml.parsers.DocumentBuilderFactory

abstract class CheckForceDarkDisabledTask : DefaultTask() {

    @get:InputDirectory
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val resDir: DirectoryProperty

    @get:OutputFile
    abstract val stampFile: RegularFileProperty

    @TaskAction
    fun verify() {
        val dir = resDir.get().asFile
        val xmlFiles = dir.walkTopDown()
            .filter { it.isFile && it.extension == "xml" && it.parentFile.name.startsWith("values") }
            .toList()

        var foundForceDarkFalse = false
        val factory = DocumentBuilderFactory.newInstance()

        for (file in xmlFiles) {
            val doc = factory.newDocumentBuilder().parse(file)
            val items = doc.getElementsByTagName("item")
            for (i in 0 until items.length) {
                val item = items.item(i) as? Element ?: continue
                val attrName = item.getAttribute("name").trim()
                val value = item.textContent.trim()
                if (attrName == "android:forceDarkAllowed") {
                    if (value != "false") {
                        throw GradleException(
                            "[Sec 9.3 Violation] Found android:forceDarkAllowed='$value' in ${file.name}; must be 'false'."
                        )
                    }
                    foundForceDarkFalse = true
                }
            }
        }

        if (!foundForceDarkFalse) {
            throw GradleException(
                "[Sec 9.3 Violation] App theme in res/values*/ must explicitly declare " +
                    "<item name=\"android:forceDarkAllowed\">false</item> to block vendor forced-dark inversion."
            )
        }

        val out = stampFile.get().asFile
        out.parentFile.mkdirs()
        out.writeText("OK forceDarkAllowed=false\n")
    }
}
