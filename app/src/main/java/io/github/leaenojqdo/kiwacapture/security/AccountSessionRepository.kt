package io.github.leaenojqdo.kiwacapture.security

import android.webkit.CookieManager
import android.webkit.WebStorage
import androidx.webkit.CookieManagerCompat
import androidx.webkit.WebViewFeature
import androidx.webkit.WebStorageCompat
import io.github.leaenojqdo.kiwacapture.engine.BrowserSessionCookieSnapshot
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume

enum class AccountPlatform(
    val site: String,
    val label: String,
    val homeUrl: String
) {
    STRIPCHAT(
        "stripchat",
        "Stripchat",
        "https://stripchat.com/"
    ),
    CHATURBATE(
        "chaturbate",
        "Chaturbate",
        "https://chaturbate.com/"
    )
}

fun AccountPlatform.cookieTargets(usernames: List<String>): List<String> = buildList {
    add(homeUrl)
    usernames.asSequence()
        .map { it.trim() }
        .filter { it.matches(Regex("[A-Za-z0-9_-]{1,64}")) }
        .distinct()
        .forEach { username ->
            when (this@cookieTargets) {
                AccountPlatform.STRIPCHAT ->
                    add("https://stripchat.com/api/front/v2/models/$username/cam")
                AccountPlatform.CHATURBATE -> {
                    add("https://chaturbate.com/api/chatvideocontext/$username/")
                    add("https://chaturbate.com/api/biocontext/$username/")
                }
            }
        }
}.distinct()

data class BrowserCookieSnapshotResult(
    val supported: Boolean,
    val bySite: Map<String, List<BrowserSessionCookieSnapshot>>
)

/**
 * Uses WebView's one normal, persistent app profile. It never reads a Cookie
 * request header and never persists snapshots; they are transient Go inputs.
 */
class AccountSessionRepository {
    fun cookieInfoSupported(): Boolean =
        WebViewFeature.isFeatureSupported(WebViewFeature.GET_COOKIE_INFO)

    fun selectiveDeletionSupported(): Boolean =
        WebViewFeature.isFeatureSupported(WebViewFeature.DELETE_BROWSING_DATA)

    fun flush() {
        CookieManager.getInstance().flush()
    }

    fun snapshotForGo(channelUsernames: Map<String, List<String>> = emptyMap()): BrowserCookieSnapshotResult {
        if (!cookieInfoSupported()) return BrowserCookieSnapshotResult(false, emptyMap())
        val manager = CookieManager.getInstance()
        val snapshots = AccountPlatform.entries.associate { platform ->
            platform.site to runCatching {
                platform.cookieTargets(channelUsernames[platform.site].orEmpty()).flatMap { target ->
                    CookieManagerCompat.getCookieInfo(manager, target)
                        .take(128)
                        .filter { it.length <= 4096 && !it.contains('\r') && !it.contains('\n') }
                        .map { BrowserSessionCookieSnapshot(target, it) }
                }.distinctBy { snapshot ->
                    // The source path is part of cookie scope when Path is absent;
                    // deduplicating by host alone can widen a default-path cookie.
                    snapshot.sourceUrl to snapshot.setCookieInfo
                }.take(128)
            }.getOrDefault(emptyList())
        }
        return BrowserCookieSnapshotResult(true, snapshots)
    }

    suspend fun deleteSite(platform: AccountPlatform): Boolean {
        if (!selectiveDeletionSupported()) return false
        return suspendCancellableCoroutine { continuation ->
            try {
                WebStorageCompat.deleteBrowsingDataForSite(
                    WebStorage.getInstance(),
                    platform.homeUrl,
                    Runnable {
                        if (continuation.isActive) continuation.resume(true)
                    }
                )
            } catch (_: UnsupportedOperationException) {
                if (continuation.isActive) continuation.resume(false)
            } catch (_: IllegalArgumentException) {
                if (continuation.isActive) continuation.resume(false)
            }
        }
    }
}
