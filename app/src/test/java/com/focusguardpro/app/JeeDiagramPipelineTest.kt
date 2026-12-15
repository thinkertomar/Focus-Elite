package com.focusguardpro.app

import android.app.Application
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class JeeDiagramPipelineTest {

    private lateinit var context: Context
    private lateinit var tempCacheDir: File
    private lateinit var pack: OfflineDiagramPack

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        tempCacheDir = File(context.cacheDir, "test_offline_pack_${System.nanoTime()}").apply { mkdirs() }
        pack = OfflineDiagramPack(context.assets, tempCacheDir)
    }

    private fun hasValidImageMagic(bytes: ByteArray): Boolean {
        if (bytes.size < 12) return false
        val isPng = bytes[0] == 0x89.toByte() && bytes[1] == 0x50.toByte() &&
            bytes[2] == 0x4E.toByte() && bytes[3] == 0x47.toByte()
        val isJpeg = bytes[0] == 0xFF.toByte() && bytes[1] == 0xD8.toByte() && bytes[2] == 0xFF.toByte()
        val isGif = bytes[0] == 'G'.code.toByte() && bytes[1] == 'I'.code.toByte() && bytes[2] == 'F'.code.toByte()
        val isWebp = bytes[0] == 'R'.code.toByte() && bytes[1] == 'I'.code.toByte() &&
            bytes[2] == 'F'.code.toByte() && bytes[3] == 'F'.code.toByte() &&
            bytes[8] == 'W'.code.toByte() && bytes[9] == 'E'.code.toByte() &&
            bytes[10] == 'B'.code.toByte() && bytes[11] == 'P'.code.toByte()
        val isSvg = String(bytes, 0, minOf(bytes.size, 64)).contains("<svg", ignoreCase = true)
        return isPng || isJpeg || isGif || isWebp || isSvg
    }

    @Test
    fun offlineDiagramPack_indexesAll2224DiagramsAndEveryDataJsReferenceResolves() {
        assertEquals("Offline diagram pack must contain all 2,224 diagrams", 2224, pack.entryCount)

        val dataJs = context.assets.open("jee-pwa/data.js").bufferedReader().use { it.readText() }
        assertFalse("data.js must contain zero external cdn.quizrr.in URLs", dataJs.contains("cdn.quizrr.in"))

        val regex = Regex("""diagrams/([a-f0-9]+\.[a-z0-9]+)""")
        val matches = regex.findAll(dataJs).map { it.groupValues[1] }.toList()
        assertTrue("Expected >2000 diagram references in data.js", matches.size >= 2400)

        val uniqueNames = matches.toSet()
        assertEquals("All 2,224 unique diagram files must be referenced in data.js", 2224, uniqueNames.size)

        var missing = 0
        for (name in uniqueNames) {
            if (!pack.contains("diagrams/$name")) missing++
        }
        assertEquals("Every diagram referenced in data.js must exist in diagrams.pak", 0, missing)

        // Spot-check Alternating Current primary coil transformer question + 10 diverse entries
        val acIdx = dataJs.indexOf("primary coil")
        assertTrue("Alternating Current transformer question must exist in data.js", acIdx > 0)
        val acSlice = dataJs.substring(acIdx, minOf(dataJs.length, acIdx + 1500))
        val acDiagrams = regex.findAll(acSlice).map { it.groupValues[1] }.toList()
        assertTrue("Alternating Current transformer question must reference local offline diagrams", acDiagrams.isNotEmpty())

        val samples = (acDiagrams + uniqueNames.take(10)).distinct()
        for (sample in samples) {
            val payload = pack.readDiagram("file:///android_asset/jee-pwa/diagrams/$sample?retry=1")
            assertNotNull("Expected readable payload for $sample", payload)
            assertTrue("Payload for $sample must have valid image magic bytes", hasValidImageMagic(payload!!.bytes))

            val webResp = pack.fetchAsWebResourceResponse("diagrams/$sample")
            assertEquals(200, webResp.statusCode)
            assertEquals(payload.mimeType, webResp.mimeType)
            assertEquals("*", webResp.responseHeaders["Access-Control-Allow-Origin"])
            assertEquals("cross-origin", webResp.responseHeaders["Cross-Origin-Resource-Policy"])
            assertEquals("offline-pack", webResp.responseHeaders["X-FocusElite-Diagram-Source"])
            assertEquals(payload.bytes.size.toString(), webResp.responseHeaders["Content-Length"])

            val dataUri = pack.fetchAsDataUri("diagrams/$sample")
            assertNotNull("Expected base64 data URI for $sample", dataUri)
            assertTrue(dataUri!!.startsWith("data:${payload.mimeType};base64,"))
        }
    }

    @Test
    fun offlineDiagramPack_rejectsTraversalAndMissingDiagramsSafely() {
        val badInputs = listOf(
            null,
            "",
            "   ",
            "diagrams/../../etc/passwd",
            "diagrams/nonexistent_file_12345.png",
            "https://cdn.quizrr.in/question-assets/a.png"
        )
        for (bad in badInputs) {
            assertNull("Expected null payload for $bad", pack.readDiagram(bad))
            assertNull("Expected null data URI for $bad", pack.fetchAsDataUri(bad))
            val resp = pack.fetchAsWebResourceResponse(bad)
            assertEquals("Expected HTTP 404 for $bad", 404, resp.statusCode)
        }
    }

    @Test
    fun practiceSession_offlineDiagramUriHelper_matchesOnlyLocalBundledDiagrams() {
        assertTrue(
            PracticeSessionActivity.isOfflineDiagramAssetUri(
                Uri.parse("file:///android_asset/jee-pwa/diagrams/123456789abc.png")
            )
        )
        assertFalse(
            PracticeSessionActivity.isOfflineDiagramAssetUri(
                Uri.parse("file:///android_asset/jee-pwa/index.html")
            )
        )
        assertFalse(
            PracticeSessionActivity.isOfflineDiagramAssetUri(
                Uri.parse("file:///android_asset/jee-pwa/diagrams/../../etc/passwd")
            )
        )
        assertFalse(
            PracticeSessionActivity.isOfflineDiagramAssetUri(
                Uri.parse("https://cdn.quizrr.in/question-assets/a.png")
            )
        )
    }

    @Test
    fun appManifest_hasZeroInternetPermission() {
        val pkgInfo = context.packageManager.getPackageInfo(
            context.packageName,
            PackageManager.GET_PERMISSIONS
        )
        val perms = pkgInfo.requestedPermissions?.toSet() ?: emptySet()
        assertFalse("android.permission.INTERNET must be absent (100% offline app)", perms.contains("android.permission.INTERNET"))
    }

    @Test
    fun bundledJeePwaAssets_are100PercentOfflineAndPreserveImgProtection() {
        val appJs = context.assets.open("jee-pwa/app.js").bufferedReader().use { it.readText() }
        val indexHtml = context.assets.open("jee-pwa/index.html").bufferedReader().use { it.readText() }

        assertFalse("index.html must not load external MathJax CDN", indexHtml.contains("cdn.jsdelivr.net"))
        assertFalse("index.html must not reference http:// or https:// scripts", indexHtml.contains("<script src=\"http"))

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
