package com.focusguardpro.app

import android.util.Log
import android.webkit.WebResourceResponse
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import java.net.URI
import java.net.URL
import java.net.UnknownHostException
import java.security.MessageDigest
import java.util.Base64
import java.util.Locale
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLException

/**
 * Reliable, allowlist-locked, disk-cached HTTPS loader for JEE Practice question diagrams.
 *
 * Security & privacy invariants:
 * - Strictly enforces HTTPS + explicit host allowlist (default: cdn.quizrr.in) on initial URL
 *   AND on every HTTP redirect hop (manual redirect handling; max 2 hops).
 * - Never sends Referer headers or user-identifying data.
 * - Rejects non-image payloads (e.g., HTML error/captive-portal pages) and payloads > 8 MB.
 * - Records bounded, non-PII diagnostic state per canonical URL so the WebView fallback can
 *   distinguish offline vs HTTP/TLS/timeout/policy failures without silent black boxes.
 */
class JeeDiagramFetcher(
    private val cacheDir: File,
    private val allowedHosts: Set<String> = DEFAULT_DIAGRAM_HOSTS,
    private val networkAvailableProvider: () -> Boolean = { true },
    private val userAgent: String = DEFAULT_BROWSER_USER_AGENT,
    private val transport: HttpTransport = DefaultHttpsTransport(userAgent)
) {
    companion object {
        private const val TAG = "JeeDiagramFetcher"
        private const val CACHE_SUBDIR = "jee_diagrams"
        private const val MAX_REDIRECTS = 2
        private const val MAX_IMAGE_BYTES = 8 * 1024 * 1024 // 8 MB safety ceiling
        private const val MAX_CACHE_BYTES = 40L * 1024L * 1024L // 40 MB disk budget
        private const val MAX_DIAGNOSTIC_ENTRIES = 120
        private const val CONNECT_TIMEOUT_MS = 12_000
        private const val READ_TIMEOUT_MS = 15_000
        internal const val DEFAULT_BROWSER_USER_AGENT =
            "Mozilla/5.0 (Linux; Android 14; Mobile) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Mobile Safari/537.36"

        val DEFAULT_DIAGRAM_HOSTS: Set<String> = setOf("cdn.quizrr.in")
        private val SYNTHETIC_RETRY_PARAMS = setOf("t", "retry")

        internal fun isAllowedDiagramUrl(
            rawUrl: String?,
            allowedHosts: Set<String> = DEFAULT_DIAGRAM_HOSTS
        ): Boolean {
            if (rawUrl.isNullOrBlank()) return false
            val uri = try {
                URI(rawUrl.trim())
            } catch (_: Throwable) {
                return false
            }
            val scheme = uri.scheme?.lowercase(Locale.US) ?: return false
            if (scheme != "https") return false
            if (!uri.rawUserInfo.isNullOrEmpty()) return false
            if (uri.port != -1 && uri.port != 443) return false
            val host = uri.host?.lowercase(Locale.US)?.trimEnd('.') ?: return false
            return host in allowedHosts
        }

        internal fun hasSyntheticRetryParam(rawUrl: String): Boolean {
            val query = try {
                URI(rawUrl.trim()).rawQuery
            } catch (_: Throwable) {
                null
            } ?: return false
            return query.split('&').any { pair ->
                val key = pair.substringBefore('=').lowercase(Locale.US)
                key in SYNTHETIC_RETRY_PARAMS
            }
        }

        internal fun canonicalizeUrl(rawUrl: String): String {
            val trimmed = rawUrl.trim()
            val uri = try {
                URI(trimmed)
            } catch (_: Throwable) {
                return trimmed
            }
            val rawQuery = uri.rawQuery ?: return trimmed
            val kept = rawQuery.split('&').filter { pair ->
                val key = pair.substringBefore('=').lowercase(Locale.US)
                pair.isNotBlank() && key !in SYNTHETIC_RETRY_PARAMS
            }
            val rebuiltQuery = if (kept.isEmpty()) null else kept.joinToString("&")
            return try {
                URI(
                    uri.scheme,
                    uri.rawAuthority,
                    uri.rawPath,
                    rebuiltQuery,
                    null
                ).toASCIIString()
            } catch (_: Throwable) {
                trimmed
            }
        }

        internal fun sanitizeForLog(rawUrl: String): String {
            return try {
                val uri = URI(rawUrl.trim())
                val host = uri.host ?: "unknown"
                val fileName = uri.path?.substringAfterLast('/')?.take(48).orEmpty()
                "$host/.../$fileName"
            } catch (_: Throwable) {
                "invalid-url"
            }
        }

        internal fun detectImageMimeType(declaredContentType: String?, bytes: ByteArray): String? {
            if (bytes.isEmpty()) return null

            val normalizedHeader = declaredContentType
                ?.substringBefore(';')
                ?.trim()
                ?.lowercase(Locale.US)
                .orEmpty()

            // Sniff magic bytes first so misconfigured S3 objects (e.g. application/octet-stream) still render,
            // while HTML error/captive-portal pages are strictly rejected.
            val sniffed = sniffImageMagic(bytes)
            if (sniffed != null) {
                return sniffed
            }

            if (normalizedHeader.startsWith("image/")) {
                // Reject HTML masquerading as image
                val prefix = String(bytes, 0, minOf(bytes.size, 64), Charsets.UTF_8).trimStart().lowercase(Locale.US)
                if (prefix.startsWith("<!doctype html") || prefix.startsWith("<html")) {
                    return null
                }
                return normalizedHeader
            }

            return null
        }

        private fun sniffImageMagic(bytes: ByteArray): String? {
            if (bytes.size >= 8 &&
                bytes[0] == 0x89.toByte() &&
                bytes[1] == 0x50.toByte() &&
                bytes[2] == 0x4E.toByte() &&
                bytes[3] == 0x47.toByte()
            ) {
                return "image/png"
            }
            if (bytes.size >= 3 &&
                bytes[0] == 0xFF.toByte() &&
                bytes[1] == 0xD8.toByte() &&
                bytes[2] == 0xFF.toByte()
            ) {
                return "image/jpeg"
            }
            if (bytes.size >= 6 &&
                bytes[0] == 0x47.toByte() &&
                bytes[1] == 0x49.toByte() &&
                bytes[2] == 0x46.toByte() &&
                bytes[3] == 0x38.toByte()
            ) {
                return "image/gif"
            }
            if (bytes.size >= 12 &&
                bytes[0] == 0x52.toByte() &&
                bytes[1] == 0x49.toByte() &&
                bytes[2] == 0x46.toByte() &&
                bytes[3] == 0x46.toByte() &&
                bytes[8] == 0x57.toByte() &&
                bytes[9] == 0x45.toByte() &&
                bytes[10] == 0x42.toByte() &&
                bytes[11] == 0x50.toByte()
            ) {
                return "image/webp"
            }
            val head = String(bytes, 0, minOf(bytes.size, 128), Charsets.UTF_8).trimStart().lowercase(Locale.US)
            if (head.startsWith("<svg") || (head.startsWith("<?xml") && head.contains("<svg"))) {
                return "image/svg+xml"
            }
            return null
        }

        private fun sha256Hex(input: String): String {
            val digest = MessageDigest.getInstance("SHA-256").digest(input.toByteArray(Charsets.UTF_8))
            val sb = StringBuilder(digest.size * 2)
            for (b in digest) {
                sb.append(String.format(Locale.US, "%02x", b))
            }
            return sb.toString()
        }
    }

    enum class DiagnosticStatus {
        OK_CACHE,
        OK_NETWORK,
        OFFLINE,
        POLICY_BLOCKED,
        REDIRECT_BLOCKED,
        HTTP_ERROR,
        INVALID_CONTENT,
        OVERSIZED,
        SSL_ERROR,
        TIMEOUT,
        DNS_OR_NETWORK_ERROR
    }

    data class DiagramDiagnostic(
        val status: DiagnosticStatus,
        val httpCode: Int,
        val userMessage: String,
        val technicalDetail: String,
        val fromCache: Boolean,
        val attempts: Int,
        val timestampMs: Long = System.currentTimeMillis()
    )

    data class TransportResponse(
        val statusCode: Int,
        val contentType: String? = null,
        val locationHeader: String? = null,
        val body: ByteArray = ByteArray(0),
        val truncatedOversize: Boolean = false
    )

    fun interface HttpTransport {
        @Throws(IOException::class)
        fun execute(url: String): TransportResponse
    }

    sealed class FetchOutcome {
        data class Success(
            val bytes: ByteArray,
            val mimeType: String,
            val fromCache: Boolean
        ) : FetchOutcome()

        data class Failure(
            val httpCode: Int,
            val status: DiagnosticStatus,
            val userMessage: String,
            val technicalDetail: String
        ) : FetchOutcome()
    }

    private class DefaultHttpsTransport(
        private val userAgent: String
    ) : HttpTransport {
        override fun execute(url: String): TransportResponse {
            val conn = (URL(url).openConnection() as? HttpsURLConnection)
                ?: throw IOException("Non-HTTPS connection rejected")
            try {
                conn.requestMethod = "GET"
                conn.instanceFollowRedirects = false
                conn.useCaches = false
                conn.connectTimeout = CONNECT_TIMEOUT_MS
                conn.readTimeout = READ_TIMEOUT_MS
                conn.setRequestProperty(
                    "Accept",
                    "image/avif,image/webp,image/png,image/jpeg,image/*;q=0.8,*/*;q=0.5"
                )
                conn.setRequestProperty("Accept-Encoding", "identity")
                conn.setRequestProperty("User-Agent", userAgent.ifBlank { DEFAULT_BROWSER_USER_AGENT })
                // Deliberately omit Referer to preserve privacy and match no-referrer policy.

                val code = conn.responseCode
                val contentType = conn.contentType
                val location = conn.getHeaderField("Location")

                if (code !in 200..299) {
                    try { conn.errorStream?.close() } catch (_: Throwable) {}
                    return TransportResponse(
                        statusCode = code,
                        contentType = contentType,
                        locationHeader = location
                    )
                }

                val declaredLength = conn.contentLengthLong
                if (declaredLength > MAX_IMAGE_BYTES) {
                    try { conn.inputStream?.close() } catch (_: Throwable) {}
                    return TransportResponse(
                        statusCode = code,
                        contentType = contentType,
                        truncatedOversize = true
                    )
                }

                val out = ByteArrayOutputStream()
                val buf = ByteArray(8192)
                var total = 0
                conn.inputStream.use { input ->
                    while (true) {
                        val read = input.read(buf)
                        if (read == -1) break
                        total += read
                        if (total > MAX_IMAGE_BYTES) {
                            return TransportResponse(
                                statusCode = code,
                                contentType = contentType,
                                truncatedOversize = true
                            )
                        }
                        out.write(buf, 0, read)
                    }
                }
                return TransportResponse(
                    statusCode = code,
                    contentType = contentType,
                    body = out.toByteArray()
                )
            } finally {
                conn.disconnect()
            }
        }
    }

    private val diagLock = Any()
    private val diagnostics = object : LinkedHashMap<String, DiagramDiagnostic>(32, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, DiagramDiagnostic>?): Boolean {
            return size > MAX_DIAGNOSTIC_ENTRIES
        }
    }

    private val diskCacheDir: File by lazy {
        File(cacheDir, CACHE_SUBDIR).apply { mkdirs() }
    }

    fun getDiagnostic(rawUrl: String): DiagramDiagnostic? {
        val canonical = canonicalizeUrl(rawUrl)
        synchronized(diagLock) {
            return diagnostics[canonical]
        }
    }

    fun getDiagnosticSummary(rawUrl: String): String {
        val diag = getDiagnostic(rawUrl)
        return when {
            diag != null -> diag.userMessage
            !networkAvailableProvider() -> "Offline — connect to the internet and tap Retry"
            else -> "Diagram could not be loaded — check connection and tap Retry"
        }
    }

    fun recordExternalFailure(rawUrl: String, status: DiagnosticStatus, httpCode: Int, detail: String) {
        val canonical = canonicalizeUrl(rawUrl)
        val msg = when (status) {
            DiagnosticStatus.SSL_ERROR -> "Secure connection (TLS) failed for diagram server"
            DiagnosticStatus.OFFLINE -> "Offline — connect to the internet and tap Retry"
            DiagnosticStatus.HTTP_ERROR -> "Diagram server returned HTTP $httpCode"
            DiagnosticStatus.POLICY_BLOCKED -> "Blocked by strict domain allowlist"
            else -> "Diagram could not be loaded ($detail)"
        }
        recordDiagnostic(canonical, status, httpCode, msg, detail, fromCache = false)
    }

    /**
     * Fetches an allowlisted diagram and returns a base64 `data:<mime>;base64,...` URI
     * alongside a non-PII diagnostic message. Used as an automatic JS-bridge fallback when
     * Chromium's `file://` origin rejects an intercepted subresource response.
     */
    fun fetchAsDataUri(rawUrl: String): Pair<String?, String> {
        return when (val outcome = fetch(rawUrl)) {
            is FetchOutcome.Success -> {
                val b64 = Base64.getEncoder().encodeToString(outcome.bytes)
                Pair("data:${outcome.mimeType};base64,$b64", "Loaded")
            }
            is FetchOutcome.Failure -> {
                Pair(null, outcome.userMessage)
            }
        }
    }

    fun fetchAsWebResourceResponse(rawUrl: String): WebResourceResponse {
        return when (val outcome = fetch(rawUrl)) {
            is FetchOutcome.Success -> {
                val headers = mapOf(
                    "Content-Type" to outcome.mimeType,
                    "Content-Length" to outcome.bytes.size.toString(),
                    "Cache-Control" to "public, max-age=604800",
                    "Access-Control-Allow-Origin" to "*",
                    "Cross-Origin-Resource-Policy" to "cross-origin",
                    "X-FocusElite-Diagram-Source" to if (outcome.fromCache) "cache" else "network"
                )
                WebResourceResponse(
                    outcome.mimeType,
                    null,
                    200,
                    "OK",
                    headers,
                    ByteArrayInputStream(outcome.bytes)
                )
            }
            is FetchOutcome.Failure -> {
                val code = outcome.httpCode.coerceIn(400, 599)
                WebResourceResponse(
                    "text/plain",
                    "UTF-8",
                    code,
                    outcome.status.name,
                    mapOf(
                        "Cache-Control" to "no-store",
                        "X-FocusElite-Diagram-Error" to outcome.status.name
                    ),
                    ByteArrayInputStream(ByteArray(0))
                )
            }
        }
    }

    fun fetch(rawUrl: String): FetchOutcome {
        val trimmed = rawUrl.trim()
        if (!isAllowedDiagramUrl(trimmed, allowedHosts)) {
            val detail = "Disallowed diagram URL: ${sanitizeForLog(trimmed)}"
            recordDiagnostic(
                canonicalUrl = canonicalizeUrl(trimmed),
                status = DiagnosticStatus.POLICY_BLOCKED,
                httpCode = 403,
                userMessage = "Blocked by Focus Elite domain allowlist",
                technicalDetail = detail,
                fromCache = false
            )
            safeLogWarn(detail)
            return FetchOutcome.Failure(403, DiagnosticStatus.POLICY_BLOCKED, "Blocked by Focus Elite domain allowlist", detail)
        }

        val canonicalUrl = canonicalizeUrl(trimmed)
        val bypassCache = hasSyntheticRetryParam(trimmed)
        val cacheKey = sha256Hex(canonicalUrl)

        if (!bypassCache) {
            val cached = readFromDiskCache(cacheKey)
            if (cached != null) {
                recordDiagnostic(
                    canonicalUrl = canonicalUrl,
                    status = DiagnosticStatus.OK_CACHE,
                    httpCode = 200,
                    userMessage = "Loaded from local diagram cache",
                    technicalDetail = "cache-hit bytes=${cached.first.size}",
                    fromCache = true
                )
                return FetchOutcome.Success(cached.first, cached.second, fromCache = true)
            }
        }

        if (!networkAvailableProvider()) {
            val detail = "Device offline (cache miss): ${sanitizeForLog(canonicalUrl)}"
            recordDiagnostic(
                canonicalUrl = canonicalUrl,
                status = DiagnosticStatus.OFFLINE,
                httpCode = 503,
                userMessage = "Offline — connect to the internet and tap Retry",
                technicalDetail = detail,
                fromCache = false
            )
            return FetchOutcome.Failure(503, DiagnosticStatus.OFFLINE, "Offline — connect to the internet and tap Retry", detail)
        }

        return fetchFromNetwork(canonicalUrl, cacheKey)
    }

    private fun fetchFromNetwork(canonicalUrl: String, cacheKey: String): FetchOutcome {
        var currentUrl = canonicalUrl
        var redirects = 0

        while (true) {
            val response = try {
                transport.execute(currentUrl)
            } catch (e: SSLException) {
                val detail = "SSL error for ${sanitizeForLog(currentUrl)}: ${e.javaClass.simpleName}"
                recordDiagnostic(
                    canonicalUrl,
                    DiagnosticStatus.SSL_ERROR,
                    525,
                    "Secure connection (TLS) failed while loading diagram",
                    detail,
                    fromCache = false
                )
                safeLogWarn(detail)
                return FetchOutcome.Failure(525, DiagnosticStatus.SSL_ERROR, "Secure connection (TLS) failed while loading diagram", detail)
            } catch (e: SocketTimeoutException) {
                val detail = "Timeout for ${sanitizeForLog(currentUrl)}"
                recordDiagnostic(
                    canonicalUrl,
                    DiagnosticStatus.TIMEOUT,
                    504,
                    "Diagram timed out — check network and tap Retry",
                    detail,
                    fromCache = false
                )
                safeLogWarn(detail)
                return FetchOutcome.Failure(504, DiagnosticStatus.TIMEOUT, "Diagram timed out — check network and tap Retry", detail)
            } catch (e: UnknownHostException) {
                val detail = "DNS resolution failed for ${sanitizeForLog(currentUrl)}"
                recordDiagnostic(
                    canonicalUrl,
                    DiagnosticStatus.DNS_OR_NETWORK_ERROR,
                    503,
                    "Could not reach diagram server — check internet and tap Retry",
                    detail,
                    fromCache = false
                )
                safeLogWarn(detail)
                return FetchOutcome.Failure(503, DiagnosticStatus.DNS_OR_NETWORK_ERROR, "Could not reach diagram server — check internet and tap Retry", detail)
            } catch (e: IOException) {
                val detail = "Network IO error for ${sanitizeForLog(currentUrl)}: ${e.javaClass.simpleName}"
                recordDiagnostic(
                    canonicalUrl,
                    DiagnosticStatus.DNS_OR_NETWORK_ERROR,
                    503,
                    "Network error while loading diagram — tap Retry",
                    detail,
                    fromCache = false
                )
                safeLogWarn(detail)
                return FetchOutcome.Failure(503, DiagnosticStatus.DNS_OR_NETWORK_ERROR, "Network error while loading diagram — tap Retry", detail)
            }

            if (response.statusCode in setOf(
                    HttpURLConnection.HTTP_MOVED_PERM,
                    HttpURLConnection.HTTP_MOVED_TEMP,
                    HttpURLConnection.HTTP_SEE_OTHER,
                    307,
                    308
                )
            ) {
                val loc = response.locationHeader?.trim()
                if (loc.isNullOrEmpty() || redirects >= MAX_REDIRECTS) {
                    val detail = "Too many or invalid redirects (${response.statusCode}) for ${sanitizeForLog(currentUrl)}"
                    recordDiagnostic(
                        canonicalUrl,
                        DiagnosticStatus.REDIRECT_BLOCKED,
                        502,
                        "Diagram redirect could not be verified",
                        detail,
                        fromCache = false
                    )
                    safeLogWarn(detail)
                    return FetchOutcome.Failure(502, DiagnosticStatus.REDIRECT_BLOCKED, "Diagram redirect could not be verified", detail)
                }
                val resolved = try {
                    URI(currentUrl).resolve(loc).toASCIIString()
                } catch (_: Throwable) {
                    ""
                }
                if (!isAllowedDiagramUrl(resolved, allowedHosts)) {
                    val detail = "Blocked redirect outside allowlist: ${sanitizeForLog(resolved)}"
                    recordDiagnostic(
                        canonicalUrl,
                        DiagnosticStatus.REDIRECT_BLOCKED,
                        403,
                        "Diagram redirect blocked by domain allowlist",
                        detail,
                        fromCache = false
                    )
                    safeLogWarn(detail)
                    return FetchOutcome.Failure(403, DiagnosticStatus.REDIRECT_BLOCKED, "Diagram redirect blocked by domain allowlist", detail)
                }
                currentUrl = resolved
                redirects++
                continue
            }

            if (response.statusCode !in 200..299) {
                val detail = "HTTP ${response.statusCode} for ${sanitizeForLog(currentUrl)}"
                val msg = if (response.statusCode == 404) {
                    "Diagram asset not found on server (HTTP 404)"
                } else {
                    "Diagram server returned HTTP ${response.statusCode} — tap Retry"
                }
                recordDiagnostic(
                    canonicalUrl,
                    DiagnosticStatus.HTTP_ERROR,
                    response.statusCode,
                    msg,
                    detail,
                    fromCache = false
                )
                safeLogWarn(detail)
                return FetchOutcome.Failure(response.statusCode, DiagnosticStatus.HTTP_ERROR, msg, detail)
            }

            if (response.truncatedOversize || response.body.size > MAX_IMAGE_BYTES) {
                val detail = "Diagram exceeded 8 MB safety limit: ${sanitizeForLog(currentUrl)}"
                recordDiagnostic(
                    canonicalUrl,
                    DiagnosticStatus.OVERSIZED,
                    413,
                    "Diagram file is too large to display safely",
                    detail,
                    fromCache = false
                )
                safeLogWarn(detail)
                return FetchOutcome.Failure(413, DiagnosticStatus.OVERSIZED, "Diagram file is too large to display safely", detail)
            }

            val mime = detectImageMimeType(response.contentType, response.body)
            if (mime == null) {
                val ct = response.contentType ?: "unknown"
                val detail = "Invalid image payload ($ct, ${response.body.size}B) for ${sanitizeForLog(currentUrl)}"
                recordDiagnostic(
                    canonicalUrl,
                    DiagnosticStatus.INVALID_CONTENT,
                    502,
                    "Invalid image received (check Wi-Fi captive portal or retry)",
                    detail,
                    fromCache = false
                )
                safeLogWarn(detail)
                return FetchOutcome.Failure(502, DiagnosticStatus.INVALID_CONTENT, "Invalid image received (check Wi-Fi captive portal or retry)", detail)
            }

            writeToDiskCache(cacheKey, response.body, mime)
            recordDiagnostic(
                canonicalUrl = canonicalUrl,
                status = DiagnosticStatus.OK_NETWORK,
                httpCode = 200,
                userMessage = "Loaded from Quizrr CDN",
                technicalDetail = "http=200 mime=$mime bytes=${response.body.size}",
                fromCache = false
            )
            return FetchOutcome.Success(response.body, mime, fromCache = false)
        }
    }

    private fun readFromDiskCache(cacheKey: String): Pair<ByteArray, String>? {
        return try {
            val dataFile = File(diskCacheDir, "$cacheKey.bin")
            val metaFile = File(diskCacheDir, "$cacheKey.mime")
            if (!dataFile.isFile || dataFile.length() <= 0L || dataFile.length() > MAX_IMAGE_BYTES) {
                return null
            }
            val bytes = dataFile.readBytes()
            val declaredMime = if (metaFile.isFile) metaFile.readText(Charsets.UTF_8).trim() else null
            val verifiedMime = detectImageMimeType(declaredMime, bytes) ?: return null
            dataFile.setLastModified(System.currentTimeMillis())
            Pair(bytes, verifiedMime)
        } catch (_: Throwable) {
            null
        }
    }

    private fun writeToDiskCache(cacheKey: String, bytes: ByteArray, mimeType: String) {
        try {
            if (!diskCacheDir.exists()) diskCacheDir.mkdirs()
            val tmpData = File(diskCacheDir, "$cacheKey.bin.tmp")
            val finalData = File(diskCacheDir, "$cacheKey.bin")
            val metaFile = File(diskCacheDir, "$cacheKey.mime")
            tmpData.writeBytes(bytes)
            if (!tmpData.renameTo(finalData)) {
                finalData.writeBytes(bytes)
                tmpData.delete()
            }
            metaFile.writeText(mimeType, Charsets.UTF_8)
            trimDiskCacheIfNeeded()
        } catch (_: Throwable) {
            // Disk cache failure must never prevent rendering a valid network image.
        }
    }

    private fun trimDiskCacheIfNeeded() {
        try {
            val files = diskCacheDir.listFiles { f -> f.isFile && f.name.endsWith(".bin") } ?: return
            var totalBytes = files.sumOf { it.length() }
            if (totalBytes <= MAX_CACHE_BYTES) return
            val sortedOldestFirst = files.sortedBy { it.lastModified() }
            val targetBytes = (MAX_CACHE_BYTES * 8L) / 10L
            for (binFile in sortedOldestFirst) {
                if (totalBytes <= targetBytes) break
                val len = binFile.length()
                val mimeFile = File(diskCacheDir, binFile.name.removeSuffix(".bin") + ".mime")
                binFile.delete()
                mimeFile.delete()
                totalBytes -= len
            }
        } catch (_: Throwable) {}
    }

    private fun recordDiagnostic(
        canonicalUrl: String,
        status: DiagnosticStatus,
        httpCode: Int,
        userMessage: String,
        technicalDetail: String,
        fromCache: Boolean
    ) {
        synchronized(diagLock) {
            val prevAttempts = diagnostics[canonicalUrl]?.attempts ?: 0
            diagnostics[canonicalUrl] = DiagramDiagnostic(
                status = status,
                httpCode = httpCode,
                userMessage = userMessage,
                technicalDetail = technicalDetail,
                fromCache = fromCache,
                attempts = prevAttempts + 1
            )
        }
    }

    private fun safeLogWarn(message: String) {
        try {
            Log.w(TAG, message)
        } catch (_: Throwable) {
            // Unit tests without Android Log mock
        }
    }
}
