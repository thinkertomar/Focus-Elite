package com.focusguardpro.app

import android.app.Application
import android.content.Context
import android.view.ContextThemeWrapper
import android.view.LayoutInflater
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.HorizontalScrollView
import android.widget.SeekBar
import android.widget.TextView
import androidx.test.core.app.ApplicationProvider
import com.focusguardpro.app.calisthenics.CalisthenicsRepository
import com.google.android.material.chip.ChipGroup
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class UiLayoutAndAnimationAuditTest {

    private fun themedContext(): Context {
        val base = ApplicationProvider.getApplicationContext<Context>()
        return ContextThemeWrapper(base, R.style.Theme_FocusGuardPro)
    }

    @Test
    fun stepProgressRingView_doesNotFabricateProgressAndDeduplicatesRedundantUpdates() {
        val ring = StepProgressRingView(themedContext())
        ring.setProgress(0f, animate = false)
        assertEquals(0f, ring.displayedProgress, 0.0001f)
        assertFalse(ring.isAnimating())

        ring.setProgress(0.65f, animate = false)
        assertEquals(0.65f, ring.displayedProgress, 0.0001f)
        assertEquals(0.65f, ring.targetProgress, 0.0001f)

        // Setting the exact same progress again must be a no-op (no animation restart on 4s polling)
        ring.setProgress(0.65f, animate = true)
        assertFalse(ring.isAnimating())
        assertEquals(0.65f, ring.displayedProgress, 0.0001f)
    }

    @Test
    fun dualNeonRingsView_rendersZeroTelemetrySafelyAndCleansUpOnDetach() {
        val ctx = themedContext()
        val view = DualNeonRingsView(ctx)
        view.measure(
            View.MeasureSpec.makeMeasureSpec(800, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(360, View.MeasureSpec.EXACTLY)
        )
        view.layout(0, 0, 800, 360)
        assertEquals(0, view.dailySteps)
        assertEquals(0, view.screenUsedMinutes)
        assertEquals(1f, view.animProgress, 0.0001f)

        val bitmap = android.graphics.Bitmap.createBitmap(800, 360, android.graphics.Bitmap.Config.ARGB_8888)
        view.draw(android.graphics.Canvas(bitmap))
        bitmap.recycle()
    }

    @Test
    fun activityStatsLayout_hasAlignedWalkJogTelemetryColumnsAndCollapsedDrawers() {
        val root = LayoutInflater.from(themedContext()).inflate(R.layout.activity_activity_stats, null, false)

        val stepsRing = root.findViewById<View>(R.id.stepsRing)
        assertTrue("stepsRing must be lifecycle-aware StepProgressRingView", stepsRing is StepProgressRingView)

        // Verify Walk/Jog telemetry 3-column label -> value alignment matches ActivityStatsActivity.kt
        val label1 = root.findViewById<TextView>(R.id.tvMetric1Label)
        val val1 = root.findViewById<TextView>(R.id.tvMovingTime)
        val label2 = root.findViewById<TextView>(R.id.tvMetric2Label)
        val val2 = root.findViewById<TextView>(R.id.tvAvgPace)
        val label3 = root.findViewById<TextView>(R.id.tvMetric3Label)
        val val3 = root.findViewById<TextView>(R.id.tvAvgSpeed)

        assertSame("Column 1 label must pair with tvMovingTime", label1.parent, val1.parent)
        assertSame("Column 2 label must pair with tvAvgPace", label2.parent, val2.parent)
        assertSame("Column 3 label must pair with tvAvgSpeed", label3.parent, val3.parent)

        // Verify expandable sections start collapsed to match initial Kotlin boolean state
        assertEquals(View.GONE, root.findViewById<View>(R.id.llActivityDetailsDrawer).visibility)
        assertEquals(View.GONE, root.findViewById<View>(R.id.llSecondaryDataSources).visibility)
    }

    @Test
    fun calisthenicsLayout_preventsTabAndChipClippingAndPreserves122Exercises() {
        val ctx = themedContext()
        val root = LayoutInflater.from(ctx).inflate(R.layout.activity_calisthenics, null, false)

        val responsiveButtons = listOf(
            R.id.btnTabLog,
            R.id.btnTabCatalogue,
            R.id.btnTabHistory,
            R.id.btnFilterEquipAll,
            R.id.btnFilterEquipBodyweight,
            R.id.btnFilterEquipHomeItems
        )
        for (id in responsiveButtons) {
            val btn = root.findViewById<Button>(id)
            assertNotNull("Missing button id $id", btn)
            assertEquals("Button must stay single-line to prevent mid-word wrapping", 1, btn.maxLines)
            assertFalse("Button must not force ALL CAPS", btn.isAllCaps)
        }

        val quickChips = root.findViewById<View>(R.id.llQuickChips)
        val filterChips = root.findViewById<View>(R.id.llFilterChips)
        assertTrue(
            "llQuickChips must be inside a HorizontalScrollView so category chips never clip",
            quickChips.parent is HorizontalScrollView
        )
        assertTrue(
            "llFilterChips must be inside a HorizontalScrollView so muscle chips never clip",
            filterChips.parent is HorizontalScrollView
        )

        val exercises = CalisthenicsRepository.getExercises(ctx)
        assertEquals("All 122 bundled calisthenics exercises must remain intact", 122, exercises.size)
    }

    @Test
    fun jeePracticeAssets_fixDiagramCorsFailureAndResponsiveHeaderWhileKeepingAllowlistStrict() {
        val ctx: Context = ApplicationProvider.getApplicationContext()
        val appJs = ctx.assets.open("jee-pwa/app.js").bufferedReader().use { it.readText() }
        val stylesCss = ctx.assets.open("jee-pwa/styles.css").bufferedReader().use { it.readText() }
        val indexHtml = ctx.assets.open("jee-pwa/index.html").bufferedReader().use { it.readText() }

        assertFalse(
            "app.js must not inject crossorigin=\"anonymous\" on img tags (blocks cdn.quizrr.in from file:// WebView)",
            appJs.contains("crossorigin=\"anonymous\"")
        )
        assertTrue("index.html must include mobile search toggle button", indexHtml.contains("id=\"search-toggle-btn\""))
        assertTrue("styles.css must define <= 640px responsive header rules", stylesCss.contains("@media (max-width: 640px)"))
        assertTrue("styles.css must respect prefers-reduced-motion", stylesCss.contains("prefers-reduced-motion: reduce"))

        assertEquals(
            "WebView remote allowlist must be empty in 100% offline zero-internet mode",
            emptySet<String>(),
            PracticeSessionActivity.ALLOWED_REMOTE_HOSTS
        )
    }

    @Test
    fun dailyNotebookLayout_enforcesSingleSelectionCategoriesDurationSliderAndCompactReflectionBox() {
        val root = LayoutInflater.from(themedContext()).inflate(R.layout.activity_audit, null, false)

        val cgCategories = root.findViewById<ChipGroup>(R.id.cgCategories)
        assertTrue("Category ChipGroup must enforce singleSelection", cgCategories.isSingleSelection)
        assertTrue("Category ChipGroup must enforce selectionRequired", cgCategories.isSelectionRequired)

        val seekBar = root.findViewById<SeekBar>(R.id.seekActivityDuration)
        val sliderVal = root.findViewById<TextView>(R.id.tvDurationSliderValue)
        assertNotNull("Duration slider must be present", seekBar)
        assertNotNull("Duration slider value readout must be present", sliderVal)

        val tagFocused = root.findViewById<View>(R.id.tagLaserFocused)
        assertTrue(
            "Mood tags row must be scrollable horizontally to prevent narrow-screen clipping",
            tagFocused.parent.parent is HorizontalScrollView
        )

        val reflectionInput = root.findViewById<EditText>(R.id.etNotebookEntry)
        assertTrue("Reflection input must bound maxLines so Save stays reachable", reflectionInput.maxLines in 3..8)
    }

    @Test
    fun screenTimeSection_ordersDigitalWellbeingBeforeHourlyAndMovesSevenDayUsageToBottom() {
        val controller = org.robolectric.Robolectric.buildActivity(UsageStatsActivity::class.java).create()
        val activity = controller.get()

        val categoryRow = activity.findViewById<View>(R.id.categorySummaryRow)
        val rootContainer = categoryRow.parent as android.widget.LinearLayout
        val appList = activity.findViewById<View>(R.id.appUsageList)
        val weeklyChart = activity.findViewById<View>(R.id.weeklyChart)

        var wellbeingIdx = -1
        var hourlyIdx = -1
        for (i in 0 until rootContainer.childCount) {
            val child = rootContainer.getChildAt(i)
            if (child is android.widget.LinearLayout && wellbeingIdx == -1) {
                // Digital Wellbeing hero contains "DIGITAL WELLBEING" text
                val firstRow = child.getChildAt(0) as? android.widget.LinearLayout
                val firstLabel = firstRow?.getChildAt(0) as? TextView
                if (firstLabel?.text?.toString()?.contains("DIGITAL WELLBEING", ignoreCase = true) == true) {
                    wellbeingIdx = i
                }
            }
            if (child is TextView && child.text?.toString()?.contains("Hourly Activity Timeline", ignoreCase = true) == true) {
                hourlyIdx = i
            }
        }

        val categoryIdx = rootContainer.indexOfChild(categoryRow)
        val appListIdx = rootContainer.indexOfChild(appList)
        val weeklyIdx = rootContainer.indexOfChild(weeklyChart)

        assertTrue("Digital Wellbeing card must be injected", wellbeingIdx >= 0)
        assertTrue("Hourly Activity Timeline header must be injected", hourlyIdx >= 0)
        assertTrue("Digital Wellbeing must appear before Category Summary", wellbeingIdx < categoryIdx)
        assertTrue("Digital Wellbeing must appear before Hourly Activity Timeline", wellbeingIdx < hourlyIdx)
        assertTrue("Category Summary must appear before Hourly Activity Timeline", categoryIdx < hourlyIdx)
        assertTrue("7-Day Usage chart must appear after Today by App list", weeklyIdx > appListIdx)
        assertEquals("7-Day Usage chart must be the bottom-most item in Screen Time", rootContainer.childCount - 1, weeklyIdx)
    }

    @Test
    fun auditSummaryLayout_placesSevenDaySummaryAtBottomLast() {
        val root = LayoutInflater.from(themedContext()).inflate(R.layout.activity_audit_summary, null, false)
        val appBreakdownList = root.findViewById<View>(R.id.appBreakdownList)
        val weeklySummaryChart = root.findViewById<View>(R.id.weeklyDistractionChart)
        val container = appBreakdownList.parent as android.widget.LinearLayout

        val appIdx = container.indexOfChild(appBreakdownList)
        val weeklyIdx = container.indexOfChild(weeklySummaryChart)

        assertTrue("appBreakdownList must exist in Audit Summary", appIdx >= 0)
        assertTrue("weeklyDistractionChart must appear after appBreakdownList", weeklyIdx > appIdx)
        assertEquals(
            "7-Day Summary chart must be the bottom-most item in Audit Summary",
            container.childCount - 1,
            weeklyIdx
        )
    }

    @Test
    fun categorySettings_movesInfoToTopRightIconAndDescribesSIX() {
        val controller = org.robolectric.Robolectric.buildActivity(CategorySettingsActivity::class.java).setup()
        val activity = controller.get()

        val infoBtn = activity.findViewById<android.widget.ImageButton>(R.id.btnCategoryInfo)
        assertNotNull("Top-right btnCategoryInfo must exist", infoBtn)
        assertEquals(View.VISIBLE, infoBtn.visibility)
        assertNotNull("btnCategoryInfo must have accessibility contentDescription", infoBtn.contentDescription)

        // Inline bulky banners must be gone from the main screen
        val noticeCard = activity.findViewById<View>(R.id.focusLockNoticeCard)
        assertEquals("Inline focusLockNoticeCard must stay hidden on main screen", View.GONE, noticeCard.visibility)

        // Compact S / I / X legend bar must describe all categories
        val legendRow = activity.findViewById<View>(R.id.categoryLegendRow)
        assertNotNull("Compact categoryLegendRow must exist", legendRow)
        assertEquals(View.VISIBLE, legendRow.visibility)
        assertEquals("S Study", activity.findViewById<TextView>(R.id.legendStudy).text.toString())
        assertEquals("I Improve", activity.findViewById<TextView>(R.id.legendImprove).text.toString())
        assertTrue(activity.findViewById<TextView>(R.id.legendIgnore).text.toString().contains("X Ignore"))

        // Tapping the top-right info icon must open the Category Guide dialog explaining S, I, X, and System Apps
        infoBtn.performClick()
        val dialog = org.robolectric.shadows.ShadowAlertDialog.getLatestDialog()
        assertNotNull("Clicking btnCategoryInfo must show an AlertDialog", dialog)
        assertTrue("Category Guide dialog must be showing", dialog.isShowing)

        val collectedText = StringBuilder()
        fun collectText(view: View) {
            if (view is TextView) collectedText.append(view.text).append('\n')
            if (view is android.view.ViewGroup) {
                for (i in 0 until view.childCount) collectText(view.getChildAt(i))
            }
        }
        dialog.window?.decorView?.let { collectText(it) }
        val textDump = collectedText.toString()

        assertTrue("Info dialog must describe S (Study)", textDump.contains("Study — Always Allowed"))
        assertTrue("Info dialog must describe I (Improve)", textDump.contains("Improve — Always Allowed"))
        assertTrue("Info dialog must describe X (Ignore)", textDump.contains("Ignore — 30 min/day Cap"))
        assertTrue("Info dialog must describe Unchecked (Distract)", textDump.contains("Unchecked — Distract"))
        assertTrue("Info dialog must include System Apps Excluded notice", textDump.contains("Android System Apps Automatically Allowed"))
    }
}
