package dev.planetarium.sky.buildlogic.tasks

import org.gradle.api.DefaultTask
import org.gradle.api.GradleException
import org.gradle.api.file.Directory
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.file.RegularFile
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.provider.ListProperty
import org.gradle.api.provider.Property
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.InputDirectory
import org.gradle.api.tasks.InputFiles
import org.gradle.api.tasks.Optional
import org.gradle.api.tasks.OutputFile
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction
import java.io.DataInputStream
import java.io.InputStream
import java.util.zip.ZipFile

/**
 * PLAN.md Section 3, 9.1, & 10:
 * Enforces all plugin package, forbidden-import, forbidden-API, and vendor-sniffing rules
 * across BOTH Kotlin/Java AST source tokens AND compiled JVM `.class` bytecode constant pools:
 * - Package prefix MUST be `dev.planetarium.sky.plugin.<id>`
 * - Forbidden packages/classes:
 *   `java.net.*`, `okhttp3.*`, `javax.net.*`, `java.io.File*`, `java.io.RandomAccessFile`,
 *   `java.nio.file.*`, `android.content.SharedPreferences`, `android.webkit.*`, `coil*`,
 *   `android.graphics.BitmapFactory`, `android.app.Service`, `android.app.AlarmManager`,
 *   `java.lang.Thread`, `java.util.Timer`
 * - Forbidden device-vendor fields:
 *   `Build.MANUFACTURER`, `Build.BRAND` (`android/os/Build.MANUFACTURER`, `android/os/Build.BRAND`)
 */
abstract class CheckPluginForbiddenApisTask : DefaultTask() {

    private companion object {
        val PACKAGE_DECL_REGEX = Regex("""^\s*package\s+([A-Za-z0-9_.]+)""")
        val IMPORT_DECL_REGEX = Regex("""^\s*import\s+([A-Za-z0-9_.*]+)""")

        val FORBIDDEN_IMPORT_PREFIXES = listOf(
            "java.net",
            "okhttp3",
            "javax.net",
            "java.io.File",
            "java.io.RandomAccessFile",
            "java.nio.file",
            "android.content.SharedPreferences",
            "android.webkit",
            "coil",
            "coil3",
            "android.graphics.BitmapFactory",
            "android.app.Service",
            "android.app.AlarmManager",
            "java.lang.Thread",
            "java.util.Timer",
            "android.os.Build.MANUFACTURER",
            "android.os.Build.BRAND",
        )

        val SOURCE_INLINE_PATTERNS = listOf(
            Regex("""\bBuild\s*\.\s*(MANUFACTURER|BRAND)\b""") to "Build.MANUFACTURER / Build.BRAND (PLAN.md 9.1)",
            Regex("""\bjava\s*\.\s*net\s*\.""") to "java.net.*",
            Regex("""\bokhttp3\s*\.""") to "okhttp3.*",
            Regex("""\bjavax\s*\.\s*net\s*\.""") to "javax.net.*",
            Regex("""\bjava\s*\.\s*io\s*\.\s*File\w*\b""") to "java.io.File*",
            Regex("""\bjava\s*\.\s*nio\s*\.\s*file\s*\.""") to "java.nio.file.*",
            Regex("""\bSharedPreferences\b""") to "android.content.SharedPreferences",
            Regex("""\bandroid\s*\.\s*webkit\s*\.""") to "android.webkit.*",
            Regex("""\bBitmapFactory\b""") to "android.graphics.BitmapFactory",
            Regex("""\bAlarmManager\b""") to "android.app.AlarmManager",
            Regex("""\bThread\s*\(""") to "java.lang.Thread(...)",
            Regex("""\bjava\s*\.\s*lang\s*\.\s*Thread\b""") to "java.lang.Thread",
            Regex("""\bjava\s*\.\s*util\s*\.\s*Timer\b""") to "java.util.Timer",
        )

        val FORBIDDEN_BINARY_CLASS_PREFIXES = listOf(
            "java/net/",
            "okhttp3/",
            "javax/net/",
            "java/io/File",
            "java/io/RandomAccessFile",
            "java/nio/file/",
            "android/content/SharedPreferences",
            "android/webkit/",
            "coil/",
            "coil3/",
            "android/graphics/BitmapFactory",
            "android/app/Service",
            "android/app/AlarmManager",
            "java/lang/Thread",
            "java/util/Timer",
        )
    }

    @get:Input
    abstract val pluginId: Property<String>

    @get:Input
    abstract val expectedPackagePrefix: Property<String>

    @get:InputDirectory
    @get:Optional
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val sourceDir: DirectoryProperty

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
        val violations = mutableListOf<String>()
        val expectedPkg = expectedPackagePrefix.get()

        // 1. Scan Kotlin/Java source files for package prefix, forbidden imports, and inline API usage
        val srcRoot = sourceDir.orNull?.asFile
        var hasEntryPluginSource = false
        if (srcRoot != null && srcRoot.isDirectory) {
            srcRoot.walkTopDown()
                .filter { it.isFile && it.extension in setOf("kt", "java") }
                .sortedBy { it.relativeTo(srcRoot).invariantSeparatorsPath }
                .forEach { srcFile ->
                    hasEntryPluginSource = true
                    val rel = srcFile.relativeTo(srcRoot).invariantSeparatorsPath
                    val rawText = srcFile.readText()
                    val stripped = stripCommentsAndStringLiterals(rawText)
                    val lines = stripped.lines()

                    val pkgLine = lines.firstOrNull { PACKAGE_DECL_REGEX.containsMatchIn(it) }
                    val pkgName = pkgLine?.let { PACKAGE_DECL_REGEX.find(it)?.groupValues?.get(1) }
                    if (pkgName == null || (pkgName != expectedPkg && !pkgName.startsWith("$expectedPkg."))) {
                        violations += "$rel: package '$pkgName' must be '$expectedPkg' (or subpackage) for crash attribution (PLAN.md Sec 3)."
                    }

                    lines.forEachIndexed { idx, line ->
                        val importMatch = IMPORT_DECL_REGEX.find(line)
                        if (importMatch != null) {
                            val imported = importMatch.groupValues[1].removeSuffix(".*")
                            val hit = FORBIDDEN_IMPORT_PREFIXES.firstOrNull { prefix ->
                                imported == prefix || imported.startsWith("$prefix.") ||
                                    (prefix == "java.io.File" && imported.startsWith("java.io.File")) ||
                                    (prefix == "coil" && imported.startsWith("coil"))
                            }
                            if (hit != null) {
                                violations += "$rel:${idx + 1}: forbidden import '${importMatch.groupValues[1]}' matches rule '$hit' (PLAN.md Sec 10)."
                            }
                        }

                        for ((regex, ruleLabel) in SOURCE_INLINE_PATTERNS) {
                            if (regex.containsMatchIn(line)) {
                                violations += "$rel:${idx + 1}: forbidden API usage [$ruleLabel] (PLAN.md Sec 10)."
                            }
                        }
                    }
                }
        }

        // 2. Scan compiled JVM .class constant pools so star-imports / typealiases / inline FQNs cannot bypass
        compiledClassDirs.get()
            .map { it.asFile }
            .filter { it.exists() }
            .forEach { dir ->
                dir.walkTopDown()
                    .filter { it.isFile && it.extension == "class" }
                    .sortedBy { it.name }
                    .forEach { classFile ->
                        classFile.inputStream().buffered().use { ins ->
                            scanClassBytecode(classFile.name, ins, violations)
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
                                scanClassBytecode(entry.name, ins, violations)
                            }
                        }
                    }
                }
            }

        if (violations.isNotEmpty()) {
            throw GradleException(
                buildString {
                    appendLine("[Sec 10 Violation] Plugin ':plugins:plugin-${pluginId.get()}' failed forbidden-API / package check:")
                    violations.distinct().forEach { appendLine("  - $it") }
                }
            )
        }

        val out = stampFile.get().asFile
        out.parentFile.mkdirs()
        out.writeText("OK plugin=${pluginId.get()} sourceChecked=$hasEntryPluginSource\n")
    }

    private fun scanClassBytecode(classLabel: String, inputStream: InputStream, violations: MutableList<String>) {
        DataInputStream(inputStream).use { dis ->
            val magic = dis.readInt()
            if (magic != 0xCAFEBABE.toInt()) return
            dis.readUnsignedShort() // minor
            dis.readUnsignedShort() // major
            val cpCount = dis.readUnsignedShort()

            val utf8Table = arrayOfNulls<String>(cpCount)
            val classNameIndices = mutableListOf<Int>()
            val fieldRefs = mutableListOf<Pair<Int, Int>>() // classIndex to nameAndTypeIndex
            val nameAndTypes = HashMap<Int, Pair<Int, Int>>() // index -> (nameIdx, descIdx)

            var i = 1
            while (i < cpCount) {
                when (val tag = dis.readUnsignedByte()) {
                    1 -> utf8Table[i] = dis.readUTF()
                    3, 4 -> dis.skipBytes(4)
                    5, 6 -> {
                        dis.skipBytes(8)
                        i++ // 8-byte constants occupy two slots
                    }
                    7 -> classNameIndices += dis.readUnsignedShort()
                    8, 16, 19, 20 -> dis.skipBytes(2)
                    9 -> {
                        val clsIdx = dis.readUnsignedShort()
                        val natIdx = dis.readUnsignedShort()
                        fieldRefs += (clsIdx to natIdx)
                    }
                    10, 11, 17, 18 -> dis.skipBytes(4)
                    12 -> {
                        val nameIdx = dis.readUnsignedShort()
                        val descIdx = dis.readUnsignedShort()
                        nameAndTypes[i] = (nameIdx to descIdx)
                    }
                    15 -> dis.skipBytes(3)
                    else -> throw GradleException("Unsupported constant pool tag $tag in $classLabel")
                }
                i++
            }

            for (nameIdx in classNameIndices) {
                val internalName = utf8Table.getOrNull(nameIdx)?.trimStart('[')?.removePrefix("L")?.removeSuffix(";") ?: continue
                val hit = FORBIDDEN_BINARY_CLASS_PREFIXES.firstOrNull { prefix ->
                    if (prefix.endsWith("/")) {
                        internalName.startsWith(prefix)
                    } else {
                        internalName == prefix || internalName.startsWith("$prefix$") ||
                            (prefix == "java/io/File" && internalName.startsWith("java/io/File"))
                    }
                }
                if (hit != null) {
                    violations += "$classLabel: bytecode references forbidden class '${internalName.replace('/', '.')}' (rule '$hit')."
                }
            }

            val hasBuildClass = classNameIndices.any { utf8Table.getOrNull(it) == "android/os/Build" }
            if (hasBuildClass) {
                for ((_, natIdx) in fieldRefs) {
                    val nat = nameAndTypes[natIdx] ?: continue
                    val fieldName = utf8Table.getOrNull(nat.first)
                    if (fieldName == "MANUFACTURER" || fieldName == "BRAND") {
                        violations += "$classLabel: bytecode reads forbidden vendor field 'android.os.Build.$fieldName' (PLAN.md Sec 9.1 & 10)."
                    }
                }
            }
        }
    }

    /**
     * Replaces string/char literals and line/block comments with spaces while preserving line numbers.
     */
    private fun stripCommentsAndStringLiterals(src: String): String {
        val sb = StringBuilder(src.length)
        var i = 0
        val n = src.length
        while (i < n) {
            val c = src[i]
            val next = if (i + 1 < n) src[i + 1] else '\u0000'
            if (c == '/' && next == '/') {
                while (i < n && src[i] != '\n') {
                    sb.append(' ')
                    i++
                }
            } else if (c == '/' && next == '*') {
                sb.append("  ")
                i += 2
                while (i < n && !(src[i] == '*' && i + 1 < n && src[i + 1] == '/')) {
                    sb.append(if (src[i] == '\n') '\n' else ' ')
                    i++
                }
                if (i < n) {
                    sb.append("  ")
                    i += 2
                }
            } else if (c == '"' && next == '"' && i + 2 < n && src[i + 2] == '"') {
                sb.append("   ")
                i += 3
                while (i < n && !(src[i] == '"' && i + 2 < n && src[i + 1] == '"' && src[i + 2] == '"')) {
                    sb.append(if (src[i] == '\n') '\n' else ' ')
                    i++
                }
                if (i < n) {
                    sb.append("   ")
                    i += 3
                }
            } else if (c == '"' || c == '\'') {
                val quote = c
                sb.append(' ')
                i++
                while (i < n && src[i] != quote) {
                    if (src[i] == '\\' && i + 1 < n) {
                        sb.append("  ")
                        i += 2
                        continue
                    }
                    sb.append(if (src[i] == '\n') '\n' else ' ')
                    i++
                }
                if (i < n) {
                    sb.append(' ')
                    i++
                }
            } else {
                sb.append(c)
                i++
            }
        }
        return sb.toString()
    }
}
