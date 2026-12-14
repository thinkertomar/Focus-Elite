package com.focusguardpro.app

import android.annotation.SuppressLint
import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import android.webkit.JavascriptInterface
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebChromeClient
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
import java.io.ByteArrayInputStream
import java.io.File
import java.util.Locale

class PracticeSessionActivity : AppCompatActivity() {

    companion object {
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
    }

    private lateinit var configManager: SystemConfigManager
    private var webView: WebView? = null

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
            cacheMode = if (isNetworkAvailable()) {
                WebSettings.LOAD_DEFAULT
            } else {
                WebSettings.LOAD_CACHE_ELSE_NETWORK
            }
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
            },
            "FocusEliteBridge"
        )

        wv.webChromeClient = WebChromeClient()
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
                if (isAllowedResourceUri(uri)) {
                    return super.shouldInterceptRequest(view, request)
                }
                return buildBlockedResponse()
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
        webView?.let { wv ->
            (wv.parent as? ViewGroup)?.removeView(wv)
            wv.destroy()
        }
        webView = null
        super.onDestroy()
    }
}
