package com.focusguardpro.app

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.provider.Settings

/**
 * Handles notification shade action to resume Focus Elite's Accessibility Shield
 * after automatic Payment Auto-Yield completes.
 */
class PaymentSafeActionReceiver : BroadcastReceiver() {

    companion object {
        const val ACTION_RESUME_SHIELD = "com.focusguardpro.app.ACTION_RESUME_SHIELD"
    }

    override fun onReceive(context: Context, intent: Intent?) {
        if (intent?.action == ACTION_RESUME_SHIELD) {
            val restored = PaymentSafeModeManager.exitPaymentSafeModeAndRestore(
                context = context,
                reason = "notification_action"
            )
            if (!restored) {
                SettingsTamperGuard.grantAccessibilityResumeOnlyGrace(context, 120_000L)
                try {
                    context.startActivity(
                        Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).apply {
                            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                        }
                    )
                } catch (_: Throwable) {}
            }
        }
        try {
            FocusForegroundMonitorService.start(context)
        } catch (_: Throwable) {}
    }
}
