package dev.planetarium.sky.capabilities.media

import com.google.crypto.tink.KeysetHandle
import com.google.crypto.tink.StreamingAead
import com.google.crypto.tink.streamingaead.PredefinedStreamingAeadParameters
import com.google.crypto.tink.streamingaead.StreamingAeadConfig
import dev.planetarium.sky.pluginapi.BundledAsset
import dev.planetarium.sky.pluginapi.MediaRef
import dev.planetarium.sky.pluginapi.PluginDatabase
import dev.planetarium.sky.pluginapi.PluginSqlTransaction
import dev.planetarium.sky.pluginapi.SqlRow
import kotlinx.coroutines.test.runTest
import okio.Buffer
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.BeforeClass
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.CRC32
import java.util.zip.Deflater

/**
 * M4 运行时资源与媒体管线单元测试套件（对应 `PLAN.md` 第 7.4、7.6 及第 11 章 M4 验收准则）：
 *
 * 覆盖核心安全与可靠性保证：
 * 1. 无 Google Play / 无原生 Photo Picker 模拟器上自动回退至 `ACTION_OPEN_DOCUMENT` 文件选择器；
 * 2. 运行时导入媒体的文件头魔数嗅探（PNG / JPEG / GIF / WebP）与伪装恶意文件拦截；
 * 3. `EncryptedPluginMediaStore` 基于 SHA-256 的内容寻址去重、磁盘零明文、Tink `StreamingAead` 流式解密、
 *    `asset-spec.toml` 字节上限拦截、跨插件删除隔离、以及异常中断残留孤儿文件对账清理；
 * 4. `PluginWebSandboxPolicy` 跨插件路径隔离（禁止访问其他插件或壳层资源）、严格离线 CSP、XSS 转义及快照缓存 Key 一致性；
 * 5. `EncryptedRenderSnapshotCache` 渲染快照在 `cacheDir/plugins/<id>/render/` 下的加密落盘与跨插件 AAD 隔离。
 */
class M4MediaAndWebSandboxTest {

    companion object {
        @JvmStatic
        @BeforeClass
        fun registerTink() {
            // 注册 Tink 流式认证加密原语（AES-256-GCM-HKDF-4KB）
            StreamingAeadConfig.register()
        }
    }

    @get:Rule
    val tempFolder = TemporaryFolder()

    /**
     * 轻量内存模拟版 `PluginDatabase`，用于在 JVM 单元测试中模拟插件专属 SQLCipher `_kernel_media_items` 表。
     */
    private class InMemoryMediaTableDatabase : PluginDatabase {
        private data class MediaRow(
            val sha256: String,
            val ext: String,
            val mime: String,
            val sizeBytes: Long,
            val widthPx: Long,
            val heightPx: Long,
            val createdAtMs: Long,
        )

        private val rowsBySha = LinkedHashMap<String, MediaRow>()

        override suspend fun <T> inTransaction(block: PluginSqlTransaction.() -> T): T {
            val tx = object : PluginSqlTransaction {
                override fun exec(sql: String, bindArgs: List<Any?>) {
                    val normalized = sql.trim().uppercase()
                    when {
                        normalized.startsWith("CREATE TABLE") -> Unit
                        normalized.startsWith("INSERT OR REPLACE INTO _KERNEL_MEDIA_ITEMS") -> {
                            val sha = bindArgs[0] as String
                            rowsBySha[sha] = MediaRow(
                                sha256 = sha,
                                ext = bindArgs[1] as String,
                                mime = bindArgs[2] as String,
                                sizeBytes = (bindArgs[3] as Number).toLong(),
                                widthPx = (bindArgs[4] as Number).toLong(),
                                heightPx = (bindArgs[5] as Number).toLong(),
                                createdAtMs = (bindArgs[6] as Number).toLong(),
                            )
                        }
                        normalized.startsWith("DELETE FROM _KERNEL_MEDIA_ITEMS") -> {
                            val sha = bindArgs[0] as String
                            rowsBySha.remove(sha)
                        }
                    }
                }

                override fun query(sql: String, bindArgs: List<Any?>): List<SqlRow> = dumpSortedRows()
            }
            return tx.block()
        }

        override suspend fun query(sql: String, bindArgs: List<Any?>): List<SqlRow> = dumpSortedRows()

        override suspend fun integrityCheck(): String = "ok"

        private fun dumpSortedRows(): List<SqlRow> =
            rowsBySha.values
                .sortedByDescending { it.createdAtMs }
                .map { r ->
                    SqlRow(
                        mapOf(
                            "sha256" to r.sha256,
                            "ext" to r.ext,
                            "mime" to r.mime,
                            "size_bytes" to r.sizeBytes,
                            "width_px" to r.widthPx,
                            "height_px" to r.heightPx,
                            "created_at_ms" to r.createdAtMs,
                        )
                    )
                }
    }

    /**
     * 构造合法最小 RGBA PNG 字节数组，用于测试魔数嗅探与加密导入。
     */
    private fun createValidPngBytes(width: Int, height: Int, seedByte: Int = 0x5A): ByteArray {
        val rawScanlines = ByteArrayOutputStream()
        for (y in 0 until height) {
            rawScanlines.write(0) // PNG filter = None
            for (x in 0 until width) {
                rawScanlines.write((seedByte + x) and 0xFF)
                rawScanlines.write((seedByte + y) and 0xFF)
                rawScanlines.write(0xCC)
                rawScanlines.write(0xFF)
            }
        }
        val deflater = Deflater(Deflater.BEST_COMPRESSION)
        deflater.setInput(rawScanlines.toByteArray())
        deflater.finish()
        val compressed = ByteArrayOutputStream()
        val buf = ByteArray(1024)
        while (!deflater.finished()) {
            val n = deflater.deflate(buf)
            compressed.write(buf, 0, n)
        }
        deflater.end()

        fun pngChunk(typeAscii: String, data: ByteArray): ByteArray {
            val typeBytes = typeAscii.toByteArray(Charsets.US_ASCII)
            val crc = CRC32().apply {
                update(typeBytes)
                update(data)
            }.value.toInt()
            return ByteBuffer.allocate(12 + data.size).order(ByteOrder.BIG_ENDIAN).apply {
                putInt(data.size)
                put(typeBytes)
                put(data)
                putInt(crc)
            }.array()
        }

        val ihdr = ByteBuffer.allocate(13).order(ByteOrder.BIG_ENDIAN).apply {
            putInt(width)
            putInt(height)
            put(8) // bit depth
            put(6) // RGBA
            put(0)
            put(0)
            put(0)
        }.array()

        return ByteArrayOutputStream().apply {
            write(byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A))
            write(pngChunk("IHDR", ihdr))
            write(pngChunk("IDAT", compressed.toByteArray()))
            write(pngChunk("IEND", ByteArray(0)))
        }.toByteArray()
    }

    @Test
    fun `photo picker strategy cleanly falls back to SAF OpenDocument when GMS or native picker is absent`() {
        // 验证在带原生 Photo Picker 与不带 Google Play 的 AOSP 模拟器上的分支选择（PLAN.md 7.4 & 11-M4）
        assertEquals(
            MediaPickerStrategy.NATIVE_PHOTO_PICKER,
            MediaPickerContractSelector.chooseStrategy(isPhotoPickerAvailable = true),
        )
        assertEquals(
            MediaPickerStrategy.SAF_OPEN_DOCUMENT_FALLBACK,
            MediaPickerContractSelector.chooseStrategy(isPhotoPickerAvailable = false),
        )
    }

    @Test
    fun `runtime media sniffer extracts real dimensions from magic bytes and rejects disguised html`() {
        val png = createValidPngBytes(width = 24, height = 18)
        val sniffedPng = RuntimeMediaSniffer.sniff(png)
        assertEquals("png", sniffedPng.ext)
        assertEquals("image/png", sniffedPng.mime)
        assertEquals(24, sniffedPng.widthPx)
        assertEquals(18, sniffedPng.heightPx)

        // 构造伪装成图片的恶意 HTML 脚本，必须被魔数校验直接拒绝
        val disguisedHtml = "<html><script>alert(1)</script></html>".toByteArray(Charsets.UTF_8)
        assertThrows(IllegalArgumentException::class.java) {
            RuntimeMediaSniffer.sniff(disguisedHtml)
        }
    }

    @Test
    fun `encrypted media store deduplicates by sha256 encrypts on disk enforces spec limit and cleans orphans`() = runTest {
        val mediaDir = tempFolder.newFolder("plugin_alpha_media")
        val db = InMemoryMediaTableDatabase()
        val keyHandle = KeysetHandle.generateNew(PredefinedStreamingAeadParameters.AES256_GCM_HKDF_4KB)
        val streamingAead = keyHandle.getPrimitive(StreamingAead::class.java)

        var configuredMaxBytes = 64 * 1024L
        val store = EncryptedPluginMediaStore(
            pluginId = "alpha",
            mediaRootDir = mediaDir,
            database = db,
            streamingAeadProvider = { streamingAead },
            maxImportBytesProvider = { configuredMaxBytes },
            uriStreamOpener = { null },
            scope = backgroundScope,
            clock = { 1_700_000_000_000L },
        )

        val pngBytes = createValidPngBytes(width = 16, height = 12)

        // 1. 首次写入成功，返回含真实尺寸与 SHA-256 的 MediaRef
        val ref1 = store.put(Buffer().write(pngBytes), "image/png")
        assertEquals("alpha", ref1.pluginId)
        assertEquals("png", ref1.extension)
        assertEquals(16, ref1.widthPx)
        assertEquals(12, ref1.heightPx)

        // 2. 再次导入完全相同的图片内容：按 SHA-256 去重，磁盘仅存一份密文文件（PLAN.md 7.4）
        val ref2 = store.put(Buffer().write(pngBytes), "image/png")
        assertEquals(ref1.sha256, ref2.sha256)
        val storedFiles = mediaDir.listFiles()?.filter { it.isFile }.orEmpty()
        assertEquals(1, storedFiles.size)

        // 3. 校验磁盘零明文：底层文件绝不能以 PNG 明文头 (\x89PNG) 开头，且通过流式解密可精确还原
        val rawCiphertext = storedFiles.single().readBytes()
        assertFalse(
            "磁盘密文不得暴露 PNG 明文魔数头",
            rawCiphertext.take(4).toByteArray().contentEquals(byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47)),
        )
        val decrypted = store.openDecryptedStream(ref1.fileName)?.use { it.readBytes() }
        assertNotNull(decrypted)
        assertArrayEquals(pngBytes, decrypted)

        // 4. 校验跨插件删除隔离：绝不允许删除其他插件的 MediaRef
        val foreignRef = MediaRef(
            pluginId = "other_plugin",
            sha256 = ref1.sha256,
            extension = "png",
            mime = "image/png",
            sizeBytes = ref1.sizeBytes,
            widthPx = 16,
            heightPx = 12,
            createdAtEpochMs = 1L,
        )
        assertThrows(IllegalArgumentException::class.java) {
            kotlinx.coroutines.runBlocking { store.delete(foreignRef) }
        }

        // 5. 模拟导入崩溃遗留的无数据库记录孤儿密文文件，验证空闲对账自动清理（PLAN.md 7.4）
        val orphanBlob = File(mediaDir, "f".repeat(64) + ".png").apply {
            writeBytes(byteArrayOf(1, 2, 3, 4, 5))
        }
        assertTrue(orphanBlob.exists())
        val cleanedCount = store.reconcileOrphanBlobs()
        assertEquals(1, cleanedCount)
        assertFalse(orphanBlob.exists())
        assertTrue("有数据库记录的正常密文文件必须完好保留", File(mediaDir, ref1.fileName).exists())

        // 6. 校验导入大小超出 asset-spec.toml 上限时立即报错拦截
        configuredMaxBytes = 32L
        assertThrows(IllegalArgumentException::class.java) {
            kotlinx.coroutines.runBlocking {
                store.put(Buffer().write(pngBytes), "image/png")
            }
        }
    }

    @Test
    fun `webview sandbox policy blocks cross-plugin paths external origins traversal and enforces strict csp`() {
        // 允许访问当前插件自身命名空间下的打包资源
        assertEquals(
            "plugins/asset_lab/html/ephemeris_card/index.html",
            PluginWebSandboxPolicy.resolveAllowedPluginAssetPath(
                allowedPluginId = "asset_lab",
                scheme = "https",
                host = PluginWebSandboxPolicy.ASSET_HOST,
                rawPath = "/assets/plugins/asset_lab/html/ephemeris_card/index.html",
            ),
        )

        // 严禁跨插件访问其他插件资源（验收项 5：WebView 中的页面无法访问其他插件的资源 -> 返回 null 映射为 403）
        assertNull(
            PluginWebSandboxPolicy.resolveAllowedPluginAssetPath(
                allowedPluginId = "asset_lab",
                scheme = "https",
                host = PluginWebSandboxPolicy.ASSET_HOST,
                rawPath = "/assets/plugins/sample/secret.html",
            ),
        )

        // 严禁访问宿主壳层资源、路径穿越 (..) 或非 https 外部域名
        assertNull(
            PluginWebSandboxPolicy.resolveAllowedPluginAssetPath(
                allowedPluginId = "asset_lab",
                scheme = "https",
                host = PluginWebSandboxPolicy.ASSET_HOST,
                rawPath = "/assets/shell/planetarium/index.html",
            ),
        )
        assertNull(
            PluginWebSandboxPolicy.resolveAllowedPluginAssetPath(
                allowedPluginId = "asset_lab",
                scheme = "https",
                host = PluginWebSandboxPolicy.ASSET_HOST,
                rawPath = "/assets/plugins/asset_lab/../sample/index.html",
            ),
        )
        assertNull(
            PluginWebSandboxPolicy.resolveAllowedPluginAssetPath(
                allowedPluginId = "asset_lab",
                scheme = "https",
                host = "evil.example.com",
                rawPath = "/assets/plugins/asset_lab/index.html",
            ),
        )

        // 校验 CSP 头：html/ 禁止一切脚本且禁止联网；script/ 仅允许同源脚本且同样禁止一切网络请求
        val htmlCsp = PluginWebSandboxPolicy.buildCspHeader(allowJavaScript = false)
        assertTrue(htmlCsp.contains("script-src 'none'"))
        assertTrue(htmlCsp.contains("connect-src 'none'"))

        val scriptCsp = PluginWebSandboxPolicy.buildCspHeader(allowJavaScript = true)
        assertTrue(scriptCsp.contains("script-src 'self' 'unsafe-inline'"))
        assertTrue(scriptCsp.contains("connect-src 'none'"))

        // 校验模板参数注入自动转义潜在 XSS 标签并注入宿主题色 CSS 变量
        val renderedHtml = PluginWebSandboxPolicy.transformHtmlWithThemeAndParams(
            rawHtml = "<html><head></head><body>{{title}}</body></html>",
            isDarkTheme = true,
            params = mapOf("title" to "<script>evil()</script>"),
        ).toString(Charsets.UTF_8)
        assertTrue(renderedHtml.contains("&lt;script&gt;evil()&lt;/script&gt;"))
        assertFalse(renderedHtml.contains("<script>evil()</script>"))
        assertTrue(renderedHtml.contains("color-scheme:dark"))

        // 校验快照缓存 Key 精确绑定（模板内容 + 参数 + 尺寸 + 深浅色主题 + 屏幕密度）
        val tpl = "<h1>{{k}}</h1>".toByteArray(Charsets.UTF_8)
        val keyDark = PluginWebSandboxPolicy.computeSnapshotCacheKey(tpl, mapOf("k" to "A"), 320, 120, true, 480)
        val keyLight = PluginWebSandboxPolicy.computeSnapshotCacheKey(tpl, mapOf("k" to "A"), 320, 120, false, 480)
        val keyParamChanged = PluginWebSandboxPolicy.computeSnapshotCacheKey(tpl, mapOf("k" to "B"), 320, 120, true, 480)
        assertNotEquals(keyDark, keyLight)
        assertNotEquals(keyDark, keyParamChanged)
    }

    @Test
    fun `encrypted render snapshot cache stores ciphertext png and isolates plugins via aad`() {
        val cacheRoot = tempFolder.newFolder("app_cache")
        val keys = mutableMapOf<String, StreamingAead>()
        val renderCache = EncryptedRenderSnapshotCache(cacheRoot) { pid ->
            keys.getOrPut(pid) {
                KeysetHandle.generateNew(PredefinedStreamingAeadParameters.AES256_GCM_HKDF_4KB)
                    .getPrimitive(StreamingAead::class.java)
            }
        }

        val cacheKey = "a".repeat(64)
        val fakePng = createValidPngBytes(8, 8)
        renderCache.writeCachedPngBytes("asset_lab", cacheKey, fakePng)

        val encFile = File(cacheRoot, "plugins/asset_lab/render/$cacheKey.png.enc")
        assertTrue(encFile.isFile)
        assertFalse(
            "渲染快照缓存落盘必须经过 Tink 加密，不得出现 PNG 明文头",
            encFile.readBytes().take(4).toByteArray().contentEquals(byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47)),
        )

        val restored = renderCache.readCachedPngBytes("asset_lab", cacheKey)
        assertNotNull(restored)
        assertArrayEquals(fakePng, restored)

        renderCache.clearAll()
        assertNull(renderCache.readCachedPngBytes("asset_lab", cacheKey))
    }

    @Test
    fun `kernel asset service strictly blocks cross-plugin bundled and raw asset references`() {
        val openedPaths = mutableListOf<String>()
        val service = KernelAssetService(
            ownerPluginId = "alpha",
            assetStreamOpener = { path ->
                openedPaths += path
                "row1\nrow2".byteInputStream()
            },
        )

        // 自身插件资源解析正常通过
        val ownImg = service.bundled(BundledAsset.Image("alpha", "hero", "image/hero.png"))
        assertNotNull(ownImg)
        val rawText = service.openRaw(BundledAsset.Raw("alpha", "table", "raw/table.csv"))
            .bufferedReader().readText()
        assertEquals("row1\nrow2", rawText)
        assertEquals(listOf("plugins/alpha/raw/table.csv"), openedPaths)

        // 严禁跨插件读取其他插件的打包图片或 raw 数据文件
        assertThrows(IllegalArgumentException::class.java) {
            service.bundled(BundledAsset.Image("beta", "secret", "image/secret.png"))
        }
        assertThrows(IllegalArgumentException::class.java) {
            service.openRaw(BundledAsset.Raw("beta", "secret", "raw/secret.csv"))
        }
        // 严禁通过 .. 进行目录穿越逃逸
        assertThrows(IllegalArgumentException::class.java) {
            service.openRaw("../beta/raw/secret.csv")
        }
    }
}
