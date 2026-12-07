package dev.planetarium.sky.pluginloader

/**
 * Minimal, defensive reader for the class_defs table of a DEX file.
 * Returns the type descriptors of **defined** classes only (never references), which is
 * what the forbidden-namespace policy needs.
 *
 * Pure Kotlin / no android imports so it is covered by JVM unit tests. Every offset and
 * size read from the file is bounds-checked; malformed input throws [DexFormatException].
 */
object DexClassScanner {

    private const val HEADER_SIZE = 0x70
    private const val MAGIC_DEX = "dex\n"

    /** Returns the list of defined class descriptors (e.g. `Ldev/foo/Bar;`) in the dex. */
    fun definedClasses(dex: ByteArray): List<String> {
        val head = DexReader(dex)
        if (dex.size < HEADER_SIZE) throw DexFormatException("DEX 文件过小：${dex.size} 字节")
        val magic = dex.copyOfRange(0, 8).decodeToString()
        if (!magic.startsWith(MAGIC_DEX)) {
            throw DexFormatException("不是有效的 DEX 文件（magic=${magic.take(4)}…）")
        }

        val stringIdsSize = head.u32(0x38); val stringIdsOff = head.u32(0x3C)
        val typeIdsSize = head.u32(0x40); val typeIdsOff = head.u32(0x44)
        val classDefsSize = head.u32(0x60); val classDefsOff = head.u32(0x64)

        checkRange(dex, stringIdsOff, stringIdsSize.toLong() * 4, "string_ids")
        checkRange(dex, typeIdsOff, typeIdsSize.toLong() * 4, "type_ids")
        checkRange(dex, classDefsOff, classDefsSize.toLong() * 32, "class_defs")

        // string_ids → offset lookup (lazy; strings are only materialized for defined classes)
        fun stringAt(index: Int): String {
            if (index < 0 || index >= stringIdsSize) {
                throw DexFormatException("string_ids 越界：index=$index size=$stringIdsSize")
            }
            var off = head.u32(stringIdsOff + index * 4).toLong()
            if (off >= dex.size) throw DexFormatException("string_data 偏移越界：$off")
            // uleb128 utf16 length (skipped), then modified-UTF-8 bytes, NUL-terminated
            var p = off.toInt()
            p = skipUleb128(dex, p)
            val end = indexOfZero(dex, p)
            return dex.copyOfRange(p, end).decodeToString()
        }

        val out = ArrayList<String>(classDefsSize)
        for (i in 0 until classDefsSize) {
            val base = classDefsOff + i * 32
            val classIdx = head.u32(base)
            if (classIdx < 0 || classIdx >= typeIdsSize) {
                throw DexFormatException("class_defs[$i].class_idx 越界：$classIdx (type_ids size=$typeIdsSize)")
            }
            val descIdx = head.u32(typeIdsOff + classIdx * 4)
            out += stringAt(descIdx)
        }
        return out
    }

    /**
     * Namespaces the host owns; an external package must never *define* classes there.
     * Prefixes are slash-form (`kotlin/collections/Map` → `Lkotlin/collections/Map;`).
     */
    val FORBIDDEN_DEFINITION_PREFIXES: List<String> = listOf(
        "Lkotlin/",
        "Lkotlinx/",
        "Lorg/jetbrains/",
        "Lorg/intellij/",
        "Landroidx/",
        "Landroid/",
        "Ldalvik/",
        "Ljava/",
        "Ljavax/",
        "Lsun/",
        "Ldev/planetarium/sky/pluginapi/",
        "Ldev/planetarium/sky/kernel/",
        "Ldev/planetarium/sky/capabilities/",
        "Ldev/planetarium/sky/generated/",
        "Ldev/planetarium/sky/buildlogic/",
        "Ldev/planetarium/sky/pluginloader/",
    )

    /** Returns the defined-class descriptors that fall under [FORBIDDEN_DEFINITION_PREFIXES]. */
    fun forbiddenDefinitions(dex: ByteArray): List<String> =
        definedClasses(dex).filter { desc -> FORBIDDEN_DEFINITION_PREFIXES.any(desc::startsWith) }

    private fun checkRange(dex: ByteArray, off: Int, len: Long, what: String) {
        if (off < 0 || len < 0 || off.toLong() + len > dex.size.toLong()) {
            throw DexFormatException("$what 区域越界：off=$off len=$len file=${dex.size}")
        }
    }

    private fun indexOfZero(dex: ByteArray, from: Int): Int {
        var p = from
        while (p < dex.size) {
            if (dex[p] == 0.toByte()) return p
            p++
        }
        throw DexFormatException("string_data 缺少 NUL 终止符")
    }

    private fun skipUleb128(dex: ByteArray, from: Int): Int {
        var p = from
        var shift = 0
        while (p < dex.size && shift < 35) {
            val b = dex[p].toInt() and 0xFF
            p++
            if (b < 0x80) return p
            shift += 7
        }
        throw DexFormatException("uleb128 解码失败（偏移 $from）")
    }

    private class DexReader(private val b: ByteArray) {
        fun u32(off: Int): Int {
            if (off < 0 || off + 4 > b.size) throw DexFormatException("读取 u32 越界：$off")
            return (b[off].toInt() and 0xFF) or
                ((b[off + 1].toInt() and 0xFF) shl 8) or
                ((b[off + 2].toInt() and 0xFF) shl 16) or
                ((b[off + 3].toInt() and 0xFF) shl 24)
        }
    }
}

class DexFormatException(message: String) : Exception(message)
