package io.github.leaenojqdo.kiwacapture.engine

/**
 * Parses a user-supplied HTTP Cookie header for the isolated Stripchat recovery
 * WebView. Cookie attributes are discarded; values are installed only on
 * Stripchat HTTPS pages and never copied to CDN hosts.
 */
data class ImportedStripchatCookie(
    val name: String,
    val value: String
)

object StripchatCookieHeader {
    private const val MAX_INPUT_CHARS = 65_536
    private const val MAX_COOKIES = 128
    private val cookieNamePattern = Regex("[A-Za-z0-9!#$%&'*+.^_|~-]+")
    private val blockedChallengeCookies = setOf("cf_clearance", "__cf_bm")
    private val ignoredAttributes = setOf(
        "domain", "path", "expires", "max-age", "secure", "httponly",
        "samesite", "priority", "partitioned"
    )

    fun parse(raw: String): List<ImportedStripchatCookie> {
        if (raw.isBlank() || raw.length > MAX_INPUT_CHARS) return emptyList()
        val byName = linkedMapOf<String, ImportedStripchatCookie>()
        raw.replace("\r", "\n")
            .split(';', '\n')
            .forEach { rawPart ->
                var part = rawPart.trim()
                if (part.startsWith("Cookie:", ignoreCase = true)) {
                    part = part.substringAfter(':').trim()
                }
                val separator = part.indexOf('=')
                if (separator <= 0) return@forEach
                val name = part.substring(0, separator).trim()
                val value = part.substring(separator + 1).trim()
                if (!cookieNamePattern.matches(name)) return@forEach
                val normalizedName = name.lowercase()
                if (normalizedName in ignoredAttributes) return@forEach
                if (normalizedName in blockedChallengeCookies || normalizedName.startsWith("cf_chl_")) return@forEach
                if (value.any { it.code < 0x21 || it.code > 0x7e || it == ';' }) return@forEach
                byName[name] = ImportedStripchatCookie(name, value)
            }
        return byName.values.take(MAX_COOKIES)
    }
}
