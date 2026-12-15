package com.focusguardpro.app

import android.content.res.AssetManager
import android.webkit.WebResourceResponse
import java.io.ByteArrayInputStream
import java.io.File
import java.io.FileInputStream
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.util.Base64
import java.util.Locale

/**
 * 100% offline, O(1) random-access reader for the bundled JEE Practice diagram pack
 * (`assets/jee-pwa/diagrams.idx` + `assets/jee-pwa/diagrams.pak`).
 *
 * Zero network calls, zero INTERNET permission required.
 * Uses direct AssetFileDescriptor FileChannel positional reads when uncompressed in the APK
 * (`noCompress += "pak"`), with an automatic cached-file fallback for test/compressed runners.
 */
class OfflineDiagramPack(
    private val assets: AssetManager,
    private val cacheDir: File
) {
    companion object {
        private const val INDEX_ASSET_PATH = "jee-pwa/diagrams.idx"
        private const val PACK_ASSET_PATH = "jee-pwa/diagrams.pak"
        private const val FALLBACK_CACHE_FILE = "jee_diagrams_pack_v1.pak"
        private const val MAX_ENTRY_BYTES = 8 * 1024 * 1024

        internal fun normalizeDiagramFileName(rawPathOrUrl: String?): String? {
            if (rawPathOrUrl.isNullOrBlank()) return null
            val cleaned = rawPathOrUrl.trim()
                .substringBefore('?')
                .substringBefore('#')
                .replace('\\', '/')
            val marker = "diagrams/"
            val idx = cleaned.lastIndexOf(marker)
            val candidate = if (idx >= 0) {
                cleaned.substring(idx + marker.length)
            } else {
                cleaned.substringAfterLast('/')
            }
            if (candidate.isEmpty() || candidate.contains("..") || candidate.contains("/")) {
                return null
            }
            return candidate.lowercase(Locale.US)
        }
    }

    data class PackEntry(
        val fileName: String,
        val offset: Long,
        val length: Int,
        val mimeType: String
    )

    data class DiagramPayload(
        val bytes: ByteArray,
        val mimeType: String
    )

    private val indexMap: Map<String, PackEntry> by lazy { loadIndex() }
    private val fallbackLock = Any()
    @Volatile
    private var materializedPackFile: File? = null

    val entryCount: Int
        get() = indexMap.size

    fun contains(rawPathOrUrl: String?): Boolean {
        val name = normalizeDiagramFileName(rawPathOrUrl) ?: return false
        return indexMap.containsKey(name)
    }

    fun readDiagram(rawPathOrUrl: String?): DiagramPayload? {
        val name = normalizeDiagramFileName(rawPathOrUrl) ?: return null
        val entry = indexMap[name] ?: return null
        if (entry.length <= 0 || entry.length > MAX_ENTRY_BYTES) return null

        val bytes = readViaAssetFd(entry) ?: readViaMaterializedFile(entry) ?: return null
        return DiagramPayload(bytes = bytes, mimeType = entry.mimeType)
    }

    fun fetchAsWebResourceResponse(rawPathOrUrl: String?): WebResourceResponse {
        val payload = readDiagram(rawPathOrUrl)
        if (payload == null) {
            return WebResourceResponse(
                "text/plain",
                "UTF-8",
                404,
                "Offline Diagram Not Found",
                mapOf("Cache-Control" to "no-store"),
                ByteArrayInputStream(ByteArray(0))
            )
        }
        val headers = mapOf(
            "Content-Type" to payload.mimeType,
            "Content-Length" to payload.bytes.size.toString(),
            "Cache-Control" to "public, max-age=31536000, immutable",
            "Access-Control-Allow-Origin" to "*",
            "Cross-Origin-Resource-Policy" to "cross-origin",
            "X-FocusElite-Diagram-Source" to "offline-pack"
        )
        return WebResourceResponse(
            payload.mimeType,
            null,
            200,
            "OK",
            headers,
            ByteArrayInputStream(payload.bytes)
        )
    }

    fun fetchAsDataUri(rawPathOrUrl: String?): String? {
        val payload = readDiagram(rawPathOrUrl) ?: return null
        val b64 = Base64.getEncoder().encodeToString(payload.bytes)
        return "data:${payload.mimeType};base64,$b64"
    }

    private fun loadIndex(): Map<String, PackEntry> {
        val map = HashMap<String, PackEntry>(2500)
        try {
            assets.open(INDEX_ASSET_PATH).bufferedReader(Charsets.UTF_8).use { reader ->
                reader.forEachLine { line ->
                    if (line.isBlank()) return@forEachLine
                    val parts = line.split('\t')
                    if (parts.size < 4) return@forEachLine
                    val name = parts[0].trim().lowercase(Locale.US)
                    val offset = parts[1].toLongOrNull() ?: return@forEachLine
                    val length = parts[2].toIntOrNull() ?: return@forEachLine
                    val mime = parts[3].trim().ifEmpty { "image/png" }
                    if (name.isNotEmpty() && offset >= 0L && length > 0) {
                        map[name] = PackEntry(name, offset, length, mime)
                    }
                }
            }
        } catch (_: Throwable) {
            // Return empty map if pack asset is unavailable in a minimal test environment.
        }
        return map
    }

    private fun readViaAssetFd(entry: PackEntry): ByteArray? {
        return try {
            assets.openFd(PACK_ASSET_PATH).use { afd ->
                FileInputStream(afd.fileDescriptor).use { fis ->
                    val channel = fis.channel
                    val out = ByteArray(entry.length)
                    val buf = ByteBuffer.wrap(out)
                    var pos = afd.startOffset + entry.offset
                    while (buf.hasRemaining()) {
                        val read = channel.read(buf, pos)
                        if (read <= 0) return null
                        pos += read
                    }
                    out
                }
            }
        } catch (_: Throwable) {
            // Expected when APK asset is compressed or running under Robolectric.
            null
        }
    }

    private fun readViaMaterializedFile(entry: PackEntry): ByteArray? {
        return try {
            val file = ensureMaterializedPackFile() ?: return null
            RandomAccessFile(file, "r").use { raf ->
                if (entry.offset + entry.length > raf.length()) return null
                val out = ByteArray(entry.length)
                raf.seek(entry.offset)
                raf.readFully(out)
                out
            }
        } catch (_: Throwable) {
            null
        }
    }

    private fun ensureMaterializedPackFile(): File? {
        materializedPackFile?.let { existing ->
            if (existing.isFile && existing.length() > 0L) return existing
        }
        synchronized(fallbackLock) {
            materializedPackFile?.let { existing ->
                if (existing.isFile && existing.length() > 0L) return existing
            }
            val expectedMinSize = indexMap.values.maxOfOrNull { it.offset + it.length } ?: return null
            val target = File(cacheDir, FALLBACK_CACHE_FILE)
            if (target.isFile && target.length() == expectedMinSize) {
                materializedPackFile = target
                return target
            }
            if (!cacheDir.exists()) cacheDir.mkdirs()
            val tmp = File(cacheDir, "$FALLBACK_CACHE_FILE.tmp")
            assets.open(PACK_ASSET_PATH).use { input ->
                tmp.outputStream().use { output ->
                    input.copyTo(output, bufferSize = 64 * 1024)
                }
            }
            if (!tmp.renameTo(target)) {
                tmp.copyTo(target, overwrite = true)
                tmp.delete()
            }
            materializedPackFile = target
            return target
        }
    }
}
