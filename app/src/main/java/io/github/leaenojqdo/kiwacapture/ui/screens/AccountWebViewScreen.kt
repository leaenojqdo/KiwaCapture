package io.github.leaenojqdo.kiwacapture.ui.screens

import android.content.Intent
import android.net.Uri
import android.webkit.CookieManager
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import io.github.leaenojqdo.kiwacapture.security.AccountPlatform

@Composable
fun AccountWebViewScreen(
    platform: AccountPlatform,
    onClose: () -> Unit,
    onBrowserClosed: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val hostView = LocalView.current
    var webView by remember { mutableStateOf<WebView?>(null) }
    var currentUrl by remember { mutableStateOf(platform.homeUrl) }
    var pageTitle by remember { mutableStateOf(platform.label) }
    var errorText by remember { mutableStateOf<String?>(null) }
    val disposed = remember { java.util.concurrent.atomic.AtomicBoolean(false) }

    fun closeBrowser() {
        if (disposed.compareAndSet(false, true)) {
            webView?.let { view ->
                runCatching {
                    view.stopLoading()
                    view.loadUrl("about:blank")
                    view.removeAllViews()
                    view.destroy()
                }
            }
            runCatching { CookieManager.getInstance().flush() }
            onBrowserClosed()
        }
        onClose()
    }

    BackHandler(enabled = true) {
        val view = webView
        if (view?.canGoBack() == true) view.goBack() else closeBrowser()
    }

    DisposableEffect(Unit) {
        hostView.keepScreenOn = true
        onDispose { hostView.keepScreenOn = false }
    }

    Column(modifier.fillMaxSize().padding(horizontal = 8.dp, vertical = 4.dp)) {
        Text(platform.label, style = MaterialTheme.typography.titleLarge)
        Text(
            text = Uri.parse(currentUrl).host.orEmpty(),
            style = MaterialTheme.typography.bodySmall,
            maxLines = 1
        )
        Spacer(Modifier.height(4.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            IconButton(onClick = { webView?.takeIf { it.canGoBack() }?.goBack() }) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Atrás")
            }
            IconButton(onClick = { webView?.takeIf { it.canGoForward() }?.goForward() }) {
                Icon(Icons.AutoMirrored.Filled.ArrowForward, contentDescription = "Adelante")
            }
            IconButton(onClick = { webView?.reload() }) {
                Icon(Icons.Default.Refresh, contentDescription = "Recargar")
            }
            IconButton(onClick = ::closeBrowser) {
                Icon(Icons.Default.Close, contentDescription = "Cerrar navegador")
            }
        }
        errorText?.let {
            Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
        }
        AndroidView(
            modifier = Modifier.weight(1f).fillMaxWidth(),
            factory = { viewContext ->
                WebView(viewContext).apply {
                    settings.javaScriptEnabled = true
                    settings.domStorageEnabled = true
                    settings.allowFileAccess = false
                    settings.allowContentAccess = false
                    settings.mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
                    settings.mediaPlaybackRequiresUserGesture = true
                    settings.setSupportMultipleWindows(false)
                    webViewClient = object : WebViewClient() {
                        override fun shouldOverrideUrlLoading(
                            view: WebView,
                            request: WebResourceRequest
                        ): Boolean {
                            val uri = request.url
                            if (!uri.scheme.equals("https", ignoreCase = true)) {
                                if (uri.scheme in setOf("mailto", "tel")) {
                                    runCatching {
                                        context.startActivity(Intent(Intent.ACTION_VIEW, uri))
                                    }
                                }
                                return true
                            }
                            if (uri.host.equals("accounts.google.com", ignoreCase = true)) {
                                errorText = "Google requiere el navegador del sistema. La sesión externa no se copia automáticamente a KiwaCapture."
                                runCatching {
                                    context.startActivity(
                                        Intent(Intent.ACTION_VIEW, uri).addCategory(Intent.CATEGORY_BROWSABLE)
                                    )
                                }
                                return true
                            }
                            return false
                        }

                        override fun onPageStarted(view: WebView?, url: String?, favicon: android.graphics.Bitmap?) {
                            super.onPageStarted(view, url, favicon)
                            currentUrl = url?.takeIf { it.startsWith("https://", true) } ?: currentUrl
                            errorText = null
                        }

                        override fun onPageFinished(view: WebView?, url: String?) {
                            super.onPageFinished(view, url)
                            pageTitle = view?.title?.takeIf(String::isNotBlank) ?: platform.label
                        }

                        override fun onReceivedError(
                            view: WebView?,
                            request: WebResourceRequest?,
                            error: android.webkit.WebResourceError?
                        ) {
                            super.onReceivedError(view, request, error)
                            if (request?.isForMainFrame == true) {
                                errorText = "No se pudo cargar esta página. Revisa la conexión e inténtalo de nuevo."
                            }
                        }
                    }
                    webView = this
                    loadUrl(platform.homeUrl)
                }
            }
        )
        Text(pageTitle, style = MaterialTheme.typography.labelSmall, maxLines = 1)
    }

    DisposableEffect(Unit) {
        onDispose {
            if (disposed.compareAndSet(false, true)) {
                webView?.let { view ->
                    runCatching {
                        view.stopLoading()
                        view.loadUrl("about:blank")
                        view.removeAllViews()
                        view.destroy()
                    }
                }
                onBrowserClosed()
            }
        }
    }
}
