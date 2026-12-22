package io.github.leaenojqdo.kiwacapture.ui.screens

import android.annotation.SuppressLint
import android.net.Uri
import android.webkit.CookieManager
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.webkit.CookieManagerCompat
import androidx.webkit.WebViewFeature
import io.github.leaenojqdo.kiwacapture.R
import io.github.leaenojqdo.kiwacapture.domain.model.ChannelConfig
import io.github.leaenojqdo.kiwacapture.engine.RecoveryDiagnostics
import io.github.leaenojqdo.kiwacapture.engine.RecoveryResourceSource
import io.github.leaenojqdo.kiwacapture.engine.StripchatBrowserCookieSnapshot
import io.github.leaenojqdo.kiwacapture.engine.StripchatBrowserRequestContext
import io.github.leaenojqdo.kiwacapture.engine.StripchatRecoveryAnalyzer
import io.github.leaenojqdo.kiwacapture.engine.StripchatRecoveryCollector
import io.github.leaenojqdo.kiwacapture.engine.StripchatCookieHeader
import io.github.leaenojqdo.kiwacapture.ui.theme.LocalAeroPalette
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

enum class RecoveryInspectionPhase {
    WAITING_PAGE,
    INSPECTING,
    NO_CANDIDATE,
    CANDIDATE_READY,
    INSPECTION_ERROR
}

sealed interface RecoverySubmitState {
    data object Idle : RecoverySubmitState
    data object Sending : RecoverySubmitState
    data class AcceptedByBridge(val playlistUrl: String) : RecoverySubmitState
    data class Failed(val message: String) : RecoverySubmitState
}

/**
 * Computes whether the "Enviar al motor" button may fire a submission.
 * Extracted as a pure function so unit tests can verify gating and duplicate prevention.
 */
fun canSubmitStripchatRecovery(
    diagnostics: RecoveryDiagnostics,
    submitState: RecoverySubmitState
): Boolean {
    val candidate = diagnostics.bestCandidate ?: return false
    if (submitState is RecoverySubmitState.Sending) return false
    if (submitState is RecoverySubmitState.AcceptedByBridge && submitState.playlistUrl == candidate.url) {
        return false
    }
    return true
}

/**
 * Lightweight on-demand WebView bridge for Stripchat recovery.
 *
 * Security & lifecycle guarantees:
 * - Instantiated strictly when opened by the user; destroyed completely on dismiss.
 * - Never exposes a JavaScript bridge (`addJavascriptInterface`).
 * - Never disables file/content restrictions or TLS/SSL verification.
 * - Never installs a process-global `ServiceWorkerClient` (Chaturbate stays untouched).
 * - Combines passive `shouldInterceptRequest` observation with read-only periodic
 *   `evaluateJavascript` inspection of `performance.getEntriesByType('resource')` and `<video>`.
 * - Does not read Firefox/Fennec profiles; only optional user-supplied Stripchat cookies are seeded on Stripchat.
 * - Does not import Cloudflare challenge cookies or forward Stripchat cookies to CDN hosts.
 */
@SuppressLint("SetJavaScriptEnabled")
@Composable
fun StripchatBrowserRecoveryDialog(
    channel: ChannelConfig,
    stripchatDomain: String,
    stripchatUserAgent: String,
    stripchatCookies: String = "",
    onDismiss: () -> Unit,
    onSubmitRecovery: (
        playlistUrl: String,
        resourceUrls: List<String>,
        pageTitle: String,
        requestContext: StripchatBrowserRequestContext,
        onResult: (Result<Unit>) -> Unit
    ) -> Unit
) {
    val context = LocalContext.current
    val submitScope = rememberCoroutineScope()
    val collector = remember(channel.id) { StripchatRecoveryCollector() }
    val isDisposed = remember(channel.id) { AtomicBoolean(false) }
    val isInspectionInFlight = remember(channel.id) { AtomicBoolean(false) }

    var diagnostics by remember(channel.id) { mutableStateOf(RecoveryDiagnostics()) }
    var inspectionPhase by remember(channel.id) { mutableStateOf(RecoveryInspectionPhase.WAITING_PAGE) }
    var inspectionError by remember(channel.id) { mutableStateOf<String?>(null) }
    var submitState by remember(channel.id) { mutableStateOf<RecoverySubmitState>(RecoverySubmitState.Idle) }
    var pageLoaded by remember(channel.id) { mutableStateOf(false) }
    var requestContextStatus by remember(channel.id) { mutableStateOf<String?>(null) }
    var cookieInstallStatus by remember(channel.id) { mutableStateOf<String?>(null) }
    var observedMediaReferer by remember(channel.id) { mutableStateOf<String?>(null) }
    var observedMediaOrigin by remember(channel.id) { mutableStateOf<String?>(null) }
    var observedMediaUserAgent by remember(channel.id) { mutableStateOf<String?>(null) }

    val baseDomain = remember(stripchatDomain) {
        val raw = stripchatDomain.trim().ifBlank { "https://stripchat.com/" }
        val normalized = StripchatRecoveryAnalyzer.normalizeUrl(raw)
        if (normalized != null && StripchatRecoveryAnalyzer.isAllowedEcosystemUrl(normalized)) {
            normalized.trimEnd('/')
        } else {
            "https://stripchat.com"
        }
    }
    val targetUrl = remember(baseDomain, channel.username) {
        "$baseDomain/${Uri.encode(channel.username)}"
    }

    fun syncDiagnostics(fallbackError: String? = null) {
        val snap = collector.snapshot()
        diagnostics = snap
        inspectionError = fallbackError
        inspectionPhase = when {
            snap.bestCandidate != null -> RecoveryInspectionPhase.CANDIDATE_READY
            fallbackError != null -> RecoveryInspectionPhase.INSPECTION_ERROR
            !pageLoaded -> RecoveryInspectionPhase.WAITING_PAGE
            else -> RecoveryInspectionPhase.NO_CANDIDATE
        }
    }

    fun runJsInspection(view: WebView, markInspecting: Boolean = false) {
        if (isDisposed.get() || !isInspectionInFlight.compareAndSet(false, true)) return
        if (markInspecting && diagnostics.bestCandidate == null) {
            inspectionPhase = RecoveryInspectionPhase.INSPECTING
        }
        runCatching {
            view.evaluateJavascript(StripchatRecoveryAnalyzer.INSPECTION_JS) { raw ->
                isInspectionInFlight.set(false)
                if (isDisposed.get()) return@evaluateJavascript
                val parsed = StripchatRecoveryAnalyzer.parseJsInspectionResult(raw)
                collector.ingestJsInspection(parsed)
                syncDiagnostics(fallbackError = parsed.errorMessage)
            }
        }.onFailure { ex ->
            isInspectionInFlight.set(false)
            if (!isDisposed.get()) {
                syncDiagnostics(fallbackError = ex.message ?: "Error al ejecutar inspección")
            }
        }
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
                    return !StripchatRecoveryAnalyzer.isAllowedEcosystemUrl(uri.toString())
                }

                override fun shouldInterceptRequest(
                    view: WebView?,
                    request: WebResourceRequest?
                ): WebResourceResponse? {
                    val uri = request?.url ?: return null
                    val raw = uri.toString()
                    if (isDoppioMediaUrl(raw)) {
                        val headers = request.requestHeaders
                        val referer = headerValue(headers, "Referer")?.takeIf(::isAllowedStripchatPageUrl)
                        val origin = headerValue(headers, "Origin")?.takeIf(::isAllowedStripchatOrigin)
                        val requestUserAgent = headerValue(headers, "User-Agent")
                            ?.takeIf { it.length <= 512 && !it.contains('\r') && !it.contains('\n') }
                        if (referer != null || origin != null || requestUserAgent != null) {
                            view?.post {
                                if (!isDisposed.get()) {
                                    if (referer != null) observedMediaReferer = referer
                                    if (origin != null) observedMediaOrigin = origin
                                    if (requestUserAgent != null) observedMediaUserAgent = requestUserAgent
                                }
                            }
                        }
                    }
                    if (StripchatRecoveryAnalyzer.isAllowedEcosystemUrl(raw)) {
                        view?.post {
                            if (isDisposed.get()) return@post
                            collector.recordResource(
                                rawUrl = raw,
                                source = RecoveryResourceSource.INTERCEPT
                            )
                            syncDiagnostics(fallbackError = inspectionError)
                        }
                    }
                    // Returning null keeps normal network loading and TLS verification untouched.
                    return null
                }

                override fun onPageFinished(view: WebView?, url: String?) {
                    super.onPageFinished(view, url)
                    if (isDisposed.get() || view == null) return
                    pageLoaded = true
                    collector.updatePageTitle(view.title.orEmpty())
                    syncDiagnostics()
                    runJsInspection(view, markInspecting = true)
                }
            }
        }
    }

    LaunchedEffect(webView, targetUrl, stripchatCookies) {
        cookieInstallStatus = installImportedStripchatCookies(targetUrl, stripchatCookies)
        if (!isDisposed.get()) webView.loadUrl(targetUrl)
    }

    LaunchedEffect(webView, pageLoaded) {
        if (!pageLoaded) return@LaunchedEffect
        while (!isDisposed.get()) {
            delay(INSPECTION_INTERVAL_MS)
            if (!isDisposed.get()) {
                runJsInspection(webView, markInspecting = false)
            }
        }
    }

    DisposableEffect(webView) {
        onDispose {
            isDisposed.set(true)
            isInspectionInFlight.set(false)
            runCatching {
                webView.stopLoading()
                webView.loadUrl("about:blank")
                webView.removeAllViews()
                webView.destroy()
            }
        }
    }

    StripchatRecoveryDialogScaffold(
        username = channel.username,
        diagnostics = diagnostics,
        inspectionPhase = inspectionPhase,
        inspectionError = inspectionError,
        submitState = submitState,
        requestContextStatus = requestContextStatus,
        onDismiss = onDismiss,
        onRescan = {
            if (submitState is RecoverySubmitState.AcceptedByBridge) {
                submitState = RecoverySubmitState.Idle
            }
            runJsInspection(webView, markInspecting = true)
        },
        onReload = {
            collector.clear()
            pageLoaded = false
            submitState = RecoverySubmitState.Idle
            inspectionError = null
            inspectionPhase = RecoveryInspectionPhase.WAITING_PAGE
            diagnostics = RecoveryDiagnostics()
            webView.reload()
        },
        onSubmit = {
            val candidate = diagnostics.bestCandidate ?: return@StripchatRecoveryDialogScaffold
            if (!canSubmitStripchatRecovery(diagnostics, submitState)) return@StripchatRecoveryDialogScaffold
            val submittedUrl = candidate.url
            val payloadResources = diagnostics.observedResourceUrls
            val title = diagnostics.pageTitle
            submitState = RecoverySubmitState.Sending
            val pageUrl = webView.url.orEmpty()
            val userAgent = observedMediaUserAgent ?: webView.settings.userAgentString.orEmpty()
            val pageOrigin = runCatching {
                Uri.parse(pageUrl).let { uri -> "${uri.scheme}://${uri.authority}" }
            }.getOrDefault("")
            val origin = observedMediaOrigin ?: pageOrigin
            val referer = observedMediaReferer ?: pageUrl
            val thirdPartyAllowed = CookieManager.getInstance().acceptThirdPartyCookies(webView)
            submitScope.launch {
                val cookieInfoSupported = WebViewFeature.isFeatureSupported(WebViewFeature.GET_COOKIE_INFO)
                val cookieSnapshots = if (cookieInfoSupported) {
                    withContext(Dispatchers.IO) {
                        val manager = CookieManager.getInstance()
                        (payloadResources + submittedUrl)
                            .distinct()
                            .filter { StripchatRecoveryAnalyzer.isAllowedEcosystemUrl(it) }
                            .take(StripchatRecoveryAnalyzer.MAX_OBSERVED_URLS)
                            .flatMap { resourceUrl ->
                                runCatching {
                                    CookieManagerCompat.getCookieInfo(manager, resourceUrl)
                                        .map { info -> StripchatBrowserCookieSnapshot(resourceUrl, info) }
                                }.getOrDefault(emptyList())
                            }
                            .take(MAX_COOKIE_SNAPSHOTS)
                    }
                } else {
                    emptyList()
                }
                val requestContext = StripchatBrowserRequestContext(
                    topLevelUrl = pageUrl,
                    referer = referer,
                    origin = origin,
                    userAgent = userAgent,
                    allowThirdPartyCookies = thirdPartyAllowed,
                    cookieInfoSupported = cookieInfoSupported,
                    cookies = cookieSnapshots
                )
                requestContextStatus = buildString {
                    cookieInstallStatus?.let { append(it).append(' ') }
                    if (cookieInfoSupported) {
                        append("Contexto WebView: ${cookieSnapshots.size} cookies con alcance; valores ocultos. ")
                        append(if (observedMediaReferer != null) "Referer observado." else "Referer de página (fallback).")
                    } else {
                        append("WebView no ofrece atributos de cookies; el contexto multimedia se enviará sin cookies.")
                    }
                }
                onSubmitRecovery(submittedUrl, payloadResources, title, requestContext) { result ->
                    if (isDisposed.get()) return@onSubmitRecovery
                    submitState = result.fold(
                        onSuccess = { RecoverySubmitState.AcceptedByBridge(submittedUrl) },
                        onFailure = { err ->
                            RecoverySubmitState.Failed(err.message ?: "Error desconocido al enviar.")
                        }
                    )
                }
            }
        },
        webViewSlot = {
            AndroidView(
                factory = { webView },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(290.dp)
            )
        }
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun StripchatRecoveryDialogScaffold(
    username: String,
    diagnostics: RecoveryDiagnostics,
    inspectionPhase: RecoveryInspectionPhase,
    inspectionError: String?,
    submitState: RecoverySubmitState,
    requestContextStatus: String? = null,
    onDismiss: () -> Unit,
    onRescan: () -> Unit,
    onReload: () -> Unit,
    onSubmit: () -> Unit,
    webViewSlot: @Composable () -> Unit
) {
    val palette = LocalAeroPalette.current
    val scrollState = rememberScrollState()
    val canSubmit = canSubmitStripchatRecovery(diagnostics, submitState)

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
            shape = MaterialTheme.shapes.large,
            color = palette.navContainer.copy(alpha = 0.96f),
            tonalElevation = 6.dp
        ) {
            Column(
                modifier = Modifier
                    .padding(16.dp)
                    .heightIn(max = 680.dp)
                    .verticalScroll(scrollState),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    text = stringResource(R.string.stripchat_recovery_title, username),
                    style = MaterialTheme.typography.titleMedium,
                    color = palette.textPrimary
                )
                Text(
                    text = stringResource(R.string.stripchat_recovery_firefox_notice),
                    style = MaterialTheme.typography.bodySmall,
                    color = palette.textSecondary
                )

                RecoveryDiagnosticsPanel(
                    diagnostics = diagnostics,
                    inspectionPhase = inspectionPhase,
                    inspectionError = inspectionError,
                    submitState = submitState,
                    requestContextStatus = requestContextStatus
                )

                webViewSlot()

                Spacer(Modifier.height(2.dp))
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    TextButton(
                        onClick = onDismiss,
                        modifier = Modifier.testTag("recovery_cancel_button")
                    ) {
                        Text(
                            if (submitState is RecoverySubmitState.AcceptedByBridge) {
                                stringResource(R.string.stripchat_recovery_close)
                            } else {
                                stringResource(R.string.action_cancel)
                            }
                        )
                    }
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        OutlinedButton(
                            onClick = onRescan,
                            enabled = submitState !is RecoverySubmitState.Sending,
                            modifier = Modifier.testTag("recovery_rescan_button")
                        ) {
                            Text(stringResource(R.string.stripchat_recovery_rescan))
                        }
                        OutlinedButton(
                            onClick = onReload,
                            enabled = submitState !is RecoverySubmitState.Sending,
                            modifier = Modifier.testTag("recovery_reload_button")
                        ) {
                            Text(stringResource(R.string.action_refresh))
                        }
                        Button(
                            onClick = onSubmit,
                            enabled = canSubmit,
                            modifier = Modifier.testTag("recovery_submit_button")
                        ) {
                            if (submitState is RecoverySubmitState.Sending) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    CircularProgressIndicator(
                                        modifier = Modifier.size(14.dp),
                                        strokeWidth = 2.dp,
                                        color = MaterialTheme.colorScheme.onPrimary
                                    )
                                    Text(stringResource(R.string.stripchat_recovery_sending))
                                }
                            } else if (
                                submitState is RecoverySubmitState.AcceptedByBridge &&
                                submitState.playlistUrl == diagnostics.bestCandidate?.url
                            ) {
                                Text(stringResource(R.string.stripchat_recovery_sent))
                            } else {
                                Text(stringResource(R.string.stripchat_recovery_send))
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun RecoveryDiagnosticsPanel(
    diagnostics: RecoveryDiagnostics,
    inspectionPhase: RecoveryInspectionPhase,
    inspectionError: String?,
    submitState: RecoverySubmitState,
    requestContextStatus: String?
) {
    val palette = LocalAeroPalette.current
    val (statusText, statusColor) = when (inspectionPhase) {
        RecoveryInspectionPhase.WAITING_PAGE ->
            stringResource(R.string.stripchat_recovery_state_waiting) to palette.textSecondary
        RecoveryInspectionPhase.INSPECTING ->
            stringResource(R.string.stripchat_recovery_state_inspecting) to palette.accentAqua
        RecoveryInspectionPhase.NO_CANDIDATE ->
            stringResource(R.string.stripchat_recovery_state_none) to palette.accentAmber
        RecoveryInspectionPhase.CANDIDATE_READY ->
            stringResource(R.string.stripchat_recovery_state_ready) to palette.accentMint
        RecoveryInspectionPhase.INSPECTION_ERROR ->
            stringResource(
                R.string.stripchat_recovery_state_error,
                inspectionError ?: "sin detalle"
            ) to palette.accentCoral
    }

    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("recovery_diagnostics_panel"),
        shape = MaterialTheme.shapes.small,
        color = palette.backdropTop.copy(alpha = 0.72f),
        border = BorderStroke(1.dp, palette.glassBorderBottom)
    ) {
        Column(
            modifier = Modifier.padding(10.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Text(
                text = statusText,
                style = MaterialTheme.typography.labelMedium,
                color = statusColor,
                modifier = Modifier.testTag("recovery_inspection_status")
            )
            Text(
                text = "Multimedia: ${diagnostics.mediaResourcesCount} · Playlists candidatas: ${diagnostics.candidatePlaylistCount} · <video>: ${diagnostics.videoElementCount}",
                style = MaterialTheme.typography.labelSmall,
                color = palette.textPrimary,
                modifier = Modifier.testTag("recovery_counters")
            )
            diagnostics.bestCandidate?.let { candidate ->
                Text(
                    text = "Candidata (${sourceLabel(candidate.source)}): ${candidate.sanitizedDisplay}",
                    style = MaterialTheme.typography.labelSmall,
                    color = palette.accentMint,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.testTag("recovery_candidate_summary")
                )
            }
            if (diagnostics.sawBlobVideoSource && diagnostics.bestCandidate == null) {
                Text(
                    text = stringResource(R.string.stripchat_recovery_blob_note),
                    style = MaterialTheme.typography.bodySmall,
                    color = palette.accentAmber
                )
            }
            diagnostics.lastDiscardReason?.let { reason ->
                Text(
                    text = "Descartadas: $reason",
                    style = MaterialTheme.typography.labelSmall,
                    color = palette.textSecondary,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.testTag("recovery_discard_summary")
                )
            }
            requestContextStatus?.let { contextStatus ->
                Text(
                    text = contextStatus,
                    style = MaterialTheme.typography.labelSmall,
                    color = palette.textSecondary,
                    modifier = Modifier.testTag("recovery_cookie_context_status")
                )
            }

            when (submitState) {
                RecoverySubmitState.Idle -> Unit
                RecoverySubmitState.Sending -> {
                    Text(
                        text = "Enviando solicitud al bridge del motor…",
                        style = MaterialTheme.typography.labelSmall,
                        color = palette.accentAqua,
                        modifier = Modifier.testTag("recovery_submit_status")
                    )
                }
                is RecoverySubmitState.AcceptedByBridge -> {
                    Text(
                        text = stringResource(R.string.stripchat_recovery_submit_ok),
                        style = MaterialTheme.typography.labelSmall,
                        color = palette.accentMint,
                        modifier = Modifier.testTag("recovery_submit_status")
                    )
                }
                is RecoverySubmitState.Failed -> {
                    Text(
                        text = stringResource(R.string.stripchat_recovery_submit_err, submitState.message),
                        style = MaterialTheme.typography.labelSmall,
                        color = palette.accentCoral,
                        modifier = Modifier.testTag("recovery_submit_status")
                    )
                }
            }
        }
    }
}

private const val MAX_COOKIE_SNAPSHOTS = 128

private suspend fun installImportedStripchatCookies(
    pageUrl: String,
    cookieHeader: String
): String {
    val cookies = StripchatCookieHeader.parse(cookieHeader)
    if (cookieHeader.isBlank()) {
        return "No hay cookies importadas; puedes iniciar sesión directamente en esta ventana."
    }
    if (cookies.isEmpty()) {
        return "No hay cookies de sesión compatibles o el formato no se reconoce; cookies de desafío anti-bot excluidas. Usa nombre=valor; nombre2=valor2."
    }

    val manager = CookieManager.getInstance()
    manager.setAcceptCookie(true)
    val accepted = suspendCancellableCoroutine<Int> { continuation ->
        val remaining = AtomicInteger(cookies.size)
        val acceptedCount = AtomicInteger(0)

        fun finishOne(success: Boolean) {
            if (success) acceptedCount.incrementAndGet()
            if (remaining.decrementAndGet() == 0 && continuation.isActive) {
                continuation.resume(acceptedCount.get())
            }
        }

        cookies.forEach { cookie ->
            val attributes = buildString {
                if (!cookie.name.startsWith("__Host-", ignoreCase = true)) {
                    append("Domain=stripchat.com; ")
                }
                append("Path=/; Secure; SameSite=Lax")
            }
            runCatching {
                manager.setCookie(pageUrl, "${cookie.name}=${cookie.value}; $attributes") { success ->
                    finishOne(success)
                }
            }.onFailure {
                finishOne(false)
            }
        }
    }
    manager.flush()
    return "Cookies importadas al dominio Stripchat: $accepted/${cookies.size} aceptadas; valores ocultos. Esto no confirma que sigan vigentes."
}

private fun headerValue(headers: Map<String, String>, name: String): String? =
    headers.entries.firstOrNull { it.key.equals(name, ignoreCase = true) }
        ?.value
        ?.takeIf { it.isNotBlank() }

private fun isAllowedStripchatPageUrl(raw: String): Boolean {
    val uri = Uri.parse(raw)
    val host = uri.host?.lowercase().orEmpty()
    return uri.scheme.equals("https", ignoreCase = true) &&
        (host == "stripchat.com" || host.endsWith(".stripchat.com"))
}

private fun isAllowedStripchatOrigin(raw: String): Boolean = isAllowedStripchatPageUrl(raw)

private fun isDoppioMediaUrl(raw: String): Boolean {
    val uri = Uri.parse(raw)
    val host = uri.host?.lowercase().orEmpty()
    return uri.scheme.equals("https", ignoreCase = true) &&
        listOf("doppiocdn.com", "doppiocdn.net", "doppiocdn.media").any { suffix ->
            host == suffix || host.endsWith(".$suffix")
        }
}

private fun sourceLabel(source: RecoveryResourceSource): String = when (source) {
    RecoveryResourceSource.INTERCEPT -> "tráfico"
    RecoveryResourceSource.PERFORMANCE_API -> "Performance API"
    RecoveryResourceSource.VIDEO_ELEMENT -> "<video>"
}

private const val INSPECTION_INTERVAL_MS = 1500L
