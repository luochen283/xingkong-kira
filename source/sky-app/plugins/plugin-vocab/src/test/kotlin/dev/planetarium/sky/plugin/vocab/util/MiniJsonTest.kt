package dev.planetarium.sky.plugin.vocab.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MiniJsonTest {

    @Test
    fun `round trips nested structures and preserves key order`() {
        val value = linkedMapOf<String, Any?>(
            "name" to "词卡 \"学习\"\n换行\t制表\\反斜杠",
            "count" to 42L,
            "ratio" to 0.9,
            "negative" to -3L,
            "flag" to true,
            "nothing" to null,
            "list" to listOf(1L, 2.5, "x", null, listOf(true)),
            "nested" to linkedMapOf("a" to 1L, "b" to listOf<Any?>()),
            "empty" to linkedMapOf<String, Any?>(),
        )
        val json = MiniJson.encode(value)
        val parsed = MiniJson.parse(json).asJsonObject()
        assertEquals(value, parsed)
        assertEquals(listOf("name", "count", "ratio", "negative", "flag", "nothing", "list", "nested", "empty"), parsed.keys.toList())
        assertEquals(json, MiniJson.encode(parsed))
    }

    @Test
    fun `parses standard json with whitespace unicode escapes and exponents`() {
        val parsed = MiniJson.parse(
            """
            {
              "s" : "\u4e2d\u6587 / \"q\" \/ \\",
              "big" : 1e3, "neg": -1.5E-2, "int": 9007199254740993,
              "arr" : [ ],
              "obj" : { "k" : [1, {"z": null}] }
            }
            """.trimIndent(),
        ).asJsonObject()
        assertEquals("中文 / \"q\" / \\", parsed.string("s"))
        assertEquals(1000.0, parsed.double("big")!!, 0.0)
        assertEquals(-0.015, parsed.double("neg")!!, 1e-12)
        assertEquals(9007199254740993L, parsed.long("int"))
        assertTrue(parsed.list("arr").isEmpty())
        assertNull(parsed.obj("obj")!!.list("k")[1].asJsonObject()["z"])
    }

    @Test
    fun `rejects malformed input`() {
        for (bad in listOf("", "{", "[1,]", "{\"a\" 1}", "tru", "\"unterminated", "{} x", "[1 2]")) {
            val error = runCatching { MiniJson.parse(bad) }.exceptionOrNull()
            assertTrue("expected failure for '$bad'", error is IllegalArgumentException || error is IllegalStateException)
        }
    }

    private enum class Sample { A }

    @Test
    fun `encodes enums arrays and control characters`() {
        assertEquals("[\"A\",1,2,\"\\u0001\"]", MiniJson.encode(listOf(Sample.A, 1, 2L, "\u0001")))
        assertEquals("[1,2]", MiniJson.encode(longArrayOf(1, 2)))
        assertEquals("{\"k\":2.5}", MiniJson.encode(mapOf("k" to 2.5f)))
    }
}
