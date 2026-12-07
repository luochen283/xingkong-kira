package dev.planetarium.sky.plugin.vocab.util

/**
 * 极简 Protocol Buffers 线格式读取器（只读、无 schema），用于解析 Anki 新版 `.apkg` 里的
 * `MediaEntries`（媒体索引）、`PackageMetadata`（版本）与 `notetypes.config`（笔记类型种类）。
 * 支持 varint / 64 位 / 变长 / 32 位四种线类型；分组类型（已废弃）视为损坏。
 */
class ProtoReader(private val buf: ByteArray, private var pos: Int = 0, private val end: Int = buf.size) {

    class Field(val number: Int, val wireType: Int, val varint: Long, val bytes: ByteArray?) {
        val text: String get() = bytes?.let { String(it, Charsets.UTF_8) }.orEmpty()
    }

    fun next(): Field? {
        if (pos >= end) return null
        val tag = readVarint()
        val number = (tag ushr 3).toInt()
        val wireType = (tag and 7L).toInt()
        if (number <= 0) throw IllegalArgumentException("protobuf 字段号非法")
        return when (wireType) {
            0 -> Field(number, 0, readVarint(), null)
            1 -> Field(number, 1, readFixed(8), null)
            2 -> {
                val len = readVarint()
                if (len < 0 || len > end - pos) throw IllegalArgumentException("protobuf 长度越界")
                val out = buf.copyOfRange(pos, pos + len.toInt())
                pos += len.toInt()
                Field(number, 2, 0L, out)
            }
            5 -> Field(number, 5, readFixed(4), null)
            else -> throw IllegalArgumentException("protobuf 线类型不支持：$wireType")
        }
    }

    fun fields(): Sequence<Field> = generateSequence { next() }

    private fun readVarint(): Long {
        var shift = 0
        var v = 0L
        while (true) {
            if (pos >= end) throw IllegalArgumentException("protobuf 数据截断")
            val b = buf[pos++].toInt() and 0xFF
            v = v or ((b and 0x7F).toLong() shl shift)
            if (b and 0x80 == 0) return v
            shift += 7
            if (shift > 63) throw IllegalArgumentException("protobuf varint 过长")
        }
    }

    private fun readFixed(n: Int): Long {
        if (end - pos < n) throw IllegalArgumentException("protobuf 数据截断")
        var v = 0L
        for (i in 0 until n) v = v or ((buf[pos + i].toLong() and 0xFF) shl (8 * i))
        pos += n
        return v
    }

    companion object {
        /** 取第一个 [number] 号 varint 字段；没有或解析失败返回 null。 */
        fun firstVarint(bytes: ByteArray, number: Int): Long? = try {
            ProtoReader(bytes).fields().firstOrNull { it.number == number && it.wireType == 0 }?.varint
        } catch (e: IllegalArgumentException) {
            null
        }
    }
}
