package com.focusguardpro.app

import android.annotation.SuppressLint
import android.net.Uri
import android.os.Bundle
import android.util.Log
import android.view.View
import android.view.ViewGroup
import android.webkit.ConsoleMessage
import android.webkit.JavascriptInterface
import android.webkit.RenderProcessGoneDetail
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
        private const val LOCAL_DIAGRAM_PREFIX = "/android_asset/jee-pwa/diagrams/"
        private const val LOCAL_ENTRY_URL = "file:///android_asset/jee-pwa/index.html"

        // 100% OFFLINE / ZERO-INTERNET: All JEE questions, math rendering, and all 2,224
        // diagrams are bundled locally inside APK assets. Zero remote domains are permitted.
        internal val ALLOWED_REMOTE_HOSTS: Set<String> = emptySet()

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
                "about" -> uri.toString().equals("about:blank", ignoreCase = true)
                "data" -> {
                    val ssp = uri.schemeSpecificPart?.lowercase(Locale.US) ?: return false
                    ssp.startsWith("image/") || ssp.startsWith("font/") || ssp.startsWith("application/font")
                }
                else -> false
            }
        }

        internal fun isOfflineDiagramAssetUri(uri: Uri?): Boolean {
            if (!isAllowedLocalAssetUri(uri)) return false
            val rawPath = uri?.path ?: return false
            val normalized = try {
                File(rawPath).canonicalPath
            } catch (_: Throwable) {
                return false
            }
            return normalized.startsWith(LOCAL_DIAGRAM_PREFIX)
        }
    }

    private lateinit var configManager: SystemConfigManager
    private lateinit var diagramPack: OfflineDiagramPack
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
        diagramPack = OfflineDiagramPack(
            assets = applicationContext.assets,
            cacheDir = applicationContext.cacheDir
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
            allowUniversalAccessFromFileURLs = false
            loadsImagesAutomatically = true
            blockNetworkImage = false
            // Hard-disable all network requests at the WebView engine level (100% offline).
            blockNetworkLoads = true
            mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
            setGeolocationEnabled(false)
            @Suppress("DEPRECATION")
            saveFormData = false
            setSupportMultipleWindows(false)
            cacheMode = WebSettings.LOAD_NO_CACHE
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
                fun isDeviceOnline(): Boolean = false

                @JavascriptInterface
                fun getDiagramDiagnostic(rawUrl: String?): String {
                    return if (diagramPack.contains(rawUrl)) {
                        "Bundled offline diagram ready — tap Retry"
                    } else {
                        "Offline diagram asset missing from bundle"
                    }
                }

                @JavascriptInterface
                fun reportImageError(rawUrl: String?, attempt: Int, jsOnline: Boolean) {
                    val safeName = OfflineDiagramPack.normalizeDiagramFileName(rawUrl) ?: "unknown"
                    Log.w(TAG, "Offline diagram <img> error file=$safeName attempt=$attempt inPack=${diagramPack.contains(rawUrl)}")
                }

                @JavascriptInterface
                fun requestDiagramDataUri(rawUrl: String?, requestId: String?) {
                    val safeReqId = requestId.orEmpty()
                    val url = rawUrl.orEmpty().trim()
                    if (safeReqId.isEmpty() || url.isEmpty()) return
                    lifecycleScope.launch(Dispatchers.IO) {
                        val dataUri = diagramPack.fetchAsDataUri(url)
                        val diagMsg = if (dataUri != null) {
                            "Loaded from offline pack"
                        } else {
                            "Offline diagram asset could not be read"
                        }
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
                    Log.w(TAG, "Blocked external/disallowed subresource (offline mode): ${uri?.scheme ?: "unknown"}")
                    return buildBlockedResponse()
                }
                if (isOfflineDiagramAssetUri(uri)) {
                    return diagramPack.fetchAsWebResourceResponse(uri?.path)
                }
                return super.shouldInterceptRequest(view, request)
            }

            override fun onReceivedError(
                view: WebView?,
                request: WebResourceRequest?,
                error: WebResourceError?
            ) {
                super.onReceivedError(view, request, error)
                Log.w(
                    TAG,
                    "WebView local resource error code=${error?.errorCode ?: -1} desc=${error?.description?.toString()?.take(120)}"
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
        webView?.onResume()
    }

    override fun onPause() {
        webView?.onPause()
        super.onPause()
    }

    private fun buildBlockedResponse(): WebResourceResponse {
        return WebResourceResponse(
            "text/plain",
            "UTF-8",
            403,
            "Blocked — Focus Elite is 100% Offline",
            mapOf("Cache-Control" to "no-store"),
            ByteArrayInputStream(ByteArray(0))
        )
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
