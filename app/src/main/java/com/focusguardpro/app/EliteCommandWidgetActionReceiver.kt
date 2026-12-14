package com.focusguardpro.app

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/**
 * Internal-only (non-exported) BroadcastReceiver for Command Deck widget actions.
 * Launcher AppWidgetHost delivers immutable PendingIntents created by Focus Elite
 * directly to this internal receiver, preventing external apps from spoofing
 * shield toggles or focus session starts.
 */
class EliteCommandWidgetActionReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: return
        FocusGuardApp.ensureRoomMainThreadQueries(context)
        when (action) {
            EliteCommandWidgetProvider.ACTION_TOGGLE_FOCUS -> {
                FocusWidgetService.toggleShieldFromWidget(context)
            }

            EliteCommandWidgetProvider.ACTION_QUICK_FOCUS -> {
                FocusWidgetService.triggerQuickFocusFromWidget(context)
            }

            EliteCommandWidgetProvider.ACTION_REFRESH_WIDGET -> {
                FocusWidgetService.syncTelemetryNow(context)
            }
        }
    }
}
