package dev.planetarium.sky.kernel.compat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DeviceProbeMarkdownTest {

    @Test
    fun `formatMarkdownRow produces 8-column DEVICE_NOTES row and escapes pipes`() {
        val row = DeviceProbeReport.formatMarkdownRow(
            vendorAndModel = "HUAWEI (ALN-AL00)",
            systemVersion = "HarmonyOS 4.1.0 (Android 12)",
            sdkInt = 31,
            gmsStatus = "无",
            webViewPackageAndVersion = "com.huawei.webview 14.0.0.332",
            keystoreLocation = "TEE",
            backgroundTaskNote = "待 M5 后台自测",
            observedIssuesNote = "M0 | 正常\n无截断",
        )

        assertEquals(
            "| HUAWEI (ALN-AL00) | HarmonyOS 4.1.0 (Android 12) | 31 | 无 | com.huawei.webview 14.0.0.332 | TEE | 待 M5 后台自测 | M0 \\| 正常 无截断 |",
            row,
        )

        // Verify unescaped column count = 8
        val unescapedBars = Regex("""(?<!\\)\|""").findAll(row).count()
        assertEquals(9, unescapedBars)
        assertTrue(row.contains("HarmonyOS 4.1.0"))
    }
}
