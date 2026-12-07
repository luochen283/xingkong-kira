package dev.planetarium.sky.plugin.vocab.compat

import java.io.ByteArrayOutputStream

/**
 * 纯 Kotlin 的 SQLite 文件生成器（只写、一次成型）：给定若干表的建表语句与行，输出一个合法的 SQLite 3 数据库文件。
 * 用途：导出 Anki `.apkg`（旧版格式里的 `collection.anki21` / `collection.anki2`）。插件禁止第三方依赖，也拿不到宿主的
 * SQLCipher 文件，所以按文件格式（https://www.sqlite.org/fileformat2.html）直接构造页面。
 *
 * 支持：rowid 表（含 `INTEGER PRIMARY KEY` 别名列）、任意行数（多级表 B 树）、大记录（溢出页）、NULL / 整数 / 浮点 / 文本 / 二进制。
 * 不支持：索引、`WITHOUT ROWID`、自由页、修改已有文件（Anki 导入只做读取；缺索引只影响查询速度，不影响正确性）。
 * 生成的文件可被 [SqliteReader] 读回，并通过 sqlite 的 `PRAGMA integrity_check`（见 verification 测试）。
 */
class SqliteWriter(private val pageSize: Int = DEFAULT_PAGE_SIZE) {

    /**
     * 一张表：名字、建表 SQL（原样写进 sqlite_master）、rowid 别名列下标（`INTEGER PRIMARY KEY` 列；null = 自动 1..n）、行。
     * 别名列的值就是 rowid，记录里按 SQLite 规则存 NULL。
     */
    class TableSpec(
        val name: String,
        val createSql: String,
        val rowidColumn: Int?,
        val rows: List<List<Any?>>,
    )

    init {
        require(pageSize in 512..65536 && (pageSize and (pageSize - 1)) == 0) { "页大小必须是 512..65536 的 2 的幂：$pageSize" }
    }

    private val usable = pageSize // 不保留尾部字节
    private val maxLocal = usable - 35
    private val minLocal = ((usable - 12) * 32 / 255) - 23

    private class Cell(val rowid: Long, val payload: ByteArray)

    private class Child(val page: Int, val maxKey: Long)

    private val pages = ArrayList<ByteArray?>()

    /** 生成整个文件。表按给定顺序写进 sqlite_master。 */
    fun build(tables: List<TableSpec>): ByteArray {
        pages.clear()
        pages += null // 第 1 页：sqlite_master，最后填
        val master = ArrayList<List<Any?>>()
        for (t in tables) {
            val root = buildTable(t)
            master += listOf("table", t.name, t.name, root.toLong(), t.createSql)
        }
        val masterCells = master.mapIndexed { i, row -> Cell((i + 1).toLong(), record(row)) }
        val encoded = masterCells.map { encodeLeafCell(it) }
        val headerSpace = FILE_HEADER_SIZE + LEAF_HEADER
        require(headerSpace + encoded.sumOf { 2 + it.size } <= usable) { "sqlite_master 放不进第 1 页（表太多或建表语句太长）" }
        pages[0] = leafPage(encoded, FILE_HEADER_SIZE)
        writeFileHeader(pages[0]!!, pages.size)
        val out = ByteArrayOutputStream(pages.size * pageSize)
        for (p in pages) out.write(p ?: error("页未填充"))
        return out.toByteArray()
    }

    // ------------------------------------------------------------------
    // 表 B 树
    // ------------------------------------------------------------------

    private fun buildTable(t: TableSpec): Int {
        val cells = ArrayList<Cell>(t.rows.size)
        var auto = 0L
        for (row in t.rows) {
            val rowid: Long
            val values: List<Any?>
            if (t.rowidColumn != null) {
                val raw = row.getOrNull(t.rowidColumn) ?: throw IllegalArgumentException("表 ${t.name} 的 rowid 列不能为空")
                rowid = (raw as? Number)?.toLong() ?: throw IllegalArgumentException("表 ${t.name} 的 rowid 列必须是整数：$raw")
                values = row.mapIndexed { i, v -> if (i == t.rowidColumn) null else v }
            } else {
                rowid = ++auto
                values = row
            }
            cells += Cell(rowid, record(values))
        }
        cells.sortBy { it.rowid }
        for (i in 1 until cells.size) require(cells[i].rowid != cells[i - 1].rowid) { "表 ${t.name} 的 rowid 重复：${cells[i].rowid}" }
        // 叶子
        var level = ArrayList<Child>()
        var current = ArrayList<ByteArray>()
        var used = LEAF_HEADER
        var lastKey = 0L
        fun flushLeaf() {
            val page = allocate(leafPage(current, 0))
            level += Child(page, lastKey)
            current = ArrayList()
            used = LEAF_HEADER
        }
        for (c in cells) {
            val enc = encodeLeafCell(c)
            if (current.isNotEmpty() && used + 2 + enc.size > usable) flushLeaf()
            current += enc
            used += 2 + enc.size
            lastKey = c.rowid
        }
        flushLeaf() // 空表也要有一个空叶子作为根
        // 内部节点，自底向上
        while (level.size > 1) {
            val parents = ArrayList<Child>()
            var children = ArrayList<Child>()
            var size = INTERIOR_HEADER
            fun flushInterior() {
                parents += Child(allocate(interiorPage(children)), children.last().maxKey)
                children = ArrayList()
                size = INTERIOR_HEADER
            }
            for (ch in level) {
                val cellSize = 4 + varintLength(ch.maxKey)
                // 至少放两个孩子（最后一个孩子走右指针，不占单元格空间）
                if (children.size >= 2 && size + 2 + cellSize > usable) flushInterior()
                children += ch
                size += 2 + cellSize
            }
            flushInterior()
            level = parents
        }
        return level.single().page
    }

    private fun allocate(page: ByteArray): Int {
        pages += page
        return pages.size
    }

    /** 叶子单元格：varint(负载长) varint(rowid) 本地负载 [首个溢出页号]。溢出页在此分配。 */
    private fun encodeLeafCell(cell: Cell): ByteArray {
        val p = cell.payload.size
        val local = if (p <= maxLocal) {
            p
        } else {
            val k = minLocal + (p - minLocal) % (usable - 4)
            if (k <= maxLocal) k else minLocal
        }
        val out = ByteArrayOutputStream(local + 18)
        putVarint(out, p.toLong())
        putVarint(out, cell.rowid)
        out.write(cell.payload, 0, local)
        if (local < p) {
            val first = writeOverflow(cell.payload, local)
            out.write(first ushr 24)
            out.write(first ushr 16)
            out.write(first ushr 8)
            out.write(first)
        }
        return out.toByteArray()
    }

    /** 溢出链：每页 4 字节下一页号 + 数据；返回首页号。 */
    private fun writeOverflow(payload: ByteArray, from: Int): Int {
        val chunk = usable - 4
        var offset = from
        val chain = ArrayList<ByteArray>()
        while (offset < payload.size) {
            val n = minOf(chunk, payload.size - offset)
            val page = ByteArray(pageSize)
            System.arraycopy(payload, offset, page, 4, n)
            chain += page
            offset += n
        }
        val numbers = chain.map { allocate(it) }
        for (i in 0 until chain.size - 1) putInt(chain[i], 0, numbers[i + 1])
        return numbers.first()
    }

    private fun leafPage(cells: List<ByteArray>, headerOffset: Int): ByteArray {
        val page = ByteArray(pageSize)
        page[headerOffset] = 0x0D
        putShort(page, headerOffset + 3, cells.size)
        var contentStart = pageSize
        for ((i, cell) in cells.withIndex()) {
            contentStart -= cell.size
            System.arraycopy(cell, 0, page, contentStart, cell.size)
            putShort(page, headerOffset + LEAF_HEADER + 2 * i, contentStart)
        }
        putShort(page, headerOffset + 5, if (contentStart == 65536) 0 else contentStart)
        return page
    }

    /** 内部页：前 n−1 个孩子是单元格（左孩子页号 + 其最大 rowid），最后一个孩子是右指针。 */
    private fun interiorPage(children: List<Child>): ByteArray {
        require(children.size >= 2)
        val page = ByteArray(pageSize)
        page[0] = 0x05
        val cellCount = children.size - 1
        putShort(page, 3, cellCount)
        putInt(page, 8, children.last().page)
        var contentStart = pageSize
        for (i in 0 until cellCount) {
            val ch = children[i]
            val out = ByteArrayOutputStream(13)
            out.write(ch.page ushr 24)
            out.write(ch.page ushr 16)
            out.write(ch.page ushr 8)
            out.write(ch.page)
            putVarint(out, ch.maxKey)
            val cell = out.toByteArray()
            contentStart -= cell.size
            System.arraycopy(cell, 0, page, contentStart, cell.size)
            putShort(page, INTERIOR_HEADER + 2 * i, contentStart)
        }
        putShort(page, 5, if (contentStart == 65536) 0 else contentStart)
        return page
    }

    private fun writeFileHeader(page1: ByteArray, pageCount: Int) {
        val magic = "SQLite format 3".toByteArray(Charsets.US_ASCII)
        System.arraycopy(magic, 0, page1, 0, magic.size)
        page1[15] = 0
        putShort(page1, 16, if (pageSize == 65536) 1 else pageSize)
        page1[18] = 1 // 写格式（legacy）
        page1[19] = 1 // 读格式
        page1[20] = 0 // 每页保留字节
        page1[21] = 64
        page1[22] = 32
        page1[23] = 32
        putInt(page1, 24, 1) // 文件变更计数
        putInt(page1, 28, pageCount)
        putInt(page1, 32, 0) // 自由页链首
        putInt(page1, 36, 0) // 自由页数
        putInt(page1, 40, 1) // 模式 cookie
        putInt(page1, 44, 4) // 模式格式号（4：允许 DESC 索引与 0/1 的紧凑序列类型）
        putInt(page1, 48, 0)
        putInt(page1, 52, 0)
        putInt(page1, 56, 1) // UTF-8
        putInt(page1, 60, 0) // user_version
        putInt(page1, 64, 0)
        putInt(page1, 68, 0) // application_id
        putInt(page1, 92, 1) // version-valid-for = 变更计数
        putInt(page1, 96, SQLITE_VERSION_NUMBER)
    }

    // ------------------------------------------------------------------
    // 记录格式
    // ------------------------------------------------------------------

    companion object {
        const val DEFAULT_PAGE_SIZE = 4096
        private const val FILE_HEADER_SIZE = 100
        private const val LEAF_HEADER = 8
        private const val INTERIOR_HEADER = 12
        private const val SQLITE_VERSION_NUMBER = 3047002

        /** 一条记录：头（总长 varint + 每列序列类型 varint）+ 列体。 */
        fun record(values: List<Any?>): ByteArray {
            val types = LongArray(values.size)
            val bodies = arrayOfNulls<ByteArray>(values.size)
            for ((i, v) in values.withIndex()) {
                when (v) {
                    null -> types[i] = 0
                    is Boolean -> encodeInt(if (v) 1L else 0L, i, types, bodies)
                    is Int, is Long, is Short, is Byte -> encodeInt((v as Number).toLong(), i, types, bodies)
                    is Float -> encodeDouble(v.toDouble(), i, types, bodies)
                    is Double -> encodeDouble(v, i, types, bodies)
                    is ByteArray -> {
                        types[i] = 12L + 2L * v.size
                        bodies[i] = v
                    }
                    else -> {
                        val bytes = v.toString().toByteArray(Charsets.UTF_8)
                        types[i] = 13L + 2L * bytes.size
                        bodies[i] = bytes
                    }
                }
            }
            val typeBytes = ByteArrayOutputStream(values.size * 2)
            for (t in types) putVarint(typeBytes, t)
            var headerLen = typeBytes.size() + 1
            if (varintLength(headerLen.toLong()) > 1) headerLen = typeBytes.size() + varintLength(headerLen.toLong())
            val out = ByteArrayOutputStream(headerLen + bodies.sumOf { it?.size ?: 0 })
            putVarint(out, headerLen.toLong())
            out.write(typeBytes.toByteArray())
            for (b in bodies) if (b != null) out.write(b)
            return out.toByteArray()
        }

        private fun encodeInt(v: Long, i: Int, types: LongArray, bodies: Array<ByteArray?>) {
            when {
                v == 0L -> types[i] = 8
                v == 1L -> types[i] = 9
                v in -128L..127L -> { types[i] = 1; bodies[i] = bigEndian(v, 1) }
                v in -32768L..32767L -> { types[i] = 2; bodies[i] = bigEndian(v, 2) }
                v in -8388608L..8388607L -> { types[i] = 3; bodies[i] = bigEndian(v, 3) }
                v in Int.MIN_VALUE.toLong()..Int.MAX_VALUE.toLong() -> { types[i] = 4; bodies[i] = bigEndian(v, 4) }
                v in -140737488355328L..140737488355327L -> { types[i] = 5; bodies[i] = bigEndian(v, 6) }
                else -> { types[i] = 6; bodies[i] = bigEndian(v, 8) }
            }
        }

        private fun encodeDouble(v: Double, i: Int, types: LongArray, bodies: Array<ByteArray?>) {
            types[i] = 7
            bodies[i] = bigEndian(v.toRawBits(), 8)
        }

        private fun bigEndian(v: Long, bytes: Int): ByteArray {
            val out = ByteArray(bytes)
            for (i in 0 until bytes) out[i] = (v ushr (8 * (bytes - 1 - i))).toByte()
            return out
        }

        /** SQLite 变长整数（大端 7 位组，最长 9 字节，第 9 字节用满 8 位）。 */
        fun putVarint(out: ByteArrayOutputStream, value: Long) {
            var v = value
            if (v in 0L..0x7fL) {
                out.write(v.toInt())
                return
            }
            if (v in 0L..0x3fffL) {
                out.write(((v ushr 7) or 0x80).toInt())
                out.write((v and 0x7f).toInt())
                return
            }
            if ((v and (0xffL shl 56)) != 0L) {
                val buf = ByteArray(9)
                buf[8] = (v and 0xff).toByte()
                v = v ushr 8
                for (i in 7 downTo 0) {
                    buf[i] = ((v and 0x7f) or 0x80).toByte()
                    v = v ushr 7
                }
                out.write(buf, 0, 9)
                return
            }
            val buf = ByteArray(9)
            var n = 0
            do {
                buf[n++] = ((v and 0x7f) or 0x80).toByte()
                v = v ushr 7
            } while (v != 0L)
            buf[0] = (buf[0].toInt() and 0x7f).toByte()
            for (i in 0 until n / 2) {
                val t = buf[i]
                buf[i] = buf[n - 1 - i]
                buf[n - 1 - i] = t
            }
            out.write(buf, 0, n)
        }

        fun varintLength(value: Long): Int {
            if ((value and (0xffL shl 56)) != 0L) return 9
            var v = value
            var n = 0
            do {
                n++
                v = v ushr 7
            } while (v != 0L)
            return n
        }

        private fun putShort(page: ByteArray, offset: Int, value: Int) {
            page[offset] = (value ushr 8).toByte()
            page[offset + 1] = value.toByte()
        }

        private fun putInt(page: ByteArray, offset: Int, value: Int) {
            page[offset] = (value ushr 24).toByte()
            page[offset + 1] = (value ushr 16).toByte()
            page[offset + 2] = (value ushr 8).toByte()
            page[offset + 3] = value.toByte()
        }
    }
}
