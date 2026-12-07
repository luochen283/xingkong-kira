package dev.planetarium.sky.plugin.vocab.ext

import dev.planetarium.sky.pluginapi.PipeValue
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** `add_card` 载荷解析：默认词书、必填校验、不擅自 trim 其它字段。 */
class CardPayloadParserTest {

    private fun ok(payload: Map<String, PipeValue>): CardFields {
        val result = CardPayloadParser.parse(payload, "收件箱")
        assertTrue("期望解析成功，实际：$result", result is CardPayloadParser.Result.Ok)
        return (result as CardPayloadParser.Result.Ok).fields
    }

    private fun reason(payload: Map<String, PipeValue>): String {
        val result = CardPayloadParser.parse(payload, "收件箱")
        assertTrue("期望解析失败，实际：$result", result is CardPayloadParser.Result.Invalid)
        return (result as CardPayloadParser.Result.Invalid).reason
    }

    @Test fun `uses inbox deck when deck is missing blank or whitespace`() {
        assertEquals("收件箱", ok(mapOf("word" to PipeValue.Text("apple"))).deck)
        assertEquals("收件箱", ok(mapOf("word" to PipeValue.Text("apple"), "deck" to PipeValue.Text(""))).deck)
        assertEquals("收件箱", ok(mapOf("word" to PipeValue.Text("apple"), "deck" to PipeValue.Text("   "))).deck)
    }

    @Test fun `keeps explicit deck after trimming`() {
        assertEquals("雅思核心", ok(mapOf("word" to PipeValue.Text("apple"), "deck" to PipeValue.Text(" 雅思核心 "))).deck)
    }

    @Test fun `rejects blank word`() {
        assertEquals("缺少单词", reason(emptyMap()))
        assertEquals("缺少单词", reason(mapOf("word" to PipeValue.Text("   "))))
    }

    @Test fun `coerces non text pipe values through getText`() {
        // PipeValue.IntVal 经 getText 会变成 "1"：这不是解析器的宽松，而是内核约定的取值语义。
        // 钉住它是为了说明"数字当单词"会被接受，若将来要拒绝，得在这里明确改。
        assertEquals("1", ok(mapOf("word" to PipeValue.IntVal(1))).word)
        assertEquals("true", ok(mapOf("word" to PipeValue.BoolVal(true))).word)
    }

    @Test fun `trims word but preserves other fields verbatim`() {
        val fields = ok(
            mapOf(
                "word" to PipeValue.Text("  apple  "),
                "meaning" to PipeValue.Text("  苹果\n水果  "),
                "reading" to PipeValue.Text("/ˈæpl/"),
                "example" to PipeValue.Text("An apple a day."),
                "tags" to PipeValue.Text("food fruit"),
            ),
        )
        assertEquals("apple", fields.word)
        // 多义项常带换行，解析层不许悄悄修剪。
        assertEquals("  苹果\n水果  ", fields.meaning)
        assertEquals("/ˈæpl/", fields.reading)
        assertEquals("An apple a day.", fields.example)
        assertEquals("food fruit", fields.tags)
    }

    @Test fun `missing optional fields become empty strings`() {
        val fields = ok(mapOf("word" to PipeValue.Text("apple")))
        assertEquals("", fields.meaning)
        assertEquals("", fields.reading)
        assertEquals("", fields.example)
        assertEquals("", fields.tags)
    }
}
