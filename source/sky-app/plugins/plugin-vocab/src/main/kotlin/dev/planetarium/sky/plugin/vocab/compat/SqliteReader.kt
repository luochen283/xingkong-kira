package dev.planetarium.sky.plugin.vocab.compat

import java.nio.charset.Charset

/**
 * 只读的 SQLite 文件格式解析器（纯 Kotlin，无 JDBC、无 Android），用来读取 Anki `.apkg` 里的
 * `collection.anki2` / `collection.anki21`（插件不能用 `java.io.File`，也拿不到 SQLite 驱动，只能自己解析字节）。
 *
 * 支持：表 B 树（叶页 / 内部页）、`WITHOUT ROWID` 表（索引 B 树，主键列在记录最前）、溢出页链、
 * 记录格式的全部序列类型、`INTEGER PRIMARY KEY` 的 rowid 别名、UTF-8 / UTF-16LE / UTF-16BE 文本、页大小 512–65536。
 * 不支持（Anki 用不到）：WAL / 日志回放、二级索引、加密。整个文件常驻内存，大小由调用方限制。
 *
 * 格式依据：https://www.sqlite.org/fileformat2.html
 */
class SqliteReader private constructor(private val data: ByteArray) {

    class Table internal constructor(
        val name: String,
        val rootPage: Int,
        val columns: List<String>,
        /** `INTEGER PRIMARY KEY` 列的下标（记录里存 NULL，值即 rowid）；没有则为 -1。 */
        val rowidAlias: Int,
        val sql: String,
        val withoutRowid: Boolean = false,
        /** WITHOUT ROWID 表：记录中第 i 个值对应的声明列下标（主键列在前，其余按声明顺序）。 */
        internal val recordOrder: IntArray? = null,
    )

    class Row internal constructor(private val table: Table, val rowid: Long, val values: List<Any?>) {
        operator fun get(column: String): Any? {
            val i = table.columns.indexOf(column)
            return if (i < 0) null else values.getOrNull(i)
        }

        fun long(column: String): Long? = when (val v = get(column)) {
            is Long -> v
            is Double -> v.toLong()
            is String -> v.trim().toLongOrNull()
            else -> null
        }

        fun int(column: String): Int? = long(column)?.toInt()

        fun double(column: String): Double? = when (val v = get(column)) {
            is Double -> v
            is Long -> v.toDouble()
            is String -> v.trim().toDoubleOrNull()
            else -> null
        }

        fun text(column: String): String? = when (val v = get(column)) {
            null -> null
            is String -> v
            is ByteArray -> String(v, Charsets.UTF_8)
            else -> v.toString()
        }

        fun blob(column: String): ByteArray? = get(column) as? ByteArray
    }

    val pageSize: Int
    val encodingName: String
    private val usableSize: Int
    private val charset: Charset
    private val maxLocalTable: Int
    private val maxLocalIndex: Int
    private val minLocal: Int
    private val pageCount: Int

    /** 所有普通表（不含索引 / 视图 / 虚拟表），按 sqlite_master 顺序。 */
    val tables: Map<String, Table>

    init {
        require(data.size >= 100 && isSqlite(data)) { "不是 SQLite 数据库文件" }
        val rawPageSize = u16(16)
        pageSize = if (rawPageSize == 1) 65536 else rawPageSize
        require(pageSize in 512..65536 && (pageSize and (pageSize - 1)) == 0) { "SQLite 页大小非法：$pageSize" }
        val reserved = data[20].toInt() and 0xFF
        usableSize = pageSize - reserved
        require(usableSize >= 480) { "SQLite 可用页大小非法：$usableSize" }
        val enc = u32(56)
        charset = when (enc) {
            2L -> Charsets.UTF_16LE
            3L -> Charsets.UTF_16BE
            else -> Charsets.UTF_8
        }
        encodingName = charset.name()
        maxLocalTable = usableSize - 35
        maxLocalIndex = ((usableSize - 12) * 64 / 255) - 23
        minLocal = ((usableSize - 12) * 32 / 255) - 23
        pageCount = data.size / pageSize
        require(pageCount >= 1) { "SQLite 文件不完整" }
        tables = readSchema()
    }

    fun table(name: String): Table = tables[name] ?: throw IllegalArgumentException("SQLite 里没有表 $name")

    fun hasTable(name: String): Boolean = tables.containsKey(name)

    /** 按 rowid 升序遍历一张表的所有行（惰性）。 */
    fun rows(tableName: String): Sequence<Row> {
        val table = table(tableName)
        return sequence { walk(table.rootPage, table, 0) }
    }

    fun count(tableName: String): Int = rows(tableName).count()

    // ------------------------------------------------------------------
    // B 树遍历
    // ------------------------------------------------------------------

    private suspend fun SequenceScope<Row>.walk(page: Int, table: Table, depth: Int) {
        require(depth < 64) { "SQLite B 树深度异常（页 $page）" }
        val base = pageOffset(page)
        val header = if (page == 1) base + 100 else base
        val type = byteAt(header)
        val cellCount = u16(header + 3)
        when (type) {
            0x0D -> {
                val pointers = header + 8
                for (i in 0 until cellCount) {
                    val cell = base + u16(pointers + i * 2)
                    yield(readLeafCell(cell, table))
                }
            }
            0x05 -> {
                val pointers = header + 12
                for (i in 0 until cellCount) {
                    val cell = base + u16(pointers + i * 2)
                    walk(u32(cell).toInt(), table, depth + 1)
                }
                walk(u32(header + 8).toInt(), table, depth + 1)
            }
            // WITHOUT ROWID 表存成索引 B 树：叶页只有记录；内部页每个单元 = 左子页 + 记录，最后是右子页
            0x0A -> {
                val pointers = header + 8
                for (i in 0 until cellCount) {
                    val cell = base + u16(pointers + i * 2)
                    yield(readIndexCell(cell, table))
                }
            }
            0x02 -> {
                val pointers = header + 12
                for (i in 0 until cellCount) {
                    val cell = base + u16(pointers + i * 2)
                    walk(u32(cell).toInt(), table, depth + 1)
                    yield(readIndexCell(cell + 4, table))
                }
                walk(u32(header + 8).toInt(), table, depth + 1)
            }
            else -> throw IllegalArgumentException("SQLite 页类型不支持：0x${type.toString(16)}（页 $page，表 ${table.name}）")
        }
    }

    private fun readLeafCell(cellOffset: Int, table: Table): Row {
        var pos = cellOffset
        val payloadSize = varint(pos)
        pos += lastVarintLength
        val rowid = varint(pos)
        pos += lastVarintLength
        require(payloadSize in 0..MAX_PAYLOAD_BYTES) { "SQLite 记录长度非法：$payloadSize" }
        val payload = readPayload(pos, payloadSize.toInt(), maxLocalTable)
        val raw = decodeRecord(payload)
        val values = ArrayList<Any?>(table.columns.size)
        for (i in table.columns.indices) {
            val v = raw.getOrNull(i)
            values += if (i == table.rowidAlias && v == null) rowid else v
        }
        return Row(table, rowid, values)
    }

    private fun readIndexCell(cellOffset: Int, table: Table): Row {
        val payloadSize = varint(cellOffset)
        val pos = cellOffset + lastVarintLength
        require(payloadSize in 0..MAX_PAYLOAD_BYTES) { "SQLite 记录长度非法：$payloadSize" }
        val payload = readPayload(pos, payloadSize.toInt(), maxLocalIndex)
        val raw = decodeRecord(payload)
        val values = arrayOfNulls<Any?>(table.columns.size)
        val order = table.recordOrder
        if (order != null) {
            for (i in order.indices) if (i < raw.size) values[order[i]] = raw[i]
        } else {
            for (i in table.columns.indices) values[i] = raw.getOrNull(i)
        }
        return Row(table, -1L, values.asList())
    }

    /** 单元的本地负载 + 溢出页链（fileformat2 §1.6 的 X / M / K 公式；表叶页与索引页的 X 不同）。 */
    private fun readPayload(start: Int, payloadSize: Int, maxLocal: Int): ByteArray {
        if (payloadSize <= maxLocal) {
            checkRange(start, payloadSize)
            return data.copyOfRange(start, start + payloadSize)
        }
        val k = minLocal + (payloadSize - minLocal) % (usableSize - 4)
        val local = if (k <= maxLocal) k else minLocal
        checkRange(start, local + 4)
        val out = ByteArray(payloadSize)
        System.arraycopy(data, start, out, 0, local)
        var filled = local
        var next = u32(start + local).toInt()
        var hops = 0
        while (filled < payloadSize) {
            require(next != 0 && hops++ <= pageCount) { "SQLite 溢出页链损坏" }
            val off = pageOffset(next)
            val chunk = minOf(usableSize - 4, payloadSize - filled)
            System.arraycopy(data, off + 4, out, filled, chunk)
            filled += chunk
            next = u32(off).toInt()
        }
        return out
    }

    // ------------------------------------------------------------------
    // 记录格式
    // ------------------------------------------------------------------

    private fun decodeRecord(p: ByteArray): List<Any?> {
        val headerSize = varintOf(p, 0)
        var pos = lastVarintLength
        require(headerSize in 1..p.size.toLong()) { "SQLite 记录头非法" }
        val types = ArrayList<Long>()
        while (pos < headerSize) {
            types += varintOf(p, pos)
            pos += lastVarintLength
        }
        var body = headerSize.toInt()
        val values = ArrayList<Any?>(types.size)
        for (t in types) {
            when {
                t == 0L -> values += null
                t == 1L -> { values += signed(p, body, 1); body += 1 }
                t == 2L -> { values += signed(p, body, 2); body += 2 }
                t == 3L -> { values += signed(p, body, 3); body += 3 }
                t == 4L -> { values += signed(p, body, 4); body += 4 }
                t == 5L -> { values += signed(p, body, 6); body += 6 }
                t == 6L -> { values += signed(p, body, 8); body += 8 }
                t == 7L -> { values += Double.fromBits(signed(p, body, 8)); body += 8 }
                t == 8L -> values += 0L
                t == 9L -> values += 1L
                t == 10L || t == 11L -> throw IllegalArgumentException("SQLite 记录使用了保留的序列类型 $t")
                t % 2L == 0L -> {
                    val len = ((t - 12L) / 2L).toInt()
                    require(len >= 0 && body + len <= p.size) { "SQLite BLOB 越界" }
                    values += p.copyOfRange(body, body + len)
                    body += len
                }
                else -> {
                    val len = ((t - 13L) / 2L).toInt()
                    require(len >= 0 && body + len <= p.size) { "SQLite 文本越界" }
                    values += String(p, body, len, charset)
                    body += len
                }
            }
        }
        return values
    }

    private fun signed(p: ByteArray, pos: Int, bytes: Int): Long {
        require(pos + bytes <= p.size) { "SQLite 整数越界" }
        var v = 0L
        for (i in 0 until bytes) v = (v shl 8) or (p[pos + i].toLong() and 0xFFL)
        val shift = 64 - bytes * 8
        return (v shl shift) shr shift
    }

    // ------------------------------------------------------------------
    // 模式（sqlite_master）
    // ------------------------------------------------------------------

    private fun readSchema(): Map<String, Table> {
        val master = Table("sqlite_master", 1, listOf("type", "name", "tbl_name", "rootpage", "sql"), -1, "")
        val out = LinkedHashMap<String, Table>()
        for (row in sequence { walk(1, master, 0) }) {
            if (row.text("type") != "table") continue
            val name = row.text("name") ?: continue
            val root = row.long("rootpage")?.toInt() ?: continue
            val sql = row.text("sql") ?: continue
            if (root <= 0 || name.startsWith("sqlite_")) continue
            val def = parseTableDef(sql)
            if (def.columns.isEmpty()) continue
            out[name] = Table(
                name = name,
                rootPage = root,
                columns = def.columns,
                rowidAlias = def.rowidAlias,
                sql = sql,
                withoutRowid = def.withoutRowid,
                recordOrder = if (def.withoutRowid) def.recordOrder else null,
            )
        }
        return out
    }

    // ------------------------------------------------------------------
    // 底层读取
    // ------------------------------------------------------------------

    private var lastVarintLength = 0

    private fun varint(pos: Int): Long {
        checkRange(pos, 1)
        return varintOf(data, pos)
    }

    private fun varintOf(p: ByteArray, start: Int): Long {
        var v = 0L
        var i = 0
        while (i < 8) {
            require(start + i < p.size) { "SQLite 变长整数越界" }
            val b = p[start + i].toInt() and 0xFF
            v = (v shl 7) or (b and 0x7F).toLong()
            i++
            if (b and 0x80 == 0) {
                lastVarintLength = i
                return v
            }
        }
        require(start + 8 < p.size) { "SQLite 变长整数越界" }
        v = (v shl 8) or (p[start + 8].toLong() and 0xFFL)
        lastVarintLength = 9
        return v
    }

    private fun pageOffset(page: Int): Int {
        require(page in 1..pageCount) { "SQLite 页号越界：$page / $pageCount" }
        return (page - 1) * pageSize
    }

    private fun checkRange(start: Int, length: Int) {
        require(start >= 0 && length >= 0 && start.toLong() + length <= data.size) { "SQLite 文件截断或损坏" }
    }

    private fun byteAt(pos: Int): Int {
        checkRange(pos, 1)
        return data[pos].toInt() and 0xFF
    }

    private fun u16(pos: Int): Int {
        checkRange(pos, 2)
        return ((data[pos].toInt() and 0xFF) shl 8) or (data[pos + 1].toInt() and 0xFF)
    }

    private fun u32(pos: Int): Long {
        checkRange(pos, 4)
        return ((data[pos].toLong() and 0xFFL) shl 24) or ((data[pos + 1].toLong() and 0xFFL) shl 16) or
            ((data[pos + 2].toLong() and 0xFFL) shl 8) or (data[pos + 3].toLong() and 0xFFL)
    }

    companion object {
        private const val MAX_PAYLOAD_BYTES = 1_000_000_000L
        private const val MAGIC = "SQLite format 3"

        fun open(bytes: ByteArray): SqliteReader = SqliteReader(bytes)

        fun isSqlite(bytes: ByteArray): Boolean {
            if (bytes.size < 16) return false
            for (i in MAGIC.indices) if (bytes[i] != MAGIC[i].code.toByte()) return false
            return bytes[15] == 0.toByte()
        }

        private val TABLE_CONSTRAINT_PREFIXES = listOf("CONSTRAINT", "PRIMARY", "UNIQUE", "CHECK", "FOREIGN")
        private val COLUMN_PRIMARY_KEY = Regex("""\bPRIMARY\s+KEY\b""", RegexOption.IGNORE_CASE)
        private val TABLE_PRIMARY_KEY = Regex("""\bPRIMARY\s+KEY\s*\(([^)]*)\)""", RegexOption.IGNORE_CASE)

        internal class TableDef(
            val columns: List<String>,
            val rowidAlias: Int,
            val withoutRowid: Boolean,
            /** WITHOUT ROWID 表的记录顺序：主键列（按主键声明顺序）在前，其余列按声明顺序。 */
            val recordOrder: IntArray,
        )

        /** 兼容旧调用：列名与 rowid 别名标记。 */
        internal fun parseColumns(sql: String): List<Pair<String, Boolean>> {
            val def = parseTableDef(sql)
            return def.columns.mapIndexed { i, name -> name to (i == def.rowidAlias) }
        }

        /** 从 `CREATE TABLE` 语句里取列名、rowid 别名、WITHOUT ROWID 与主键顺序（够用即可：Anki 的建表语句都很规整）。 */
        internal fun parseTableDef(sql: String): TableDef {
            val open = sql.indexOf('(')
            val close = sql.lastIndexOf(')')
            if (open < 0 || close <= open) return TableDef(emptyList(), -1, false, IntArray(0))
            val body = sql.substring(open + 1, close)
            val parts = splitTopLevel(body)
            val withoutRowid = sql.substring(close + 1).contains("WITHOUT ROWID", ignoreCase = true)
            val columns = ArrayList<String>()
            val integerTyped = ArrayList<Boolean>()
            var alias = -1
            val pk = ArrayList<String>()
            var tablePk: List<String> = emptyList()
            for (raw in parts) {
                val part = raw.trim()
                if (part.isEmpty()) continue
                val upper = part.uppercase()
                if (TABLE_CONSTRAINT_PREFIXES.any { upper.startsWith(it) }) {
                    TABLE_PRIMARY_KEY.find(part)?.let { m ->
                        val names = splitTopLevel(m.groupValues[1]).mapNotNull { firstIdentifier(it.trim()) }
                        if (pk.isEmpty()) pk += names
                        if (tablePk.isEmpty()) tablePk = names
                    }
                    continue
                }
                val (name, remainder) = splitIdentifier(part) ?: continue
                columns += name
                // rowid 别名：声明类型恰为 INTEGER（大小写不限，可夹 NOT NULL 等约束）且为 PRIMARY KEY（非 DESC）
                val typeToken = remainder.trim().split(WHITESPACE).firstOrNull().orEmpty()
                val isInteger = typeToken.equals("INTEGER", ignoreCase = true)
                integerTyped += isInteger
                if (COLUMN_PRIMARY_KEY.containsMatchIn(part) && pk.isEmpty()) pk += name
                if (!withoutRowid && alias < 0 && isInteger && COLUMN_PRIMARY_KEY.containsMatchIn(part) && !PRIMARY_KEY_DESC.containsMatchIn(part)) alias = columns.size - 1
            }
            if (alias < 0 && !withoutRowid && tablePk.size == 1) {
                val i = columns.indexOfFirst { it.equals(tablePk[0], ignoreCase = true) }
                if (i >= 0 && integerTyped[i]) alias = i
            }
            val pkIndices = pk.mapNotNull { n -> columns.indexOfFirst { it.equals(n, ignoreCase = true) }.takeIf { it >= 0 } }.distinct()
            val order = (pkIndices + columns.indices.filter { it !in pkIndices }).toIntArray()
            return TableDef(columns, alias, withoutRowid, order)
        }

        private val WHITESPACE = Regex("\\s+")
        private val PRIMARY_KEY_DESC = Regex("""\bPRIMARY\s+KEY\s+DESC\b""", RegexOption.IGNORE_CASE)

        private fun splitTopLevel(body: String): List<String> {
            val parts = ArrayList<String>()
            val sb = StringBuilder()
            var depth = 0
            var quote: Char? = null
            for (c in body) {
                when {
                    quote != null -> {
                        sb.append(c)
                        if (c == quote) quote = null
                    }
                    c == '\'' || c == '"' || c == '`' -> { quote = c; sb.append(c) }
                    c == '[' -> { quote = ']'; sb.append(c) }
                    c == '(' -> { depth++; sb.append(c) }
                    c == ')' -> { depth--; sb.append(c) }
                    c == ',' && depth == 0 -> { parts += sb.toString(); sb.setLength(0) }
                    else -> sb.append(c)
                }
            }
            if (sb.isNotBlank()) parts += sb.toString()
            return parts
        }

        private fun firstIdentifier(part: String): String? = splitIdentifier(part)?.first

        /** 列定义开头的标识符（支持 "x" / 'x' / `x` / [x] 引号）与其后的剩余文本。 */
        private fun splitIdentifier(part: String): Pair<String, String>? {
            val s = part.trimStart()
            if (s.isEmpty()) return null
            val first = s[0]
            val closing = when (first) {
                '"' -> '"'
                '\'' -> '\''
                '`' -> '`'
                '[' -> ']'
                else -> null
            }
            if (closing != null) {
                val end = s.indexOf(closing, 1)
                return if (end > 1) s.substring(1, end) to s.substring(end + 1) else null
            }
            val end = s.indexOfFirst { it.isWhitespace() || it == '(' }
            return if (end < 0) s to "" else s.substring(0, end) to s.substring(end)
        }
    }
}
