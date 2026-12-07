package dev.planetarium.sky.buildlogic.tasks

import org.gradle.api.DefaultTask
import org.gradle.api.GradleException
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.provider.Property
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.InputDirectory
import org.gradle.api.tasks.OutputFile
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.ZipEntry
import java.util.zip.ZipFile

/**
 * PLAN.md Section 9.2, 10, & 11 (M2):
 * Verifies 16 KB memory-page compatibility on all packaged native `.so` libraries inside the APK:
 * 1. Runs `zipalign -c -P 16 4 <apk>` to verify 16 KB page alignment of uncompressed `.so` entries inside the APK ZIP.
 * 2. Inspects the ELF64 `PT_LOAD` program headers of every 64-bit `.so` (`arm64-v8a` / `x86_64`)
 *    and enforces `p_align >= 16384` (0x4000) and `(p_vaddr - p_offset) % 16384 == 0`.
 */
abstract class CheckNativeLib16KbAlignmentTask : DefaultTask() {

    private companion object {
        const val PAGE_16KB = 16_384L
        const val ELFCLASS64 = 2
        const val ELFDATA2LSB = 1
        const val PT_LOAD = 1
        const val EM_X86_64 = 62
        const val EM_AARCH64 = 183
    }

    @get:InputDirectory
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val apkFolder: DirectoryProperty

    @get:Input
    abstract val variantName: Property<String>

    @get:OutputFile
    abstract val stampFile: RegularFileProperty

    @TaskAction
    fun check() {
        val dir = apkFolder.get().asFile
        val apkFiles = dir.walkTopDown()
            .filter { it.isFile && it.extension.equals("apk", ignoreCase = true) }
            .sortedBy { it.name }
            .toList()

        if (apkFiles.isEmpty()) {
            throw GradleException("[16KB Alignment Check] No APK files found in ${dir.absolutePath}")
        }

        val zipalignBin = locateZipalign()
            ?: throw GradleException(
                "[16KB Alignment Check] Could not locate 'zipalign' under ANDROID_HOME/ANDROID_SDK_ROOT build-tools."
            )

        val summaryLines = mutableListOf<String>()

        for (apk in apkFiles) {
            // 1. Run `zipalign -c -P 16 4 <apk>`
            val proc = ProcessBuilder(
                zipalignBin.absolutePath,
                "-c",
                "-P",
                "16",
                "4",
                apk.absolutePath,
            ).redirectErrorStream(true).start()
            val zipalignOut = proc.inputStream.bufferedReader().readText()
            val exitCode = proc.waitFor()
            if (exitCode != 0) {
                throw GradleException(
                    "[Sec 9.2 / Sec 10 Violation][${variantName.get()}] APK '${apk.name}' failed " +
                        "`zipalign -c -P 16 4` (exit=$exitCode):\n$zipalignOut"
                )
            }

            // 2. Parse ELF64 PT_LOAD segment alignment of every packaged `.so`
            var checkedSoCount = 0
            var checked64BitSoCount = 0
            ZipFile(apk).use { zip ->
                val entries = zip.entries()
                while (entries.hasMoreElements()) {
                    val entry = entries.nextElement()
                    if (entry.isDirectory || !entry.name.endsWith(".so")) continue
                    checkedSoCount += 1

                    if (entry.method != ZipEntry.STORED) {
                        throw GradleException(
                            "[Sec 9.2 / Sec 10 Violation][${variantName.get()}] Native library '${entry.name}' " +
                                "in '${apk.name}' is ZIP-compressed (method=${entry.method}); must be STORED uncompressed with 16 KB alignment."
                        )
                    }

                    val bytes = zip.getInputStream(entry).use { it.readBytes() }
                    verifyElfLoadAlignment(apk.name, entry.name, bytes)?.let {
                        checked64BitSoCount += 1
                        summaryLines += "${apk.name}:${entry.name} -> $it"
                    }
                }
            }
            summaryLines += "${apk.name}: zipalign_P16=PASS totalSo=$checkedSoCount elf64So=$checked64BitSoCount"
        }

        val out = stampFile.get().asFile
        out.parentFile.mkdirs()
        out.writeText(summaryLines.joinToString("\n") + "\n")
    }

    private fun verifyElfLoadAlignment(apkName: String, entryName: String, bytes: ByteArray): String? {
        if (bytes.size < 64) {
            throw GradleException("[16KB Alignment Check] '$entryName' in '$apkName' is truncated (< 64 bytes).")
        }
        if (bytes[0] != 0x7f.toByte() ||
            bytes[1] != 'E'.code.toByte() ||
            bytes[2] != 'L'.code.toByte() ||
            bytes[3] != 'F'.code.toByte()
        ) {
            throw GradleException("[16KB Alignment Check] '$entryName' in '$apkName' is not a valid ELF binary.")
        }

        val elfClass = bytes[4].toInt() and 0xFF
        if (elfClass != ELFCLASS64) {
            // 32-bit armeabi-v7a uses 4 KB pages; Android 16 KB page mandate applies to 64-bit ABIs.
            return null
        }

        val endian = if ((bytes[5].toInt() and 0xFF) == ELFDATA2LSB) {
            ByteOrder.LITTLE_ENDIAN
        } else {
            ByteOrder.BIG_ENDIAN
        }
        val buf = ByteBuffer.wrap(bytes).order(endian)
        val eMachine = buf.getShort(18).toInt() and 0xFFFF
        if (eMachine != EM_AARCH64 && eMachine != EM_X86_64) {
            return null
        }

        val ePhoff = buf.getLong(32)
        val ePhentsize = buf.getShort(54).toInt() and 0xFFFF
        val ePhnum = buf.getShort(56).toInt() and 0xFFFF

        if (ePhoff <= 0L || ePhentsize < 56 || ePhnum == 0) {
            throw GradleException("[16KB Alignment Check] Invalid ELF64 program header table in '$entryName'.")
        }

        var minLoadAlign = Long.MAX_VALUE
        var loadSegments = 0

        for (i in 0 until ePhnum) {
            val base = (ePhoff + i.toLong() * ePhentsize.toLong()).toInt()
            if (base + 56 > bytes.size) {
                throw GradleException("[16KB Alignment Check] Out-of-bounds Phdr #$i in '$entryName'.")
            }
            val pType = buf.getInt(base)
            if (pType != PT_LOAD) continue
            loadSegments += 1

            val pOffset = buf.getLong(base + 8)
            val pVaddr = buf.getLong(base + 16)
            val pAlign = buf.getLong(base + 48)

            if (pAlign < PAGE_16KB) {
                throw GradleException(
                    "[Sec 9.2 / Sec 10 Violation][${variantName.get()}] 64-bit native library '$entryName' " +
                        "in '$apkName' has PT_LOAD #$i p_align=$pAlign (< 16384 / 16 KB)!"
                )
            }
            if (((pVaddr - pOffset) and (PAGE_16KB - 1L)) != 0L) {
                throw GradleException(
                    "[Sec 9.2 / Sec 10 Violation][${variantName.get()}] 64-bit native library '$entryName' " +
                        "in '$apkName' has PT_LOAD #$i (p_vaddr - p_offset) not congruent modulo 16 KB!"
                )
            }
            if (pAlign < minLoadAlign) {
                minLoadAlign = pAlign
            }
        }

        return "PT_LOAD=$loadSegments minAlign=$minLoadAlign"
    }

    private fun locateZipalign(): File? {
        val sdkDirCandidates = listOfNotNull(
            System.getenv("ANDROID_HOME"),
            System.getenv("ANDROID_SDK_ROOT"),
        ).map { File(it, "build-tools") }

        for (btRoot in sdkDirCandidates) {
            if (!btRoot.isDirectory) continue
            val tool = btRoot.listFiles()
                ?.filter { it.isDirectory }
                ?.sortedByDescending { it.name }
                ?.map { File(it, "zipalign") }
                ?.firstOrNull { it.isFile && it.canExecute() }
            if (tool != null) return tool
        }

        val pathDirs = System.getenv("PATH")?.split(File.pathSeparator).orEmpty()
        return pathDirs.map { File(it, "zipalign") }.firstOrNull { it.isFile && it.canExecute() }
    }
}
