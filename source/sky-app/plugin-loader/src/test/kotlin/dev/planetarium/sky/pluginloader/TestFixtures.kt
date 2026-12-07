package dev.planetarium.sky.pluginloader

import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * Builds a minimal DEX file (035-era layout) with given class definitions and optional external
 * type references. Enough for [DexClassScanner] table tests; it contains no code or method items.
 */
object TestDex {

    fun build(
        classDescriptors: List<String>,
        referencedTypeDescriptors: List<String> = emptyList(),
    ): ByteArray {
        val strings = (classDescriptors + referencedTypeDescriptors).distinct()
        val descriptorIndexes = strings.withIndex().associate { (index, descriptor) -> descriptor to index }
        val n = strings.size
        val c = classDescriptors.size
        val headerSize = 0x70
        val stringIdsOff = headerSize
        val typeIdsOff = stringIdsOff + 4 * n
        val classDefsOff = typeIdsOff + 4 * n
        var dataOff = classDefsOff + 32 * c

        // Sequential layout of string_data; record each string's file offset
        val descriptors = strings.toTypedArray()
        val stringDataOffsets = IntArray(n)
        var running = dataOff
        for (i in 0 until n) {
            stringDataOffsets[i] = running
            val s = descriptors[i]
            running += uleb128(s.length).size + s.toByteArray(Charsets.UTF_8).size + 1
        }
        val dataBuffer = ByteArrayOutputStream()
        for (i in 0 until n) {
            val s = descriptors[i]
            dataBuffer.write(uleb128(s.length))
            dataBuffer.write(s.toByteArray(Charsets.UTF_8))
            dataBuffer.write(0)
        }
        val data = dataBuffer.toByteArray()

        val total = dataOff + data.size
        val buf = ByteArray(total)

        fun w32(off: Int, v: Int) {
            buf[off] = v.toByte()
            buf[off + 1] = (v ushr 8).toByte()
            buf[off + 2] = (v ushr 16).toByte()
            buf[off + 3] = (v ushr 24).toByte()
        }

        "dex\n035\u0000".toByteArray(Charsets.US_ASCII).copyInto(buf, 0)
        w32(0x20, total)          // file_size
        w32(0x24, headerSize)     // header_size
        w32(0x28, 0x12345678)     // endian_tag
        w32(0x38, n)              // string_ids_size
        w32(0x3C, stringIdsOff)   // string_ids_off
        w32(0x40, n)              // type_ids_size
        w32(0x44, typeIdsOff)     // type_ids_off
        w32(0x60, c)              // class_defs_size
        w32(0x64, classDefsOff)   // class_defs_off
        w32(0x68, data.size)      // data_size
        w32(0x6C, dataOff)        // data_off

        for (i in 0 until n) {
            w32(stringIdsOff + i * 4, stringDataOffsets[i])
            w32(typeIdsOff + i * 4, i)
        }
        for (i in 0 until c) {
            val base = classDefsOff + i * 32
            w32(base, descriptorIndexes.getValue(classDescriptors[i])) // class_idx
            w32(base + 4, 1)                   // access_flags = public
            w32(base + 8, 0xFFFFFFFF.toInt())  // superclass_idx = NO_INDEX
        }
        data.copyInto(buf, dataOff)
        return buf
    }

    fun uleb128(value: Int): ByteArray {
        var v = value
        val out = ByteArrayOutputStream()
        while (true) {
            var b = v and 0x7F
            v = v ushr 7
            if (v != 0) b = b or 0x80
            out.write(b)
            if (v == 0) break
        }
        return out.toByteArray()
    }
}

/** Zip helpers for building `.skypkg` fixtures. */
object TestSkypkg {

    const val VALID_ENTRY_CLASS = "dev.planetarium.sky.plugin.faketest.FakePlugin"
    const val VALID_PACKAGE_NAME = "dev.planetarium.sky.plugin.faketest"
    const val VALID_CLASS_DESCRIPTOR = "Ldev/planetarium/sky/plugin/faketest/FakePlugin;"

    fun zipOf(entries: List<Pair<String, ByteArray>>): ByteArray {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { zip ->
            for ((name, bytes) in entries) {
                zip.putNextEntry(ZipEntry(name))
                zip.write(bytes)
                zip.closeEntry()
            }
        }
        return out.toByteArray()
    }

    fun validDex(): ByteArray = TestDex.build(listOf(VALID_CLASS_DESCRIPTOR))

    fun manifestJson(
        id: String = "faketest",
        displayName: String = "测试插件",
        versionName: String = "0.1.0",
        versionCode: Int = 1,
        schemaVersion: Int = 1,
        apiVersion: Int = 1,
        dataVersion: Int = 1,
        entryClass: String = VALID_ENTRY_CLASS,
        packageName: String = VALID_PACKAGE_NAME,
        sensitive: Boolean = false,
        background: String = "None",
        permissions: List<String> = emptyList(),
        minSdk: Int = 28,
        dependsOn: List<String> = emptyList(),
        requiredFeatures: List<String> = emptyList(),
        sha256sums: Map<String, String> = emptyMap(),
        signerSha256: String? = null,
    ): String = buildString {
        append("{")
        append("\"schemaVersion\":$schemaVersion,")
        append("\"id\":\"$id\",")
        append("\"displayName\":\"$displayName\",")
        append("\"versionName\":\"$versionName\",")
        append("\"versionCode\":$versionCode,")
        append("\"apiVersion\":$apiVersion,")
        append("\"dataVersion\":$dataVersion,")
        append("\"entryClass\":\"$entryClass\",")
        append("\"packageName\":\"$packageName\",")
        append("\"sensitive\":$sensitive,")
        append("\"background\":\"$background\",")
        append("\"permissions\":[" + permissions.joinToString(",") { "\"$it\"" } + "],")
        append("\"minSdk\":$minSdk,")
        append("\"dependsOn\":[" + dependsOn.joinToString(",") { "\"$it\"" } + "]")
        if (requiredFeatures.isNotEmpty()) {
            append(",\"requiredFeatures\":[" + requiredFeatures.joinToString(",") { "\"$it\"" } + "]")
        }
        if (sha256sums.isNotEmpty()) {
            append(",\"sha256sums\":{" + sha256sums.entries.joinToString(",") { (k, v) -> "\"$k\":\"$v\"" } + "}")
        }
        if (signerSha256 != null) {
            append(",\"signerSha256\":\"$signerSha256\"")
        }
        append("}")
    }

    fun validSkypkgBytes(
        id: String = "faketest",
        versionCode: Int = 1,
        schemaVersion: Int = 1,
        apiVersion: Int = 1,
        permissions: List<String> = emptyList(),
        dependsOn: List<String> = emptyList(),
        requiredFeatures: List<String> = emptyList(),
        sha256sums: Map<String, String> = emptyMap(),
        entryClass: String = VALID_ENTRY_CLASS,
        packageName: String = VALID_PACKAGE_NAME,
        dexClassDescriptors: List<String> = listOf(descriptorFor(entryClass)),
        referencedTypeDescriptors: List<String> = emptyList(),
        background: String = "None",
    ): ByteArray = zipOf(
        listOf(
            "manifest.json" to manifestJson(
                id = id,
                versionCode = versionCode,
                schemaVersion = schemaVersion,
                apiVersion = apiVersion,
                permissions = permissions,
                dependsOn = dependsOn,
                requiredFeatures = requiredFeatures,
                sha256sums = sha256sums,
                entryClass = entryClass,
                packageName = packageName,
                background = background,
            ).toByteArray(Charsets.UTF_8),
            "classes.dex" to TestDex.build(dexClassDescriptors, referencedTypeDescriptors),
        ),
    )

    fun sha256Hex(bytes: ByteArray): String =
        java.security.MessageDigest.getInstance("SHA-256").digest(bytes)
            .joinToString("") { "%02x".format(it) }

    fun descriptorFor(entryClass: String): String =
        "L" + entryClass.replace('.', '/') + ";"
}
