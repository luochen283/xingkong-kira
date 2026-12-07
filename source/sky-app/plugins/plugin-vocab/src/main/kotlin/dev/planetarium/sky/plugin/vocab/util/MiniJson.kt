package dev.planetarium.sky.plugin.vocab.util

/**
 * 极简 JSON 编解码（插件不能引入 kotlinx-serialization-json，`org.json` 在 JVM 单测里不可用）。
 *
 * 值模型直接用 Kotlin 类型：`Map<String, Any?>`（保持插入顺序）、`List<Any?>`、`String`、`Long`、`Double`、`Boolean`、`null`。
 * 整数字面量解析为 Long，含小数点或指数的解析为 Double。
 */
object MiniJson {

    fun encode(value: Any?): String = StringBuilder().also { write(it, value) }.toString()

    fun parse(text: String): Any? {
        val parser = Parser(text)
        val value = parser.readValue()
        parser.skipWhitespace()
        require(parser.pos == text.length) { "JSON 末尾有多余内容（位置 ${parser.pos}）" }
        return value
    }

    private fun write(sb: StringBuilder, value: Any?) {
        when (value) {
            null -> sb.append("null")
            is String -> writeString(sb, value)
            is Boolean -> sb.append(value)
            is Int, is Long, is Short, is Byte -> sb.append(value.toString())
            is Double -> {
                require(value.isFinite()) { "JSON 不支持 NaN / Infinity" }
                sb.append(value.toString())
            }
            is Float -> write(sb, value.toDouble())
            is Enum<*> -> writeString(sb, value.name)
            is Map<*, *> -> {
                sb.append('{')
                var first = true
                for ((k, v) in value) {
                    if (!first) sb.append(',')
                    first = false
                    writeString(sb, k.toString())
                    sb.append(':')
                    write(sb, v)
                }
                sb.append('}')
            }
            is Iterable<*> -> {
                sb.append('[')
                var first = true
                for (v in value) {
                    if (!first) sb.append(',')
                    first = false
                    write(sb, v)
                }
                sb.append(']')
            }
            is Array<*> -> write(sb, value.asList())
            is LongArray -> write(sb, value.asList())
            is IntArray -> write(sb, value.asList())
            is DoubleArray -> write(sb, value.asList())
            else -> writeString(sb, value.toString())
        }
    }

    private fun writeString(sb: StringBuilder, s: String) {
        sb.append('"')
        for (c in s) {
            when (c) {
                '"' -> sb.append("\\\"")
                '\\' -> sb.append("\\\\")
                '\n' -> sb.append("\\n")
                '\r' -> sb.append("\\r")
                '\t' -> sb.append("\\t")
                '\b' -> sb.append("\\b")
                '\u000C' -> sb.append("\\f")
                else -> if (c < ' ') {
                    sb.append("\\u").append(c.code.toString(16).padStart(4, '0'))
                } else {
                    sb.append(c)
                }
            }
        }
        sb.append('"')
    }

    private class Parser(private val s: String) {
        var pos: Int = 0

        fun skipWhitespace() {
            while (pos < s.length && s[pos].isWhitespace()) pos++
        }

        fun readValue(): Any? {
            skipWhitespace()
            require(pos < s.length) { "JSON 提前结束" }
            return when (s[pos]) {
                '{' -> readObject()
                '[' -> readArray()
                '"' -> readString()
                't' -> readLiteral("true", true)
                'f' -> readLiteral("false", false)
                'n' -> readLiteral("null", null)
                else -> readNumber()
            }
        }

        private fun readObject(): Map<String, Any?> {
            val out = LinkedHashMap<String, Any?>()
            pos++ // {
            skipWhitespace()
            if (peek() == '}') {
                pos++
                return out
            }
            while (true) {
                skipWhitespace()
                require(peek() == '"') { "JSON 对象的键必须是字符串（位置 $pos）" }
                val key = readString()
                skipWhitespace()
                require(peek() == ':') { "JSON 对象缺少冒号（位置 $pos）" }
                pos++
                out[key] = readValue()
                skipWhitespace()
                when (peek()) {
                    ',' -> pos++
                    '}' -> {
                        pos++
                        return out
                    }
                    else -> throw IllegalArgumentException("JSON 对象缺少逗号或右花括号（位置 $pos）")
                }
            }
        }

        private fun readArray(): List<Any?> {
            val out = ArrayList<Any?>()
            pos++ // [
            skipWhitespace()
            if (peek() == ']') {
                pos++
                return out
            }
            while (true) {
                out += readValue()
                skipWhitespace()
                when (peek()) {
                    ',' -> pos++
                    ']' -> {
                        pos++
                        return out
                    }
                    else -> throw IllegalArgumentException("JSON 数组缺少逗号或右方括号（位置 $pos）")
                }
            }
        }

        private fun readString(): String {
            pos++ // opening quote
            val sb = StringBuilder()
            while (true) {
                require(pos < s.length) { "JSON 字符串未闭合" }
                val c = s[pos++]
                when (c) {
                    '"' -> return sb.toString()
                    '\\' -> {
                        require(pos < s.length) { "JSON 转义不完整" }
                        when (val e = s[pos++]) {
                            '"' -> sb.append('"')
                            '\\' -> sb.append('\\')
                            '/' -> sb.append('/')
                            'b' -> sb.append('\b')
                            'f' -> sb.append('\u000C')
                            'n' -> sb.append('\n')
                            'r' -> sb.append('\r')
                            't' -> sb.append('\t')
                            'u' -> {
                                require(pos + 4 <= s.length) { "JSON \\u 转义不完整" }
                                sb.append(s.substring(pos, pos + 4).toInt(16).toChar())
                                pos += 4
                            }
                            else -> throw IllegalArgumentException("JSON 未知转义 \\$e")
                        }
                    }
                    else -> sb.append(c)
                }
            }
        }

        private fun readLiteral(word: String, value: Any?): Any? {
            require(s.startsWith(word, pos)) { "JSON 非法字面量（位置 $pos）" }
            pos += word.length
            return value
        }

        private fun readNumber(): Any {
            val start = pos
            while (pos < s.length && (s[pos].isDigit() || s[pos] in "+-.eE")) pos++
            val token = s.substring(start, pos)
            require(token.isNotEmpty()) { "JSON 非法字符 '${s[start]}'（位置 $start）" }
            return if (token.any { it == '.' || it == 'e' || it == 'E' }) {
                token.toDoubleOrNull() ?: throw IllegalArgumentException("JSON 非法数字 '$token'")
            } else {
                token.toLongOrNull() ?: token.toDoubleOrNull() ?: throw IllegalArgumentException("JSON 非法数字 '$token'")
            }
        }

        private fun peek(): Char = if (pos < s.length) s[pos] else '\u0000'
    }
}

@Suppress("UNCHECKED_CAST")
fun Any?.asJsonObject(): Map<String, Any?> =
    this as? Map<String, Any?> ?: throw IllegalArgumentException("期望 JSON 对象，实际 ${this?.javaClass?.simpleName}")

@Suppress("UNCHECKED_CAST")
fun Any?.asJsonList(): List<Any?> =
    this as? List<Any?> ?: throw IllegalArgumentException("期望 JSON 数组，实际 ${this?.javaClass?.simpleName}")

fun Map<String, Any?>.string(key: String): String? = this[key]?.toString()
fun Map<String, Any?>.long(key: String): Long? = (this[key] as? Number)?.toLong()
fun Map<String, Any?>.int(key: String): Int? = (this[key] as? Number)?.toInt()
fun Map<String, Any?>.double(key: String): Double? = (this[key] as? Number)?.toDouble()
fun Map<String, Any?>.bool(key: String): Boolean? = this[key] as? Boolean
fun Map<String, Any?>.list(key: String): List<Any?> = (this[key] as? List<*>)?.toList() ?: emptyList()

@Suppress("UNCHECKED_CAST")
fun Map<String, Any?>.obj(key: String): Map<String, Any?>? = this[key] as? Map<String, Any?>
