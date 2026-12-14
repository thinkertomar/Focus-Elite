package com.focusguardpro.app

import android.app.Application
import android.content.Context
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.net.SocketTimeoutException
import java.util.concurrent.atomic.AtomicInteger
import javax.net.ssl.SSLException

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class JeeDiagramPipelineTest {

    private lateinit var tempCacheDir: File

    // Minimal valid 1x1 PNG header + bytes
    private val samplePngBytes = byteArrayOf(
        0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A,
        0x00, 0x00, 0x00, 0x0D, 0x49, 0x48, 0x44, 0x52
    )

    @Before
    fun setUp() {
        val ctx: Context = ApplicationProvider.getApplicationContext()
        tempCacheDir = File(ctx.cacheDir, "test_jee_diagrams_${System.nanoTime()}").apply { mkdirs() }
    }

    @Test
    fun fetcher_blocksCleartextAndNonAllowlistedHosts() {
        val calls = AtomicInteger(0)
        val fetcher = JeeDiagramFetcher(
            cacheDir = tempCacheDir,
            networkAvailableProvider = { true },
            transport = {
                calls.incrementAndGet()
                JeeDiagramFetcher.TransportResponse(200, "image/png", body = samplePngBytes)
            }
        )

        val blockedUrls = listOf(
            "http://cdn.quizrr.in/question-assets/a.png",
            "https://evil.com/question-assets/a.png",
            "https://cdn.quizrr.in.evil.com/question-assets/a.png",
            "https://cdn.quizrr.in:8443/question-assets/a.png",
            "https://user@cdn.quizrr.in/question-assets/a.png",
            "https://cdn.jsdelivr.net/npm/mathjax@3/es5/tex-chtml.js"
        )

        for (url in blockedUrls) {
            val outcome = fetcher.fetch(url)
            assertTrue("Expected POLICY_BLOCKED for $url", outcome is JeeDiagramFetcher.FetchOutcome.Failure)
            val failure = outcome as JeeDiagramFetcher.FetchOutcome.Failure
            assertEquals(JeeDiagramFetcher.DiagnosticStatus.POLICY_BLOCKED, failure.status)
            assertEquals(403, failure.httpCode)
        }
        assertEquals("Blocked URLs must never touch network transport", 0, calls.get())
    }

    @Test
    fun fetcher_cachesValidImageAndServesOfflineOnSubsequentLoad_whileRetryBypassesCache() {
        val networkCalls = AtomicInteger(0)
        var online = true
        val requestedUrls = mutableListOf<String>()

        val fetcher = JeeDiagramFetcher(
            cacheDir = tempCacheDir,
            networkAvailableProvider = { online },
            transport = { url ->
                networkCalls.incrementAndGet()
                requestedUrls.add(url)
                JeeDiagramFetcher.TransportResponse(200, "image/png", body = samplePngBytes)
            }
        )

        val url = "https://cdn.quizrr.in/question-assets/ts_eamcet/download(49).png"

        // 1. First load fetches over HTTPS and caches locally
        val first = fetcher.fetch(url)
        assertTrue(first is JeeDiagramFetcher.FetchOutcome.Success)
        first as JeeDiagramFetcher.FetchOutcome.Success
        assertFalse(first.fromCache)
        assertEquals("image/png", first.mimeType)
        assertEquals(1, networkCalls.get())

        // 2. Device goes offline -> second normal load succeeds from disk cache!
        online = false
        val second = fetcher.fetch(url)
        assertTrue(second is JeeDiagramFetcher.FetchOutcome.Success)
        second as JeeDiagramFetcher.FetchOutcome.Success
        assertTrue(second.fromCache)
        assertEquals(1, networkCalls.get())

        // 3. Device comes back online and user taps Retry (?retry=1&t=...) -> bypasses cache and strips synthetic params
        online = true
        val retryOutcome = fetcher.fetch("$url?retry=1&t=1730000000")
        assertTrue(retryOutcome is JeeDiagramFetcher.FetchOutcome.Success)
        retryOutcome as JeeDiagramFetcher.FetchOutcome.Success
        assertFalse(retryOutcome.fromCache)
        assertEquals(2, networkCalls.get())
        assertEquals(url, requestedUrls.last())

        // 4. WebResourceResponse includes CORS, CORP, and Content-Length headers for file:// WebView compatibility
        val webResp = fetcher.fetchAsWebResourceResponse(url)
        assertEquals(200, webResp.statusCode)
        assertEquals("image/png", webResp.mimeType)
        assertEquals("*", webResp.responseHeaders["Access-Control-Allow-Origin"])
        assertEquals("cross-origin", webResp.responseHeaders["Cross-Origin-Resource-Policy"])
        assertEquals(samplePngBytes.size.toString(), webResp.responseHeaders["Content-Length"])

        // 5. Base64 data URI fallback returns valid data:image/png;base64,... string
        val (dataUri, diag) = fetcher.fetchAsDataUri(url)
        assertTrue("Expected valid PNG data URI", dataUri != null && dataUri.startsWith("data:image/png;base64,"))
        assertEquals("Loaded", diag)
    }

    @Test
    fun fetcher_allowsSameHostHttpsRedirect_andBlocksRedirectOutsideAllowlist() {
        val urlInside = "https://cdn.quizrr.in/question-assets/old.png"
        val urlOutside = "https://cdn.quizrr.in/question-assets/leak.png"

        val fetcher = JeeDiagramFetcher(
            cacheDir = tempCacheDir,
            networkAvailableProvider = { true },
            transport = { url ->
                when (url) {
                    urlInside -> JeeDiagramFetcher.TransportResponse(
                        statusCode = 302,
                        locationHeader = "https://cdn.quizrr.in/question-assets/new.png"
                    )
                    "https://cdn.quizrr.in/question-assets/new.png" -> JeeDiagramFetcher.TransportResponse(
                        statusCode = 200,
                        contentType = "image/png",
                        body = samplePngBytes
                    )
                    urlOutside -> JeeDiagramFetcher.TransportResponse(
                        statusCode = 302,
                        locationHeader = "https://tracker.evil.com/img.png"
                    )
                    else -> JeeDiagramFetcher.TransportResponse(404)
                }
            }
        )

        val ok = fetcher.fetch(urlInside)
        assertTrue(ok is JeeDiagramFetcher.FetchOutcome.Success)

        val blocked = fetcher.fetch(urlOutside)
        assertTrue(blocked is JeeDiagramFetcher.FetchOutcome.Failure)
        blocked as JeeDiagramFetcher.FetchOutcome.Failure
        assertEquals(JeeDiagramFetcher.DiagnosticStatus.REDIRECT_BLOCKED, blocked.status)
        assertEquals(403, blocked.httpCode)
    }

    @Test
    fun fetcher_recordsAccurateDiagnosticsForOfflineHttpErrorHtmlPayloadSslAndTimeout() {
        val baseUrl = "https://cdn.quizrr.in/question-assets/q1.png"

        // Offline cache miss
        val offlineFetcher = JeeDiagramFetcher(
            cacheDir = tempCacheDir,
            networkAvailableProvider = { false },
            transport = { throw AssertionError("Should not call transport when offline") }
        )
        val offlineOutcome = offlineFetcher.fetch(baseUrl) as JeeDiagramFetcher.FetchOutcome.Failure
        assertEquals(JeeDiagramFetcher.DiagnosticStatus.OFFLINE, offlineOutcome.status)
        assertTrue(offlineFetcher.getDiagnosticSummary(baseUrl).contains("Offline", ignoreCase = true))

        // HTTP 404
        val notFoundFetcher = JeeDiagramFetcher(
            cacheDir = tempCacheDir,
            networkAvailableProvider = { true },
            transport = { JeeDiagramFetcher.TransportResponse(404, "text/plain") }
        )
        val notFound = notFoundFetcher.fetch(baseUrl) as JeeDiagramFetcher.FetchOutcome.Failure
        assertEquals(JeeDiagramFetcher.DiagnosticStatus.HTTP_ERROR, notFound.status)
        assertEquals(404, notFound.httpCode)
        assertTrue(notFoundFetcher.getDiagnosticSummary(baseUrl).contains("404"))

        // Captive portal HTML masquerading with HTTP 200
        val htmlFetcher = JeeDiagramFetcher(
            cacheDir = tempCacheDir,
            networkAvailableProvider = { true },
            transport = {
                JeeDiagramFetcher.TransportResponse(
                    statusCode = 200,
                    contentType = "text/html",
                    body = "<!DOCTYPE html><html><body>Wi-Fi Login</body></html>".toByteArray()
                )
            }
        )
        val invalid = htmlFetcher.fetch(baseUrl) as JeeDiagramFetcher.FetchOutcome.Failure
        assertEquals(JeeDiagramFetcher.DiagnosticStatus.INVALID_CONTENT, invalid.status)

        // SSL failure
        val sslFetcher = JeeDiagramFetcher(
            cacheDir = tempCacheDir,
            networkAvailableProvider = { true },
            transport = { throw SSLException("Cert mismatch") }
        )
        val ssl = sslFetcher.fetch(baseUrl) as JeeDiagramFetcher.FetchOutcome.Failure
        assertEquals(JeeDiagramFetcher.DiagnosticStatus.SSL_ERROR, ssl.status)

        // Timeout failure
        val timeoutFetcher = JeeDiagramFetcher(
            cacheDir = tempCacheDir,
            networkAvailableProvider = { true },
            transport = { throw SocketTimeoutException("Read timed out") }
        )
        val timeout = timeoutFetcher.fetch(baseUrl) as JeeDiagramFetcher.FetchOutcome.Failure
        assertEquals(JeeDiagramFetcher.DiagnosticStatus.TIMEOUT, timeout.status)
    }

    @Test
    fun practiceSession_diagramUriHelper_matchesOnlyQuizrrHttps() {
        assertTrue(
            PracticeSessionActivity.isAllowlistedDiagramUri(
                Uri.parse("https://cdn.quizrr.in/question-assets/99_percentile_module/a.png")
            )
        )
        assertFalse(
            PracticeSessionActivity.isAllowlistedDiagramUri(
                Uri.parse("https://cdn.jsdelivr.net/npm/mathjax@3/es5/tex-chtml.js")
            )
        )
        assertFalse(
            PracticeSessionActivity.isAllowlistedDiagramUri(
                Uri.parse("http://cdn.quizrr.in/question-assets/a.png")
            )
        )
    }

    @Test
    fun bundledAppJs_protectsImgTagsBeforeMathFormattingAndSetsHandlersBeforeSrcOnRetry() {
        val ctx: Context = ApplicationProvider.getApplicationContext()
        val appJs = ctx.assets.open("jee-pwa/app.js").bufferedReader().use { it.readText() }

        // Must tokenize <img> tags before LaTeX / formatInnerMath passes
        assertTrue(appJs.contains("@@IMGTOKEN"))
        assertTrue(appJs.contains("data-orig-src"))
        assertTrue(appJs.contains("MAX_IMG_AUTO_RETRIES"))
        assertTrue("app.js must define escapeHtml so fallback card never throws ReferenceError", appJs.contains("function escapeHtml("))
        assertTrue("app.js must use loading=\"lazy\" to prevent IO thread starvation", appJs.contains("loading=\"lazy\""))
        assertTrue("app.js must support native base64 data URI fallback", appJs.contains("window.__onDiagramDataUri"))
        assertFalse("Must never reintroduce crossorigin=\"anonymous\" on file:// diagrams", appJs.contains("crossorigin=\"anonymous\""))

        // In retryLoadImg, img.onerror must be wired BEFORE img.src is assigned
        val retryStart = appJs.indexOf("function retryLoadImg")
        val retryEnd = appJs.indexOf("function retryOfflineDiagrams")
        assertTrue(retryStart in 1 until retryEnd)
        val retryBody = appJs.substring(retryStart, retryEnd)
        val onErrorIdx = retryBody.indexOf("img.onerror")
        val srcAssignIdx = retryBody.indexOf("img.src =")
        assertTrue("retryLoadImg must assign img.onerror before img.src", onErrorIdx in 1 until srcAssignIdx)
    }
}
