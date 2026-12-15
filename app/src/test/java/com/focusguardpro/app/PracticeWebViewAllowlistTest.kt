package com.focusguardpro.app

import android.app.Application
import android.content.Context
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class PracticeWebViewAllowlistTest {

    @Test
    fun allowlist_permitsOnlyLocalBundledAssetsInlineDataAndAboutBlank() {
        assertEquals(
            "100% offline architecture must allow zero remote hosts",
            emptySet<String>(),
            PracticeSessionActivity.ALLOWED_REMOTE_HOSTS
        )

        // Allowed local assets
        assertTrue(
            PracticeSessionActivity.isAllowedLocalAssetUri(
                Uri.parse("file:///android_asset/jee-pwa/index.html")
            )
        )
        assertTrue(
            PracticeSessionActivity.isAllowedResourceUri(
                Uri.parse("file:///android_asset/jee-pwa/app.js")
            )
        )
        assertTrue(
            PracticeSessionActivity.isAllowedResourceUri(
                Uri.parse("file:///android_asset/jee-pwa/diagrams/123456789abc.png")
            )
        )

        // Allowed inline data image/font & about:blank
        assertTrue(PracticeSessionActivity.isAllowedResourceUri(Uri.parse("about:blank")))
        assertTrue(PracticeSessionActivity.isAllowedResourceUri(Uri.parse("data:image/png;base64,iVBOR")))
    }

    @Test
    fun allowlist_hardBlocksAllRemoteHostsLocalhostCleartextTrackersAndPathTraversal() {
        val blockedResources = listOf(
            "https://cdn.quizrr.in/images/physics/q101.png",
            "https://cdn.jsdelivr.net/npm/mathjax@3/es5/tex-svg.js",
            "http://localhost:3000/api/progress",
            "http://127.0.0.1:3000/api/status",
            "http://cdn.quizrr.in/images/q1.png",
            "https://fonts.googleapis.com/css2?family=Space+Grotesk",
            "https://cdn.quizrr.in.evil.com/payload.js",
            "https://cdn.quizrr.in@evil.com/payload.js",
            "https://evil.com/cdn.quizrr.in/img.png",
            "https://cdn.quizrr.in:8443/img.png",
            "https://www.google-analytics.com/collect",
            "file:///android_asset/jee-pwa/../../etc/passwd",
            "file:///android_asset/jee-pwa/%2e%2e/secret.txt",
            "file:///android_asset/jee-pwa\\..\\secret.txt",
            "file:///data/data/com.focuselite.app/databases/focusguard_fitness_db",
            "content://com.focuselite.app.fileprovider/exports/backup.json",
            "javascript:alert(1)",
            "data:text/html,<script>alert(1)</script>"
        )

        for (url in blockedResources) {
            assertFalse("Expected URL to be blocked: $url", PracticeSessionActivity.isAllowedResourceUri(Uri.parse(url)))
        }
    }

    @Test
    fun bundledJeePwaAssets_containNoExternalNetworkDependencies() {
        val context: Context = ApplicationProvider.getApplicationContext()
        val appJs = context.assets.open("jee-pwa/app.js").bufferedReader().use { it.readText() }
        val stylesCss = context.assets.open("jee-pwa/styles.css").bufferedReader().use { it.readText() }
        val indexHtml = context.assets.open("jee-pwa/index.html").bufferedReader().use { it.readText() }

        assertFalse("app.js must not call http://localhost:3000", appJs.contains("localhost:3000"))
        assertFalse("app.js must not perform Termux /api fetches", appJs.contains("fetch("))
        assertFalse("styles.css must not import external Google Fonts", stylesCss.contains("fonts.googleapis.com"))
        assertFalse("index.html must not load external MathJax CDN", indexHtml.contains("cdn.jsdelivr.net"))
    }
}
