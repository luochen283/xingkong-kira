package dev.planetarium.sky.pluginloader

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class DexClassScannerTest {

    @Test
    fun `defined classes are returned in declaration order`() {
        val dex = TestDex.build(listOf("Lcom/example/Foo;", "Ldev/planetarium/sky/plugin/faketest/FakePlugin;"))
        assertEquals(
            listOf("Lcom/example/Foo;", "Ldev/planetarium/sky/plugin/faketest/FakePlugin;"),
            DexClassScanner.definedClasses(dex),
        )
    }

    @Test
    fun `referenced types include external API types`() {
        val dex = TestDex.build(
            classDescriptors = listOf("Ldev/planetarium/sky/plugin/faketest/FakePlugin;"),
            referencedTypeDescriptors = listOf("Ldev/planetarium/sky/pluginapi/PluginContext;"),
        )

        assertTrue(DexClassScanner.referencedTypes(dex).contains("Ldev/planetarium/sky/pluginapi/PluginContext;"))
        assertTrue(DexClassScanner.definedClasses(dex).none { it == "Ldev/planetarium/sky/pluginapi/PluginContext;" })
        assertTrue(!DexClassScanner.usesStructuredDiagnosticsApi(dex))
    }

    @Test
    fun `structured diagnostics references are detected`() {
        val dex = TestDex.build(
            classDescriptors = listOf("Ldev/planetarium/sky/plugin/faketest/FakePlugin;"),
            referencedTypeDescriptors = listOf(
                "Ldev/planetarium/sky/pluginapi/DiagnosticsKt;",
                "Ldev/planetarium/sky/pluginapi/DiagnosticEvent;",
            ),
        )

        assertTrue(DexClassScanner.usesStructuredDiagnosticsApi(dex))
    }

    @Test
    fun `forbidden namespaces are detected in defined classes`() {
        val dex = TestDex.build(
            listOf(
                "Ldev/planetarium/sky/plugin/faketest/FakePlugin;",
                "Lkotlin/collections/Map;",
                "Ldev/planetarium/sky/pluginapi/Plugin;",
            ),
        )
        val forbidden = DexClassScanner.forbiddenDefinitions(dex)
        assertEquals(setOf("Lkotlin/collections/Map;", "Ldev/planetarium/sky/pluginapi/Plugin;"), forbidden.toSet())
    }

    @Test
    fun `clean dex produces no forbidden definitions`() {
        val dex = TestDex.build(listOf("Ldev/planetarium/sky/plugin/faketest/FakePlugin;"))
        assertTrue(DexClassScanner.forbiddenDefinitions(dex).isEmpty())
    }

    @Test
    fun `garbage bytes are rejected`() {
        try {
            DexClassScanner.definedClasses(ByteArray(200) { it.toByte() })
            fail("expected DexFormatException")
        } catch (expected: DexFormatException) {
        }
    }

    @Test
    fun `truncated class_defs region is rejected`() {
        val dex = TestDex.build(listOf("Lcom/example/Foo;"))
        val truncated = dex.copyOfRange(0, dex.size - 40)
        try {
            DexClassScanner.definedClasses(truncated)
            fail("expected DexFormatException")
        } catch (expected: DexFormatException) {
        }
    }

    @Test
    fun `negative string data offsets are rejected safely`() {
        val dex = TestDex.build(listOf("Ldev/planetarium/sky/plugin/faketest/FakePlugin;"))
        dex[0x70] = 0xFF.toByte()
        dex[0x71] = 0xFF.toByte()
        dex[0x72] = 0xFF.toByte()
        dex[0x73] = 0xFF.toByte()

        try {
            DexClassScanner.referencedTypes(dex).first()
            fail("expected DexFormatException")
        } catch (expected: DexFormatException) {
        }
    }

    @Test
    fun `short file is rejected`() {
        try {
            DexClassScanner.definedClasses(ByteArray(16))
            fail("expected DexFormatException")
        } catch (expected: DexFormatException) {
        }
    }
}
