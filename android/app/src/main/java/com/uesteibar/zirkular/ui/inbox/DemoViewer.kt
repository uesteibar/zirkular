package com.uesteibar.zirkular.ui.inbox

import android.annotation.SuppressLint
import android.view.MotionEvent
import android.webkit.CookieManager
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
import java.io.ByteArrayInputStream

/**
 * Strict URL allowlist for sandboxed HTML demos:
 * Only the exact ticket URL on the main frame is allowed over the network.
 * Every other network request (any `fetch`, `XHR`, image/script/CSS URL, or redirect) is blocked.
 */
object DemoSandboxPolicy {
    fun isAllowedRequest(requestUrl: String?, ticketUrl: String, isForMainFrame: Boolean): Boolean {
        if (requestUrl.isNullOrEmpty()) return false
        if (requestUrl.startsWith("data:") || requestUrl.startsWith("blob:")) return true
        return isForMainFrame && requestUrl == ticketUrl
    }

    fun isAllowedNavigation(targetUrl: String?, ticketUrl: String): Boolean =
        targetUrl == ticketUrl
}

/**
 * Sandboxed WebView for `demo` blocks:
 * - JavaScript enabled (so interactive HTML demos work)
 * - No file access, no content access, no DOM storage, no database, no geolocation
 * - No cookies (first-party or third-party)
 * - No JS bridge (`addJavascriptInterface` never called)
 * - Navigation outside the ticket URL blocked (`shouldOverrideUrlLoading`)
 * - All subresource / fetch / XHR network requests outside the ticket URL blocked (`shouldInterceptRequest`)
 */
@SuppressLint("SetJavaScriptEnabled", "ClickableViewAccessibility")
@Composable
fun SandboxedDemoWebView(
    ticketUrl: String,
    modifier: Modifier = Modifier,
    interactive: Boolean = true,
) {
    val context = LocalContext.current
    val webView = remember(context, ticketUrl, interactive) {
        val wv = WebView(context)
        wv.apply {
            CookieManager.getInstance().apply {
                setAcceptCookie(false)
                setAcceptThirdPartyCookies(wv, false)
            }
            settings.apply {
                javaScriptEnabled = true
                allowFileAccess = false
                allowContentAccess = false
                @Suppress("DEPRECATION")
                allowFileAccessFromFileURLs = false
                @Suppress("DEPRECATION")
                allowUniversalAccessFromFileURLs = false
                domStorageEnabled = false
                @Suppress("DEPRECATION")
                databaseEnabled = false
                @Suppress("DEPRECATION")
                setGeolocationEnabled(false)
                javaScriptCanOpenWindowsAutomatically = false
                setSupportMultipleWindows(false)
                mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
                cacheMode = WebSettings.LOAD_NO_CACHE
                loadWithOverviewMode = true
                useWideViewPort = true
                builtInZoomControls = false
                displayZoomControls = false
            }
            isFocusable = interactive
            isFocusableInTouchMode = interactive
            if (!interactive) {
                setOnTouchListener { _, _ -> true }
            } else {
                setOnTouchListener { v, event ->
                    if (event.action == MotionEvent.ACTION_DOWN) {
                        v.parent?.requestDisallowInterceptTouchEvent(true)
                    }
                    false
                }
            }
            webViewClient = object : WebViewClient() {
                override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                    val target = request?.url?.toString()
                    return !DemoSandboxPolicy.isAllowedNavigation(target, ticketUrl)
                }

                override fun shouldInterceptRequest(view: WebView?, request: WebResourceRequest?): WebResourceResponse? {
                    val url = request?.url?.toString()
                    val mainFrame = request?.isForMainFrame == true
                    if (DemoSandboxPolicy.isAllowedRequest(url, ticketUrl, mainFrame)) {
                        return null
                    }
                    return WebResourceResponse(
                        "text/plain",
                        "utf-8",
                        403,
                        "Blocked by sandbox",
                        emptyMap(),
                        ByteArrayInputStream(ByteArray(0)),
                    )
                }
            }
            loadUrl(ticketUrl)
        }
    }

    DisposableEffect(webView) {
        onDispose {
            webView.stopLoading()
            webView.loadUrl("about:blank")
            webView.destroy()
        }
    }

    AndroidView(
        factory = { webView },
        modifier = modifier,
    )
}
