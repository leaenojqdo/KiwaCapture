package io.github.leaenojqdo.kiwacapture.engine

import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener
import java.net.URI
import java.util.Locale

enum class RecoveryResourceSource {
    INTERCEPT,
    PERFORMANCE_API,
    VIDEO_ELEMENT
}

enum class RejectionReason(val shortLabel: String) {
    INVALID_URL("URL inválida"),
    BLOB_OR_MSE_SCHEME("blob:/MSE sin URL HTTP"),
    NON_HTTPS("no HTTPS"),
    DISALLOWED_HOST("host no permitido"),
    NON_CDN_HOST("no CDN doppiocdn"),
    INIT_SEGMENT("segmento _init_"),
    MEDIA_SEGMENT("segmento multimedia"),
    STATIC_ASSET("imagen/asset estático"),
    API_OR_PAGE("API o página"),
    NOT_HLS_PLAYLIST("sin formato HLS")
}

data class PlaylistEvaluation(
    val normalizedUrl: String?,
    val isCandidate: Boolean,
    val score: Int,
    val rejectionReason: RejectionReason?
)

data class RecoveryCandidate(
    val url: String,
    val score: Int,
    val source: RecoveryResourceSource,
    val sanitizedDisplay: String,
    val hasExplicitM3u8: Boolean
)

data class JsResourceEntry(
    val url: String,
    val initiatorType: String = ""
)

data class JsVideoEntry(
    val currentSrc: String = "",
    val src: String = "",
    val readyState: Int = 0,
    val paused: Boolean = true
)

data class JsInspectionSnapshot(
    val pageUrl: String = "",
    val pageTitle: String = "",
    val resources: List<JsResourceEntry> = emptyList(),
    val videos: List<JsVideoEntry> = emptyList(),
    val errorMessage: String? = null
)

data class RecoveryDiagnostics(
    val totalInspected: Int = 0,
    val mediaResourcesCount: Int = 0,
    val candidatePlaylistCount: Int = 0,
    val bestCandidate: RecoveryCandidate? = null,
    val observedResourceUrls: List<String> = emptyList(),
    val discardReasonCounts: Map<RejectionReason, Int> = emptyMap(),
    val lastDiscardReason: String? = null,
    val videoElementCount: Int = 0,
    val sawBlobVideoSource: Boolean = false,
    val pageTitle: String = ""
)

/**
 * Pure Kotlin analyzer/collector for Stripchat WebView recovery resources.
 *
 * Strictly enforces HTTPS and exact/subdomain host allowlists matching the Go
 * `stripchat.SubmitBrowserRecovery` contract (`stripchat.com`, `doppiocdn.com`,
 * `doppiocdn.net`, observed `doppiocdn.media`, and `strpst.com`; playlist URLs are restricted to DoppioCDN suffixes).
 * Never exposes tokens, pkey values, or cookies in display strings.
 */
object StripchatRecoveryAnalyzer {
    const val MAX_OBSERVED_URLS = 64
    private const val MAX_SEEN_KEYS = 256

    private val ecosystemSuffixes = listOf(
        "stripchat.com",
        "doppiocdn.com",
        "doppiocdn.net",
        "doppiocdn.media",
        "strpst.com"
    )

    private val cdnSuffixes = listOf(
        "doppiocdn.com",
        "doppiocdn.net",
        "doppiocdn.media"
    )

    private val segmentExtensions = listOf(
        ".ts", ".m4s", ".mp4", ".cmfv", ".cmfa", ".fmp4", ".aac", ".mp3", ".webm", ".m4a", ".vtt"
    )

    private val staticExtensions = listOf(
        ".jpg", ".jpeg", ".png", ".webp", ".gif", ".svg", ".ico",
        ".css", ".js", ".mjs", ".woff", ".woff2", ".ttf", ".otf",
        ".map", ".wasm", ".avif"
    )

    private val rootNumericM3u8Regex = Regex("^\\d+\\.m3u8$")
    private val qualityPlaylistRegex = Regex("_(?:160p|240p|360p|480p|540p|720p|1080p|1440p|2160p)\\.")
    private val initSegmentRegex = Regex("(?:^|/|_)init(?:[_.-]|$)")
    private val safeQueryKeys = setOf("playlisttype")

    /**
     * JavaScript snippet run via `WebView.evaluateJavascript`.
     * Read-only: inspects PerformanceResourceTiming entries and `<video>` elements
     * without hooking network APIs or exposing cookies/storage/JS bridges.
     */
    const val INSPECTION_JS: String = """
        (function() {
            try {
                var perf = (typeof performance !== 'undefined' && performance.getEntriesByType)
                    ? performance.getEntriesByType('resource')
                    : [];
                var maxPerf = 150;
                var start = perf.length > maxPerf ? perf.length - maxPerf : 0;
                var resources = [];
                for (var i = start; i < perf.length; i++) {
                    var entry = perf[i];
                    if (entry && entry.name) {
                        resources.push({
                            name: String(entry.name),
                            initiatorType: entry.initiatorType ? String(entry.initiatorType) : ''
                        });
                    }
                }
                var videos = [];
                var videoNodes = document.querySelectorAll('video');
                for (var j = 0; j < videoNodes.length; j++) {
                    var v = videoNodes[j];
                    videos.push({
                        currentSrc: v.currentSrc ? String(v.currentSrc) : '',
                        src: v.src ? String(v.src) : '',
                        readyState: typeof v.readyState === 'number' ? v.readyState : 0,
                        paused: !!v.paused
                    });
                    var sources = v.querySelectorAll('source');
                    for (var k = 0; k < sources.length; k++) {
                        if (sources[k].src) {
                            resources.push({
                                name: String(sources[k].src),
                                initiatorType: 'video'
                            });
                        }
                    }
                }
                return {
                    pageUrl: String(location.href || ''),
                    pageTitle: String(document.title || ''),
                    resources: resources,
                    videos: videos
                };
            } catch (err) {
                return {
                    pageUrl: '',
                    pageTitle: '',
                    resources: [],
                    videos: [],
                    error: String(err && err.message ? err.message : err)
                };
            }
        })();
    """

    fun normalizeUrl(raw: String, baseUrl: String? = null): String? {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return null
        if (trimmed.any { it == '\r' || it == '\n' || it == '\t' || it.code < 0x20 }) return null

        val candidate = when {
            trimmed.startsWith("//") -> "https:$trimmed"
            trimmed.startsWith("http://", ignoreCase = true) ||
                trimmed.startsWith("https://", ignoreCase = true) -> trimmed
            trimmed.contains("://") ||
                trimmed.startsWith("blob:", ignoreCase = true) ||
                trimmed.startsWith("data:", ignoreCase = true) ||
                trimmed.startsWith("javascript:", ignoreCase = true) -> return null
            !baseUrl.isNullOrBlank() -> runCatching {
                URI(baseUrl.trim()).resolve(trimmed).toString()
            }.getOrNull() ?: return null
            else -> return null
        }

        val uri = runCatching { URI(candidate) }.getOrNull() ?: return null
        val scheme = uri.scheme?.lowercase(Locale.US) ?: return null
        val host = uri.host?.lowercase(Locale.US)?.trimEnd('.') ?: return null
        if (host.isEmpty()) return null
        if (uri.userInfo != null) return null

        val normalizedPort = when {
            uri.port == -1 -> ""
            scheme == "https" && uri.port == 443 -> ""
            scheme == "http" && uri.port == 80 -> ""
            else -> ":${uri.port}"
        }
        val path = uri.rawPath.orEmpty()
        val query = uri.rawQuery?.let { if (it.isNotEmpty()) "?$it" else "" }.orEmpty()
        return "$scheme://$host$normalizedPort$path$query"
    }

    /** Builds a secret-free key for duplicate detection while preserving query values in payloads. */
    fun dedupeKey(normalizedUrl: String): String {
        val uri = runCatching { URI(normalizedUrl) }.getOrNull() ?: return normalizedUrl
        val scheme = uri.scheme?.lowercase(Locale.US).orEmpty()
        val host = uri.host?.lowercase(Locale.US).orEmpty()
        val path = uri.rawPath.orEmpty()
        val query = uri.rawQuery.orEmpty()
        if (query.isEmpty()) return "$scheme://$host$path"
        val sortedParams = query.split('&')
            .filter { it.isNotEmpty() }
            .sorted()
            .joinToString("&")
        return "$scheme://$host$path?$sortedParams"
    }

    fun isAllowedEcosystemUrl(rawUrl: String): Boolean {
        val uri = runCatching { URI(rawUrl) }.getOrNull() ?: return false
        if (!uri.scheme.equals("https", ignoreCase = true)) return false
        val host = uri.host?.lowercase(Locale.US)?.trimEnd('.') ?: return false
        return matchesAnySuffix(host, ecosystemSuffixes)
    }

    fun isAllowedCdnHost(host: String): Boolean {
        return matchesAnySuffix(host.lowercase(Locale.US).trimEnd('.'), cdnSuffixes)
    }

    private fun matchesAnySuffix(host: String, suffixes: List<String>): Boolean {
        if (host.isEmpty()) return false
        return suffixes.any { suffix -> host == suffix || host.endsWith(".$suffix") }
    }

    fun classifyAndScorePlaylist(rawUrl: String, baseUrl: String? = null): PlaylistEvaluation {
        val trimmed = rawUrl.trim()
        if (trimmed.isEmpty()) {
            return PlaylistEvaluation(null, false, -1, RejectionReason.INVALID_URL)
        }
        if (trimmed.startsWith("blob:", ignoreCase = true) || trimmed.startsWith("mediasource:", ignoreCase = true)) {
            return PlaylistEvaluation(null, false, -1, RejectionReason.BLOB_OR_MSE_SCHEME)
        }

        val normalized = normalizeUrl(trimmed, baseUrl)
            ?: return PlaylistEvaluation(null, false, -1, RejectionReason.INVALID_URL)
        val uri = runCatching { URI(normalized) }.getOrNull()
            ?: return PlaylistEvaluation(null, false, -1, RejectionReason.INVALID_URL)

        val scheme = uri.scheme?.lowercase(Locale.US).orEmpty()
        if (scheme != "https") {
            return PlaylistEvaluation(normalized, false, -1, RejectionReason.NON_HTTPS)
        }

        val host = uri.host?.lowercase(Locale.US)?.trimEnd('.').orEmpty()
        if (!matchesAnySuffix(host, ecosystemSuffixes)) {
            return PlaylistEvaluation(normalized, false, -1, RejectionReason.DISALLOWED_HOST)
        }
        if (!isAllowedCdnHost(host)) {
            val pathLower = uri.rawPath.orEmpty().lowercase(Locale.US)
            val reason = if (staticExtensions.any { pathLower.endsWith(it) }) {
                RejectionReason.STATIC_ASSET
            } else if (pathLower.contains("/api/") || !pathLower.contains(".m3u8")) {
                RejectionReason.API_OR_PAGE
            } else {
                RejectionReason.NON_CDN_HOST
            }
            return PlaylistEvaluation(normalized, false, -1, reason)
        }

        val pathRaw = uri.rawPath.orEmpty()
        val pathLower = pathRaw.lowercase(Locale.US)
        val fileName = pathLower.substringAfterLast('/')
        val queryLower = uri.rawQuery.orEmpty().lowercase(Locale.US)

        if (fileName.contains("_init_") || initSegmentRegex.containsMatchIn(fileName) && !fileName.endsWith(".m3u8")) {
            return PlaylistEvaluation(normalized, false, -1, RejectionReason.INIT_SEGMENT)
        }
        if (segmentExtensions.any { pathLower.endsWith(it) }) {
            return PlaylistEvaluation(normalized, false, -1, RejectionReason.MEDIA_SEGMENT)
        }
        if (staticExtensions.any { pathLower.endsWith(it) } ||
            (host.startsWith("img.") && pathLower.contains("/thumbs/"))
        ) {
            return PlaylistEvaluation(normalized, false, -1, RejectionReason.STATIC_ASSET)
        }

        val endsWithM3u8 = pathLower.endsWith(".m3u8")
        val hasHlsHintWithoutSuffix = !endsWithM3u8 && hasNonSuffixHlsPlaylistEvidence(host, pathLower, queryLower)
        if (!endsWithM3u8 && !hasHlsHintWithoutSuffix) {
            return PlaylistEvaluation(normalized, false, -1, RejectionReason.NOT_HLS_PLAYLIST)
        }

        var score = if (endsWithM3u8) 100 else 40
        if (host.contains("media-hls.")) score += 200
        if (host.contains("edge-hls.")) score -= 25
        if (host.startsWith("b-hls-") || host.startsWith("b-")) score += 60
        if (endsWithM3u8 && rootNumericM3u8Regex.matches(fileName)) score += 100
        if (qualityPlaylistRegex.containsMatchIn(fileName)) score += 25
        if (queryLower.contains("playlisttype=lowlatency")) score += 50
        if (queryLower.contains("psch=v2")) score += 10
        if (queryLower.contains("pkey=")) score += 100
        if (queryLower.contains("_hls_msn=")) score += 10

        return PlaylistEvaluation(normalized, true, score, null)
    }

    /**
     * Recognizes Stripchat `doppiocdn` HLS playlist/manifest URLs that omit a literal
     * `.m3u8` suffix at the end of the path (e.g. manifest endpoints carrying explicit
     * HLS format or `playlistType=lowLatency` / `psch=v2` + `pkey=` query hints).
     */
    private fun hasNonSuffixHlsPlaylistEvidence(
        host: String,
        pathLower: String,
        queryLower: String
    ): Boolean {
        val isHlsHost = host.contains("media-hls.") ||
            host.contains("edge-hls.") ||
            host.startsWith("b-hls-") ||
            host.contains("/hls/") ||
            pathLower.contains("/hls/")
        if (!isHlsHost) return false

        if (pathLower.contains(".m3u8/")) return true
        val hasManifestPath = pathLower.contains("/playlist") ||
            pathLower.contains("/manifest") ||
            pathLower.contains("/master")
        val hasHlsQuery = queryLower.contains("playlisttype=lowlatency") ||
            queryLower.contains("format=hls") ||
            (queryLower.contains("psch=v2") && queryLower.contains("pkey="))
        return hasHlsQuery && (hasManifestPath || pathLower.contains("/hls/"))
    }

    fun isMediaResource(normalizedUrl: String, initiatorType: String = ""): Boolean {
        val uri = runCatching { URI(normalizedUrl) }.getOrNull() ?: return false
        val host = uri.host?.lowercase(Locale.US).orEmpty()
        val pathLower = uri.rawPath.orEmpty().lowercase(Locale.US)
        val initLower = initiatorType.lowercase(Locale.US)
        if (!matchesAnySuffix(host, ecosystemSuffixes)) return false
        if (isAllowedCdnHost(host)) {
            if (pathLower.endsWith(".m3u8")) return true
            if (segmentExtensions.any { pathLower.endsWith(it) }) return true
            if (host.startsWith("img.") && pathLower.contains("/thumbs/")) return true
            if (hasNonSuffixHlsPlaylistEvidence(host, pathLower, uri.rawQuery.orEmpty().lowercase(Locale.US))) return true
        }
        return initLower == "video" || initLower == "media"
    }

    fun isCdnSegmentResource(normalizedUrl: String): Boolean {
        val uri = runCatching { URI(normalizedUrl) }.getOrNull() ?: return false
        if (!uri.scheme.equals("https", ignoreCase = true)) return false
        val host = uri.host?.lowercase(Locale.US).orEmpty()
        val pathLower = uri.rawPath.orEmpty().lowercase(Locale.US)
        return isAllowedCdnHost(host) && segmentExtensions.any { pathLower.endsWith(it) }
    }

    /** Formats a URL for on-screen diagnostics without exposing query tokens, pkey, or cookies. */
    fun sanitizeForDisplay(rawUrl: String): String {
        val uri = runCatching { URI(rawUrl) }.getOrNull() ?: return "(URL no válida)"
        val host = uri.host?.lowercase(Locale.US).orEmpty()
        val path = uri.rawPath.orEmpty()
        val query = uri.rawQuery.orEmpty()
        if (query.isEmpty()) return "$host$path"

        val params = query.split('&').filter { it.isNotEmpty() }
        val kept = mutableListOf<String>()
        var maskedCount = 0
        for (p in params) {
            val eq = p.indexOf('=')
            val key = (if (eq >= 0) p.substring(0, eq) else p).lowercase(Locale.US)
            if (key in safeQueryKeys && eq > 0 && eq < p.lastIndex) {
                kept += "${p.substring(0, eq)}=${p.substring(eq + 1)}"
            } else {
                maskedCount++
            }
        }
        if (maskedCount > 0) {
            kept += "+$maskedCount param. ocultos"
        }
        return if (kept.isEmpty()) "$host$path" else "$host$path?${kept.joinToString("&")}"
    }

    /**
     * Parses the return value from `WebView.evaluateJavascript`.
     * Handles both direct JSON objects (`{"resources":[...]}`) and quoted JSON
     * string literals (`"{\"resources\":[...]}"`), plus `"null"` / empty responses.
     */
    fun parseJsInspectionResult(rawJsResult: String?): JsInspectionSnapshot {
        val trimmed = rawJsResult?.trim().orEmpty()
        if (trimmed.isEmpty() || trimmed == "null" || trimmed == "undefined") {
            return JsInspectionSnapshot()
        }
        return runCatching {
            val unwrapped: Any? = if (trimmed.startsWith("\"")) {
                val decoded = JSONTokener(trimmed).nextValue()
                if (decoded is String) JSONTokener(decoded).nextValue() else decoded
            } else {
                JSONTokener(trimmed).nextValue()
            }
            val obj = unwrapped as? JSONObject ?: return JsInspectionSnapshot()
            val errorMsg = obj.optString("error").takeIf { it.isNotBlank() }
            val resourcesArr = obj.optJSONArray("resources") ?: JSONArray()
            val resources = buildList(resourcesArr.length()) {
                for (i in 0 until resourcesArr.length()) {
                    val item = resourcesArr.optJSONObject(i) ?: continue
                    val name = item.optString("name")
                    if (name.isNotBlank()) {
                        add(
                            JsResourceEntry(
                                url = name,
                                initiatorType = item.optString("initiatorType")
                            )
                        )
                    }
                }
            }
            val videosArr = obj.optJSONArray("videos") ?: JSONArray()
            val videos = buildList(videosArr.length()) {
                for (i in 0 until videosArr.length()) {
                    val item = videosArr.optJSONObject(i) ?: continue
                    add(
                        JsVideoEntry(
                            currentSrc = item.optString("currentSrc"),
                            src = item.optString("src"),
                            readyState = item.optInt("readyState", 0),
                            paused = item.optBoolean("paused", true)
                        )
                    )
                }
            }
            JsInspectionSnapshot(
                pageUrl = obj.optString("pageUrl"),
                pageTitle = obj.optString("pageTitle"),
                resources = resources,
                videos = videos,
                errorMessage = errorMsg
            )
        }.getOrElse { ex ->
            JsInspectionSnapshot(errorMessage = ex.message ?: "Error al interpretar respuesta JS")
        }
    }

    internal fun trimSeenSet(sizeLimit: Int = MAX_SEEN_KEYS): Int = sizeLimit
}

/**
 * Bounded, deduplicating collector fed by both `shouldInterceptRequest` and
 * periodic JS `performance.getEntriesByType('resource')` + `<video>` inspections.
 */
class StripchatRecoveryCollector(
    private val maxObservedUrls: Int = StripchatRecoveryAnalyzer.MAX_OBSERVED_URLS
) {
    private val seenKeys = LinkedHashSet<String>()
    private val observedEcosystemUrls = LinkedHashMap<String, String>()
    private val candidates = LinkedHashMap<String, RecoveryCandidate>()
    private val mediaKeys = LinkedHashSet<String>()
    private val discardCounts = LinkedHashMap<RejectionReason, Int>()
    private var videoElementCount: Int = 0
    private var sawBlobVideoSource: Boolean = false
    private var pageTitle: String = ""

    fun clear() {
        seenKeys.clear()
        observedEcosystemUrls.clear()
        candidates.clear()
        mediaKeys.clear()
        discardCounts.clear()
        videoElementCount = 0
        sawBlobVideoSource = false
        pageTitle = ""
    }

    fun updatePageTitle(title: String) {
        if (title.isNotBlank()) {
            pageTitle = title.trim()
        }
    }

    fun recordResource(
        rawUrl: String,
        source: RecoveryResourceSource,
        initiatorType: String = "",
        baseUrl: String? = null
    ): Boolean {
        val trimmed = rawUrl.trim()
        if (trimmed.isEmpty()) return false

        if (trimmed.startsWith("blob:", ignoreCase = true) || trimmed.startsWith("mediasource:", ignoreCase = true)) {
            if (source == RecoveryResourceSource.VIDEO_ELEMENT) {
                sawBlobVideoSource = true
            }
            val blobKey = "blob:${source.name}"
            if (seenKeys.add(blobKey)) {
                incrementDiscard(RejectionReason.BLOB_OR_MSE_SCHEME)
            }
            return false
        }

        val eval = StripchatRecoveryAnalyzer.classifyAndScorePlaylist(trimmed, baseUrl)
        val normalized = eval.normalizedUrl
        if (normalized == null) {
            val badKey = "invalid:${trimmed.take(64).hashCode()}"
            if (seenKeys.size < StripchatRecoveryAnalyzer.trimSeenSet() && seenKeys.add(badKey)) {
                incrementDiscard(eval.rejectionReason ?: RejectionReason.INVALID_URL)
            }
            return false
        }

        val key = StripchatRecoveryAnalyzer.dedupeKey(normalized)
        val isNew = seenKeys.add(key)
        if (seenKeys.size > StripchatRecoveryAnalyzer.trimSeenSet()) {
            val first = seenKeys.firstOrNull()
            if (first != null && first != key) seenKeys.remove(first)
        }

        val isEcosystemAllowed = StripchatRecoveryAnalyzer.isAllowedEcosystemUrl(normalized)
        if (isEcosystemAllowed && !observedEcosystemUrls.containsKey(key)) {
            observedEcosystemUrls[key] = normalized
            trimObservedOverflow()
        }

        if (isEcosystemAllowed && StripchatRecoveryAnalyzer.isMediaResource(normalized, initiatorType)) {
            mediaKeys.add(key)
        }

        if (eval.isCandidate) {
            val existing = candidates[key]
            val explicitM3u8 = normalized.substringBefore('?').lowercase(Locale.US).endsWith(".m3u8")
            if (existing == null || eval.score > existing.score) {
                candidates[key] = RecoveryCandidate(
                    url = normalized,
                    score = eval.score,
                    source = source,
                    sanitizedDisplay = StripchatRecoveryAnalyzer.sanitizeForDisplay(normalized),
                    hasExplicitM3u8 = explicitM3u8
                )
            }
            return existing == null
        }

        if (isNew && eval.rejectionReason != null) {
            incrementDiscard(eval.rejectionReason)
        }
        return false
    }

    fun ingestJsInspection(snapshot: JsInspectionSnapshot): Boolean {
        var changed = false
        if (snapshot.pageTitle.isNotBlank() && snapshot.pageTitle.trim() != pageTitle) {
            pageTitle = snapshot.pageTitle.trim()
            changed = true
        }
        if (snapshot.videos.size != videoElementCount) {
            videoElementCount = snapshot.videos.size
            changed = true
        }
        val baseUrl = snapshot.pageUrl.takeIf { it.isNotBlank() }
        for (video in snapshot.videos) {
            if (video.currentSrc.isNotBlank()) {
                if (recordResource(video.currentSrc, RecoveryResourceSource.VIDEO_ELEMENT, "video", baseUrl)) {
                    changed = true
                }
            }
            if (video.src.isNotBlank() && video.src != video.currentSrc) {
                if (recordResource(video.src, RecoveryResourceSource.VIDEO_ELEMENT, "video", baseUrl)) {
                    changed = true
                }
            }
        }
        for (entry in snapshot.resources) {
            if (recordResource(entry.url, RecoveryResourceSource.PERFORMANCE_API, entry.initiatorType, baseUrl)) {
                changed = true
            }
        }
        return changed
    }

    fun snapshot(): RecoveryDiagnostics {
        val rankedCandidates = rankedCandidates()
        val best = rankedCandidates.firstOrNull()
        val prioritizedUrls = buildPrioritizedObservedUrls()
        val summary = buildDiscardSummary()
        return RecoveryDiagnostics(
            totalInspected = seenKeys.size,
            mediaResourcesCount = mediaKeys.size,
            candidatePlaylistCount = candidates.size,
            bestCandidate = best,
            observedResourceUrls = prioritizedUrls,
            discardReasonCounts = discardCounts.toMap(),
            lastDiscardReason = summary,
            videoElementCount = videoElementCount,
            sawBlobVideoSource = sawBlobVideoSource,
            pageTitle = pageTitle
        )
    }

    private fun incrementDiscard(reason: RejectionReason) {
        discardCounts[reason] = (discardCounts[reason] ?: 0) + 1
    }

    private fun rankedCandidates(): List<RecoveryCandidate> = candidates.values.sortedWith(
        compareByDescending<RecoveryCandidate> { it.score }
            .thenByDescending { it.hasExplicitM3u8 }
    )

    /**
     * Keeps playlist candidates and CDN media segments first so the Go engine's
     * MOUFLON mask learner keeps real playlist+segment pairs even when capped at 64 URLs.
     */
    private fun buildPrioritizedObservedUrls(): List<String> {
        val ordered = LinkedHashSet<String>()
        val rankedCandidates = rankedCandidates()
        // Keep the exact playlist chosen by the dialog first, but reserve the
        // remaining budget for real CDN segments. MOUFLON recovery needs a
        // playlist/segment pair; putting every LL-HLS reload URL first can
        // otherwise consume all 64 slots before any segment is included.
        rankedCandidates.firstOrNull()?.let { ordered.add(it.url) }
        observedEcosystemUrls.values
            .filter { StripchatRecoveryAnalyzer.isCdnSegmentResource(it) }
            .forEach { ordered.add(it) }
        rankedCandidates.drop(1).forEach { ordered.add(it.url) }
        observedEcosystemUrls.values
            .filter { it.contains("img.doppiocdn.net/thumbs/", ignoreCase = true) || it.contains("/previews/", ignoreCase = true) }
            .forEach { ordered.add(it) }
        observedEcosystemUrls.values.forEach { ordered.add(it) }
        return ordered.take(maxObservedUrls)
    }

    private fun trimObservedOverflow() {
        val maxInternal = maxObservedUrls * 2
        while (observedEcosystemUrls.size > maxInternal) {
            val removableKey = observedEcosystemUrls.entries.firstOrNull { (k, url) ->
                !candidates.containsKey(k) && !StripchatRecoveryAnalyzer.isCdnSegmentResource(url)
            }?.key ?: observedEcosystemUrls.keys.firstOrNull() ?: break
            observedEcosystemUrls.remove(removableKey)
        }
    }

    private fun buildDiscardSummary(): String? {
        if (discardCounts.isEmpty()) return null
        return discardCounts.entries
            .sortedByDescending { it.value }
            .take(3)
            .joinToString(" · ") { (reason, count) -> "$count ${reason.shortLabel}" }
    }
}
