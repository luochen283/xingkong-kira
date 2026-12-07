package dev.planetarium.sky.capabilities.security

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File

class M1AtomicFileIoCrashWindowTest {

    @get:Rule
    val tmpDir: TemporaryFolder = TemporaryFolder()

    private val oldData = "committed-v1".toByteArray()
    private val newData = "incoming-v2".toByteArray()

    @Test
    fun `crash between staging and commit restores the complete previous version`() {
        val root = tmpDir.newFolder("plugins")
        val target = File(root, "ledger.bin")
        val rollback = File(root, "ledger.bin${AtomicFileIo.ROLLBACK_SUFFIX}")
        val orphanTmp = File(root, "ledger.bin${AtomicFileIo.TMP_SUFFIX}")

        rollback.writeBytes(oldData)
        orphanTmp.writeBytes(newData)
        assertFalse(target.exists())

        val removed = AtomicFileIo.cleanResidualTmpFiles(root)

        assertTrue(target.isFile)
        assertArrayEquals(oldData, target.readBytes())
        assertFalse(rollback.exists())
        assertFalse(orphanTmp.exists())
        assertEquals(1, AtomicFileIo.lastRestoredCount)
        assertEquals(1, removed)
    }

    @Test
    fun `crash after commit discards stale rollback copy`() {
        val root = tmpDir.newFolder("plugins")
        val target = File(root, "ledger.bin")
        val rollback = File(root, "ledger.bin${AtomicFileIo.ROLLBACK_SUFFIX}")

        target.writeBytes(newData)
        rollback.writeBytes(oldData)

        val removed = AtomicFileIo.cleanResidualTmpFiles(root)

        assertArrayEquals(newData, target.readBytes())
        assertFalse(rollback.exists())
        assertEquals(0, AtomicFileIo.lastRestoredCount)
        assertEquals(1, removed)
    }

    @Test
    fun `orphan tmp without rollback is deleted and never promoted`() {
        val root = tmpDir.newFolder("plugins")
        val target = File(root, "firstwrite.bin")
        val partialTmp = File(root, "firstwrite.bin${AtomicFileIo.TMP_SUFFIX}")
        partialTmp.writeBytes("truncated".toByteArray())

        val removed = AtomicFileIo.cleanResidualTmpFiles(root)

        assertFalse(target.exists())
        assertFalse(partialTmp.exists())
        assertEquals(0, AtomicFileIo.lastRestoredCount)
        assertEquals(1, removed)
    }

    @Test
    fun `bounded copy aborts immediately when quota is exceeded`() {
        val oversized = ByteArray(1024) { 0x42 }
        val out = ByteArrayOutputStream()
        var quotaThrown = false
        try {
            BoundedIo.copyBounded(ByteArrayInputStream(oversized), out, maxBytes = 512L)
        } catch (_: StreamQuotaExceededException) {
            quotaThrown = true
        }
        assertTrue(quotaThrown)
        assertTrue(out.size() <= 512)
    }
}
