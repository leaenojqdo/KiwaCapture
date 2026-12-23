package io.github.leaenojqdo.kiwacapture

import io.github.leaenojqdo.kiwacapture.engine.EngineJsonCodec
import io.github.leaenojqdo.kiwacapture.engine.JsInspectionSnapshot
import io.github.leaenojqdo.kiwacapture.engine.JsResourceEntry
import io.github.leaenojqdo.kiwacapture.engine.JsVideoEntry
import io.github.leaenojqdo.kiwacapture.engine.RecoveryCandidate
import io.github.leaenojqdo.kiwacapture.engine.RecoveryDiagnostics
import io.github.leaenojqdo.kiwacapture.engine.RecoveryResourceSource
import io.github.leaenojqdo.kiwacapture.engine.RejectionReason
import io.github.leaenojqdo.kiwacapture.engine.StripchatRecoveryAnalyzer
import io.github.leaenojqdo.kiwacapture.engine.StripchatRecoveryCollector
import io.github.leaenojqdo.kiwacapture.ui.screens.RecoverySubmitState
import io.github.leaenojqdo.kiwacapture.ui.screens.canSubmitStripchatRecovery
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class StripchatRecoveryAnalyzerTest {

    @Test
    fun `identifies valid doppiocdn m3u8 playlists and scores media-hls root higher`() {
        val edgeMaster = StripchatRecoveryAnalyzer.classifyAndScorePlaylist(
            "https://edge-hls.doppiocdn.net/hls/123456/master/123456_auto.m3u8?playlistType=lowLatency"
        )
        val mediaRoot = StripchatRecoveryAnalyzer.classifyAndScorePlaylist(
            "https://media-hls.doppiocdn.com/b-hls-01/123456/123456.m3u8?playlistType=lowLatency&psch=v2&pkey=superSecretKey"
        )
        val harObservedDomain = StripchatRecoveryAnalyzer.classifyAndScorePlaylist(
            "https://media-hls.doppiocdn.media/b-hls-01/123456/123456.m3u8?playlistType=lowLatency"
        )
        assertTrue(edgeMaster.isCandidate)
        assertTrue(mediaRoot.isCandidate)
        assertTrue(harObservedDomain.isCandidate)
        assertTrue(StripchatRecoveryAnalyzer.isAllowedEcosystemUrl("https://media-hls.doppiocdn.media/b-hls-01/123456/segment.mp4"))
        assertTrue(mediaRoot.score > edgeMaster.score)
        assertNull(mediaRoot.rejectionReason)
        assertNull(harObservedDomain.rejectionReason)
    }

    @Test
    fun `rejects non-https, invalid, blob, spoofed, and chaturbate hosts`() {
        val cases = listOf(
            "http://media-hls.doppiocdn.com/b-hls-01/1/1.m3u8" to RejectionReason.NON_HTTPS,
            "blob:https://stripchat.com/9f2a1b" to RejectionReason.BLOB_OR_MSE_SCHEME,
            "mediasource:https://stripchat.com/abc" to RejectionReason.BLOB_OR_MSE_SCHEME,
            "javascript:alert(1)" to RejectionReason.INVALID_URL,
            "not a url\nwith newline" to RejectionReason.INVALID_URL,
            "https://evil-doppiocdn.com/b-hls-01/1/1.m3u8" to RejectionReason.DISALLOWED_HOST,
            "https://doppiocdn.com.attacker.example/1.m3u8" to RejectionReason.DISALLOWED_HOST,
            "https://doppiocdn.media.attacker.example/b-hls-01/1/1.m3u8" to RejectionReason.DISALLOWED_HOST,
            "https://edge-hls.live.mmcdn.com/live-hls/amlst:cb/playlist.m3u8" to RejectionReason.DISALLOWED_HOST,
            "https://stripchat.com/api/front/v2/models/username/alice/cam" to RejectionReason.API_OR_PAGE,
            "https://stripchat.com/alice" to RejectionReason.API_OR_PAGE
        )
        for ((url, expectedReason) in cases) {
            val eval = StripchatRecoveryAnalyzer.classifyAndScorePlaylist(url)
            assertFalse("Expected rejection for $url", eval.isCandidate)
            assertEquals("Unexpected reason for $url", expectedReason, eval.rejectionReason)
        }
    }

    @Test
    fun `rejects media segments, init segments, and static assets as playlist candidates`() {
        val segments = listOf(
            "https://media-hls.doppiocdn.com/b-hls-01/123/123_720p_h264_init_1.mp4",
            "https://media-hls.doppiocdn.com/b-hls-01/123/123_720p_001.mp4",
            "https://media-hls.doppiocdn.com/b-hls-01/123/123_720p_001.m4s",
            "https://media-hls.doppiocdn.com/b-hls-01/123/123_720p_001.ts",
            "https://media-hls.doppiocdn.com/b-hls-01/123/init-stream0.m4s"
        )
        for (url in segments) {
            val eval = StripchatRecoveryAnalyzer.classifyAndScorePlaylist(url)
            assertFalse("Segment must not be candidate: $url", eval.isCandidate)
            assertTrue(
                eval.rejectionReason == RejectionReason.MEDIA_SEGMENT ||
                    eval.rejectionReason == RejectionReason.INIT_SEGMENT
            )
        }

        val thumb = StripchatRecoveryAnalyzer.classifyAndScorePlaylist(
            "https://img.doppiocdn.net/thumbs/1700000000/123456"
        )
        assertFalse(thumb.isCandidate)
        assertEquals(RejectionReason.STATIC_ASSET, thumb.rejectionReason)

        val css = StripchatRecoveryAnalyzer.classifyAndScorePlaylist(
            "https://media-hls.doppiocdn.com/static/player.js"
        )
        assertFalse(css.isCandidate)
        assertEquals(RejectionReason.STATIC_ASSET, css.rejectionReason)
    }

    @Test
    fun `normalizes urls preserving query parameters and deduplicates reordered queries`() {
        val n1 = StripchatRecoveryAnalyzer.normalizeUrl(
            "  //MEDIA-HLS.doppiocdn.com:443/b-hls-01/123/123.m3u8?pkey=abc123&psch=v2#frag  "
        )
        val n2 = StripchatRecoveryAnalyzer.normalizeUrl(
            "https://media-hls.doppiocdn.com/b-hls-01/123/123.m3u8?psch=v2&pkey=abc123"
        )
        assertEquals("https://media-hls.doppiocdn.com/b-hls-01/123/123.m3u8?pkey=abc123&psch=v2", n1)
        assertNotNull(n2)
        assertEquals(StripchatRecoveryAnalyzer.dedupeKey(n1!!), StripchatRecoveryAnalyzer.dedupeKey(n2!!))

        val relative = StripchatRecoveryAnalyzer.normalizeUrl(
            "/hls/123/123.m3u8?playlistType=lowLatency",
            baseUrl = "https://edge-hls.doppiocdn.net/hls/123/master/index.html"
        )
        assertEquals("https://edge-hls.doppiocdn.net/hls/123/123.m3u8?playlistType=lowLatency", relative)
    }

    @Test
    fun `accepts doppiocdn hls manifest without literal m3u8 suffix only when explicit hls evidence exists`() {
        val manifestWithEvidence = StripchatRecoveryAnalyzer.classifyAndScorePlaylist(
            "https://media-hls.doppiocdn.com/hls/123456/manifest?playlistType=lowLatency&psch=v2&pkey=tok"
        )
        val literalM3u8 = StripchatRecoveryAnalyzer.classifyAndScorePlaylist(
            "https://media-hls.doppiocdn.com/hls/123456/123456.m3u8?playlistType=lowLatency&psch=v2&pkey=tok"
        )
        val vagueCdnUrl = StripchatRecoveryAnalyzer.classifyAndScorePlaylist(
            "https://media-hls.doppiocdn.com/hls/123456/info?foo=bar"
        )

        assertTrue(manifestWithEvidence.isCandidate)
        assertTrue(literalM3u8.isCandidate)
        assertTrue(literalM3u8.score > manifestWithEvidence.score)
        assertFalse(vagueCdnUrl.isCandidate)
        assertEquals(RejectionReason.NOT_HLS_PLAYLIST, vagueCdnUrl.rejectionReason)
    }

    @Test
    fun `sanitizeForDisplay masks sensitive query params and keeps playlistType hint`() {
        val display = StripchatRecoveryAnalyzer.sanitizeForDisplay(
            "https://media-hls.doppiocdn.com/b-hls-01/123/123.m3u8?playlistType=lowLatency&psch=v2&pkey=VERY_SECRET_PKEY&token=TOK999"
        )
        assertTrue(display.contains("media-hls.doppiocdn.com/b-hls-01/123/123.m3u8"))
        assertTrue(display.contains("playlistType=lowLatency"))
        assertFalse(display.contains("VERY_SECRET_PKEY"))
        assertFalse(display.contains("TOK999"))
        assertFalse(display.contains("pkey="))
    }

    @Test
    fun `collector parses quoted or direct js inspection results, deduplicates, and prioritizes playlist plus segments within 64 cap`() {
        val quotedJs = "\"{\\\"pageUrl\\\":\\\"https://stripchat.com/demo\\\",\\\"pageTitle\\\":\\\"demo live\\\",\\\"resources\\\":[{\\\"name\\\":\\\"https://media-hls.doppiocdn.com/b-hls-01/123/123_720p_001.mp4\\\",\\\"initiatorType\\\":\\\"fetch\\\"},{\\\"name\\\":\\\"https://media-hls.doppiocdn.com/b-hls-01/123/123.m3u8?psch=v2&pkey=secret123\\\",\\\"initiatorType\\\":\\\"fetch\\\"}],\\\"videos\\\":[{\\\"currentSrc\\\":\\\"blob:https://stripchat.com/abc\\\",\\\"readyState\\\":4,\\\"paused\\\":false}]}\""
        val parsed = StripchatRecoveryAnalyzer.parseJsInspectionResult(quotedJs)
        assertNull(parsed.errorMessage)
        assertEquals("demo live", parsed.pageTitle)
        assertEquals(2, parsed.resources.size)
        assertEquals(1, parsed.videos.size)

        val collector = StripchatRecoveryCollector()
        // Add 80 harmless Stripchat page URLs to try to crowd out playlist/segment
        for (i in 1..80) {
            collector.recordResource("https://stripchat.com/assets/chunk-$i", RecoveryResourceSource.INTERCEPT)
        }
        collector.ingestJsInspection(parsed)
        // Re-ingest exact duplicate with reordered query params
        collector.ingestJsInspection(
            JsInspectionSnapshot(
                pageUrl = "https://stripchat.com/demo",
                resources = listOf(
                    JsResourceEntry("https://media-hls.doppiocdn.com/b-hls-01/123/123.m3u8?pkey=secret123&psch=v2", "fetch")
                ),
                videos = listOf(JsVideoEntry(currentSrc = "blob:https://stripchat.com/abc", readyState = 4, paused = false))
            )
        )

        val snap = collector.snapshot()
        assertEquals(1, snap.candidatePlaylistCount)
        assertEquals(2, snap.mediaResourcesCount)
        assertTrue(snap.sawBlobVideoSource)
        assertEquals(1, snap.videoElementCount)
        assertEquals("demo live", snap.pageTitle)
        assertTrue(snap.observedResourceUrls.size <= StripchatRecoveryAnalyzer.MAX_OBSERVED_URLS)
        assertEquals(snap.bestCandidate?.url, snap.observedResourceUrls.first())
        assertTrue(snap.observedResourceUrls.any { it.endsWith("123_720p_001.mp4") })
        assertEquals(RecoveryResourceSource.PERFORMANCE_API, snap.bestCandidate?.source)
        assertNotNull(snap.lastDiscardReason)
    }

    @Test
    fun `collector reserves recovery payload capacity for segments when HLS reload candidates exceed cap`() {
        val collector = StripchatRecoveryCollector()
        // LL-HLS updates make the same playlist appear as many distinct
        // candidates. This mirrors the recovery dialog showing >64 playlists.
        for (i in 1..232) {
            collector.recordResource(
                "https://media-hls.doppiocdn.media/b-hls-17/115716302/115716302_480p.m3u8?playlistType=lowLatency&pkey=secret&psch=v2&_HLS_msn=$i",
                RecoveryResourceSource.INTERCEPT,
                "fetch"
            )
        }
        val matchingSegment =
            "https://media-hls.doppiocdn.media/b-hls-17/115716302/115716302_480p_h264_628_token_1797835699_part0.mp4"
        collector.recordResource(matchingSegment, RecoveryResourceSource.INTERCEPT, "video")

        val snapshot = collector.snapshot()
        assertTrue(snapshot.candidatePlaylistCount > StripchatRecoveryAnalyzer.MAX_OBSERVED_URLS)
        assertNotNull(snapshot.bestCandidate)
        assertEquals(snapshot.bestCandidate?.url, snapshot.observedResourceUrls.first())
        assertTrue(
            "matching media segment must survive the 64-URL cap",
            matchingSegment in snapshot.observedResourceUrls
        )
        assertTrue(snapshot.observedResourceUrls.size <= StripchatRecoveryAnalyzer.MAX_OBSERVED_URLS)
    }

    @Test
    fun `canSubmitStripchatRecovery gates empty, sending, accepted, and failed states`() {
        val empty = RecoveryDiagnostics()
        assertFalse(canSubmitStripchatRecovery(empty, RecoverySubmitState.Idle))

        val candidate = RecoveryCandidate(
            url = "https://media-hls.doppiocdn.com/b-hls-01/1/1.m3u8",
            score = 400,
            source = RecoveryResourceSource.PERFORMANCE_API,
            sanitizedDisplay = "media-hls.doppiocdn.com/b-hls-01/1/1.m3u8",
            hasExplicitM3u8 = true
        )
        val ready = RecoveryDiagnostics(candidatePlaylistCount = 1, bestCandidate = candidate)
        assertTrue(canSubmitStripchatRecovery(ready, RecoverySubmitState.Idle))
        assertFalse(canSubmitStripchatRecovery(ready, RecoverySubmitState.Sending))
        assertFalse(canSubmitStripchatRecovery(ready, RecoverySubmitState.AcceptedByBridge(candidate.url)))
        assertTrue(canSubmitStripchatRecovery(ready, RecoverySubmitState.Failed("engine stopped")))

        val newerCandidate = ready.copy(
            bestCandidate = candidate.copy(url = "https://media-hls.doppiocdn.com/b-hls-02/1/1.m3u8")
        )
        assertTrue(canSubmitStripchatRecovery(newerCandidate, RecoverySubmitState.AcceptedByBridge(candidate.url)))
    }

    @Test
    fun `encodeBrowserRecovery strictly preserves existing 6-field AAR payload contract and caps at 64`() {
        val dupAndOverflow = (1..80).map { "https://stripchat.com/r/$it" } + "https://stripchat.com/r/1"
        val jsonStr = EngineJsonCodec.encodeBrowserRecovery(
            channelId = "stripchat__demo",
            username = "demo",
            playlistUrl = "https://media-hls.doppiocdn.com/b-hls-01/1/1.m3u8?playlistType=lowLatency",
            resourceUrls = dupAndOverflow,
            pageTitle = "demo live"
        )
        val obj = JSONObject(jsonStr)
        val keys = obj.keys().asSequence().toSet()
        assertEquals(
            setOf("channel_id", "site", "username", "playlist_url", "resource_urls", "page_title"),
            keys
        )
        assertEquals("stripchat", obj.getString("site"))
        assertEquals(64, obj.getJSONArray("resource_urls").length())
    }
}
