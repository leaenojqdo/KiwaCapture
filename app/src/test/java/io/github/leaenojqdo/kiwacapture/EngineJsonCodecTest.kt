package io.github.leaenojqdo.kiwacapture

import io.github.leaenojqdo.kiwacapture.domain.model.ChannelConfig
import io.github.leaenojqdo.kiwacapture.domain.model.ChannelIdentity
import io.github.leaenojqdo.kiwacapture.domain.model.ChannelVisualStatus
import io.github.leaenojqdo.kiwacapture.domain.model.SupportedSite
import io.github.leaenojqdo.kiwacapture.engine.EngineInitConfig
import io.github.leaenojqdo.kiwacapture.engine.EngineJsonCodec
import io.github.leaenojqdo.kiwacapture.engine.StripchatBrowserCookieSnapshot
import io.github.leaenojqdo.kiwacapture.engine.StripchatBrowserRequestContext
import io.github.leaenojqdo.kiwacapture.security.LogRedactor
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class EngineJsonCodecTest {

    @Test
    fun `channel sanitization and id match Go engine format`() {
        assertEquals("demouser_-1", ChannelIdentity.sanitizeUsername("demo user@!#_-1"))
        assertEquals("chaturbate__demouser", ChannelIdentity.buildId(SupportedSite.CHATURBATE, "demo user!"))
        assertEquals("stripchat__model99", ChannelIdentity.buildId(SupportedSite.STRIPCHAT, "model99"))
        assertEquals(
            "stripchat__Zorrita_Fox",
            ChannelIdentity.buildId(SupportedSite.STRIPCHAT, "https://es.stripchat.com/Zorrita_Fox")
        )
        assertEquals(
            "stripchat__LaraLuxx",
            ChannelIdentity.buildId(SupportedSite.STRIPCHAT, "https://stripchat.com/LaraLuxx/")
        )
        assertEquals(
            "chaturbate__httpsesstripchatcommodel",
            ChannelIdentity.buildId(SupportedSite.CHATURBATE, "https://es.stripchat.com/model")
        )
        assertEquals(
            "",
            ChannelIdentity.sanitizeUsername(SupportedSite.STRIPCHAT, "https://stripchat.com.attacker.example/model")
        )
    }

    @Test
    fun `channel validation rejects invalid site, empty username, negative duration, and duplicates`() {
        assertNotNull(
            ChannelIdentity.validateChannelInput("unknown", "alice", 720, 30, 20, 0)
        )
        assertNotNull(
            ChannelIdentity.validateChannelInput("chaturbate", "!!!", 720, 30, 20, 0)
        )
        assertNotNull(
            ChannelIdentity.validateChannelInput("chaturbate", "alice", 720, 30, -1, 0)
        )
        assertNotNull(
            ChannelIdentity.validateChannelInput(
                "chaturbate", "alice", 720, 30, 20, 0,
                existingIds = setOf("chaturbate__alice")
            )
        )
        assertNull(
            ChannelIdentity.validateChannelInput("stripchat", "alice_2", 1080, 60, 0, 500)
        )
    }

    @Test
    fun `encode and decode preserve exact nanosecond timestamps and explicit zero duration`() {
        val initJson = EngineJsonCodec.encodeEngineConfig(
            EngineInitConfig(
                recordingRoot = "/data/user/0/io.github.leaenojqdo.kiwacapture/files/kiwacapture/staging",
                intervalMinutes = 2,
                framerate = 60,
                resolution = 1080,
                cookies = "cf_clearance=secret123"
            )
        )
        assertTrue(initJson.contains(""""recording_root":"""))
        assertTrue(initJson.contains(""""interval":2"""))

        val chJson = EngineJsonCodec.encodeChannelConfig(
            ChannelConfig(
                id = "chaturbate__demo",
                site = SupportedSite.CHATURBATE,
                username = "demo",
                enabled = true,
                resolution = 720,
                framerate = 30,
                maxDurationMinutes = 0,
                maxFilesizeMb = 0,
                createdAtEpochSec = 1700000000L
            )
        )
        assertTrue(chJson.contains(""""max_duration":0"""))
        assertTrue(chJson.contains(""""is_paused":false"""))

        val exactNanos = 1734567890123456789L
        val filesJson = """{"version":1,"files":[{"name":"demo_2026-01-01_00-00-00.ts","size":4096,"modified_at":$exactNanos}]}"""
        val decoded = EngineJsonCodec.decodeStagedFiles(filesJson, isRecovery = false)
        assertEquals(1, decoded.version)
        assertEquals(1, decoded.files.size)
        assertEquals(4096L, decoded.files[0].sizeBytes)
        assertEquals(exactNanos, decoded.files[0].modifiedAtNanos)
    }

    @Test
    fun `snapshot distinguishes finalizing, paused, monitoring, and recording`() {
        val snap = EngineJsonCodec.decodeSnapshot(
            """
            {
              "version": 1,
              "channels": [
                {"id":"chaturbate__a","site":"chaturbate","username":"a","status":"recording","online":true,"paused":false,"finalizing":false},
                {"id":"chaturbate__b","site":"chaturbate","username":"b","status":"finalizing","online":true,"paused":false,"finalizing":true},
                {"id":"stripchat__c","site":"stripchat","username":"c","status":"paused","online":false,"paused":true,"finalizing":false},
                {"id":"stripchat__d","site":"stripchat","username":"d","status":"offline","online":false,"paused":false,"finalizing":false}
              ]
            }
            """.trimIndent()
        )
        val byId = snap.channels.associateBy { it.id }
        assertEquals(ChannelVisualStatus.RECORDING, byId["chaturbate__a"]?.status)
        assertEquals(ChannelVisualStatus.FINALIZING, byId["chaturbate__b"]?.status)
        assertEquals(ChannelVisualStatus.PAUSED, byId["stripchat__c"]?.status)
        assertEquals(ChannelVisualStatus.MONITORING, byId["stripchat__d"]?.status)
    }

    @Test
    fun `log redactor removes cookies, tokens, pd keys, and exact runtime secrets`() {
        val line = "GET failed Cookie: session=abc; cf_clearance=xyz987 stripchat_pd_key=my_super_key rawsecretvalue"
        val redacted = LogRedactor.redact(line, activeSecrets = listOf("rawsecretvalue"))
        assertTrue(!redacted.contains("xyz987"))
        assertTrue(!redacted.contains("my_super_key"))
        assertTrue(!redacted.contains("rawsecretvalue"))
        assertTrue(redacted.contains("[REDACTADO]"))
    }

    @Test
    fun `isolated service profiles encode separately without leaking stripchat cookies into legacy field`() {
        val json = EngineJsonCodec.encodeEngineConfig(
            EngineInitConfig(
                recordingRoot = "/staging",
                chaturbateCookies = "cb_sess=cb123",
                chaturbateUserAgent = "CB-UA/1.0",
                stripchatCookies = "sc_sess=sc456",
                stripchatUserAgent = "SC-UA/2.0",
                stripchatDomain = "https://stripchat.example/"
            )
        )
        assertTrue(json.contains(""""cookies":"cb_sess=cb123""""))
        assertTrue(json.contains(""""chaturbate_cookies":"cb_sess=cb123""""))
        assertTrue(json.contains(""""user_agent":"CB-UA\/1.0"""") || json.contains(""""user_agent":"CB-UA/1.0""""))
        assertTrue(json.contains(""""chaturbate_user_agent":"CB-UA\/1.0"""") || json.contains(""""chaturbate_user_agent":"CB-UA/1.0""""))
        assertTrue(json.contains(""""stripchat_cookies":"sc_sess=sc456""""))
        assertTrue(json.contains(""""stripchat_user_agent":"SC-UA\/2.0"""") || json.contains(""""stripchat_user_agent":"SC-UA/2.0""""))
        assertTrue(json.contains(""""stripchat_domain":"https:\/\/stripchat.example\/"""") || json.contains(""""stripchat_domain":"https://stripchat.example/""""))

        val scOnlyJson = EngineJsonCodec.encodeEngineConfig(
            EngineInitConfig(
                recordingRoot = "/staging",
                stripchatCookies = "sc_only=secret789"
            )
        )
        assertTrue(!scOnlyJson.contains(""""cookies":"""))
        assertTrue(!scOnlyJson.contains(""""chaturbate_cookies":"""))
        assertTrue(scOnlyJson.contains(""""stripchat_cookies":"sc_only=secret789""""))
    }

    @Test
    fun `encodeBrowserRecovery serializes stripchat recovery payload accurately`() {
        val json = EngineJsonCodec.encodeBrowserRecovery(
            channelId = "stripchat__model1",
            username = "model1",
            playlistUrl = "https://media-hls.doppiocdn.com/b-hls-01/123/123.m3u8?playlistType=lowLatency",
            resourceUrls = listOf(
                "https://stripchat.com/model1",
                "https://edge-hls.doppiocdn.net/hls/123/master/123_auto.m3u8"
            ),
            pageTitle = "model1 live"
        )
        assertTrue(json.contains(""""channel_id":"stripchat__model1""""))
        assertTrue(json.contains(""""site":"stripchat""""))
        assertTrue(json.contains(""""username":"model1""""))
        assertTrue(json.contains("media-hls.doppiocdn.com"))
        assertTrue(json.contains("edge-hls.doppiocdn.net"))
        assertTrue(json.contains(""""page_title":"model1 live""""))
    }

    @Test
    fun `browser recovery carries scoped WebView cookie attributes`() {
        val json = EngineJsonCodec.encodeBrowserRecovery(
            channelId = "stripchat__model1",
            username = "model1",
            playlistUrl = "https://media-hls.doppiocdn.net/hls/model1/master.m3u8",
            resourceUrls = listOf("https://media-hls.doppiocdn.net/hls/model1/segment.ts"),
            requestContext = StripchatBrowserRequestContext(
                topLevelUrl = "https://stripchat.com/model1",
                referer = "https://stripchat.com/model1",
                origin = "https://stripchat.com",
                userAgent = "WebView-Test-UA",
                allowThirdPartyCookies = true,
                cookieInfoSupported = true,
                cookies = listOf(
                    StripchatBrowserCookieSnapshot(
                        sourceUrl = "https://media-hls.doppiocdn.net/hls/model1/master.m3u8",
                        setCookieInfo = "media_session=private; Domain=.doppiocdn.net; Path=/hls/model1; Secure; SameSite=None"
                    )
                )
            )
        )
        assertTrue(json.contains("WebView-Test-UA"))
        assertTrue(json.contains("source_url"))
        val context = JSONObject(json).getJSONObject("request_context")
        val cookie = context.getJSONArray("cookies").getJSONObject(0)
        assertEquals(
            "media_session=private; Domain=.doppiocdn.net; Path=/hls/model1; Secure; SameSite=None",
            cookie.getString("set_cookie_info")
        )
    }

    @Test
    fun `log redactor removes isolated cookie keys and pkey query parameters`() {
        val line = """chaturbate_cookies="cb=secretA" stripchat_cookies=sc=secretB https://media-hls.doppiocdn.com/a.m3u8?psch=v2&pkey=superpkey123&x=1"""
        val redacted = LogRedactor.redact(line)
        assertTrue(!redacted.contains("secretA"))
        assertTrue(!redacted.contains("secretB"))
        assertTrue(!redacted.contains("superpkey123"))
        assertTrue(redacted.contains("[REDACTADO]"))
    }

    @Test
    fun `snapshot detects newly classified http, mouflon, tls, and dns errors`() {
        val snap = EngineJsonCodec.decodeSnapshot(
            """
            {
              "version": 1,
              "channels": [
                {"id":"stripchat__a","site":"stripchat","username":"a","status":"error","online":false,"paused":false,"finalizing":false,"logs":["HTTP 429 rate limited"]},
                {"id":"stripchat__b","site":"stripchat","username":"b","status":"error","online":false,"paused":false,"finalizing":false,"logs":["MOUFLON decryption failed"]},
                {"id":"stripchat__c","site":"stripchat","username":"c","status":"error","online":false,"paused":false,"finalizing":false,"logs":["TLS verification error"]},
                {"id":"stripchat__d","site":"stripchat","username":"d","status":"error","online":false,"paused":false,"finalizing":false,"logs":["DNS resolution failed"]},
                {"id":"chaturbate__e","site":"chaturbate","username":"e","status":"error","online":false,"paused":false,"finalizing":false,"logs":["HTTP 401 unauthorized"]}
              ]
            }
            """.trimIndent()
        )
        val byId = snap.channels.associateBy { it.id }
        assertEquals(ChannelVisualStatus.ERROR, byId["stripchat__a"]?.status)
        assertEquals(ChannelVisualStatus.ERROR, byId["stripchat__b"]?.status)
        assertEquals(ChannelVisualStatus.ERROR, byId["stripchat__c"]?.status)
        assertEquals(ChannelVisualStatus.ERROR, byId["stripchat__d"]?.status)
        assertEquals(ChannelVisualStatus.ERROR, byId["chaturbate__e"]?.status)
    }
}
