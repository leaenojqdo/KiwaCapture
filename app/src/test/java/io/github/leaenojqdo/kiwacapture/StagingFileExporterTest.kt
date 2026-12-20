package io.github.leaenojqdo.kiwacapture

import io.github.leaenojqdo.kiwacapture.domain.model.StagedFileEntry
import io.github.leaenojqdo.kiwacapture.storage.StagingDirectories
import io.github.leaenojqdo.kiwacapture.storage.StagingFileExporter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.OutputStream

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class StagingFileExporterTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun `resolveSafeFile rejects path traversal attempts`() {
        val root = tempFolder.newFolder("staging")
        val staging = StagingDirectories(root).apply { ensureExists() }

        for (badName in listOf("../escape.mp4", "sub/file.mp4", "..\\file.ts", "", ".")) {
            try {
                staging.resolveSafeFile(
                    StagedFileEntry(badName, 10L, 1000L, isRecovery = false)
                )
                fail("Expected SecurityException for $badName")
            } catch (_: SecurityException) {
                // Expected
            }
        }
    }

    @Test
    fun `copyAndVerifyStream verifies exact bytes and sha256 digest`() {
        val source = tempFolder.newFile("segment-001.mp4")
        val payload = "KiwaCapture-test-segment-bytes".repeat(100).toByteArray()
        source.writeBytes(payload)

        val outBuffer = ByteArrayOutputStream()
        val result = StagingFileExporter.copyAndVerifyStream(
            source = source,
            openOut = { outBuffer },
            openInForVerify = { ByteArrayInputStream(outBuffer.toByteArray()) }
        )

        assertEquals(payload.size.toLong(), result.bytesCopied)
        assertEquals(64, result.sha256Hex.length)
        assertTrue(source.exists())
    }

    @Test
    fun `copyAndVerifyStream fails and preserves source when destination is corrupted`() {
        val source = tempFolder.newFile("segment-corrupt.ts")
        val payload = "authentic-bytes-1234567890".toByteArray()
        source.writeBytes(payload)

        val outBuffer = ByteArrayOutputStream()
        try {
            StagingFileExporter.copyAndVerifyStream(
                source = source,
                openOut = { outBuffer },
                openInForVerify = {
                    val tampered = outBuffer.toByteArray().copyOf()
                    tampered[0] = (tampered[0].toInt() xor 0xFF).toByte()
                    ByteArrayInputStream(tampered)
                }
            )
            fail("Expected SHA-256 mismatch error")
        } catch (ex: IllegalStateException) {
            assertTrue(ex.message.orEmpty().contains("SHA-256"))
            assertTrue(source.exists())
        }
    }

    @Test
    fun `copyAndVerifyStream preserves source when write fails mid-stream`() {
        val source = tempFolder.newFile("segment-iofail.mp4")
        source.writeBytes(ByteArray(1024) { 7 })

        val failingOut = object : OutputStream() {
            private var written = 0
            override fun write(b: Int) {
                if (written++ > 128) throw IOException("Disk full")
            }
        }

        try {
            StagingFileExporter.copyAndVerifyStream(
                source = source,
                openOut = { failingOut },
                openInForVerify = { ByteArrayInputStream(ByteArray(0)) }
            )
            fail("Expected IOException")
        } catch (_: IOException) {
            assertTrue(File(source.absolutePath).exists())
        }
    }
}
