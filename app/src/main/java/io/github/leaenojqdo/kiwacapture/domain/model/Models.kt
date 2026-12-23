package io.github.leaenojqdo.kiwacapture.domain.model

import java.net.URI
import java.util.Locale

enum class SupportedSite(val wireName: String, val displayName: String, val defaultDomain: String) {
    CHATURBATE("chaturbate", "Chaturbate", "https://chaturbate.com/"),
    STRIPCHAT("stripchat", "Stripchat", "https://stripchat.com/");

    companion object {
        fun normalize(raw: String?): SupportedSite {
            return when (raw?.trim()?.lowercase()) {
                "stripchat" -> STRIPCHAT
                else -> CHATURBATE
            }
        }

        fun isSupported(raw: String?): Boolean {
            return when (raw?.trim()?.lowercase()) {
                "chaturbate", "stripchat" -> true
                else -> false
            }
        }
    }
}

enum class ChannelVisualStatus {
    OFFLINE,
    MONITORING,
    RECORDING,
    PAUSED,
    FINALIZING,
    RECOVERED,
    ERROR
}

enum class ExportStatus {
    PENDING,
    EXPORTING,
    VERIFIED,
    FAILED,
    DISCARDED
}

enum class LogSeverity {
    INFO,
    WARNING,
    ERROR
}

data class ChannelConfig(
    val id: String,
    val site: SupportedSite,
    val username: String,
    val enabled: Boolean,
    val resolution: Int,
    val framerate: Int,
    val maxDurationMinutes: Int, // 0 disables time splitting; engine defaults to 20 when omitted
    val maxFilesizeMb: Int,      // 0 disables size cap
    val createdAtEpochSec: Long,
    val roomTitle: String = "",
    val gender: String = "",
    val summaryCardImage: String = "",
    val lastStreamedAtEpochSec: Long = 0L
)

data class ChannelRuntimeState(
    val id: String,
    val site: SupportedSite,
    val username: String,
    val status: ChannelVisualStatus,
    val online: Boolean,
    val paused: Boolean,
    val finalizing: Boolean,
    val roomTitle: String,
    val gender: String,
    val viewers: Int,
    val streamedAtLabel: String,
    val durationLabel: String,
    val fileSizeLabel: String,
    val totalDiskUsageLabel: String,
    val currentFile: String,
    val summaryCardImage: String,
    val liveThumbnailUrl: String,
    val maxDurationLabel: String,
    val maxFilesizeLabel: String,
    val lastError: String? = null,
    val recentLogs: List<String> = emptyList()
)

data class StagedFileEntry(
    val name: String,
    val sizeBytes: Long,
    val modifiedAtNanos: Long,
    val isRecovery: Boolean
)

data class ActivityLogItem(
    val id: Long,
    val timestampMillis: Long,
    val channelId: String?,
    val severity: LogSeverity,
    val message: String
)

object ChannelIdentity {
    private val allowedUsernameChars = Regex("[^a-zA-Z0-9_-]")

    /** Matches entity.ChannelConfig.Sanitize() in Go exactly. */
    fun sanitizeUsername(raw: String): String {
        return allowedUsernameChars.replace(raw, "").trim()
    }

    /** Extracts a model name from an HTTPS regional Stripchat profile URL. */
    fun sanitizeUsername(site: SupportedSite, raw: String): String {
        val trimmed = raw.trim()
        if (site == SupportedSite.STRIPCHAT &&
            (trimmed.startsWith("https://", ignoreCase = true) ||
                trimmed.startsWith("http://", ignoreCase = true))
        ) {
            val uri = runCatching { URI(trimmed) }.getOrNull() ?: return ""
            val host = uri.host?.lowercase(Locale.US)?.trimEnd('.')
            val allowedHost = host == "stripchat.com" || host?.endsWith(".stripchat.com") == true
            val path = uri.rawPath.orEmpty().trim('/')
            val secure = uri.scheme.equals("https", ignoreCase = true)
            val safePort = uri.port == -1 || uri.port == 443
            if (secure && safePort && uri.userInfo == null && allowedHost &&
                uri.rawQuery.isNullOrEmpty() && uri.rawFragment == null &&
                path.matches(Regex("[a-zA-Z0-9_-]+"))
            ) {
                // URL input is a single literal username segment, not an
                // arbitrary string to sanitize (which could turn encoded or
                // malformed paths into a different valid account name).
                return path
            }
            return ""
        }
        return sanitizeUsername(trimmed)
    }

    /** Matches entity.ChannelID(site, username) in Go exactly. */
    fun buildId(site: SupportedSite, rawUsername: String): String {
        val clean = sanitizeUsername(site, rawUsername)
        return "${site.wireName}__$clean"
    }

    fun parseUsernameFromFile(fileName: String): String? {
        val match = Regex("^([a-zA-Z0-9_-]+)_\\d{4}-\\d{2}-\\d{2}_").find(fileName)
        return match?.groupValues?.getOrNull(1)
    }

    fun validateChannelInput(
        siteRaw: String,
        usernameRaw: String,
        resolution: Int,
        framerate: Int,
        maxDurationMinutes: Int,
        maxFilesizeMb: Int,
        existingIds: Set<String> = emptySet(),
        isEdit: Boolean = false
    ): String? {
        if (!SupportedSite.isSupported(siteRaw)) {
            return "Sitio no compatible. Selecciona Chaturbate o Stripchat."
        }
        val sanitized = sanitizeUsername(SupportedSite.normalize(siteRaw), usernameRaw)
        if (sanitized.isBlank()) {
            return "Introduce un nombre de usuario válido (letras, números, _ o -)."
        }
        if (resolution !in listOf(240, 360, 480, 720, 1080, 1440, 2160) && resolution <= 0) {
            return "La resolución debe ser un número positivo."
        }
        if (framerate !in 1..120) {
            return "El framerate debe estar entre 1 y 120 fps."
        }
        if (maxDurationMinutes < 0) {
            return "La duración de segmento no puede ser negativa (0 desactiva el límite)."
        }
        if (maxFilesizeMb < 0) {
            return "El tamaño máximo no puede ser negativo (0 desactiva el límite)."
        }
        if (!isEdit) {
            val id = buildId(SupportedSite.normalize(siteRaw), sanitized)
            if (existingIds.contains(id)) {
                return "El canal $id ya existe."
            }
        }
        return null
    }
}
