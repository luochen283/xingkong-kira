package dev.planetarium.sky.buildlogic.tasks

import org.gradle.api.DefaultTask
import org.gradle.api.GradleException
import org.gradle.api.file.Directory
import org.gradle.api.file.RegularFile
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.provider.ListProperty
import org.gradle.api.provider.Property
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.InputFiles
import org.gradle.api.tasks.OutputFile
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction
import java.io.DataInputStream
import java.io.InputStream
import java.util.zip.ZipFile

/**
 * Compile-time bytecode guard preventing `[BUG-P0-01]`:
 * Scans every compiled `.class` in the module. If any class carries `@kotlinx.serialization.Serializable`
 * (`RuntimeVisibleAnnotations`), verifies that the `kotlin.serialization` compiler plugin actually ran
 * and emitted either `<ClassName>$$serializer` or a `serializer` factory method on `<ClassName>` / `<ClassName>$Companion`.
 */
abstract class CheckKotlinxSerializersTask : DefaultTask() {

    private data class ParsedClassInfo(
        val internalName: String,
        val hasSerializableAnnotation: Boolean,
        val methodNames: Set<String>,
    )

    @get:Input
    abstract val modulePath: Property<String>

    @get:InputFiles
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val compiledClassJars: ListProperty<RegularFile>

    @get:InputFiles
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val compiledClassDirs: ListProperty<Directory>

    @get:OutputFile
    abstract val stampFile: RegularFileProperty

    @TaskAction
    fun verify() {
        val classes = linkedMapOf<String, ParsedClassInfo>()

        compiledClassDirs.get()
            .map { it.asFile }
            .filter { it.exists() }
            .forEach { dir ->
                dir.walkTopDown()
                    .filter { it.isFile && it.extension == "class" }
                    .forEach { file ->
                        file.inputStream().buffered().use { ins ->
                            parseClass(ins)?.let { info -> classes[info.internalName] = info }
                        }
                    }
            }

        compiledClassJars.get()
            .map { it.asFile }
            .filter { it.isFile }
            .forEach { jarFile ->
                ZipFile(jarFile).use { zip ->
                    val entries = zip.entries()
                    while (entries.hasMoreElements()) {
                        val entry = entries.nextElement()
                        if (!entry.isDirectory && entry.name.endsWith(".class")) {
                            zip.getInputStream(entry).buffered().use { ins ->
                                parseClass(ins)?.let { info -> classes[info.internalName] = info }
                            }
                        }
                    }
                }
            }

        val missing = mutableListOf<String>()
        for ((internalName, info) in classes) {
            if (!info.hasSerializableAnnotation) continue
            // Generated `$$serializer` classes themselves are not target user models
            if (internalName.endsWith("\$\$serializer")) continue

            val hasGeneratedSerializerClass = classes.containsKey("$internalName\$\$serializer")
            val hasSelfSerializerMethod = "serializer" in info.methodNames
            val companionInfo = classes["$internalName\$Companion"]
            val hasCompanionSerializerMethod = companionInfo != null && "serializer" in companionInfo.methodNames

            if (!hasGeneratedSerializerClass && !hasSelfSerializerMethod && !hasCompanionSerializerMethod) {
                missing += internalName.replace('/', '.')
            }
        }

        if (missing.isNotEmpty()) {
            throw GradleException(
                buildString {
                    appendLine("[Bytecode Serialization Guard] Module '${modulePath.get()}' defines @Serializable classes without generated serializers:")
                    missing.sorted().forEach { appendLine("  - $it") }
                    append("Fix: apply `alias(libs.plugins.kotlin.serialization)` in '${modulePath.get()}/build.gradle.kts'.")
                }
            )
        }

        val out = stampFile.get().asFile
        out.parentFile.mkdirs()
        val checkedCount = classes.values.count { it.hasSerializableAnnotation && !it.internalName.endsWith("\$\$serializer") }
        out.writeText("OK module=${modulePath.get()} serializableClassesVerified=$checkedCount\n")
    }

    private fun parseClass(inputStream: InputStream): ParsedClassInfo? {
        DataInputStream(inputStream).use { dis ->
            if (dis.readInt() != 0xCAFEBABE.toInt()) return null
            dis.readUnsignedShort() // minor
            dis.readUnsignedShort() // major
            val cpCount = dis.readUnsignedShort()

            val utf8 = arrayOfNulls<String>(cpCount)
            val classNameIdx = IntArray(cpCount)
            var i = 1
            while (i < cpCount) {
                when (val tag = dis.readUnsignedByte()) {
                    1 -> utf8[i] = dis.readUTF()
                    3, 4 -> dis.skipBytes(4)
                    5, 6 -> {
                        dis.skipBytes(8)
                        i++
                    }
                    7 -> classNameIdx[i] = dis.readUnsignedShort()
                    8, 16, 19, 20 -> dis.skipBytes(2)
                    9, 10, 11, 12, 17, 18 -> dis.skipBytes(4)
                    15 -> dis.skipBytes(3)
                    else -> throw GradleException("Unsupported constant-pool tag $tag")
                }
                i++
            }

            dis.readUnsignedShort() // access_flags
            val thisClassCp = dis.readUnsignedShort()
            dis.readUnsignedShort() // super_class
            val ifCount = dis.readUnsignedShort()
            dis.skipBytes(ifCount * 2)

            val fieldsCount = dis.readUnsignedShort()
            repeat(fieldsCount) {
                dis.skipBytes(6)
                val fAttrCount = dis.readUnsignedShort()
                repeat(fAttrCount) {
                    dis.skipBytes(2)
                    val len = dis.readInt()
                    dis.skipBytes(len)
                }
            }

            val methodNames = mutableSetOf<String>()
            val methodsCount = dis.readUnsignedShort()
            repeat(methodsCount) {
                dis.readUnsignedShort() // access
                val nameIdx = dis.readUnsignedShort()
                dis.readUnsignedShort() // desc
                utf8.getOrNull(nameIdx)?.let { methodNames += it }
                val mAttrCount = dis.readUnsignedShort()
                repeat(mAttrCount) {
                    dis.skipBytes(2)
                    val len = dis.readInt()
                    dis.skipBytes(len)
                }
            }

            var hasSerializable = false
            val classAttrCount = dis.readUnsignedShort()
            repeat(classAttrCount) {
                val attrNameIdx = dis.readUnsignedShort()
                val attrLen = dis.readInt()
                val attrName = utf8.getOrNull(attrNameIdx)
                if (attrName == "RuntimeVisibleAnnotations") {
                    val bytes = ByteArray(attrLen)
                    dis.readFully(bytes)
                    if (containsAnnotationDesc(bytes, utf8, "Lkotlinx/serialization/Serializable;")) {
                        hasSerializable = true
                    }
                } else {
                    dis.skipBytes(attrLen)
                }
            }

            val internalName = utf8.getOrNull(classNameIdx.getOrElse(thisClassCp) { 0 }) ?: return null
            return ParsedClassInfo(
                internalName = internalName,
                hasSerializableAnnotation = hasSerializable,
                methodNames = methodNames,
            )
        }
    }

    private fun containsAnnotationDesc(
        attrBytes: ByteArray,
        utf8: Array<String?>,
        targetDesc: String,
    ): Boolean {
        // Parse top-level RuntimeVisibleAnnotations table (`u2 num_annotations; annotation annotations[num_annotations]`)
        return runCatching {
            DataInputStream(attrBytes.inputStream()).use { dis ->
                val numAnn = dis.readUnsignedShort()
                repeat(numAnn) {
                    val typeIdx = dis.readUnsignedShort()
                    if (utf8.getOrNull(typeIdx) == targetDesc) return true
                    skipElementValuePairs(dis)
                }
                false
            }
        }.getOrDefault(false)
    }

    private fun skipElementValuePairs(dis: DataInputStream) {
        val numPairs = dis.readUnsignedShort()
        repeat(numPairs) {
            dis.readUnsignedShort() // element_name_index
            skipElementValue(dis)
        }
    }

    private fun skipElementValue(dis: DataInputStream) {
        when (val tag = dis.readUnsignedByte().toChar()) {
            'B', 'C', 'D', 'F', 'I', 'J', 'S', 'Z', 's', 'c' -> dis.skipBytes(2)
            'e' -> dis.skipBytes(4)
            '@' -> {
                dis.readUnsignedShort() // type_index
                skipElementValuePairs(dis)
            }
            '[' -> {
                val n = dis.readUnsignedShort()
                repeat(n) { skipElementValue(dis) }
            }
            else -> throw IllegalArgumentException("Unknown annotation element tag: $tag")
        }
    }
}
