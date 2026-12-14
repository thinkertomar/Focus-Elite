package com.focusguardpro.app

import android.app.Application
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import androidx.test.core.app.ApplicationProvider
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class WidgetSecurityTest {

    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        FocusSessionManager.suppressSideEffectsForTest = true
        FocusSessionManager.resetInMemoryForTest()
    }

    @After
    fun tearDown() {
        FocusSessionManager.resetInMemoryForTest()
        FocusSessionManager.suppressSideEffectsForTest = false
    }

    @Test
    fun manifestSecurityBoundaries_backupDisabledAndReceiversHardened() {
        val pm = context.packageManager

        // 1. Android Auto Backup must be disabled in manifest
        val appInfo = pm.getApplicationInfo(context.packageName, 0)
        assertEquals(
            "android:allowBackup must be false",
            0,
            appInfo.flags and ApplicationInfo.FLAG_ALLOW_BACKUP
        )

        // 2. MainActivity must NOT be exported (OnboardingActivity is the sole launcher entry)
        val mainActivityInfo = pm.getActivityInfo(
            ComponentName(context, MainActivity::class.java),
            0
        )
        assertFalse("MainActivity must not be exported", mainActivityInfo.exported)

        // 3. Internal widget action receiver MUST be non-exported
        val internalReceiverInfo = pm.getReceiverInfo(
            ComponentName(context, EliteCommandWidgetActionReceiver::class.java),
            0
        )
        assertFalse(
            "EliteCommandWidgetActionReceiver must have exported=false",
            internalReceiverInfo.exported
        )

        // 4. Exported EliteCommandWidgetProvider must NOT resolve custom privileged actions
        val exportedWidgetInfo = pm.getReceiverInfo(
            ComponentName(context, EliteCommandWidgetProvider::class.java),
            0
        )
        assertTrue("EliteCommandWidgetProvider must remain exported for AppWidgetHost", exportedWidgetInfo.exported)

        for (action in listOf(
            EliteCommandWidgetProvider.ACTION_TOGGLE_FOCUS,
            EliteCommandWidgetProvider.ACTION_QUICK_FOCUS,
            EliteCommandWidgetProvider.ACTION_REFRESH_WIDGET
        )) {
            val resolved = pm.queryBroadcastReceivers(Intent(action), 0)
            val exposedViaWidgetProvider = resolved.any {
                it.activityInfo.name == EliteCommandWidgetProvider::class.java.name
            }
            assertFalse(
                "Exported widget provider must NOT declare intent-filter for $action",
                exposedViaWidgetProvider
            )
        }
    }

    @Test
    fun exportedWidgetProvider_rejectsSpoofedCustomBroadcasts() {
        val provider = EliteCommandWidgetProvider()
        val spoofedQuickFocus = Intent(EliteCommandWidgetProvider.ACTION_QUICK_FOCUS)
        provider.onReceive(context, spoofedQuickFocus)

        // Spoofed broadcast sent to exported widget provider must NOT start a focus session
        assertEquals(
            FocusSessionManager.SessionState.IDLE,
            FocusSessionManager.snapshot.value.state
        )
    }
}
