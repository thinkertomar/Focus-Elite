# 🛡️ Security, Privacy & Permission Boundaries

## 1. Local-First Privacy Architecture & Explicit Network Boundary

**Focus Elite (`com.focuselite.app`)** stores all personal discipline data **100% locally on your device** (private Room SQLite database + private `SharedPreferences`) with **zero analytics, zero telemetry, zero ads, zero user accounts, and zero cloud sync**.

### Exact Network Boundary (`INTERNET` & `ACCESS_NETWORK_STATE`)
Focus Elite declares `android.permission.INTERNET` and `android.permission.ACCESS_NETWORK_STATE` for **one strictly isolated feature only**:
- **Practice Mode (`PracticeSessionActivity`)**: Loads remote JEE question diagrams (`https://cdn.quizrr.in`) and MathJax rendering scripts (`https://cdn.jsdelivr.net`) inside a locked-down `WebView`.
- **Hard Enforcement**:
  - `android:usesCleartextTraffic="false"` is enforced app-wide (plaintext HTTP is disabled).
  - `PracticeSessionActivity` intercepts every WebView resource request via `shouldInterceptRequest` and hard-blocks (HTTP 403) any host outside `{cdn.quizrr.in, cdn.jsdelivr.net}` and any navigation outside local `/android_asset/jee-pwa/`.
  - Core focus blocking, Usage Stats, Calendar, Journal, Tasks, Sleep, and Physical Activity make **zero network calls**.

### Optional Opt-In Location Boundary (`GpsWalkTracker`)
Focus Elite declares optional location permissions (`ACCESS_COARSE_LOCATION`, `ACCESS_FINE_LOCATION`, `ACCESS_BACKGROUND_LOCATION`) solely for **user-initiated outdoor walk distance calibration** inside Physical Activity (`ActivityStatsActivity` / `GpsWalkTracker`):
- Location is **never accessed** unless you explicitly grant permission.
- Coordinates are processed strictly in-memory on-device to compute distance deltas and are **never transmitted off-device**.

### Android Backup & Data Extraction Boundary
- `android:allowBackup="false"` is set in `AndroidManifest.xml`, backed by explicit `backup_rules.xml` (API 26–30) and `data_extraction_rules.xml` (API 31+) excluding local databases and `SharedPreferences` from both Google Cloud Auto Backup and Device-to-Device transfer by default.
- Users control backups and exports explicitly via the in-app **Backup & Restore** and **Export** tools.

---

## 2. Permission-to-Feature Matrix

| Permission | Scope | Used By | Purpose |
| :--- | :--- | :--- | :--- |
| `INTERNET`, `ACCESS_NETWORK_STATE` | Practice Mode WebView only | `PracticeSessionActivity` | Strictly HTTPS-allowlisted to `cdn.quizrr.in` & `cdn.jsdelivr.net` for JEE diagrams & MathJax. |
| `ACCESS_FINE_LOCATION`, `ACCESS_COARSE_LOCATION`, `ACCESS_BACKGROUND_LOCATION` | Optional opt-in, on-device only | `ActivityStatsActivity`, `WatchdogService` (`GpsWalkTracker`) | Calibrates outdoor walking distance on-device when granted by user. |
| `PACKAGE_USAGE_STATS` | On-device only | `UsageStatsHelper`, `FocusForegroundMonitorService`, `BlockPolicyEngine` | Computes screen time, hourly charts, and 30m daily app limits locally. |
| `BIND_ACCESSIBILITY_SERVICE` | On-device only | `BlockerAccessibilityService` | Detects foreground distraction apps and browser URLs to show local Focus Shield. |
| `BIND_DEVICE_ADMIN` | On-device only | `MyAdminReceiver`, `DeactivationActivity` | Optional anti-tamper protection against impulsive uninstallation during focus hours. |
| `BIND_NOTIFICATION_LISTENER_SERVICE` | On-device only | `FocusNotificationMuteService` | Optional Smart Mute of distracting notifications during Focus Hours / Deep Focus. |
| `ACTIVITY_RECOGNITION`, `health.READ_*` | On-device only | `WatchdogService`, `ActivityTelemetryEngine`, `HealthConnectManager` | Hardware step counter, Move Minutes, workout telemetry, and Proof-of-Effort gate. |
| `FOREGROUND_SERVICE`, `FOREGROUND_SERVICE_SPECIAL_USE`, `RECEIVE_BOOT_COMPLETED`, `WAKE_LOCK`, `REQUEST_IGNORE_BATTERY_OPTIMIZATIONS` | On-device only | `WatchdogService`, `FocusForegroundMonitorService`, `BootReceiver`, `TaskReminderReceiver` | Keeps local focus enforcement, step tracking, Deep Focus recovery, and task reminders reliable. |
| `QUERY_ALL_PACKAGES` | On-device only | `AppMetadataCache`, `CategorySettingsActivity`, `BlockPolicyEngine` | Lists installed apps for Study/Improvement/Blocked categorization and payment auto-yield detection. |
| `POST_NOTIFICATIONS`, `VIBRATE` | On-device only | `SmartNotificationManager`, `TaskReminderReceiver`, `SensoryFeedbackEngine` | Smart coaching notifications, task reminders, and haptic workout/focus cues. |
| `WRITE_SECURE_SETTINGS` | Optional ADB/Shizuku only | `PorterBridge` | Optional user-granted ADB enhancement to help preserve Accessibility Shield on aggressive OEM ROMs. |

---

## 3. Why Google Play Protect Flags Sideloaded Accessibility & Device Admin Apps

When installing **Focus Elite** outside Google Play (sideloading from GitHub Releases), **Google Play Protect** may display a precautionary prompt because Android 13+/14+ flags sideloaded APKs declaring `BIND_ACCESSIBILITY_SERVICE` or `BIND_DEVICE_ADMIN`:
- To proceed during installation, tap **"More details" → "Install anyway"**.
- On Android 13+, if Android greys out the Accessibility Service toggle ("Restricted Setting"), open **Android Settings → Apps → Focus Elite → Top-right `⋮` menu → "Allow restricted settings"**, then enable the Accessibility Shield.

---

## 4. Reporting a Security Issue or Bypass

If you discover a way to bypass the Focus Layer or spot a privacy/reliability bug:
1. Open **Focus Elite → Hub & Guide (`⚙️`) → `🛠️ Updates & Health`**.
2. Use the local diagnostic snapshot tool (which excludes personal journal text and sensitive records).
3. Open an issue at [GitHub Issues](https://github.com/thinkertomar/Focus-Elite/issues/new).
