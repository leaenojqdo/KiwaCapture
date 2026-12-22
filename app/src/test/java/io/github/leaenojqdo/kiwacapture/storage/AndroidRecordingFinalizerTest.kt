package io.github.leaenojqdo.kiwacapture.storage

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class AndroidRecordingFinalizerTest {
    @Test
    fun `mp4 and transport stream names become mkv`() {
        assertEquals("recording.mkv", AndroidRecordingFinalizer.outputNameFor("recording.mp4"))
        assertEquals("recording.mkv", AndroidRecordingFinalizer.outputNameFor("recording.ts"))
    }

    @Test
    fun `existing mkv is not converted again`() {
        assertEquals("recording.mkv", AndroidRecordingFinalizer.outputNameFor("recording.mkv"))
    }

    @Test
    fun `remux copies streams without invoking encoders`() {
        val args = AndroidRecordingFinalizer.remuxArguments("/tmp/in.ts", "/tmp/out.mkv")
        assertArrayEquals(
            arrayOf(
                "-hide_banner", "-loglevel", "error", "-nostdin", "-y",
                "-fflags", "+genpts", "-i", "/tmp/in.ts",
                "-map", "0:v?", "-map", "0:a?", "-map_metadata", "0",
                "-c", "copy", "-avoid_negative_ts", "make_zero",
                "-f", "matroska", "/tmp/out.mkv"
            ),
            args
        )
    }

    @Test(expected = IllegalArgumentException::class)
    fun `unknown containers are rejected instead of renamed`() {
        AndroidRecordingFinalizer.outputNameFor("recording.bin")
    }
}
