@file:Suppress("DEPRECATION")

package com.quietreader.app

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.net.Uri
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.webkit.CookieManager
import android.webkit.SslErrorHandler
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.LinearLayout
import android.widget.TextView
import java.io.ByteArrayInputStream
import java.util.Locale

internal class SourceLoginException(message: String) : Exception(message)

internal class SourceLoginTarget(val url: String, val host: String, val port: Int)

/**
 * Resolves a source login page without changing its scheme. An empty loginUrl uses baseUrl; anything
 * else must already be an absolute HTTPS URL. In particular, http:// is rejected rather than upgraded.
 */
internal fun resolveSourceLoginTarget(source: BookSource): SourceLoginTarget {
    val configured = source.loginUrl.trim()
    val value = configured.ifEmpty { source.baseUrl.trim() }
    if (value.any { it == '\r' || it == '\n' || it == '\u0000' }) {
        throw SourceLoginException("登录地址包含无效字符")
    }
    val uri = Uri.parse(value)
    if ("http".equals(uri.scheme, ignoreCase = true)) {
        throw SourceLoginException("登录地址必须使用 HTTPS，不会自动升级 HTTP 地址")
    }
    if (!"https".equals(uri.scheme, ignoreCase = true)) {
        throw SourceLoginException("登录地址必须以 https:// 开头")
    }
    val host = uri.host?.lowercase(Locale.ROOT).orEmpty()
    if (host.isEmpty()) throw SourceLoginException("登录地址缺少主机名")
    if (!uri.userInfo.isNullOrEmpty()) throw SourceLoginException("登录地址不能包含账号或密码")
    return SourceLoginTarget(uri.toString(), host, if (uri.port < 0) 443 else uri.port)
}

/**
 * Full-screen source login browser. It shares Android's process-wide CookieManager with
 * SourceClient's NetworkCookieBridge, but has no JavaScript bridge and cannot navigate away from the
 * configured HTTPS host. Closing it never clears cookies, cancels a search, or changes screen state.
 */
@SuppressLint("SetJavaScriptEnabled")
internal class SourceLoginView(
    context: Context,
    sourceName: String,
    private val target: SourceLoginTarget,
    dark: Boolean,
    private val onClose: () -> Unit,
) : LinearLayout(context) {
    private val background = if (dark) Color.rgb(16, 21, 30) else Color.rgb(247, 249, 252)
    private val ink = if (dark) Color.rgb(237, 242, 248) else Color.rgb(24, 34, 48)
    private val muted = if (dark) Color.rgb(154, 170, 192) else Color.rgb(104, 119, 141)
    private val panel = if (dark) Color.rgb(26, 34, 48) else Color.rgb(255, 255, 255)
    private val accent = if (dark) Color.rgb(118, 167, 255) else Color.rgb(52, 120, 246)

    private val status = TextView(context).apply {
        setTextColor(muted)
        textSize = 12f
        setPadding(dp(16), dp(2), dp(16), dp(8))
        text = "登录完成后点「关闭」；之后的搜索会沿用 Cookie。"
    }

    private val webView = WebView(context)
    private var closed = false

    init {
        status.text = "仅允许 https://${target.host} 页面。登录完成后点「关闭」，即可返回并重试搜索。"
        orientation = VERTICAL
        setBackgroundColor(background)
        fitsSystemWindows = true
        setOnApplyWindowInsetsListener { view, insets ->
            val bars = insets.getInsets(
                WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout(),
            )
            view.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            insets
        }

        addView(buildHeader(context, sourceName), LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        addView(status, LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        addView(webView, LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))

        configureWebView()
        webView.loadUrl(target.url)
    }

    private fun buildHeader(context: Context, sourceName: String): View =
        LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16), dp(10), dp(10), dp(6))
            setBackgroundColor(panel)

            addView(
                TextView(context).apply {
                    text = "登录 · $sourceName"
                    setTextColor(ink)
                    textSize = 17f
                    setSingleLine(true)
                    ellipsize = android.text.TextUtils.TruncateAt.END
                },
                LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f),
            )
            addView(
                TextView(context).apply {
                    text = "关闭"
                    setTextColor(accent)
                    textSize = 15f
                    gravity = Gravity.CENTER
                    setPadding(dp(16), dp(10), dp(16), dp(10))
                    isClickable = true
                    isFocusable = true
                    setOnClickListener { close() }
                },
                LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT),
            )
        }

    private fun configureWebView() {
        webView.setBackgroundColor(background)
        webView.isScrollbarFadingEnabled = true
        webView.settings.apply {
            // Login forms commonly need JavaScript. The security boundary is the absent JS bridge,
            // exact-host navigation, HTTPS-only loads and disabled local-content access.
            javaScriptEnabled = true
            javaScriptCanOpenWindowsAutomatically = false
            setSupportMultipleWindows(false)
            domStorageEnabled = true
            databaseEnabled = false
            allowFileAccess = false
            allowContentAccess = false
            allowFileAccessFromFileURLs = false
            allowUniversalAccessFromFileURLs = false
            mixedContentMode = android.webkit.WebSettings.MIXED_CONTENT_NEVER_ALLOW
            mediaPlaybackRequiresUserGesture = true
        }
        try {
            CookieManager.getInstance().apply {
                setAcceptCookie(true)
                setAcceptThirdPartyCookies(webView, false)
            }
        } catch (_: RuntimeException) {
            // SourceClient treats a missing WebView cookie store as non-fatal as well.
        }
        webView.webViewClient = GuardedClient()
    }

    fun handleBack(): Boolean {
        if (closed) return true
        if (webView.canGoBack()) {
            webView.goBack()
        } else {
            close()
        }
        return true
    }

    fun destroyLoginView() {
        if (closed) return
        closed = true
        webView.stopLoading()
        webView.webViewClient = WebViewClient()
        webView.destroy()
    }

    private fun close() {
        if (closed) return
        try {
            CookieManager.getInstance().flush()
        } catch (_: RuntimeException) {
            // The login itself already succeeded or was abandoned; closing must remain reliable.
        }
        onClose()
    }

    private fun isAllowedNavigation(uri: Uri): Boolean =
        "https".equals(uri.scheme, ignoreCase = true) &&
            uri.host?.lowercase(Locale.ROOT) == target.host &&
            (if (uri.port < 0) 443 else uri.port) == target.port && uri.userInfo.isNullOrEmpty()

    private fun rejectNavigation(uri: Uri) {
        post {
            if (closed) return@post
            status.text = if ("https".equals(uri.scheme, ignoreCase = true)) {
                "已阻止跳转到登录站点以外的域名。"
            } else {
                "已阻止非 HTTPS 跳转；不会自动升级 HTTP 地址。"
            }
        }
    }

    private fun showFailure(message: String) {
        post {
            if (closed) return@post
            status.text = message
        }
    }

    private inner class GuardedClient : WebViewClient() {
        override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
            val uri = request.url
            return if (isAllowedNavigation(uri)) {
                false
            } else {
                rejectNavigation(uri)
                true
            }
        }

        override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
            if (request.isForMainFrame && !isAllowedNavigation(request.url)) {
                rejectNavigation(request.url)
                return WebResourceResponse(
                    "text/plain",
                    "UTF-8",
                    ByteArrayInputStream("Blocked non-HTTPS or external navigation".toByteArray()),
                )
            }
            return null
        }

        override fun onPageStarted(view: WebView, url: String, favicon: android.graphics.Bitmap?) {
            val uri = Uri.parse(url)
            if (!isAllowedNavigation(uri)) {
                view.stopLoading()
                rejectNavigation(uri)
            }
        }

        override fun onReceivedSslError(view: WebView, handler: SslErrorHandler, error: android.net.http.SslError) {
            handler.cancel()
            showFailure("证书校验失败，已取消加载。")
        }

        override fun onReceivedHttpError(
            view: WebView,
            request: WebResourceRequest,
            errorResponse: WebResourceResponse,
        ) {
            if (request.isForMainFrame) {
                showFailure("登录页返回 HTTP ${errorResponse.statusCode}。")
            }
        }

        override fun onReceivedError(
            view: WebView,
            request: WebResourceRequest,
            error: WebResourceError,
        ) {
            if (request.isForMainFrame) {
                showFailure("登录页加载失败：${error.description}")
            }
        }
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density + 0.5f).toInt()
}
