package io.github.leaenojqdo.kiwacapture.security

/**
 * Redacts cookies, keys, authorization headers, and runtime secrets from any log line
 * before storing in memory or displaying in Activity.
 */
object LogRedactor {
    private val headerPatterns = listOf(
        Regex("(?i)(cookie\\s*[:=]\\s*)[^\\r\\n]+"),
        Regex("(?i)(chaturbate_cookies\\s*[:=]\\s*\"?)[^\\s\",}]+"),
        Regex("(?i)(stripchat_cookies\\s*[:=]\\s*\"?)[^\\s\",}]+"),
        Regex("(?i)(set-cookie\\s*[:=]\\s*)[^\\r\\n]+"),
        Regex("(?i)(authorization\\s*[:=]\\s*)[^\\r\\n]+"),
        Regex("(?i)(cf_clearance\\s*=\\s*)[^;\\s\"']+"),
        Regex("(?i)(stripchat_pd_key\\s*[:=]\\s*\"?)[^\\s\",}]+"),
        Regex("(?i)(pd_key\\s*[:=]\\s*\"?)[^\\s\",}]+"),
        Regex("(?i)([?&]pkey=)[^&\\s\"']+"),
        Regex("(?i)(token\\s*[:=]\\s*\"?)[^\\s\",}&]+"),
        Regex("(?i)(password\\s*[:=]\\s*\"?)[^\\s\",}&]+")
    )

    fun redact(input: String, activeSecrets: Collection<String> = emptyList()): String {
        var result = input
        val expandedSecrets = buildList {
            for (secret in activeSecrets) {
                val trimmed = secret.trim()
                if (trimmed.length >= 6) {
                    add(trimmed)
                }
                for (part in trimmed.split(';')) {
                    val piece = part.trim()
                    if (piece.length >= 6) add(piece)
                    val eqIdx = piece.indexOf('=')
                    if (eqIdx >= 0 && eqIdx < piece.lastIndex) {
                        val value = piece.substring(eqIdx + 1).trim()
                        if (value.length >= 6) add(value)
                    }
                }
            }
        }.distinctBy { it }.sortedByDescending { it.length }

        for (secret in expandedSecrets) {
            result = result.replace(secret, "[REDACTADO]")
        }
        for (pattern in headerPatterns) {
            result = pattern.replace(result) { match ->
                "${match.groupValues[1]}[REDACTADO]"
            }
        }
        return result
    }
}
