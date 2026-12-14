# 🛡️ Focus Elite

> **Local-First Personal Discipline OS — Fortress Distraction Shield, Discipline Calendar, Daily Journal, Task Manager, Smart Sleep, Physical Telemetry & JEE Practice Suite for Android**

[![Platform](https://img.shields.io/badge/Platform-Android%208.0%2B%20(API%2026%2B)-3DDC84?logo=android&logoColor=white)](https://github.com/thinkertomar/Focus-Elite)
[![Package](https://img.shields.io/badge/Package-com.focuselite.app-6366F1)](https://github.com/thinkertomar/Focus-Elite)
[![Language](https://img.shields.io/badge/Language-Kotlin-7F52FF?logo=kotlin&logoColor=white)](https://kotlinlang.org)
[![Privacy](https://img.shields.io/badge/Privacy-Local--First%20%E2%80%A2%20Zero%20Telemetry-10B981)](./SECURITY.md)
[![Build Status](https://github.com/thinkertomar/Focus-Elite/actions/workflows/build-apk.yml/badge.svg)](https://github.com/thinkertomar/Focus-Elite/actions)
[![Version](https://img.shields.io/badge/Release-v1.5.3%20(Build%209)-00B8D4)](https://github.com/thinkertomar/Focus-Elite/releases)
[![License: MIT](https://img.shields.io/badge/License-MIT-F59E0B.svg)](./LICENSE)

---

## 📖 Overview

**Focus Elite (`com.focuselite.app`)** is an open-source, privacy-first Android application engineered to eliminate digital distractions, structure your daily calendar, journal, and tasks, and connect screen discipline with real physical effort and sleep recovery.

All core discipline features—**screen time tracking, Focus Shield blocking, Deep Focus sessions, Discipline Calendar, Daily Journal, Task Manager, Smart Sleep, and Physical Activity telemetry**—run **100% locally on your device** with zero telemetry, zero analytics, zero ads, and Google Cloud Auto Backup disabled by default.

Network permissions (`INTERNET`, `ACCESS_NETWORK_STATE`) are used **strictly inside Practice Mode's WebView** over HTTPS to load JEE diagrams (`cdn.quizrr.in`) and MathJax equations (`cdn.jsdelivr.net`), with all other hosts and cleartext HTTP hard-blocked. See [SECURITY.md](./SECURITY.md) for the complete permission-to-feature matrix.

---

## ✨ Core Features & Architecture

### 1. 📅 Integrated Discipline Calendar, Daily Journal & Task Manager
- **Unified Discipline Calendar (`Month` · `Week` · `Agenda`):** 5-signal indicators (`Steps`, `Workout`, `Holiday`, `Diary`, `Tasks`), compact monthly discipline summary, selected-day overview, and strict **24-hour advance Focus Holiday rule**.
- **Daily Journal & Chronological Archive:** Distraction-free editor with race-safe date navigation, automatic local draft recovery, mood/energy ratings, custom tags, reflection prompts, and instant keyword/mood/tag search alongside the preserved **Daily Time Notebook**.
- **Calendar-Linked Tasks (`Day` · `Overdue` · `Upcoming` · `Done`):** Priorities, due times, local reminders with 1-tap "Mark Done", **Daily / Weekdays / Weekly / Monthly** recurrence (with month-end/leap-year anchoring and series-ID deduplication), overdue alerts, and bulk rescheduling.
- **Discipline Insights (`7d` · `30d` · `90d`):** Transparent real-data charts powered exclusively by on-device logs.

### 2. 🔒 Fortress Focus Layer, Automatic Payment Yield & Proof-of-Effort Gate
- **Persistent Deep Focus Studio & Focus Schedule:** Active and paused Deep Focus sessions persist durably across process death and reboot, enforced by the Accessibility Shield, Device Admin anti-uninstall lock, and monotonic clock-tamper detection.
- **Physical Proof-of-Effort Unlock:** Emergency breaks or rule edits during active focus hours require verified hardware movement (**40 steps** or **15 squats**) plus a cognitive friction typing gate.
- **Automatic Payment Auto-Yield:** Automatically yields Accessibility interference when a detected UPI or banking app is in the foreground so payments complete smoothly—with zero manual 1-tap bypass buttons.

### 3. 🌙 Smart Sleep Detection & Deep Physical Activity Studio
- **Multi-Segment Overnight Sleep Tracking:** Reconstructs true sleep duration across brief middle-of-the-night awakenings and short phone checks directly inside the **Daily Time Notebook**.
- **Physical Activity, Move Minutes & Calisthenics:** Hardware step tracking, Health Connect support, optional opt-in on-device GPS walk distance calibration, Move Minutes hourly bar charts, session breakdowns, and calisthenics routines.

### 4. 📊 Instant Usage Stats, Browser Reconciliation & Uninstalled App Retention
- **Midnight & Timezone-Safe Usage Engine:** Warm-cached usage aggregation with strict midnight rollover and DST/timezone invalidation so yesterday's metrics never bleed into a new day.
- **Uninstalled App Retention:** Preserves daily screen time, app names, and category badges even when a distracting app is uninstalled mid-day.
- **Reconciled Browser Access:** Keeps 24/7 Study Websites open while enforcing Focus Hours and shared non-study website limits.

### 5. 📚 JEE Practice Suite & Local Backup/Restore
- **JEE Practice Suite (`PracticeSessionActivity`):** Bundled offline Q-Bank PWA with local progress storage and local snapshot backup/restore, plus strict HTTPS-allowlisted loading of `cdn.quizrr.in` diagrams and `cdn.jsdelivr.net` MathJax equations.
- **User-Controlled Local Backup & Export:** Manual local database/preference backups and JSON/CSV exports while Android Cloud Auto Backup is disabled by default.

---

## 🔒 Privacy & Permission Summary

| Permission | Scope in Focus Elite | Purpose |
| :--- | :--- | :--- |
| `INTERNET`, `ACCESS_NETWORK_STATE` | 🔒 **Practice Mode WebView Only** | Hard-locked over HTTPS to `cdn.quizrr.in` & `cdn.jsdelivr.net`; cleartext HTTP disabled app-wide; zero telemetry. |
| `ACCESS_FINE_LOCATION`, `ACCESS_COARSE_LOCATION`, `ACCESS_BACKGROUND_LOCATION` | 📍 **Optional Opt-In, On-Device Only** | Calibrates outdoor walk distance (`GpsWalkTracker`) only if explicitly granted by the user; never leaves device. |
| `PACKAGE_USAGE_STATS` | ✅ Local Only | Calculates daily screen time, uninstalled app retention, and 30-minute app caps on-device. |
| `BIND_ACCESSIBILITY_SERVICE` | ✅ Local Only | Detects blocked apps or distracting browser URLs to show the local Focus Shield. |
| `BIND_DEVICE_ADMIN` | ✅ Local Only | Optional protection against impulsive uninstallation during active focus sessions. |
| `ACTIVITY_RECOGNITION` & Health Connect | ✅ Local Only | Counts hardware steps, Move Minutes, squats, and workout telemetry on-device. |
| `POST_NOTIFICATIONS` | ✅ Local Only | Powers Smart Daily Notifications, task reminders, and Shield status alerts. |

Full permission breakdown and security boundaries are documented in [**SECURITY.md**](./SECURITY.md).

---

## 📲 Installation, Play Protect & In-Place Updates

1. Download the latest debug APK from [GitHub Actions](https://github.com/thinkertomar/Focus-Elite/actions) or [GitHub Releases](https://github.com/thinkertomar/Focus-Elite/releases).
2. **Sideloaded APK & Android 13+ Restricted Settings:** Tap **"More details" → "Install anyway"** if Play Protect warns on sideloaded Accessibility/Device Admin APKs. On Android 13+, open **Settings → Apps → Focus Elite → `⋮` → "Allow restricted settings"** before enabling the Accessibility Shield.
3. Installing a newer APK updates in-place while preserving your local database via explicit non-destructive Room migrations (v1 → v7).

---

## 🛠️ Building from Source & Testing

```bash
git clone https://github.com/thinkertomar/Focus-Elite.git
cd Focus-Elite
./gradlew testDebugUnitTest assembleDebug
```

See [**CONTRIBUTING.md**](./CONTRIBUTING.md), [**SECURITY.md**](./SECURITY.md), and [**LICENSE**](./LICENSE).
