package io.github.leaenojqdo.kiwacapture.security

/**
 * Redacts cookies, keys, authorization headers, and runtime secrets from any log line
 * before storing in memory or displaying in Activity.
 */
object LogRedactor {
    private val headerPatterns = listOf(
        Regex("(?i)(cookie\\s*[:=]\\s*)[^\\r\\n]+"),
        Regex("(?i)(set-cookie\\s*[:=]\\s*)[^\\r\\n]+"),
        Regex("(?i)(authorization\\s*[:=]\\s*)[^\\r\\n]+"),
        Regex("(?i)(cf_clearance\\s*=\\s*)[^;\\s\"']+"),
        Regex("(?i)(stripchat_pd_key\\s*[:=]\\s*\"?)[^\\s\",}]+"),
        Regex("(?i)(pd_key\\s*[:=]\\s*\"?)[^\\s\",}]+"),
        Regex("(?i)(token\\s*[:=]\\s*\"?)[^\\s\",}&]+"),
        Regex("(?i)(password\\s*[:=]\\s*\"?)[^\\s\",}&]+")
    )

    fun redact(input: String, activeSecrets: Collection<String> = emptyList()): String {
        var result = input
        for (secret in activeSecrets) {
            val trimmed = secret.trim()
            if (trimmed.length >= 6) {
                result = result.replace(trimmed, "[REDACTADO]")
            }
        }
        for (pattern in headerPatterns) {
            result = pattern.replace(result) { match ->
                "${match.groupValues[1]}[REDACTADO]"
            }
        }
        return result
    }
}
