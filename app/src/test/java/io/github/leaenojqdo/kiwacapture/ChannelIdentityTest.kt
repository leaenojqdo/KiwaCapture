package io.github.leaenojqdo.kiwacapture

import io.github.leaenojqdo.kiwacapture.domain.model.ChannelIdentity
import io.github.leaenojqdo.kiwacapture.domain.model.SupportedSite
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ChannelIdentityTest {
    @Test
    fun stripchatProfileUrlAcceptsOnlyOneLiteralUsernameSegment() {
        assertEquals(
            "model_One-2",
            ChannelIdentity.sanitizeUsername(
                SupportedSite.STRIPCHAT,
                "https://stripchat.com/model_One-2"
            )
        )
    }

    @Test
    fun stripchatProfileUrlRejectsEncodedOrAmbiguousPathSegments() {
        val invalid = listOf(
            "https://stripchat.com/model%2Fother",
            "https://stripchat.com/model/other",
            "https://stripchat.com/%2e%2e",
            "https://user@stripchat.com/model",
            "https://notstripchat.com/model",
            "http://stripchat.com/model",
            "https://stripchat.com:8443/model"
        )
        invalid.forEach { input ->
            assertTrue(
                "Expected invalid profile URL to be rejected: $input",
                ChannelIdentity.sanitizeUsername(SupportedSite.STRIPCHAT, input).isEmpty()
            )
        }
    }
}
