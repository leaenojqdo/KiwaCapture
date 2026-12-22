package io.github.leaenojqdo.kiwacapture

import io.github.leaenojqdo.kiwacapture.engine.StripchatCookieHeader
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class StripchatCookieHeaderTest {
    @Test
    fun parsesCookieHeaderAndPreservesEqualsInsideValues() {
        val parsed = StripchatCookieHeader.parse(
            "Cookie: session=abc123; csrf=token==; theme=dark"
        )
        assertEquals(
            listOf("session" to "abc123", "csrf" to "token==", "theme" to "dark"),
            parsed.map { it.name to it.value }
        )
    }

    @Test
    fun acceptsMultilineHeadersAndKeepsLatestDuplicate() {
        val parsed = StripchatCookieHeader.parse(
            "Cookie: session=old\nCookie: session=new; locale=en"
        )
        assertEquals(listOf("session" to "new", "locale" to "en"), parsed.map { it.name to it.value })
    }

    @Test
    fun ignoresAttributesMalformedNamesAndControlCharacters() {
        val parsed = StripchatCookieHeader.parse(
            "session=ok; Domain=.evil.example; Path=/; Secure; cf_clearance=challenge; __cf_bm=bot; bad name=no; csrf=bad\u0001value"
        )
        assertEquals(listOf("session" to "ok"), parsed.map { it.name to it.value })
    }

    @Test
    fun rejectsEmptyAndOversizedInput() {
        assertTrue(StripchatCookieHeader.parse("").isEmpty())
        assertTrue(StripchatCookieHeader.parse("x".repeat(65_537)).isEmpty())
    }
}
