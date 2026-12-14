package com.focusguardpro.app

import android.app.Application
import android.content.Context
import android.graphics.drawable.RippleDrawable
import android.text.Layout
import android.view.ContextThemeWrapper
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.widget.NestedScrollView
import androidx.test.core.app.ApplicationProvider
import com.focusguardpro.app.insights.InsightsDashboardActivity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class MainDashboardRedesignTest {

    private fun themedContext(): Context {
        val base = ApplicationProvider.getApplicationContext<Context>()
        return ContextThemeWrapper(base, R.style.Theme_FocusGuardPro)
    }

    @Test
    fun mainLayout_rendersAllEightNavigationCardsInTwoColumnEqualWeightGrid() {
        val ctx = themedContext()
        val root = LayoutInflater.from(ctx).inflate(R.layout.activity_main, null, false)

        val scrollRoot = root.findViewById<NestedScrollView>(R.id.mainScrollRoot)
        assertNotNull("NestedScrollView root ID must exist", scrollRoot)
        assertFalse("NestedScrollView must allow bottom inset padding without clipping", scrollRoot.clipToPadding)

        val expectedRows = listOf(
            R.id.navRowDailyTop to listOf(R.id.practiceSessionLink, R.id.activityLink),
            R.id.navRowDailyBottom to listOf(R.id.calendarLink, R.id.insightsDashboardLink),
            R.id.navRowRulesTop to listOf(R.id.websiteBlockLink, R.id.auditSettingsLink),
            R.id.navRowRulesBottom to listOf(R.id.auditSummaryLink, R.id.pinWidgetLink)
        )

        val density = ctx.resources.displayMetrics.density
        for ((rowId, cardIds) in expectedRows) {
            val row = root.findViewById<LinearLayout>(rowId)
            assertNotNull("Missing 2-column row $rowId", row)
            assertEquals("Row must be horizontal", LinearLayout.HORIZONTAL, row.orientation)
            assertEquals("Each row must contain exactly 2 cards", 2, row.childCount)

            for (cardId in cardIds) {
                val card = row.findViewById<LinearLayout>(cardId)
                assertNotNull("Card $cardId must live inside its 2-column row", card)
                assertEquals("Card must stack icon above title", LinearLayout.VERTICAL, card.orientation)
                assertTrue("Card must be clickable", card.isClickable)
                assertTrue("Card must be focusable", card.isFocusable)
                assertFalse(
                    "Card must provide non-empty accessibility contentDescription",
                    card.contentDescription.isNullOrBlank()
                )
                assertTrue(
                    "Card minimum height must exceed 48dp touch target (>= 110dp)",
                    card.minimumHeight >= (110f * density).toInt()
                )

                val lp = card.layoutParams as LinearLayout.LayoutParams
                assertEquals("Card width must use 0dp for equal 2-column distribution", 0, lp.width)
                assertEquals("Card weight must be 1f for equal 2-column sizing", 1f, lp.weight, 0.001f)
                assertEquals("Card height must match row height so paired cards align", ViewGroup.LayoutParams.MATCH_PARENT, lp.height)

                val iconBadge = card.getChildAt(0) as? FrameLayout
                assertNotNull("Card must contain circular icon container as first child", iconBadge)
                val iconView = iconBadge?.getChildAt(0) as? ImageView
                assertNotNull("Icon container must hold an ImageView", iconView)
                assertNotNull("Icon ImageView must have a valid vector drawable", iconView?.drawable)

                val titleView = card.getChildAt(1) as? TextView
                assertNotNull("Card must contain a title TextView as second child", titleView)
                assertFalse("Card title must not be blank", titleView?.text.isNullOrBlank())
                assertEquals("Card title must disable hyphenation to prevent mid-word breaks", Layout.HYPHENATION_FREQUENCY_NONE, titleView?.hyphenationFrequency)
                assertTrue("Card title must allow multi-line wrap cleanly", (titleView?.maxLines ?: 0) >= 2)
            }
        }
    }

    @Test
    fun mainLayout_preservesGuidedSetupAndCoreDashboardSections() {
        val root = LayoutInflater.from(themedContext()).inflate(R.layout.activity_main, null, false)

        val requiredViews = listOf(
            R.id.btnHeaderHubGuide,
            R.id.screenTimeCard,
            R.id.screenTimeText,
            R.id.suggestionCard,
            R.id.dailyTimeAuditCard,
            R.id.tvDailyAuditSubtitle,
            R.id.permissionsCard,
            R.id.allPermissionsSetText,
            R.id.usageAccessButton,
            R.id.accessibilityButton,
            R.id.batteryOptButton,
            R.id.btnDeviceAdmin,
            R.id.sectionDailyToolsHeader,
            R.id.sectionRulesConfigHeader,
            R.id.appListView,
            R.id.backupRestoreLink,
            R.id.deactivateShieldLink
        )
        for (id in requiredViews) {
            assertNotNull("Core dashboard view $id must remain present", root.findViewById<View>(id))
        }
    }

    @Test
    fun mainActivity_clickingEachRedesignedCardLaunchesExactOriginalDestinationOnce() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        UiThemePrefs.markFirstTimeInstructionsSeen(app)
        SystemDiagnosticsAndUpdatesManager.markCurrentVersionSeen(app)

        val controller = Robolectric.buildActivity(MainActivity::class.java).create().start().resume()
        val activity = controller.get()
        val shadowActivity = shadowOf(activity)

        // Drain any incidental startup intents before verifying each navigation card
        while (shadowActivity.nextStartedActivity != null) {
            // no-op
        }

        val expectedDestinations = listOf(
            R.id.practiceSessionLink to PracticeSessionActivity::class.java.name,
            R.id.activityLink to ActivityStatsActivity::class.java.name,
            R.id.calendarLink to EliteCalendarActivity::class.java.name,
            R.id.insightsDashboardLink to InsightsDashboardActivity::class.java.name,
            R.id.websiteBlockLink to EliteWebShieldActivity::class.java.name,
            R.id.auditSettingsLink to CategorySettingsActivity::class.java.name,
            R.id.auditSummaryLink to AuditSummaryActivity::class.java.name,
            R.id.pinWidgetLink to WidgetStudioActivity::class.java.name
        )

        for ((cardId, expectedClassName) in expectedDestinations) {
            val card = activity.findViewById<View>(cardId)
            assertNotNull("MainActivity must bind card $cardId", card)
            assertTrue(
                "Redesigned navigation card $cardId must apply RippleDrawable feedback",
                card.background is RippleDrawable
            )

            assertTrue("Card $cardId must handle click", card.performClick())

            val launched = shadowActivity.nextStartedActivity
            assertNotNull("Clicking card $cardId must launch $expectedClassName", launched)
            assertEquals(expectedClassName, launched.component?.className)
            assertNull(
                "Clicking card $cardId must not fire duplicate navigation intents",
                shadowActivity.nextStartedActivity
            )
        }

        controller.pause().stop().destroy()
    }
}
