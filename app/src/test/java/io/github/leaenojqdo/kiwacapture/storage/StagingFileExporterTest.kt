package io.github.leaenojqdo.kiwacapture.storage

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FilterInputStream
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test

class StagingFileExporterTest {
    @Test
    fun `copy verifies exact bytes and sha256`() {
        val source = File.createTempFile("kiwa-export-test-", ".bin")
        val payload = ByteArray(8193) { (it % 251).toByte() }
        try {
            source.writeBytes(payload)
            val destination = ByteArrayOutputStream()

            val result = StagingFileExporter.copyAndVerifyStream(
                source = source,
                openOut = { destination },
                openInForVerify = { ByteArrayInputStream(destination.toByteArray()) }
            )

            assertEquals(payload.size.toLong(), result.bytesCopied)
            assertNotNull(result.sha256Hex)
            assertEquals(64, result.sha256Hex.length)
            assertArrayEquals(payload, destination.toByteArray())
        } finally {
            source.delete()
        }
    }

    @Test
    fun `zero length destination reads do not truncate verification`() {
        val source = File.createTempFile("kiwa-export-zero-read-", ".bin")
        val payload = ByteArray(1024) { (it % 127).toByte() }
        try {
            source.writeBytes(payload)
            val destination = ByteArrayOutputStream()

            val result = StagingFileExporter.copyAndVerifyStream(
                source = source,
                openOut = { destination },
                openInForVerify = {
                    object : FilterInputStream(ByteArrayInputStream(destination.toByteArray())) {
                        private var returnZeroOnce = true

                        override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
                            if (returnZeroOnce) {
                                returnZeroOnce = false
                                return 0
                            }
                            return super.read(buffer, offset, length)
                        }
                    }
                }
            )

            assertEquals(payload.size.toLong(), result.bytesCopied)
            assertArrayEquals(payload, destination.toByteArray())
        } finally {
            source.delete()
        }
    }
}
