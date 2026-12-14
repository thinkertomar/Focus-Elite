package com.focusguardpro.app

import android.annotation.SuppressLint
import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.Uri
import android.net.http.SslError
import android.os.Bundle
import android.util.Log
import android.view.View
import android.view.ViewGroup
import android.webkit.ConsoleMessage
import android.webkit.JavascriptInterface
import android.webkit.RenderProcessGoneDetail
import android.webkit.SslErrorHandler
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.File
import java.util.Locale

class PracticeSessionActivity : AppCompatActivity() {

    companion object {
        private const val TAG = "PracticeSession"
        private const val LOCAL_ASSET_BASE_PREFIX = "/android_asset/jee-pwa/"
        private const val LOCAL_ENTRY_URL = "file:///android_asset/jee-pwa/index.html"

        // Strict Option-A allowlist: ONLY JEE diagrams (Quizrr CDN) and MathJax equations (jsDelivr).
        // Every other domain, tracker, analytics endpoint, font host, or ad network is hard-blocked.
        internal val ALLOWED_REMOTE_HOSTS = setOf(
            "cdn.quizrr.in",
            "cdn.jsdelivr.net"
        )

        internal fun isAllowedLocalAssetUri(uri: Uri?): Boolean {
            if (uri == null) return false
            val scheme = uri.scheme?.lowercase(Locale.US) ?: return false
            if (scheme != "file") return false
            if (!uri.host.isNullOrEmpty() || uri.userInfo != null) return false
            val rawUri = uri.toString()
            if (rawUri.contains("%2e", ignoreCase = true) ||
                rawUri.contains("%5c", ignoreCase = true) ||
                rawUri.contains("\\")
            ) {
                return false
            }
            val rawPath = uri.path ?: return false
            if (rawPath.contains("..") || rawPath.contains("\\")) return false
            val normalized = try {
                File(rawPath).canonicalPath
            } catch (_: Throwable) {
                return false
            }
            return normalized.startsWith(LOCAL_ASSET_BASE_PREFIX)
        }

        internal fun isAllowedResourceUri(uri: Uri?): Boolean {
            if (uri == null) return false
            val scheme = uri.scheme?.lowercase(Locale.US) ?: return false
            return when (scheme) {
                "file" -> isAllowedLocalAssetUri(uri)
                "https" -> {
                    if (uri.userInfo != null) return false
                    if (uri.port != -1 && uri.port != 443) return false
                    val host = uri.host?.lowercase(Locale.US)?.trimEnd('.') ?: return false
                    host in ALLOWED_REMOTE_HOSTS
                }
                "about" -> uri.toString().equals("about:blank", ignoreCase = true)
                "data" -> {
                    val ssp = uri.schemeSpecificPart?.lowercase(Locale.US) ?: return false
                    ssp.startsWith("image/") || ssp.startsWith("font/") || ssp.startsWith("application/font")
                }
                else -> false
            }
        }

        internal fun isAllowlistedDiagramUri(uri: Uri?): Boolean {
            if (uri == null) return false
            val scheme = uri.scheme?.lowercase(Locale.US) ?: return false
            if (scheme != "https") return false
            if (uri.userInfo != null) return false
            if (uri.port != -1 && uri.port != 443) return false
            val host = uri.host?.lowercase(Locale.US)?.trimEnd('.') ?: return false
            return host in JeeDiagramFetcher.DEFAULT_DIAGRAM_HOSTS
        }
    }

    private lateinit var configManager: SystemConfigManager
    private lateinit var diagramFetcher: JeeDiagramFetcher
    private var webView: WebView? = null
    private var networkCallback: ConnectivityManager.NetworkCallback? = null

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_practice_session)

        findViewById<View>(R.id.practiceRoot)?.let { root ->
            ViewCompat.setOnApplyWindowInsetsListener(root) { v, insets ->
                val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.ime())
                v.setPadding(bars.left, bars.top, bars.right, bars.bottom)
                insets
            }
            ViewCompat.requestApplyInsets(root)
        }

        configManager = SystemConfigManager(this)
        val browserUa = try {
            WebSettings.getDefaultUserAgent(this)
        } catch (_: Throwable) {
            JeeDiagramFetcher.DEFAULT_BROWSER_USER_AGENT
        }
        diagramFetcher = JeeDiagramFetcher(
            cacheDir = applicationContext.cacheDir,
            allowedHosts = JeeDiagramFetcher.DEFAULT_DIAGRAM_HOSTS,
            networkAvailableProvider = { isNetworkAvailable() },
            userAgent = browserUa
        )

        // Always ensure any legacy Exam Lock flag is cleared so the user is never trapped
        lifecycleScope.launch(Dispatchers.IO) {
            try {
                configManager.setPwaLockActive(false)
            } catch (_: Throwable) {}
        }

        findViewById<View>(R.id.btnEngageLock)?.visibility = View.GONE

        val wv = findViewById<WebView>(R.id.jeeWebView) ?: run {
            finish()
            return
        }
        webView = wv

        wv.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            databaseEnabled = true
            allowFileAccess = true
            allowContentAccess = false
            @Suppress("DEPRECATION")
            allowFileAccessFromFileURLs = true
            @Suppress("DEPRECATION")
            allowUniversalAccessFromFileURLs = true
            loadsImagesAutomatically = true
            blockNetworkImage = false
            mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
            setGeolocationEnabled(false)
            @Suppress("DEPRECATION")
            saveFormData = false
            setSupportMultipleWindows(false)
            cacheMode = resolveWebViewCacheMode()
            setSupportZoom(true)
            builtInZoomControls = true
            displayZoomControls = false
            useWideViewPort = true
            loadWithOverviewMode = true
        }

        wv.addJavascriptInterface(
            object {
                @JavascriptInterface
                fun exitPractice() {
                    runOnUiThread {
                        finish()
                    }
                }

                @JavascriptInterface
                fun isDeviceOnline(): Boolean {
                    return isNetworkAvailable()
                }

                @JavascriptInterface
                fun getDiagramDiagnostic(rawUrl: String?): String {
                    if (rawUrl.isNullOrBlank()) {
                        return if (isNetworkAvailable()) {
                            "Diagram URL missing or invalid"
                        } else {
                            "Offline — connect to the internet and tap Retry"
                        }
                    }
                    return diagramFetcher.getDiagnosticSummary(rawUrl)
                }

                @JavascriptInterface
                fun reportImageError(rawUrl: String?, attempt: Int, jsOnline: Boolean) {
                    val safeRef = JeeDiagramFetcher.sanitizeForLog(rawUrl.orEmpty())
                    val diag = rawUrl?.let { diagramFetcher.getDiagnostic(it) }
                    Log.w(
                        TAG,
                        "Diagram <img> error ref=$safeRef attempt=$attempt jsOnline=$jsOnline nativeOnline=${isNetworkAvailable()} status=${diag?.status ?: "UNKNOWN"} http=${diag?.httpCode ?: -1}"
                    )
                }

                @JavascriptInterface
                fun requestDiagramDataUri(rawUrl: String?, requestId: String?) {
                    val safeReqId = requestId.orEmpty()
                    val url = rawUrl.orEmpty().trim()
                    if (safeReqId.isEmpty() || url.isEmpty()) return
                    lifecycleScope.launch(Dispatchers.IO) {
                        val (dataUri, diagMsg) = diagramFetcher.fetchAsDataUri(url)
                        val jsReqId = JSONObject.quote(safeReqId)
                        val jsDataUri = if (dataUri != null) JSONObject.quote(dataUri) else "null"
                        val jsDiag = JSONObject.quote(diagMsg)
                        runOnUiThread {
                            if (isFinishing || isDestroyed) return@runOnUiThread
                            webView?.evaluateJavascript(
                                "if (typeof window.__onDiagramDataUri === 'function') { window.__onDiagramDataUri($jsReqId, $jsDataUri, $jsDiag); }",
                                null
                            )
                        }
                    }
                }
            },
            "FocusEliteBridge"
        )

        wv.webChromeClient = object : WebChromeClient() {
            override fun onConsoleMessage(consoleMessage: ConsoleMessage?): Boolean {
                if (consoleMessage != null &&
                    (consoleMessage.messageLevel() == ConsoleMessage.MessageLevel.ERROR ||
                        consoleMessage.messageLevel() == ConsoleMessage.MessageLevel.WARNING)
                ) {
                    Log.w(
                        TAG,
                        "WebView console [${consoleMessage.messageLevel()}]: ${consoleMessage.message()?.take(240)}"
                    )
                }
                return super.onConsoleMessage(consoleMessage)
            }
        }

        wv.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                // Only allow staying inside the local bundled JEE PWA assets; block all external/scheme navigations.
                return !isAllowedLocalAssetUri(request?.url)
            }

            override fun shouldInterceptRequest(
                view: WebView?,
                request: WebResourceRequest?
            ): WebResourceResponse? {
                val uri = request?.url
                if (!isAllowedResourceUri(uri)) {
                    Log.w(TAG, "Blocked disallowed subresource: ${JeeDiagramFetcher.sanitizeForLog(uri?.toString().orEmpty())}")
                    return buildBlockedResponse()
                }
                // Serve allowlisted Quizrr CDN diagrams via our HTTPS-verified, disk-cached fetcher
                // so file:// origin WebView CORS/cache quirks never break diagram rendering.
                if (isAllowlistedDiagramUri(uri)) {
                    return diagramFetcher.fetchAsWebResourceResponse(uri.toString())
                }
                return super.shouldInterceptRequest(view, request)
            }

            override fun onReceivedError(
                view: WebView?,
                request: WebResourceRequest?,
                error: WebResourceError?
            ) {
                super.onReceivedError(view, request, error)
                val url = request?.url?.toString().orEmpty()
                val code = error?.errorCode ?: -1
                val desc = error?.description?.toString().orEmpty()
                if (isAllowlistedDiagramUri(request?.url)) {
                    val status = if (!isNetworkAvailable()) {
                        JeeDiagramFetcher.DiagnosticStatus.OFFLINE
                    } else {
                        JeeDiagramFetcher.DiagnosticStatus.DNS_OR_NETWORK_ERROR
                    }
                    diagramFetcher.recordExternalFailure(url, status, 503, "webview_err=$code")
                }
                Log.w(
                    TAG,
                    "WebView resource error ref=${JeeDiagramFetcher.sanitizeForLog(url)} code=$code desc=${desc.take(120)}"
                )
            }

            override fun onReceivedHttpError(
                view: WebView?,
                request: WebResourceRequest?,
                errorResponse: WebResourceResponse?
            ) {
                super.onReceivedHttpError(view, request, errorResponse)
                val url = request?.url?.toString().orEmpty()
                val statusCode = errorResponse?.statusCode ?: -1
                if (isAllowlistedDiagramUri(request?.url) && diagramFetcher.getDiagnostic(url) == null) {
                    diagramFetcher.recordExternalFailure(
                        url,
                        JeeDiagramFetcher.DiagnosticStatus.HTTP_ERROR,
                        statusCode,
                        "http=$statusCode"
                    )
                }
                Log.w(
                    TAG,
                    "WebView HTTP error ref=${JeeDiagramFetcher.sanitizeForLog(url)} http=$statusCode"
                )
            }

            override fun onReceivedSslError(
                view: WebView?,
                handler: SslErrorHandler?,
                error: SslError?
            ) {
                // Security invariant: NEVER call handler.proceed() on TLS/SSL errors.
                handler?.cancel()
                val url = error?.url.orEmpty()
                val primaryError = error?.primaryError ?: -1
                if (url.isNotEmpty()) {
                    diagramFetcher.recordExternalFailure(
                        url,
                        JeeDiagramFetcher.DiagnosticStatus.SSL_ERROR,
                        525,
                        "ssl_err=$primaryError"
                    )
                }
                Log.w(
                    TAG,
                    "WebView SSL error (canceled) ref=${JeeDiagramFetcher.sanitizeForLog(url)} primaryError=$primaryError"
                )
            }

            override fun onRenderProcessGone(view: WebView?, detail: RenderProcessGoneDetail?): Boolean {
                (view?.parent as? ViewGroup)?.removeView(view)
                view?.destroy()
                Toast.makeText(
                    this@PracticeSessionActivity,
                    "Practice session view reloaded.",
                    Toast.LENGTH_SHORT
                ).show()
                finish()
                return true
            }
        }

        registerConnectivityMonitor()
        wv.loadUrl(LOCAL_ENTRY_URL)

        onBackPressedDispatcher.addCallback(
            this,
            object : OnBackPressedCallback(true) {
                override fun handleOnBackPressed() {
                    val currentWv = webView
                    if (currentWv != null && currentWv.canGoBack()) {
                        currentWv.goBack()
                    } else {
                        finish()
                    }
                }
            }
        )
    }

    override fun onResume() {
        super.onResume()
        webView?.let { wv ->
            wv.settings.cacheMode = resolveWebViewCacheMode()
            wv.onResume()
        }
    }

    override fun onPause() {
        webView?.onPause()
        super.onPause()
    }

    private fun resolveWebViewCacheMode(): Int {
        return if (isNetworkAvailable()) {
            WebSettings.LOAD_DEFAULT
        } else {
            WebSettings.LOAD_CACHE_ELSE_NETWORK
        }
    }

    private fun registerConnectivityMonitor() {
        try {
            val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return
            val callback = object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) {
                    runOnUiThread {
                        if (isFinishing || isDestroyed) return@runOnUiThread
                        webView?.let { wv ->
                            wv.settings.cacheMode = WebSettings.LOAD_DEFAULT
                            wv.evaluateJavascript(
                                "if (typeof window.onNativeNetworkRestored === 'function') { window.onNativeNetworkRestored(); }",
                                null
                            )
                        }
                    }
                }
            }
            val request = NetworkRequest.Builder()
                .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                .build()
            cm.registerNetworkCallback(request, callback)
            networkCallback = callback
        } catch (_: Throwable) {
            // Best-effort connectivity listener; manual Retry remains available.
        }
    }

    private fun unregisterConnectivityMonitor() {
        val cb = networkCallback ?: return
        networkCallback = null
        try {
            val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            cm?.unregisterNetworkCallback(cb)
        } catch (_: Throwable) {}
    }

    private fun buildBlockedResponse(): WebResourceResponse {
        return WebResourceResponse(
            "text/plain",
            "UTF-8",
            403,
            "Blocked by Focus Elite Allowlist",
            mapOf("Cache-Control" to "no-store"),
            ByteArrayInputStream(ByteArray(0))
        )
    }

    private fun isNetworkAvailable(): Boolean {
        return try {
            val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return false
            val net = cm.activeNetwork ?: return false
            val caps = cm.getNetworkCapabilities(net) ?: return false
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
        } catch (_: Throwable) {
            true
        }
    }

    override fun onDestroy() {
        unregisterConnectivityMonitor()
        webView?.let { wv ->
            (wv.parent as? ViewGroup)?.removeView(wv)
            wv.destroy()
        }
        webView = null
        super.onDestroy()
    }
}
