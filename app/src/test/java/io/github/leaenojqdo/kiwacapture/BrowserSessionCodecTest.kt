package io.github.leaenojqdo.kiwacapture

import io.github.leaenojqdo.kiwacapture.engine.BrowserSessionCookieSnapshot
import io.github.leaenojqdo.kiwacapture.engine.EngineInitConfig
import io.github.leaenojqdo.kiwacapture.engine.EngineJsonCodec
import io.github.leaenojqdo.kiwacapture.security.AccountPlatform
import io.github.leaenojqdo.kiwacapture.security.cookieTargets
import io.github.leaenojqdo.kiwacapture.security.deduplicateBrowserCookieSnapshots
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
    fun cookieTargetsUseRealChannelApiPathsInsteadOfUsernamePlaceholders() {
        val stripchat = AccountPlatform.STRIPCHAT.cookieTargets(listOf("Model_One"))
        assertEquals(
            listOf(
                "https://stripchat.com/",
                "https://stripchat.com/api/front/v2/models/Model_One/cam"
            ),
            stripchat
        )
        assertFalse(stripchat.any { it.contains("/models/username/") })

        val chaturbate = AccountPlatform.CHATURBATE.cookieTargets(listOf("Model_One"))
        assertEquals(
            listOf(
                "https://chaturbate.com/",
                "https://chaturbate.com/api/chatvideocontext/Model_One/",
                "https://chaturbate.com/api/biocontext/Model_One/"
            ),
            chaturbate
        )
    }

    @Test
    fun cookieSnapshotDeduplicationKeepsDistinctSourcePaths() {
        val cookie = BrowserSessionCookieSnapshot(
            "https://stripchat.com/",
            "sid=opaque; Secure"
        )
        val snapshots = listOf(
            cookie,
            cookie.copy(sourceUrl = "https://stripchat.com/api/front/v2/models/demo/cam"),
            cookie
        )

        val result = deduplicateBrowserCookieSnapshots(snapshots)

        assertEquals(2, result.size)
        assertEquals(
            listOf(
                "https://stripchat.com/",
                "https://stripchat.com/api/front/v2/models/demo/cam"
            ),
            result.map { it.sourceUrl }
        )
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
