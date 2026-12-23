package io.github.leaenojqdo.kiwacapture

import io.github.leaenojqdo.kiwacapture.engine.BrowserSessionCookieSnapshot
import io.github.leaenojqdo.kiwacapture.engine.EngineInitConfig
import io.github.leaenojqdo.kiwacapture.engine.EngineJsonCodec
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class BrowserSessionCodecTest {
    @Test
    fun browserSnapshotsAreTransientStructuredInputsAndKeepAttributes() {
        val cookieInfo = "sid=opaque-test; Domain=.stripchat.com; Path=/api; Secure; HttpOnly; SameSite=Lax"
        val encoded = EngineJsonCodec.encodeEngineConfig(
            EngineInitConfig(
                recordingRoot = "/private/staging",
                browserSessions = mapOf(
                    "stripchat" to listOf(
                        BrowserSessionCookieSnapshot("https://stripchat.com/", cookieInfo)
                    ),
                    "chaturbate" to emptyList()
                )
            )
        )
        val root = JSONObject(encoded)
        assertEquals(
            cookieInfo,
            root.getJSONObject("browser_sessions")
                .getJSONArray("stripchat")
                .getJSONObject(0)
                .getString("set_cookie_info")
        )
        assertFalse(root.has("stripchat_cookies"))
    }

    @Test
    fun sessionUpdateContainsOnlyNamedPlatforms() {
        val encoded = EngineJsonCodec.encodeBrowserSessions(
            mapOf(
                "stripchat" to listOf(
                    BrowserSessionCookieSnapshot("https://stripchat.com/", "sid=opaque-test; Path=/; Secure")
                ),
                "untrusted" to listOf(
                    BrowserSessionCookieSnapshot("https://evil.example/", "x=y; Path=/")
                )
            )
        )
        val root = JSONObject(encoded)
        assertEquals(1, root.length())
        assertEquals(1, root.getJSONArray("stripchat").length())
        assertFalse(root.has("untrusted"))
    }
}
