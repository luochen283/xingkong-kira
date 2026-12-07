package dev.planetarium.sky.plugin.vocab.compat

import java.io.ByteArrayInputStream
import java.io.InputStream

/**
 * Zstandard（RFC 8878）解码器：纯 Kotlin、只解压、不含字典。用来读取 Anki 2.1.50+ 新版 `.apkg`
 * 里 zstd 压缩的 `collection.anki21b`、媒体索引与媒体文件（插件不能带第三方库，也不能加载本地库）。
 *
 * 依据 RFC 8878 从零实现（帧 / 块 / 字面量 / 序列 / FSE / Huffman / XXH64 校验），未复制任何上游源码。
 * 支持：标准帧、可跳过帧、多帧拼接、单段与多块、全部字面量类型（含四路 Huffman 与"复用树"）、
 * 预定义 / RLE / FSE / 重复三种序列表、重复偏移、内容校验和。不支持字典（Anki 不用）。
 *
 * 输出整体保留在内存里（调用方拿到的是 ByteArray），因此匹配回溯不受窗口限制；[decompress] 的
 * `maxOutputBytes` 是解压炸弹保护：超过即抛 [ZstdLimitExceededException]。
 */
class ZstdException(message: String) : IllegalArgumentException(message)

/** 解压结果超过调用方给定的上限。 */
class ZstdLimitExceededException(val limit: Long) : IllegalArgumentException("解压后超过 ${limit / 1024 / 1024} MB 上限")

object ZstdDecoder {
    private const val MAGIC = 0xFD2FB528L
    private const val SKIPPABLE_MASK = 0xFFFFFFF0L
    private const val SKIPPABLE_MAGIC = 0x184D2A50L
    private const val BLOCK_MAX = 128 * 1024

    fun isZstdFrame(bytes: ByteArray): Boolean {
        if (bytes.size < 4) return false
        val m = leLong(bytes, 0, 4)
        return m == MAGIC || (m and SKIPPABLE_MASK) == SKIPPABLE_MAGIC
    }

    fun decompress(bytes: ByteArray, maxOutputBytes: Long): ByteArray =
        decompress(ByteArrayInputStream(bytes), maxOutputBytes)

    /**
     * 从流里读完所有帧并返回解压结果。遇到损坏抛 [ZstdException]，超过上限抛 [ZstdLimitExceededException]。
     * 流读到结尾即停止（不会多读一个字节），因此可以直接接在 zip 条目流上。
     */
    fun decompress(input: InputStream, maxOutputBytes: Long): ByteArray {
        require(maxOutputBytes >= 0) { "上限不能为负" }
        val src = Source(input)
        val out = Output(maxOutputBytes)
        val blockBuf = ByteArray(BLOCK_MAX)
        var frames = 0
        while (true) {
            val first = src.readByteOrEnd()
            if (first < 0) break
            val magic = first.toLong() or (src.readLE(3) shl 8)
            when {
                magic == MAGIC -> {
                    decodeFrame(src, out, blockBuf)
                    frames++
                }
                (magic and SKIPPABLE_MASK) == SKIPPABLE_MAGIC -> src.skip(src.readLE(4))
                else -> throw ZstdException(if (frames == 0) "不是 zstd 数据（魔数不符）" else "帧之后有多余数据")
            }
        }
        if (frames == 0) throw ZstdException("不是 zstd 数据（内容为空）")
        return out.toByteArray()
    }

    // ------------------------------------------------------------------
    // 帧
    // ------------------------------------------------------------------

    private fun decodeFrame(src: Source, out: Output, blockBuf: ByteArray) {
        val fhd = src.readByte()
        val fcsFlag = fhd ushr 6
        val singleSegment = (fhd ushr 5) and 1 == 1
        if ((fhd ushr 3) and 1 != 0) throw ZstdException("帧头保留位非零")
        val hasChecksum = (fhd ushr 2) and 1 == 1
        val dictFlag = fhd and 3
        if (!singleSegment) {
            // 窗口大小只决定编码器的回溯范围；本解码器整体保留输出，无需据此分配缓冲
            src.readByte()
        }
        val dictIdSize = when (dictFlag) {
            0 -> 0
            1 -> 1
            2 -> 2
            else -> 4
        }
        if (dictIdSize > 0) {
            val id = src.readLE(dictIdSize)
            if (id != 0L) throw ZstdException("数据使用了 zstd 字典（ID $id），不支持")
        }
        val fcsSize = when (fcsFlag) {
            0 -> if (singleSegment) 1 else 0
            1 -> 2
            2 -> 4
            else -> 8
        }
        var fcs = -1L
        if (fcsSize > 0) {
            fcs = src.readLE(fcsSize)
            if (fcsSize == 2) fcs += 256
            if (fcs < 0) throw ZstdException("帧内容长度非法")
            out.hint(fcs)
        }
        val ctx = FrameContext()
        val frameStart = out.size
        while (true) {
            val bh = src.readLE(3).toInt()
            val last = bh and 1 == 1
            val type = (bh ushr 1) and 3
            val size = bh ushr 3
            if (size > BLOCK_MAX) throw ZstdException("块大小超过 128 KB 上限")
            when (type) {
                0 -> out.readFrom(src, size)
                1 -> out.fill(src.readByte().toByte(), size)
                2 -> {
                    src.readFully(blockBuf, 0, size)
                    decodeBlock(blockBuf, size, ctx, out, frameStart)
                }
                else -> throw ZstdException("保留的块类型")
            }
            if (last) break
        }
        if (hasChecksum) {
            val expected = src.readLE(4)
            val actual = XxHash64.hash(out.array(), frameStart, out.size - frameStart, 0L) and 0xFFFFFFFFL
            if (expected != actual) throw ZstdException("内容校验和不符，数据已损坏")
        }
        if (fcs >= 0 && (out.size - frameStart).toLong() != fcs) throw ZstdException("解压长度与帧头声明不符")
    }

    // ------------------------------------------------------------------
    // 压缩块：字面量 + 序列
    // ------------------------------------------------------------------

    private fun decodeBlock(buf: ByteArray, len: Int, ctx: FrameContext, out: Output, frameStart: Int) {
        if (len < 1) throw ZstdException("压缩块为空")
        val blockStart = out.size

        // ---- 字面量区头部
        val lh0 = buf[0].toInt() and 0xFF
        val litType = lh0 and 3
        val sizeFormat = (lh0 ushr 2) and 3
        val regen: Int
        var compSize = 0
        var streams = 1
        val headerLen: Int
        if (litType <= 1) {
            when (sizeFormat) {
                0, 2 -> {
                    regen = lh0 ushr 3
                    headerLen = 1
                }
                1 -> {
                    need(len >= 2)
                    regen = leInt(buf, 0, 2) ushr 4
                    headerLen = 2
                }
                else -> {
                    need(len >= 3)
                    regen = leInt(buf, 0, 3) ushr 4
                    headerLen = 3
                }
            }
        } else {
            val bits: Int
            when (sizeFormat) {
                0 -> {
                    streams = 1
                    headerLen = 3
                    bits = 10
                }
                1 -> {
                    streams = 4
                    headerLen = 3
                    bits = 10
                }
                2 -> {
                    streams = 4
                    headerLen = 4
                    bits = 14
                }
                else -> {
                    streams = 4
                    headerLen = 5
                    bits = 18
                }
            }
            need(len >= headerLen)
            val h = leLong(buf, 0, headerLen)
            val mask = (1L shl bits) - 1
            regen = ((h ushr 4) and mask).toInt()
            compSize = ((h ushr (4 + bits)) and mask).toInt()
        }
        var p = headerLen
        if (regen > BLOCK_MAX) throw ZstdException("字面量超过块上限")
        val literals = ByteArray(regen)
        when (litType) {
            0 -> {
                need(p + regen <= len)
                System.arraycopy(buf, p, literals, 0, regen)
                p += regen
            }
            1 -> {
                need(p + 1 <= len)
                java.util.Arrays.fill(literals, buf[p])
                p += 1
            }
            else -> {
                val end = p + compSize
                need(compSize > 0 && end <= len)
                val table: HuffmanTable
                if (litType == 2) {
                    val (t, used) = readHuffmanTable(buf, p, end)
                    table = t
                    ctx.huffman = t
                    p += used
                } else {
                    table = ctx.huffman ?: throw ZstdException("块要求复用 Huffman 树，但之前没有树")
                }
                decodeLiterals(table, buf, p, end, literals, streams)
                p = end
            }
        }

        // ---- 序列区
        need(p < len)
        val b0 = buf[p++].toInt() and 0xFF
        val nbSeq = when {
            b0 == 0 -> 0
            b0 < 128 -> b0
            b0 < 255 -> {
                need(p < len)
                ((b0 - 128) shl 8) + (buf[p++].toInt() and 0xFF)
            }
            else -> {
                need(p + 1 < len)
                val v = (buf[p].toInt() and 0xFF) + ((buf[p + 1].toInt() and 0xFF) shl 8) + 0x7F00
                p += 2
                v
            }
        }
        if (nbSeq == 0) {
            out.write(literals, 0, regen)
            return
        }
        need(p < len)
        val modes = buf[p++].toInt() and 0xFF
        if (modes and 3 != 0) throw ZstdException("序列模式保留位非零")
        val reader = SeqTableReader(buf, p, len)
        val ll = reader.table(modes ushr 6, ctx.ll, LL_DEFAULT, 35, 9, "字面量长度")
        val of = reader.table((modes ushr 4) and 3, ctx.of, OF_DEFAULT, 31, 8, "偏移")
        val ml = reader.table((modes ushr 2) and 3, ctx.ml, ML_DEFAULT, 52, 9, "匹配长度")
        ctx.ll = ll
        ctx.of = of
        ctx.ml = ml
        p = reader.position

        val br = BitReader(buf, p, len)
        var llState = br.read(ll.accuracyLog)
        var ofState = br.read(of.accuracyLog)
        var mlState = br.read(ml.accuracyLog)
        var litPos = 0
        val rep = ctx.rep
        for (i in 0 until nbSeq) {
            val ofCode = of.symbol[ofState]
            if (ofCode > 31) throw ZstdException("偏移码非法")
            val ofValue = (1L shl ofCode) + br.read(ofCode)
            val mlCode = ml.symbol[mlState]
            if (mlCode > 52) throw ZstdException("匹配长度码非法")
            val matchLength = ML_BASE[mlCode] + br.read(ML_BITS[mlCode])
            val llCode = ll.symbol[llState]
            if (llCode > 35) throw ZstdException("字面量长度码非法")
            val litLength = LL_BASE[llCode] + br.read(LL_BITS[llCode])

            val offset: Long
            if (ofValue > 3) {
                offset = ofValue - 3
                rep[2] = rep[1]
                rep[1] = rep[0]
                rep[0] = offset
            } else if (litLength == 0) {
                when (ofValue.toInt()) {
                    1 -> {
                        offset = rep[1]
                        rep[1] = rep[0]
                        rep[0] = offset
                    }
                    2 -> {
                        offset = rep[2]
                        rep[2] = rep[1]
                        rep[1] = rep[0]
                        rep[0] = offset
                    }
                    else -> {
                        offset = rep[0] - 1
                        if (offset <= 0) throw ZstdException("重复偏移为零")
                        rep[2] = rep[1]
                        rep[1] = rep[0]
                        rep[0] = offset
                    }
                }
            } else {
                when (ofValue.toInt()) {
                    1 -> offset = rep[0]
                    2 -> {
                        offset = rep[1]
                        rep[1] = rep[0]
                        rep[0] = offset
                    }
                    else -> {
                        offset = rep[2]
                        rep[2] = rep[1]
                        rep[1] = rep[0]
                        rep[0] = offset
                    }
                }
            }

            if (litLength > 0) {
                if (litPos + litLength > regen) throw ZstdException("序列引用的字面量超出范围")
                out.write(literals, litPos, litLength)
                litPos += litLength
            }
            if (offset > Int.MAX_VALUE) throw ZstdException("匹配偏移越界")
            out.copyMatch(offset.toInt(), matchLength, frameStart)

            if (i < nbSeq - 1) {
                llState = ll.baseline[llState] + br.read(ll.nbBits[llState])
                mlState = ml.baseline[mlState] + br.read(ml.nbBits[mlState])
                ofState = of.baseline[ofState] + br.read(of.nbBits[ofState])
            }
        }
        if (litPos < regen) out.write(literals, litPos, regen - litPos)
        if (out.size - blockStart > BLOCK_MAX) throw ZstdException("块解压后超过 128 KB 上限")
    }

    // ------------------------------------------------------------------
    // Huffman（字面量）
    // ------------------------------------------------------------------

    private class HuffmanTable(val maxBits: Int, val symbol: ByteArray, val nbBits: ByteArray)

    private fun readHuffmanTable(buf: ByteArray, start: Int, end: Int): Pair<HuffmanTable, Int> {
        need(start < end)
        val header = buf[start].toInt() and 0xFF
        val weights = IntArray(256)
        val count: Int
        val used: Int
        if (header >= 128) {
            count = header - 127
            val bytes = (count + 1) / 2
            need(start + 1 + bytes <= end)
            for (i in 0 until count) {
                val b = buf[start + 1 + i / 2].toInt() and 0xFF
                weights[i] = if (i % 2 == 0) b ushr 4 else b and 0xF
            }
            used = 1 + bytes
        } else {
            val compressed = header
            need(compressed > 0 && start + 1 + compressed <= end)
            val descStart = start + 1
            val descEnd = descStart + compressed
            val (table, descUsed) = readFseDescription(buf, descStart, descEnd, 255, 6)
            val br = BitReader(buf, descStart + descUsed, descEnd)
            var s1 = br.read(table.accuracyLog)
            var s2 = br.read(table.accuracyLog)
            var n = 0
            while (true) {
                if (n >= 255) throw ZstdException("Huffman 权重过多")
                weights[n++] = table.symbol[s1]
                val nb1 = table.nbBits[s1]
                if (nb1 > br.bitsLeft) {
                    if (n >= 255) throw ZstdException("Huffman 权重过多")
                    weights[n++] = table.symbol[s2]
                    break
                }
                s1 = table.baseline[s1] + br.read(nb1)
                if (n >= 255) throw ZstdException("Huffman 权重过多")
                weights[n++] = table.symbol[s2]
                val nb2 = table.nbBits[s2]
                if (nb2 > br.bitsLeft) {
                    if (n >= 255) throw ZstdException("Huffman 权重过多")
                    weights[n++] = table.symbol[s1]
                    break
                }
                s2 = table.baseline[s2] + br.read(nb2)
            }
            count = n
            used = 1 + compressed
        }
        var total = 0L
        for (i in 0 until count) {
            val w = weights[i]
            if (w > 12) throw ZstdException("Huffman 权重非法")
            if (w > 0) total += 1L shl (w - 1)
        }
        if (total == 0L) throw ZstdException("Huffman 树为空")
        val maxBits = 64 - java.lang.Long.numberOfLeadingZeros(total)
        if (maxBits > 12) throw ZstdException("Huffman 码长超限")
        val rest = (1L shl maxBits) - total
        if (rest <= 0 || rest and (rest - 1) != 0L) throw ZstdException("Huffman 权重不构成完整前缀码")
        val lastWeight = 64 - java.lang.Long.numberOfLeadingZeros(rest)
        weights[count] = lastWeight
        val numSymbols = count + 1

        val size = 1 shl maxBits
        val symbol = ByteArray(size)
        val nbBits = ByteArray(size)
        val rankCount = IntArray(maxBits + 1)
        for (s in 0 until numSymbols) rankCount[weights[s]]++
        val rankStart = IntArray(maxBits + 1)
        var next = 0
        for (w in 1..maxBits) {
            rankStart[w] = next
            next += rankCount[w] shl (w - 1)
        }
        if (next != size) throw ZstdException("Huffman 表构建失败")
        for (s in 0 until numSymbols) {
            val w = weights[s]
            if (w == 0) continue
            val len = 1 shl (w - 1)
            val nb = (maxBits + 1 - w).toByte()
            val from = rankStart[w]
            for (u in from until from + len) {
                symbol[u] = s.toByte()
                nbBits[u] = nb
            }
            rankStart[w] = from + len
        }
        return HuffmanTable(maxBits, symbol, nbBits) to used
    }

    private fun decodeLiterals(table: HuffmanTable, buf: ByteArray, start: Int, end: Int, out: ByteArray, streams: Int) {
        val regen = out.size
        if (streams == 1) {
            decodeHuffmanStream(table, buf, start, end, out, 0, regen)
            return
        }
        need(end - start >= 6)
        val s1 = leInt(buf, start, 2)
        val s2 = leInt(buf, start + 2, 2)
        val s3 = leInt(buf, start + 4, 2)
        val p1 = start + 6
        val p2 = p1 + s1
        val p3 = p2 + s2
        val p4 = p3 + s3
        need(p4 < end)
        val seg = (regen + 3) / 4
        val last = regen - 3 * seg
        if (last < 0) throw ZstdException("四路字面量长度非法")
        decodeHuffmanStream(table, buf, p1, p2, out, 0, seg)
        decodeHuffmanStream(table, buf, p2, p3, out, seg, seg)
        decodeHuffmanStream(table, buf, p3, p4, out, 2 * seg, seg)
        decodeHuffmanStream(table, buf, p4, end, out, 3 * seg, last)
    }

    private fun decodeHuffmanStream(t: HuffmanTable, buf: ByteArray, start: Int, end: Int, out: ByteArray, off: Int, count: Int) {
        val br = BitReader(buf, start, end)
        val maxBits = t.maxBits
        val symbol = t.symbol
        val nbBits = t.nbBits
        for (i in 0 until count) {
            val idx = br.peek(maxBits)
            out[off + i] = symbol[idx]
            br.skip(nbBits[idx].toInt())
        }
    }

    // ------------------------------------------------------------------
    // FSE
    // ------------------------------------------------------------------

    private class FseTable(val accuracyLog: Int, val symbol: IntArray, val nbBits: IntArray, val baseline: IntArray) {
        companion object {
            fun rle(symbol: Int): FseTable = FseTable(0, intArrayOf(symbol), intArrayOf(0), intArrayOf(0))

            fun build(norm: IntArray, accuracyLog: Int): FseTable {
                val size = 1 shl accuracyLog
                val symbol = IntArray(size)
                val nbBits = IntArray(size)
                val baseline = IntArray(size)
                val next = IntArray(norm.size)
                var high = size - 1
                for (s in norm.indices) {
                    val n = norm[s]
                    if (n == -1) {
                        if (high < 0) throw ZstdException("FSE 分布溢出")
                        symbol[high--] = s
                        next[s] = 1
                    } else {
                        if (n < -1 || n > size) throw ZstdException("FSE 概率非法")
                        next[s] = n
                    }
                }
                val step = (size ushr 1) + (size ushr 3) + 3
                val mask = size - 1
                var pos = 0
                var placed = 0
                for (s in norm.indices) {
                    val n = norm[s]
                    if (n <= 0) continue
                    for (k in 0 until n) {
                        if (++placed > high + 1) throw ZstdException("FSE 分布溢出")
                        symbol[pos] = s
                        do {
                            pos = (pos + step) and mask
                        } while (pos > high)
                    }
                }
                if (pos != 0 || placed != high + 1) throw ZstdException("FSE 表构建失败")
                for (i in 0 until size) {
                    val s = symbol[i]
                    val n = next[s]++
                    val nb = accuracyLog - (31 - Integer.numberOfLeadingZeros(n))
                    nbBits[i] = nb
                    baseline[i] = (n shl nb) - size
                }
                return FseTable(accuracyLog, symbol, nbBits, baseline)
            }
        }
    }

    private class SeqTableReader(private val buf: ByteArray, var position: Int, private val end: Int) {
        fun table(mode: Int, previous: FseTable?, predefined: FseTable, maxSymbol: Int, maxLog: Int, label: String): FseTable = when (mode) {
            0 -> predefined
            1 -> {
                need(position < end)
                val s = buf[position++].toInt() and 0xFF
                if (s > maxSymbol) throw ZstdException("$label 的 RLE 符号非法")
                FseTable.rle(s)
            }
            2 -> {
                val (t, used) = readFseDescription(buf, position, end, maxSymbol, maxLog)
                position += used
                t
            }
            else -> previous ?: throw ZstdException("$label 表要求重复使用，但之前没有表")
        }
    }

    /** 读取 FSE 分布描述（正向比特流），返回表与占用的字节数（向上取整到字节）。 */
    private fun readFseDescription(buf: ByteArray, start: Int, end: Int, maxSymbol: Int, maxLog: Int): Pair<FseTable, Int> {
        val bits = ForwardBits(buf, start, end)
        val accuracyLog = 5 + bits.read(4)
        if (accuracyLog > maxLog) throw ZstdException("FSE 精度超过上限")
        val tableSize = 1 shl accuracyLog
        var remaining = tableSize + 1
        var threshold = tableSize
        var nb = accuracyLog + 1
        val norm = IntArray(maxSymbol + 1)
        var symbol = 0
        var previousZero = false
        while (remaining > 1 && symbol <= maxSymbol) {
            if (previousZero) {
                var n0 = symbol
                while (true) {
                    val r = bits.read(2)
                    n0 += r
                    if (r != 3) break
                }
                if (n0 > maxSymbol) throw ZstdException("FSE 分布符号越界")
                while (symbol < n0) norm[symbol++] = 0
                previousZero = false
            }
            val max = 2 * threshold - 1 - remaining
            var count: Int
            val low = bits.peek(nb - 1)
            if (low < max) {
                count = low
                bits.skip(nb - 1)
            } else {
                count = bits.peek(nb)
                if (count >= threshold) count -= max
                bits.skip(nb)
            }
            count -= 1
            remaining -= if (count < 0) -count else count
            norm[symbol++] = count
            previousZero = count == 0
            while (remaining < threshold) {
                nb--
                threshold = threshold ushr 1
            }
        }
        if (remaining != 1) throw ZstdException("FSE 分布不完整")
        return FseTable.build(norm, accuracyLog) to bits.bytesUsed()
    }

    // ------------------------------------------------------------------
    // 比特流
    // ------------------------------------------------------------------

    /** 反向比特流（zstd 的 Huffman / FSE 数据从末尾往前读；末字节的最高置位比特是填充标记）。 */
    private class BitReader(private val buf: ByteArray, private val start: Int, end: Int) {
        private val len = end - start
        var bitsLeft: Long
            private set
        private var container = 0L
        private var containerEnd = Long.MIN_VALUE

        init {
            if (len <= 0) throw ZstdException("比特流为空")
            val last = buf[end - 1].toInt() and 0xFF
            if (last == 0) throw ZstdException("比特流缺少结束标记")
            val hb = 31 - Integer.numberOfLeadingZeros(last)
            bitsLeft = (len - 1) * 8L + hb
        }

        /** 看接下来的 n 比特（n ≤ 32）；越过流头的部分补零。 */
        fun peek(n: Int): Int {
            if (n == 0) return 0
            val lo = bitsLeft - n
            if (bitsLeft > containerEnd || lo < containerEnd - 64) reload()
            val shift = (lo - (containerEnd - 64)).toInt()
            return ((container ushr shift) and ((1L shl n) - 1)).toInt()
        }

        fun skip(n: Int) {
            if (n > bitsLeft) throw ZstdException("比特流越界")
            bitsLeft -= n
        }

        fun read(n: Int): Int {
            val v = peek(n)
            skip(n)
            return v
        }

        private fun reload() {
            containerEnd = ((bitsLeft + 7) / 8) * 8
            val topByte = (containerEnd / 8).toInt()
            var v = 0L
            for (i in 0 until 8) {
                val idx = topByte - 8 + i
                val b = if (idx < 0 || idx >= len) 0 else buf[start + idx].toInt() and 0xFF
                v = v or (b.toLong() shl (8 * i))
            }
            container = v
        }
    }

    /** 正向比特流（FSE 分布描述用），小端逐比特。 */
    private class ForwardBits(private val buf: ByteArray, private val start: Int, private val end: Int) {
        private var bit = 0L

        fun peek(n: Int): Int {
            var v = 0L
            val byteIdx = (bit ushr 3).toInt()
            for (i in 0 until 8) {
                val idx = start + byteIdx + i
                val b = if (idx < end) buf[idx].toInt() and 0xFF else 0
                v = v or (b.toLong() shl (8 * i))
            }
            return ((v ushr (bit and 7).toInt()) and ((1L shl n) - 1)).toInt()
        }

        fun skip(n: Int) {
            bit += n
            if (((bit + 7) ushr 3) > (end - start)) throw ZstdException("FSE 分布描述越界")
        }

        fun read(n: Int): Int {
            val v = peek(n)
            skip(n)
            return v
        }

        fun bytesUsed(): Int = ((bit + 7) ushr 3).toInt()
    }

    // ------------------------------------------------------------------
    // 输入 / 输出
    // ------------------------------------------------------------------

    private class Source(private val input: InputStream) {
        fun readByteOrEnd(): Int = input.read()

        fun readByte(): Int {
            val b = input.read()
            if (b < 0) throw ZstdException("数据不完整")
            return b
        }

        fun readLE(n: Int): Long {
            var v = 0L
            for (i in 0 until n) v = v or (readByte().toLong() shl (8 * i))
            return v
        }

        fun readFully(dst: ByteArray, off: Int, len: Int) {
            var done = 0
            while (done < len) {
                val r = input.read(dst, off + done, len - done)
                if (r < 0) throw ZstdException("数据不完整")
                done += r
            }
        }

        fun skip(n: Long) {
            var left = n
            val buf = ByteArray(8192)
            while (left > 0) {
                val r = input.read(buf, 0, minOf(left, buf.size.toLong()).toInt())
                if (r < 0) throw ZstdException("数据不完整")
                left -= r
            }
        }
    }

    private class Output(private val limit: Long) {
        private val cap: Int = minOf(limit, (Int.MAX_VALUE - 16).toLong()).toInt()
        private var buf = ByteArray(0)
        var size = 0
            private set

        fun array(): ByteArray = buf

        fun hint(expected: Long) {
            if (expected > limit) throw ZstdLimitExceededException(limit)
            if (expected > buf.size) buf = buf.copyOf(expected.toInt())
        }

        private fun ensure(extra: Int) {
            val needed = size.toLong() + extra
            if (needed > limit) throw ZstdLimitExceededException(limit)
            if (needed > buf.size) {
                var n = maxOf(buf.size.toLong() * 2, needed, 64 * 1024L)
                if (n > cap) n = cap.toLong()
                if (n < needed) throw ZstdLimitExceededException(limit)
                buf = buf.copyOf(n.toInt())
            }
        }

        fun write(src: ByteArray, off: Int, len: Int) {
            if (len == 0) return
            ensure(len)
            System.arraycopy(src, off, buf, size, len)
            size += len
        }

        fun fill(b: Byte, len: Int) {
            if (len == 0) return
            ensure(len)
            java.util.Arrays.fill(buf, size, size + len, b)
            size += len
        }

        fun readFrom(src: Source, len: Int) {
            if (len == 0) return
            ensure(len)
            src.readFully(buf, size, len)
            size += len
        }

        fun copyMatch(offset: Int, length: Int, frameStart: Int) {
            if (offset <= 0 || offset > size - frameStart) throw ZstdException("匹配偏移越界")
            if (length == 0) return
            ensure(length)
            val from = size - offset
            if (offset >= length) {
                System.arraycopy(buf, from, buf, size, length)
            } else {
                for (i in 0 until length) buf[size + i] = buf[from + i]
            }
            size += length
        }

        fun toByteArray(): ByteArray = buf.copyOf(size)
    }

    // ------------------------------------------------------------------
    // 常量表（RFC 8878）
    // ------------------------------------------------------------------

    private val LL_BASE = intArrayOf(
        0, 1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12, 13, 14, 15,
        16, 18, 20, 22, 24, 28, 32, 40, 48, 64, 128, 256, 512, 1024, 2048, 4096, 8192, 16384, 32768, 65536,
    )
    private val LL_BITS = intArrayOf(
        0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0,
        1, 1, 1, 1, 2, 2, 3, 3, 4, 6, 7, 8, 9, 10, 11, 12, 13, 14, 15, 16,
    )
    private val ML_BASE = intArrayOf(
        3, 4, 5, 6, 7, 8, 9, 10, 11, 12, 13, 14, 15, 16, 17, 18, 19, 20, 21, 22, 23, 24, 25, 26, 27, 28, 29, 30, 31, 32, 33, 34,
        35, 37, 39, 41, 43, 47, 51, 59, 67, 83, 99, 131, 259, 515, 1027, 2051, 4099, 8195, 16387, 32771, 65539,
    )
    private val ML_BITS = intArrayOf(
        0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0,
        1, 1, 1, 1, 2, 2, 3, 3, 4, 4, 5, 7, 8, 9, 10, 11, 12, 13, 14, 15, 16,
    )
    private val LL_DEFAULT: FseTable = FseTable.build(
        intArrayOf(4, 3, 2, 2, 2, 2, 2, 2, 2, 2, 2, 2, 2, 1, 1, 1, 2, 2, 2, 2, 2, 2, 2, 2, 2, 3, 2, 1, 1, 1, 1, 1, -1, -1, -1, -1),
        6,
    )
    private val ML_DEFAULT: FseTable = FseTable.build(
        intArrayOf(
            1, 4, 3, 2, 2, 2, 2, 2, 2, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1,
            1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, -1, -1, -1, -1, -1, -1, -1,
        ),
        6,
    )
    private val OF_DEFAULT: FseTable = FseTable.build(
        intArrayOf(1, 1, 1, 1, 1, 1, 2, 2, 2, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, -1, -1, -1, -1, -1),
        5,
    )

    private class FrameContext {
        var huffman: HuffmanTable? = null
        var ll: FseTable? = null
        var of: FseTable? = null
        var ml: FseTable? = null
        val rep = longArrayOf(1, 4, 8)
    }

    private fun need(condition: Boolean) {
        if (!condition) throw ZstdException("数据损坏或被截断")
    }

    private fun leInt(buf: ByteArray, off: Int, n: Int): Int = leLong(buf, off, n).toInt()

    private fun leLong(buf: ByteArray, off: Int, n: Int): Long {
        var v = 0L
        for (i in 0 until n) v = v or ((buf[off + i].toLong() and 0xFF) shl (8 * i))
        return v
    }
}

/** XXH64（zstd 内容校验和用；种子 0）。 */
internal object XxHash64 {
    private const val P1 = -7046029288634856825L // 0x9E3779B185EBCA87
    private const val P2 = -4417276706812531889L // 0xC2B2AE3D27D4EB4F
    private const val P3 = 1609587929392839161L // 0x165667B19E3779F9
    private const val P4 = -8796714831421723037L // 0x85EBCA77C2B2AE63
    private const val P5 = 2870177450012600261L // 0x27D4EB2F165667C5

    fun hash(buf: ByteArray, off: Int, len: Int, seed: Long): Long {
        var p = off
        val end = off + len
        var h: Long
        if (len >= 32) {
            var v1 = seed + P1 + P2
            var v2 = seed + P2
            var v3 = seed
            var v4 = seed - P1
            val limit = end - 32
            while (p <= limit) {
                v1 = round(v1, le64(buf, p))
                v2 = round(v2, le64(buf, p + 8))
                v3 = round(v3, le64(buf, p + 16))
                v4 = round(v4, le64(buf, p + 24))
                p += 32
            }
            h = java.lang.Long.rotateLeft(v1, 1) + java.lang.Long.rotateLeft(v2, 7) + java.lang.Long.rotateLeft(v3, 12) + java.lang.Long.rotateLeft(v4, 18)
            h = merge(h, v1)
            h = merge(h, v2)
            h = merge(h, v3)
            h = merge(h, v4)
        } else {
            h = seed + P5
        }
        h += len.toLong()
        while (p + 8 <= end) {
            h = h xor round(0L, le64(buf, p))
            h = java.lang.Long.rotateLeft(h, 27) * P1 + P4
            p += 8
        }
        if (p + 4 <= end) {
            h = h xor ((le32(buf, p) and 0xFFFFFFFFL) * P1)
            h = java.lang.Long.rotateLeft(h, 23) * P2 + P3
            p += 4
        }
        while (p < end) {
            h = h xor ((buf[p].toLong() and 0xFF) * P5)
            h = java.lang.Long.rotateLeft(h, 11) * P1
            p++
        }
        h = h xor (h ushr 33)
        h *= P2
        h = h xor (h ushr 29)
        h *= P3
        h = h xor (h ushr 32)
        return h
    }

    private fun round(acc: Long, input: Long): Long = java.lang.Long.rotateLeft(acc + input * P2, 31) * P1

    private fun merge(acc: Long, v: Long): Long = (acc xor round(0L, v)) * P1 + P4

    private fun le64(b: ByteArray, p: Int): Long {
        var v = 0L
        for (i in 0 until 8) v = v or ((b[p + i].toLong() and 0xFF) shl (8 * i))
        return v
    }

    private fun le32(b: ByteArray, p: Int): Long {
        var v = 0L
        for (i in 0 until 4) v = v or ((b[p + i].toLong() and 0xFF) shl (8 * i))
        return v
    }
}
