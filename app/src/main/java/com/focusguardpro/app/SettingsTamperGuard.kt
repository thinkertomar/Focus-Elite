package com.focusguardpro.app

import android.accessibilityservice.AccessibilityService
import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.text.TextUtils
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.Toast
import com.focusguardpro.app.db.AppDatabase
import com.focusguardpro.app.db.AuditRecord
import kotlin.math.abs

/**
 * SettingsTamperGuard
 *
 * Enforces two core Zero-Escape Fortress protections:
 * 1. Dual-Clock Monotonic Time Anchor: Pairs wall-clock time (System.currentTimeMillis)
 *    with hardware monotonic elapsed time (SystemClock.elapsedRealtime) so manually shifting
 *    the Android device clock or timezone cannot bypass the 9:00 AM - 6:00 PM Focus Layer.
 * 2. Surgical Android Settings Node Inspector: Inspects the active window inside Android
 *    Settings and blocks attempts to access Focus Elite App Info (Force Stop / Uninstall),
 *    Accessibility settings, Device Admin deactivation, or Date & Time settings while
 *    Fortress Lock or a Deep Focus session is active.
 */
object SettingsTamperGuard {

    private const val PREFS_NAME = "fortress_monotonic_clock_prefs"
    private const val KEY_ANCHOR_WALL_MS = "anchor_wall_ms"
    private const val KEY_ANCHOR_ELAPSED_MS = "anchor_elapsed_ms"
    private const val KEY_TAMPER_DETECTED_AT_ELAPSED = "tamper_detected_at_elapsed"
    private const val KEY_TAMPER_OFFSET_MS = "tamper_offset_ms"

    // Maximum legitimate drift between wall clock and monotonic clock before flagging manual clock tamper (3 minutes)
    private const val MAX_ALLOWED_CLOCK_DRIFT_MS = 180_000L

    private fun isAutomaticNetworkTimeEnabled(context: Context): Boolean {
        return try {
            Settings.Global.getInt(context.contentResolver, Settings.Global.AUTO_TIME, 1) == 1
        } catch (_: Throwable) {
            true
        }
    }

    private var lastSettingsInterceptAtMs: Long = 0L

    private val SETTINGS_PACKAGES = setOf(
        "com.android.settings",
        "com.android.permissioncontroller",
        "com.google.android.permissioncontroller",
        "com.miui.securitycenter",
        "com.samsung.android.lool",
        "com.coloros.safecenter",
        "com.vivo.permissionmanager",
        "com.huawei.systemmanager",
        "com.google.android.packageinstaller",
        "com.android.packageinstaller",
        "com.transsion.phonemaster",
        "com.transsion.settings",
        "com.transsion.hilauncher",
        "com.transsion.XOSLauncher"
    )

    fun isSettingsOrInstallerPackage(packageName: String): Boolean {
        if (packageName.isBlank()) return false
        return SETTINGS_PACKAGES.contains(packageName) ||
            packageName.endsWith(".settings") ||
            packageName.contains("packageinstaller") ||
            packageName.contains("permissioncontroller") ||
            packageName.contains("phonemaster")
    }

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    /**
     * Records a verified monotonic anchor when the system clock is in sync, or preserves
     * the monotonic offset ONLY if the user disabled Automatic Time and manually tampered with the clock.
     */
    fun recordVerifiedHeartbeat(context: Context) {
        val p = prefs(context)
        val wallNow = System.currentTimeMillis()
        val elapsedNow = SystemClock.elapsedRealtime()

        val prevWall = p.getLong(KEY_ANCHOR_WALL_MS, 0L)
        val prevElapsed = p.getLong(KEY_ANCHOR_ELAPSED_MS, 0L)

        // First initialization, device rebooted (elapsedNow < prevElapsed), or Android Automatic Network Time is active
        if (prevWall <= 0L || prevElapsed <= 0L || elapsedNow < prevElapsed || isAutomaticNetworkTimeEnabled(context)) {
            p.edit()
                .putLong(KEY_ANCHOR_WALL_MS, wallNow)
                .putLong(KEY_ANCHOR_ELAPSED_MS, elapsedNow)
                .putLong(KEY_TAMPER_DETECTED_AT_ELAPSED, 0L)
                .putLong(KEY_TAMPER_OFFSET_MS, 0L)
                .apply()
            return
        }

        val expectedWallNow = prevWall + (elapsedNow - prevElapsed)
        val drift = wallNow - expectedWallNow

        if (abs(drift) > MAX_ALLOWED_CLOCK_DRIFT_MS) {
            // Manual clock spoofing while Automatic Network Time is OFF
            p.edit()
                .putLong(KEY_TAMPER_DETECTED_AT_ELAPSED, elapsedNow)
                .putLong(KEY_TAMPER_OFFSET_MS, -drift)
                .apply()
        } else {
            // Clock is honest; refresh baseline anchor smoothly
            p.edit()
                .putLong(KEY_ANCHOR_WALL_MS, wallNow)
                .putLong(KEY_ANCHOR_ELAPSED_MS, elapsedNow)
                .putLong(KEY_TAMPER_DETECTED_AT_ELAPSED, 0L)
                .putLong(KEY_TAMPER_OFFSET_MS, 0L)
                .apply()
        }
    }

    /**
     * Called when Intent.ACTION_TIME_CHANGED or Intent.ACTION_TIMEZONE_CHANGED fires.
     */
    fun onSystemTimeChanged(context: Context) {
        recordVerifiedHeartbeat(context)
        if (isClockTamperActive(context)) {
            logTamperAudit(context, "CLOCK_SPOOF_ATTEMPT: Manual system clock modified during active monitoring")
            Handler(Looper.getMainLooper()).post {
                Toast.makeText(
                    context.applicationContext,
                    "🛡️ Fortress Clock Anchor: Manual time change detected. Schedule remains bound to hardware monotonic clock.",
                    Toast.LENGTH_LONG
                ).show()
            }
        }
    }

    /**
     * Returns true ONLY if the user disabled Automatic Time and manually shifted the system clock
     * relative to the hardware monotonic clock.
     */
    fun isClockTamperActive(context: Context): Boolean {
        if (isAutomaticNetworkTimeEnabled(context)) {
            return false
        }
        val p = prefs(context)
        val prevWall = p.getLong(KEY_ANCHOR_WALL_MS, 0L)
        val prevElapsed = p.getLong(KEY_ANCHOR_ELAPSED_MS, 0L)
        val elapsedNow = SystemClock.elapsedRealtime()
        if (prevWall <= 0L || prevElapsed <= 0L || elapsedNow < prevElapsed) {
            return false
        }
        val expectedWallNow = prevWall + (elapsedNow - prevElapsed)
        val drift = abs(System.currentTimeMillis() - expectedWallNow)
        return drift > MAX_ALLOWED_CLOCK_DRIFT_MS
    }

    /**
     * Returns the tamper-proof current timestamp in milliseconds.
     * If Android Automatic Network Time is ON, smoothly tracks wall clock so NTP/Doze/timezone syncs
     * never desync Focus Hours. If Automatic Time is OFF and the user manually spoofs the clock,
     * falls back to the hardware monotonic anchor so schedules cannot be bypassed.
     */
    fun getVerifiedCurrentTimeMillis(context: Context): Long {
        val p = prefs(context)
        val wallNow = System.currentTimeMillis()
        val elapsedNow = SystemClock.elapsedRealtime()

        val prevWall = p.getLong(KEY_ANCHOR_WALL_MS, 0L)
        val prevElapsed = p.getLong(KEY_ANCHOR_ELAPSED_MS, 0L)

        if (prevWall <= 0L || prevElapsed <= 0L || elapsedNow < prevElapsed || isAutomaticNetworkTimeEnabled(context)) {
            p.edit()
                .putLong(KEY_ANCHOR_WALL_MS, wallNow)
                .putLong(KEY_ANCHOR_ELAPSED_MS, elapsedNow)
                .putLong(KEY_TAMPER_DETECTED_AT_ELAPSED, 0L)
                .putLong(KEY_TAMPER_OFFSET_MS, 0L)
                .apply()
            return wallNow
        }

        val expectedWallNow = prevWall + (elapsedNow - prevElapsed)
        val drift = abs(wallNow - expectedWallNow)

        return if (drift > MAX_ALLOWED_CLOCK_DRIFT_MS) {
            expectedWallNow
        } else {
            wallNow
        }
    }

    private const val KEY_PERMISSION_SETUP_GRACE_UNTIL_ELAPSED = "permission_setup_grace_until_elapsed"
    private const val KEY_A11Y_RESUME_ONLY_GRACE_UNTIL_ELAPSED = "a11y_resume_only_grace_until_elapsed"
    private const val KEY_ACCESSIBILITY_CONNECTED_AT_ELAPSED = "accessibility_connected_at_elapsed"

    fun isFocusLockEnforcedNow(context: Context): Boolean {
        return FocusLayerManager.isLockedUntilCalendarHoliday(context) ||
            FocusLayerManager.isActiveNow(context) ||
            isDeepFocusSessionRunning()
    }

    /**
     * Grants a temporary grace window when the user explicitly launches an Android Settings screen
     * from inside Focus Elite during initial setup.
     *
     * Security Hardening: Once all core setup permissions are already granted AND Fortress Lock /
     * a Focus Window is active, free blanket setup grace is DENIED unless [verifiedByFriction] is true.
     */
    fun grantPermissionSetupGrace(
        context: Context,
        durationMs: Long = 180_000L,
        verifiedByFriction: Boolean = false
    ): Boolean {
        if (!verifiedByFriction && areAllCoreSetupPermissionsGranted(context) && isFocusLockEnforcedNow(context)) {
            return false
        }
        val cappedDuration = if (verifiedByFriction) durationMs.coerceAtMost(90_000L) else durationMs.coerceAtMost(180_000L)
        val until = SystemClock.elapsedRealtime() + cappedDuration
        prefs(context).edit()
            .putLong(KEY_PERMISSION_SETUP_GRACE_UNTIL_ELAPSED, until)
            .apply()
        return true
    }

    /**
     * Grants a narrowly-scoped grace window STRICTLY for re-enabling Focus Elite's Accessibility
     * Service after Payment Auto-Yield. It NEVER exempts Force Stop, Uninstall, Clear Data,
     * Device Admin, Usage Access, Notification Listener, Battery Optimization, or Date & Time.
     */
    fun grantAccessibilityResumeOnlyGrace(context: Context, durationMs: Long = 120_000L) {
        val until = SystemClock.elapsedRealtime() + durationMs.coerceAtMost(600_000L)
        prefs(context).edit()
            .putLong(KEY_A11Y_RESUME_ONLY_GRACE_UNTIL_ELAPSED, until)
            .apply()
    }

    /**
     * Immediately revokes all active SettingsTamperGuard setup and payment resume grace windows.
     */
    fun revokePermissionSetupGrace(context: Context) {
        prefs(context).edit()
            .putLong(KEY_PERMISSION_SETUP_GRACE_UNTIL_ELAPSED, 0L)
            .putLong(KEY_A11Y_RESUME_ONLY_GRACE_UNTIL_ELAPSED, 0L)
            .apply()
    }

    /**
     * Called from BlockerAccessibilityService.onServiceConnected() so that right after the user
     * toggles Accessibility ON inside Android Settings, they have 20 seconds to calmly exit
     * the Accessibility screen without triggering a false-positive Settings Tamper popup.
     */
    fun recordAccessibilityJustConnected(context: Context) {
        val nowElapsed = SystemClock.elapsedRealtime()
        prefs(context).edit()
            .putLong(KEY_ACCESSIBILITY_CONNECTED_AT_ELAPSED, nowElapsed)
            .putLong(KEY_A11Y_RESUME_ONLY_GRACE_UNTIL_ELAPSED, 0L)
            .apply()
    }

    fun isInPermissionSetupGrace(context: Context): Boolean {
        val p = prefs(context)
        val nowElapsed = SystemClock.elapsedRealtime()
        val graceUntil = p.getLong(KEY_PERMISSION_SETUP_GRACE_UNTIL_ELAPSED, 0L)
        return graceUntil > nowElapsed
    }

    fun isInAccessibilityResumeOnlyGrace(context: Context): Boolean {
        val p = prefs(context)
        val nowElapsed = SystemClock.elapsedRealtime()
        val resumeUntil = p.getLong(KEY_A11Y_RESUME_ONLY_GRACE_UNTIL_ELAPSED, 0L)
        if (resumeUntil > nowElapsed) return true

        val connectedAt = p.getLong(KEY_ACCESSIBILITY_CONNECTED_AT_ELAPSED, 0L)
        return connectedAt > 0L && nowElapsed >= connectedAt && (nowElapsed - connectedAt) < 20_000L
    }

    fun hasUsageStatsPermission(context: Context): Boolean {
        return try {
            val appOps = context.getSystemService(Context.APP_OPS_SERVICE) as? android.app.AppOpsManager ?: return false
            val mode = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.Q) {
                appOps.unsafeCheckOpNoThrow(
                    android.app.AppOpsManager.OPSTR_GET_USAGE_STATS,
                    android.os.Process.myUid(),
                    context.packageName
                )
            } else {
                @Suppress("DEPRECATION")
                appOps.checkOpNoThrow(
                    android.app.AppOpsManager.OPSTR_GET_USAGE_STATS,
                    android.os.Process.myUid(),
                    context.packageName
                )
            }
            mode == android.app.AppOpsManager.MODE_ALLOWED
        } catch (_: Throwable) {
            false
        }
    }

    fun isIgnoringBatteryOptimizations(context: Context): Boolean {
        return try {
            val pm = context.getSystemService(Context.POWER_SERVICE) as? android.os.PowerManager
            pm?.isIgnoringBatteryOptimizations(context.packageName) == true
        } catch (_: Throwable) {
            false
        }
    }

    /**
     * Returns true only when Usage Access, Device Admin, and Accessibility Service are all active.
     * Until all core permissions are enabled, SettingsTamperGuard never blocks Android Settings
     * so the user can smoothly complete the 4-step setup in order.
     */
    fun areAllCoreSetupPermissionsGranted(context: Context): Boolean {
        return hasUsageStatsPermission(context) &&
            isDeviceAdminAlreadyActive(context) &&
            isAccessibilityAlreadyEnabled(context)
    }

    /**
     * Returns true when the user has completed the initial setup (permissions + app categories).
     */
    fun isInitialSetupComplete(context: Context): Boolean {
        return areAllCoreSetupPermissionsGranted(context) &&
            UiThemePrefs.isSetupCategoriesConfigured(context)
    }

    /**
     * Surgical Android Settings Node Inspector.
     * Returns true if a tamper screen was detected and blocked.
     */
    fun inspectAndBlockSettingsTamper(
        service: AccessibilityService,
        activePkg: String,
        rootNode: AccessibilityNodeInfo?
    ): Boolean {
        if (!isSettingsOrInstallerPackage(activePkg)) return false

        // Blanket setup grace only applies during initial setup (before all core permissions are active)
        // or after explicit CognitiveFrictionGate verification.
        if (isInPermissionSetupGrace(service) || !areAllCoreSetupPermissionsGranted(service)) {
            return false
        }

        if (!isFocusLockEnforcedNow(service)) return false

        val root = rootNode ?: return false
        val collectedTexts = ArrayList<String>(80)
        collectWindowTexts(root, collectedTexts, maxNodes = 160)
        if (collectedTexts.isEmpty()) return false

        val combined = collectedTexts.joinToString(" | ").lowercase()

        val mentionsOurApp = combined.contains("focus elite") ||
            combined.contains("focusguard") ||
            combined.contains("com.focuselite") ||
            combined.contains("com.focusguardpro") ||
            combined.contains(service.packageName.lowercase())

        val allowA11yResumeOnly = isInAccessibilityResumeOnlyGrace(service)

        // 1. Package Uninstaller / App Info (Force Stop / Uninstall / Clear Storage / Clear Data) for Focus Elite
        // NEVER exempted by payment auto-yield grace!
        val isAppInfoOrUninstallTamper = mentionsOurApp && (
            combined.contains("force stop") ||
                combined.contains("do you want to uninstall") ||
                combined.contains("uninstall this app") ||
                combined.contains("clear all data") ||
                combined.contains("clear storage") ||
                combined.contains("clear data") ||
                combined.contains("delete app data") ||
                (combined.contains("uninstall") && (combined.contains("storage") || combined.contains("permissions") || combined.contains("open") || combined.contains("disable") || combined.contains("app info"))) ||
                activePkg.contains("packageinstaller") ||
                (activePkg.contains("phonemaster") && (combined.contains("uninstall") || combined.contains("freeze") || combined.contains("clean") || combined.contains("stop") || combined.contains("background")))
            )

        // 2. Accessibility Service revocation attempt specifically on Focus Elite's detail/toggle screen
        // Only exempted while narrowly scoped accessibility-resume-only grace is active
        val isAccessibilityTamper = !allowA11yResumeOnly &&
            isAccessibilityAlreadyEnabled(service) &&
            mentionsOurApp &&
            (combined.contains("use focus elite") ||
                combined.contains("stop focus elite") ||
                combined.contains("turn off focus elite") ||
                combined.contains("accessibility") && (combined.contains("shortcut") || combined.contains("full control") || combined.contains("stop")) &&
                !combined.contains("downloaded apps") &&
                !combined.contains("installed services") &&
                !combined.contains("more downloaded services"))

        // 3. Device Admin deactivation attempt (only block if Device Admin is ALREADY active)
        val isDeviceAdminTamper = isDeviceAdminAlreadyActive(service) &&
            mentionsOurApp &&
            (combined.contains("deactivate this device admin") ||
                combined.contains("remove active admin") ||
                (combined.contains("device admin") && (combined.contains("deactivate") || combined.contains("uninstall") || combined.contains("disable"))))

        // 4. Usage Access revocation attempt
        val isUsageAccessTamper = hasUsageStatsPermission(service) &&
            mentionsOurApp &&
            (combined.contains("usage access") ||
                combined.contains("permit usage access") ||
                combined.contains("usage data access") ||
                combined.contains("allow usage tracking"))

        // 5. Notification Listener revocation attempt
        val isNotificationListenerTamper = FocusNotificationMuteService.isNotificationListenerEnabled(service) &&
            mentionsOurApp &&
            (combined.contains("notification access") ||
                combined.contains("device & app notifications") ||
                combined.contains("notification listener") ||
                combined.contains("allow notification access") ||
                combined.contains("read notifications"))

        // 6. Battery Optimization restriction / background kill attempt
        val isBatteryOptTamper = isIgnoringBatteryOptimizations(service) &&
            mentionsOurApp &&
            (combined.contains("battery optimization") ||
                combined.contains("battery usage") ||
                combined.contains("background restriction") ||
                combined.contains("allow background usage") ||
                combined.contains("power marathon") ||
                combined.contains("auto-start") ||
                (combined.contains("battery") && (combined.contains("restricted") || combined.contains("optimized") || combined.contains("unrestricted") || combined.contains("don't optimize"))))

        // 7. Date & Time configuration screen (NEVER exempted by payment auto-yield grace!)
        val isDateTimeTamper = (
            combined.contains("automatic date") ||
                combined.contains("network-provided time") ||
                combined.contains("use network-provided") ||
                combined.contains("set time") ||
                combined.contains("set time automatically")
            ) && (
            combined.contains("time zone") ||
                combined.contains("24-hour format") ||
                combined.contains("set date")
            )

        val tamperReason = when {
            isAppInfoOrUninstallTamper -> "Protected App Info / Force Stop / Uninstall / Clear Data"
            isAccessibilityTamper -> "Protected Accessibility Shield Settings"
            isDeviceAdminTamper -> "Protected Device Admin Lock"
            isUsageAccessTamper -> "Protected Usage Access Sensor Settings"
            isNotificationListenerTamper -> "Protected Notification Listener Settings"
            isBatteryOptTamper -> "Protected Battery Optimization Settings"
            isDateTimeTamper -> "Protected Date & Time Clock Settings"
            else -> null
        } ?: return false

        val now = SystemClock.elapsedRealtime()
        if (now - lastSettingsInterceptAtMs < 1200L) {
            service.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK)
            return true
        }
        lastSettingsInterceptAtMs = now

        // Execute immediate defensive back-action and route away from Settings
        service.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK)
        service.performGlobalAction(AccessibilityService.GLOBAL_ACTION_HOME)

        logTamperAudit(service, "SETTINGS_TAMPER_BLOCKED: $tamperReason (pkg=$activePkg)")

        // Launch PermissionTamperWarningActivity or show prominent Toast notice
        Handler(Looper.getMainLooper()).post {
            Toast.makeText(
                service.applicationContext,
                "🛡️ Fortress Lock Active: $tamperReason cannot be modified during focus hours!",
                Toast.LENGTH_LONG
            ).show()
            try {
                val warnIntent = Intent(service, PermissionTamperWarningActivity::class.java).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                    putExtra("tamper_reason", tamperReason)
                }
                service.startActivity(warnIntent)
            } catch (_: Throwable) {}
        }

        return true
    }

    private fun isDeepFocusSessionRunning(): Boolean {
        return try {
            val state = FocusSessionManager.snapshot.value.state
            state == FocusSessionManager.SessionState.RUNNING ||
                state == FocusSessionManager.SessionState.PAUSED
        } catch (_: Throwable) {
            false
        }
    }

    fun isAccessibilityAlreadyEnabled(context: Context): Boolean {
        return try {
            val expected = ComponentName(context, BlockerAccessibilityService::class.java)
            val enabledSetting = Settings.Secure.getString(
                context.contentResolver,
                Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
            ) ?: return false
            val splitter = TextUtils.SimpleStringSplitter(':')
            splitter.setString(enabledSetting)
            while (splitter.hasNext()) {
                val item = ComponentName.unflattenFromString(splitter.next())
                if (item != null && item == expected) return true
            }
            false
        } catch (_: Throwable) {
            false
        }
    }

    fun isDeviceAdminAlreadyActive(context: Context): Boolean {
        return try {
            val dpm = context.getSystemService(Context.DEVICE_POLICY_SERVICE) as? DevicePolicyManager
            val admin = ComponentName(context, MyAdminReceiver::class.java)
            dpm?.isAdminActive(admin) == true
        } catch (_: Throwable) {
            false
        }
    }

    private fun collectWindowTexts(
        node: AccessibilityNodeInfo?,
        out: MutableList<String>,
        maxNodes: Int
    ) {
        if (node == null || out.size >= maxNodes) return
        try {
            val text = node.text?.toString()?.trim()
            if (!text.isNullOrEmpty()) {
                out.add(text)
            }
            val desc = node.contentDescription?.toString()?.trim()
            if (!desc.isNullOrEmpty() && desc != text) {
                out.add(desc)
            }
            val count = node.childCount
            for (i in 0 until count) {
                if (out.size >= maxNodes) break
                val child = try {
                    node.getChild(i)
                } catch (_: Throwable) {
                    null
                }
                if (child != null) {
                    collectWindowTexts(child, out, maxNodes)
                }
            }
        } catch (_: Throwable) {}
    }

    private fun logTamperAudit(context: Context, details: String) {
        try {
            FocusGuardApp.ensureRoomMainThreadQueries(context)
            AppDatabase.getDatabase(context).systemDao().insertAuditRecord(
                AuditRecord(
                    id = 0,
                    eventType = "TAMPER_INTERCEPT",
                    timestamp = System.currentTimeMillis(),
                    details = details,
                    durationMillis = 0L
                )
            )
        } catch (_: Throwable) {}
    }
}
