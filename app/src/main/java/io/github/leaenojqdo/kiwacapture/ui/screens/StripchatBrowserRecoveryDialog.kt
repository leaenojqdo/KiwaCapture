package io.github.leaenojqdo.kiwacapture.ui.screens

import android.annotation.SuppressLint
import android.net.Uri
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import io.github.leaenojqdo.kiwacapture.R
import io.github.leaenojqdo.kiwacapture.domain.model.ChannelConfig
import io.github.leaenojqdo.kiwacapture.ui.theme.LocalAeroPalette

/**
 * Lightweight on-demand WebView bridge for Stripchat recovery.
 *
 * Security & lifecycle guarantees:
 * - Instantiated strictly when opened by the user; destroyed completely on dismiss.
 * - Never exposes a JavaScript bridge (`addJavascriptInterface`).
 * - Never disables file/content restrictions or TLS/SSL verification.
 * - Passively observes only HTTPS resource URLs under Stripchat / doppiocdn / strpst hosts.
 * - Does not share or read cookies from Firefox or any external browser.
 */
@SuppressLint("SetJavaScriptEnabled")
@Composable
fun StripchatBrowserRecoveryDialog(
    channel: ChannelConfig,
    stripchatDomain: String,
    stripchatUserAgent: String,
    onDismiss: () -> Unit,
    onSubmitRecovery: (playlistUrl: String, resourceUrls: List<String>, pageTitle: String) -> Unit
) {
    val palette = LocalAeroPalette.current
    val context = LocalContext.current
    val observedResources = remember { mutableStateListOf<String>() }
    var detectedPlaylist by remember { mutableStateOf<String?>(null) }
    var detectedScore by remember { mutableStateOf(-1) }
    var pageTitle by remember { mutableStateOf("") }
    var statusText by remember { mutableStateOf("Cargando sala en WebView aislado…") }

    val baseDomain = remember(stripchatDomain) {
        stripchatDomain.trim().ifBlank { "https://stripchat.com/" }.trimEnd('/')
    }
    val targetUrl = remember(baseDomain, channel.username) {
        "$baseDomain/${Uri.encode(channel.username)}"
    }

    val webView = remember(context, targetUrl) {
        WebView(context).apply {
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.allowFileAccess = false
            settings.allowContentAccess = false
            settings.mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
            settings.mediaPlaybackRequiresUserGesture = true
            if (stripchatUserAgent.isNotBlank()) {
                settings.userAgentString = stripchatUserAgent
            }
            webViewClient = object : WebViewClient() {
                override fun shouldOverrideUrlLoading(
                    view: WebView?,
                    request: WebResourceRequest?
                ): Boolean {
                    val uri = request?.url ?: return true
                    return !isAllowedStripchatUrl(uri)
                }

                override fun shouldInterceptRequest(
                    view: WebView?,
                    request: WebResourceRequest?
                ): WebResourceResponse? {
                    val uri = request?.url ?: return null
                    if (isAllowedStripchatUrl(uri)) {
                        val raw = uri.toString()
                        view?.post {
                            if (observedResources.size < MAX_OBSERVED_URLS && raw !in observedResources) {
                                observedResources.add(raw)
                            }
                            val score = scoreStripchatPlaylistUrl(uri)
                            if (score > detectedScore) {
                                detectedScore = score
                                detectedPlaylist = raw
                                statusText = "Playlist HLS detectada. Puedes enviarla al motor."
                            }
                        }
                    }
                    // Returning null keeps normal network loading and TLS verification untouched.
                    return null
                }

                override fun onPageFinished(view: WebView?, url: String?) {
                    super.onPageFinished(view, url)
                    pageTitle = view?.title.orEmpty()
                    if (detectedPlaylist == null) {
                        statusText = "Página cargada. Si hay verificación Cloudflare, resuélvela aquí y espera la playlist."
                    }
                }
            }
            loadUrl(targetUrl)
        }
    }

    DisposableEffect(webView) {
        onDispose {
            runCatching {
                webView.stopLoading()
                webView.loadUrl("about:blank")
                webView.removeAllViews()
                webView.destroy()
            }
        }
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            shape = MaterialTheme.shapes.large,
            color = palette.navContainer.copy(alpha = 0.96f),
            tonalElevation = 6.dp
        ) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    text = stringResource(R.string.stripchat_recovery_title, channel.username),
                    style = MaterialTheme.typography.titleMedium,
                    color = palette.textPrimary
                )
                Text(
                    text = stringResource(R.string.stripchat_recovery_firefox_notice),
                    style = MaterialTheme.typography.bodySmall,
                    color = palette.textSecondary
                )
                Text(
                    text = statusText,
                    style = MaterialTheme.typography.labelMedium,
                    color = if (detectedPlaylist != null) palette.accentMint else palette.accentAmber,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )

                AndroidView(
                    factory = { webView },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(340.dp)
                )

                Spacer(Modifier.height(4.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    TextButton(
                        onClick = onDismiss,
                        modifier = Modifier.testTag("recovery_cancel_button")
                    ) {
                        Text(stringResource(R.string.action_cancel))
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(
                            onClick = { webView.reload() },
                            modifier = Modifier.testTag("recovery_reload_button")
                        ) {
                            Text(stringResource(R.string.action_refresh))
                        }
                        Button(
                            onClick = {
                                val playlist = detectedPlaylist ?: return@Button
                                onSubmitRecovery(playlist, observedResources.toList(), pageTitle)
                            },
                            enabled = detectedPlaylist != null,
                            modifier = Modifier.testTag("recovery_submit_button")
                        ) {
                            Text(stringResource(R.string.stripchat_recovery_send))
                        }
                    }
                }
            }
        }
    }
}

private const val MAX_OBSERVED_URLS = 64

private fun isAllowedStripchatUrl(uri: Uri): Boolean {
    if (!uri.scheme.equals("https", ignoreCase = true)) return false
    val host = uri.host?.lowercase() ?: return false
    return host == "stripchat.com" || host.endsWith(".stripchat.com") ||
        host == "doppiocdn.com" || host.endsWith(".doppiocdn.com") ||
        host == "doppiocdn.net" || host.endsWith(".doppiocdn.net") ||
        host == "strpst.com" || host.endsWith(".strpst.com")
}

private fun scoreStripchatPlaylistUrl(uri: Uri): Int {
    val host = uri.host?.lowercase() ?: return -1
    if (!host.contains("doppiocdn")) return -1
    val path = uri.path?.lowercase() ?: return -1
    if (!path.endsWith(".m3u8")) return -1
    if (path.contains("_init_")) return -1
    val query = uri.encodedQuery?.lowercase().orEmpty()
    var score = 10
    if (host.contains("media-hls.")) score += 200
    if (host.contains("edge-hls.")) score -= 25
    if (query.contains("playlisttype=lowlatency")) score += 50
    if (query.contains("psch=v2")) score += 10
    if (query.contains("pkey=")) score += 100
    return score
}
