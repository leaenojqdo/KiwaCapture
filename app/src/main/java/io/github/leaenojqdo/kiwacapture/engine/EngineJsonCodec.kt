package io.github.leaenojqdo.kiwacapture.engine

import io.github.leaenojqdo.kiwacapture.domain.model.ChannelConfig
import io.github.leaenojqdo.kiwacapture.domain.model.ChannelRuntimeState
import io.github.leaenojqdo.kiwacapture.domain.model.ChannelVisualStatus
import io.github.leaenojqdo.kiwacapture.domain.model.StagedFileEntry
import io.github.leaenojqdo.kiwacapture.domain.model.SupportedSite
import org.json.JSONArray
import org.json.JSONObject

data class EngineInitConfig(
    val recordingRoot: String,
    val domain: String = "https://chaturbate.com/",
    val intervalMinutes: Int = 1,
    val framerate: Int = 30,
    val resolution: Int = 720,
    val cookies: String = "",
    val userAgent: String = "",
    val chaturbateCookies: String = "",
    val chaturbateUserAgent: String = "",
    val stripchatCookies: String = "",
    val stripchatUserAgent: String = "",
    val stripchatDomain: String = "https://stripchat.com/",
    val debug: Boolean = false,
    val stripchatPdKey: String = "",
    val notifyStreamOnline: Boolean = false,
    val browserSessions: Map<String, List<BrowserSessionCookieSnapshot>> = emptyMap()
)

data class BrowserSessionCookieSnapshot(
    val sourceUrl: String,
    val setCookieInfo: String
)

data class StripchatBrowserCookieSnapshot(
    val sourceUrl: String,
    val setCookieInfo: String
)

data class StripchatBrowserRequestContext(
    val topLevelUrl: String,
    val referer: String,
    val origin: String,
    val userAgent: String,
    val allowThirdPartyCookies: Boolean,
    val cookieInfoSupported: Boolean,
    val cookies: List<StripchatBrowserCookieSnapshot>
)

data class SnapshotEnvelopeDto(
    val version: Int,
    val channels: List<ChannelRuntimeState>
)

data class StagedFileEnvelopeDto(
    val version: Int,
    val files: List<StagedFileEntry>
)

data class EngineEventDto(
    val version: Int,
    val type: String,
    val channel: ChannelRuntimeState?,
    val title: String?,
    val message: String?
)

/**
 * Serializes requests and parses versioned JSON envelopes produced by the Go `engine` package.
 * Matches `engine/engine.go` field names and semantics strictly.
 */
object EngineJsonCodec {
    fun encodeEngineConfig(config: EngineInitConfig): String {
        val cbCookies = config.chaturbateCookies.ifBlank { config.cookies }
        val cbUserAgent = config.chaturbateUserAgent.ifBlank { config.userAgent }
        return JSONObject().apply {
            put("recording_root", config.recordingRoot)
            put("domain", config.domain)
            put("interval", config.intervalMinutes.coerceAtLeast(1))
            put("framerate", config.framerate.coerceAtLeast(1))
            put("resolution", config.resolution.coerceAtLeast(144))
            // Keep legacy fields scoped strictly to Chaturbate for backward compatibility.
            if (cbCookies.isNotBlank()) {
                put("cookies", cbCookies)
                put("chaturbate_cookies", cbCookies)
            }
            if (cbUserAgent.isNotBlank()) {
                put("user_agent", cbUserAgent)
                put("chaturbate_user_agent", cbUserAgent)
            }
            if (config.stripchatCookies.isNotBlank()) {
                put("stripchat_cookies", config.stripchatCookies)
            }
            if (config.stripchatUserAgent.isNotBlank()) {
                put("stripchat_user_agent", config.stripchatUserAgent)
            }
            if (config.stripchatDomain.isNotBlank()) {
                put("stripchat_domain", config.stripchatDomain)
            }
            put("debug", config.debug)
            if (config.stripchatPdKey.isNotBlank()) put("stripchat_pd_key", config.stripchatPdKey)
            put("notify_stream_online", config.notifyStreamOnline)
            if (config.browserSessions.isNotEmpty()) {
                put("browser_sessions", JSONObject().apply {
                    config.browserSessions.forEach { (site, snapshots) ->
                        if (site == "stripchat" || site == "chaturbate") {
                            put(site, JSONArray().apply {
                                snapshots.take(128).forEach { snapshot ->
                                    if (snapshot.sourceUrl.length <= 2048 &&
                                        snapshot.setCookieInfo.length <= 4096 &&
                                        !snapshot.setCookieInfo.contains('\r') &&
                                        !snapshot.setCookieInfo.contains('\n')
                                    ) {
                                        put(JSONObject().apply {
                                            put("source_url", snapshot.sourceUrl)
                                            put("set_cookie_info", snapshot.setCookieInfo)
                                        })
                                    }
                                }
                            })
                        }
                    }
                })
            }
        }.toString()
    }

    fun encodeBrowserSessions(sessions: Map<String, List<BrowserSessionCookieSnapshot>>): String =
        JSONObject().apply {
            sessions.forEach { (site, snapshots) ->
                if (site == "stripchat" || site == "chaturbate") {
                    put(site, JSONArray().apply {
                        snapshots.take(128).forEach { snapshot ->
                            if (snapshot.sourceUrl.length <= 2048 &&
                                snapshot.setCookieInfo.length <= 4096 &&
                                !snapshot.setCookieInfo.contains('\r') &&
                                !snapshot.setCookieInfo.contains('\n')
                            ) {
                                put(JSONObject().apply {
                                    put("source_url", snapshot.sourceUrl)
                                    put("set_cookie_info", snapshot.setCookieInfo)
                                })
                            }
                        }
                    })
                }
            }
        }.toString()

    fun encodeBrowserRecovery(
        channelId: String,
        username: String,
        playlistUrl: String,
        resourceUrls: List<String>,
        pageTitle: String = "",
        requestContext: StripchatBrowserRequestContext? = null
    ): String {
        val cleanResources = resourceUrls
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .distinct()
            .take(StripchatRecoveryAnalyzer.MAX_OBSERVED_URLS)
        return JSONObject().apply {
            put("channel_id", channelId)
            put("site", SupportedSite.STRIPCHAT.wireName)
            put("username", username)
            put("playlist_url", playlistUrl.trim())
            put("resource_urls", JSONArray(cleanResources))
            if (pageTitle.isNotBlank()) put("page_title", pageTitle.trim())
            requestContext?.let { context ->
                put("request_context", JSONObject().apply {
                    put("top_level_url", context.topLevelUrl)
                    put("referer", context.referer)
                    put("origin", context.origin)
                    put("user_agent", context.userAgent)
                    put("allow_third_party_cookies", context.allowThirdPartyCookies)
                    put("cookie_info_supported", context.cookieInfoSupported)
                    put("cookies", JSONArray().apply {
                        context.cookies.take(128).forEach { cookie ->
                            put(JSONObject().apply {
                                put("source_url", cookie.sourceUrl)
                                put("set_cookie_info", cookie.setCookieInfo)
                            })
                        }
                    })
                })
            }
        }.toString()
    }

    fun encodeChannelConfig(channel: ChannelConfig, includePaused: Boolean = true): String {
        return JSONObject().apply {
            put("username", channel.username)
            put("site", channel.site.wireName)
            if (includePaused) put("is_paused", !channel.enabled)
            put("framerate", channel.framerate)
            put("resolution", channel.resolution)
            put("max_duration", channel.maxDurationMinutes.coerceAtLeast(0))
            put("max_filesize", channel.maxFilesizeMb.coerceAtLeast(0))
            if (channel.createdAtEpochSec > 0L) put("created_at", channel.createdAtEpochSec)
            if (channel.roomTitle.isNotBlank()) put("room_title", channel.roomTitle)
            if (channel.gender.isNotBlank()) put("gender", channel.gender)
            if (channel.summaryCardImage.isNotBlank()) put("summary_card_image", channel.summaryCardImage)
            if (channel.lastStreamedAtEpochSec > 0L) put("streamed_at", channel.lastStreamedAtEpochSec)
        }.toString()
    }

    fun decodeSnapshot(json: String): SnapshotEnvelopeDto {
        val root = JSONObject(json.ifBlank { """{"version":1,"channels":[]}""" })
        val version = root.optInt("version", 1)
        val array = root.optJSONArray("channels") ?: JSONArray()
        val list = buildList(array.length()) {
            for (i in 0 until array.length()) {
                array.optJSONObject(i)?.let { add(parseChannelSnapshot(it)) }
            }
        }
        return SnapshotEnvelopeDto(version = version, channels = list)
    }

    fun decodeEvents(json: String): List<EngineEventDto> {
        val trimmed = json.trim()
        if (trimmed.isEmpty() || trimmed == "null") return emptyList()
        val array = JSONArray(trimmed)
        return buildList(array.length()) {
            for (i in 0 until array.length()) {
                val obj = array.optJSONObject(i) ?: continue
                add(
                    EngineEventDto(
                        version = obj.optInt("version", 1),
                        type = obj.optString("type"),
                        channel = obj.optJSONObject("channel")?.let { parseChannelSnapshot(it) },
                        title = obj.optString("title").takeIf { it.isNotBlank() },
                        message = obj.optString("message").takeIf { it.isNotBlank() }
                    )
                )
            }
        }
    }

    fun decodeStagedFiles(json: String, isRecovery: Boolean): StagedFileEnvelopeDto {
        val root = JSONObject(json.ifBlank { """{"version":1,"files":[]}""" })
        val version = root.optInt("version", 1)
        val array = root.optJSONArray("files") ?: JSONArray()
        val files = buildList(array.length()) {
            for (i in 0 until array.length()) {
                val obj = array.optJSONObject(i) ?: continue
                val name = obj.optString("name")
                if (name.isBlank()) continue
                add(
                    StagedFileEntry(
                        name = name,
                        sizeBytes = obj.optLong("size", 0L),
                        modifiedAtNanos = obj.optLong("modified_at", 0L),
                        isRecovery = isRecovery
                    )
                )
            }
        }
        return StagedFileEnvelopeDto(version = version, files = files)
    }

    private fun parseChannelSnapshot(obj: JSONObject): ChannelRuntimeState {
        val online = obj.optBoolean("online", false)
        val paused = obj.optBoolean("paused", false)
        val finalizing = obj.optBoolean("finalizing", false)
        val rawStatus = obj.optString("status", "offline").lowercase()
        val logsArray = obj.optJSONArray("logs")
        val logs = if (logsArray != null) {
            buildList(logsArray.length()) {
                for (i in 0 until logsArray.length()) {
                    add(logsArray.optString(i))
                }
            }
        } else {
            emptyList()
        }
        val lastError = logs.lastOrNull {
            it.contains("[ERROR]", ignoreCase = true) ||
                it.contains("HTTP 401", ignoreCase = true) ||
                it.contains("HTTP 403", ignoreCase = true) ||
                it.contains("HTTP 429", ignoreCase = true) ||
                it.contains("HTTP 5xx", ignoreCase = true) ||
                it.contains("Cloudflare", ignoreCase = true) ||
                it.contains("MOUFLON", ignoreCase = true) ||
                it.contains("TLS verification", ignoreCase = true) ||
                it.contains("DNS resolution", ignoreCase = true)
        }

        val visualStatus = when {
            finalizing -> ChannelVisualStatus.FINALIZING
            paused -> ChannelVisualStatus.PAUSED
            online || rawStatus == "recording" -> ChannelVisualStatus.RECORDING
            lastError != null && rawStatus == "error" -> ChannelVisualStatus.ERROR
            rawStatus == "offline" && !paused -> ChannelVisualStatus.MONITORING
            else -> ChannelVisualStatus.OFFLINE
        }

        return ChannelRuntimeState(
            id = obj.optString("id"),
            site = SupportedSite.normalize(obj.optString("site")),
            username = obj.optString("username"),
            status = visualStatus,
            online = online,
            paused = paused,
            finalizing = finalizing,
            roomTitle = obj.optString("room_title"),
            gender = obj.optString("gender"),
            viewers = obj.optInt("viewers", 0),
            streamedAtLabel = obj.optString("streamed_at"),
            durationLabel = obj.optString("duration"),
            fileSizeLabel = obj.optString("file_size"),
            totalDiskUsageLabel = obj.optString("total_disk_usage"),
            currentFile = obj.optString("current_file"),
            summaryCardImage = obj.optString("summary_card_image"),
            liveThumbnailUrl = obj.optString("live_thumbnail_url"),
            maxDurationLabel = obj.optString("max_duration"),
            maxFilesizeLabel = obj.optString("max_filesize"),
            lastError = lastError,
            recentLogs = logs
        )
    }
}
