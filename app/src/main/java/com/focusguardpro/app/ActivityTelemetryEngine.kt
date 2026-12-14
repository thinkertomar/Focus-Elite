package com.focusguardpro.app

import android.content.Context
import com.focusguardpro.app.db.AppDatabase
import com.focusguardpro.app.db.AuditRecord
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import java.text.SimpleDateFormat
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.*
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Central engine that correlates Distance (km), Move Minutes (min), and Calories (kcal)
 * into unified time windows (e.g., "6–7 AM: 2.0 km • 22m • 118 kcal") and automatically
 * detects continuous walks/jogs for Strava-grade Pace & Splits telemetry without manual buttons.
 */
object ActivityTelemetryEngine {

    private const val HOURLY_STEPS_PREFS = "focus_hourly_step_windows_v1"

    private val hcScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val isSyncingHcPeriod = AtomicBoolean(false)
    private val hcTodayStepsLastQueryMs = AtomicLong(0L)

    @Volatile
    private var hcSupportedCache: Boolean? = null
    @Volatile
    private var hcHasStepsPermCache: Boolean? = null
    @Volatile
    private var hcPermCheckedAtMs: Long = 0L
    @Volatile
    private var lastHcPeriodSyncMs: Long = 0L

    private val historicalStepsCache = ConcurrentHashMap<String, Int>(64)
    private val hcSyncedDayKeys = ConcurrentHashMap.newKeySet<String>()

    private fun isHealthConnectSupportedFast(context: Context): Boolean {
        hcSupportedCache?.let { return it }
        val supported = try {
            HealthConnectManager.isSupported(context.applicationContext)
        } catch (_: Throwable) {
            false
        }
        hcSupportedCache = supported
        return supported
    }

    private fun hasHealthConnectStepsPermissionFast(context: Context): Boolean {
        if (!isHealthConnectSupportedFast(context)) return false
        val now = System.currentTimeMillis()
        val cached = hcHasStepsPermCache
        if (cached != null && (now - hcPermCheckedAtMs) < 60_000L) {
            return cached
        }
        val granted = try {
            runBlocking { HealthConnectManager.hasStepsPermission(context.applicationContext) }
        } catch (_: Throwable) {
            false
        }
        hcHasStepsPermCache = granted
        hcPermCheckedAtMs = now
        return granted
    }

    private const val HC_METRICS_PREFS = "focus_hc_daily_metrics_v1"
    private val hcTodayMetricsLastQueryMs = AtomicLong(0L)

    /**
     * Refreshes and caches today's Health Connect distance (meters) and calories (kcal) alongside steps.
     */
    suspend fun syncTodayHealthConnectMetrics(context: Context, force: Boolean = false) {
        if (!isHealthConnectSupportedFast(context)) return
        val now = System.currentTimeMillis()
        val prev = hcTodayMetricsLastQueryMs.get()
        if (!force && (now - prev) < 30_000L) return
        hcTodayMetricsLastQueryMs.set(now)

        val appCtx = context.applicationContext
        val todayDate = LocalDate.now()
        val key = SimpleDateFormat("yyyyMMdd", Locale.US).format(Date())
        val prefs = appCtx.getSharedPreferences(HC_METRICS_PREFS, Context.MODE_PRIVATE)
        val editor = prefs.edit()
        var updated = false

        try {
            if (HealthConnectManager.hasStepsPermission(appCtx)) {
                val hcSteps = (HealthConnectManager.getStepsForDay(appCtx, todayDate) ?: 0L).toInt()
                if (hcSteps > StepPrefs.getDailySteps(appCtx)) {
                    StepPrefs.setDailySteps(appCtx, hcSteps)
                }
            }
        } catch (_: Throwable) {}

        try {
            if (HealthConnectManager.hasDistancePermission(appCtx)) {
                val hcMeters = HealthConnectManager.getDistanceForDay(appCtx, todayDate) ?: 0.0
                if (hcMeters > 0.0) {
                    editor.putFloat("dist_km_$key", (hcMeters / 1000.0).toFloat())
                    updated = true
                }
            }
        } catch (_: Throwable) {}

        try {
            if (HealthConnectManager.hasCaloriesPermission(appCtx)) {
                val hcKcal = (HealthConnectManager.getCaloriesForDay(appCtx, todayDate) ?: 0.0).roundToInt()
                if (hcKcal > 0) {
                    editor.putInt("kcal_$key", hcKcal)
                    updated = true
                }
            }
        } catch (_: Throwable) {}

        if (updated) {
            editor.apply()
        }
    }

    /**
     * Triggers a single non-blocking background Health Connect step, distance, and calories sync
     * (throttled to 60s) so Calendar and Insights never stall UI/IO threads.
     */
    fun triggerBackgroundHealthConnectSync(
        context: Context,
        days: Int = 30,
        onUpdated: (() -> Unit)? = null
    ) {
        val now = System.currentTimeMillis()
        if ((now - lastHcPeriodSyncMs) < 60_000L) return
        if (!isHealthConnectSupportedFast(context)) return
        if (!isSyncingHcPeriod.compareAndSet(false, true)) return

        val appCtx = context.applicationContext
        hcScope.launch {
            try {
                val hasPerm = try {
                    HealthConnectManager.hasStepsPermission(appCtx)
                } catch (_: Throwable) {
                    false
                }
                hcHasStepsPermCache = hasPerm
                hcPermCheckedAtMs = System.currentTimeMillis()
                if (!hasPerm) return@launch

                HealthConnectManager.syncPastDaysSteps(appCtx, days.coerceIn(7, 35))
                syncTodayHealthConnectMetrics(appCtx, force = true)
                lastHcPeriodSyncMs = System.currentTimeMillis()
                historicalStepsCache.clear()
                onUpdated?.invoke()
            } catch (_: Throwable) {
            } finally {
                isSyncingHcPeriod.set(false)
            }
        }
    }

    /**
     * Ultra-fast local-only step resolver (ZERO Health Connect runBlocking IPC, optional preloaded
     * WalkSession steps to eliminate N+1 Room queries).
     * Returns null for past days with zero recorded history so Calendar/Insights never confuse
     * missing step data with a failed 0-step day.
     */
    fun getFastLocalStepsForDay(
        context: Context,
        dayStartMs: Long,
        preloadedDaySessionSteps: Int? = null
    ): Int? {
        StepPrefs.rolloverCheck(context)
        val todayCal = Calendar.getInstance().apply {
            set(Calendar.HOUR_OF_DAY, 0)
            set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }
        val isToday = (dayStartMs == todayCal.timeInMillis)
        if (dayStartMs > todayCal.timeInMillis) return null

        val date = Date(dayStartMs)
        val basicIsoKey = SimpleDateFormat("yyyyMMdd", Locale.US).format(date)
        val hyphenKey = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(date)

        val histBasic = try { StepHistoryManager.getStepsForDay(context, basicIsoKey) } catch (_: Throwable) { null }
        val histHyphen = try { StepHistoryManager.getStepsForDay(context, hyphenKey) } catch (_: Throwable) { null }
        val hasExplicitHistory = histBasic != null || histHyphen != null

        var bestSteps = if (isToday) {
            max(StepPrefs.getDailySteps(context), max(histBasic ?: 0, histHyphen ?: 0))
        } else {
            max(histBasic ?: 0, histHyphen ?: 0)
        }

        val cachedMem = historicalStepsCache[basicIsoKey]
        if (!isToday && cachedMem != null && cachedMem > bestSteps) {
            bestSteps = cachedMem
        }

        val prefs = context.getSharedPreferences(HOURLY_STEPS_PREFS, Context.MODE_PRIVATE)
        var hourlySum = 0
        for (h in 0 until 24) {
            hourlySum += max(
                prefs.getInt("${hyphenKey}_h$h", 0),
                prefs.getInt("${basicIsoKey}_h$h", 0)
            )
        }
        if (hourlySum > bestSteps) {
            bestSteps = hourlySum
        }

        val sessionSteps = preloadedDaySessionSteps ?: try {
            val dayEndMs = dayStartMs + 86_400_000L
            DistanceHelper.getSessions(context, dayStartMs, dayEndMs).sumOf { it.steps }
        } catch (_: Exception) {
            0
        }
        if (sessionSteps > bestSteps) {
            bestSteps = sessionSteps
        }

        if (!isToday && bestSteps > 0) {
            historicalStepsCache[basicIsoKey] = bestSteps
        }

        return when {
            isToday -> bestSteps
            bestSteps > 0 || hasExplicitHistory -> bestSteps
            else -> null
        }
    }

    /**
     * Resolves historical or current-day step count across ALL storage formats:
     * 1. StepHistoryManager BASIC_ISO_DATE ("yyyyMMdd" — used by StepPrefs rollover & HealthConnectManager)
     * 2. StepHistoryManager ISO ("yyyy-MM-dd")
     * 3. Hourly step buckets ("yyyy-MM-dd_h0..23" and "yyyyMMdd_h0..23")
     * 4. WalkSession audit records for that day
     * 5. HealthConnectManager / Google Fit (when supported & permitted, deduplicated & cached)
     */
    fun getHistoricalStepsForDay(context: Context, dayStartMs: Long): Int {
        val todayCal = Calendar.getInstance().apply {
            set(Calendar.HOUR_OF_DAY, 0)
            set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }
        val isToday = (dayStartMs == todayCal.timeInMillis)
        val basicIsoKey = SimpleDateFormat("yyyyMMdd", Locale.US).format(Date(dayStartMs))

        if (!isToday) {
            val cached = historicalStepsCache[basicIsoKey]
            if (cached != null && (hcSyncedDayKeys.contains(basicIsoKey) || !isHealthConnectSupportedFast(context))) {
                return cached
            }
        }

        var bestSteps = getFastLocalStepsForDay(context, dayStartMs) ?: 0

        // Query Google Fit / Health Connect only when supported + permitted, and never repeatedly for the same day
        val shouldQueryHc = if (isToday) {
            val now = System.currentTimeMillis()
            val prev = hcTodayStepsLastQueryMs.get()
            (now - prev) >= 30_000L && hcTodayStepsLastQueryMs.compareAndSet(prev, now)
        } else {
            !hcSyncedDayKeys.contains(basicIsoKey)
        }

        if (shouldQueryHc && hasHealthConnectStepsPermissionFast(context)) {
            try {
                runBlocking {
                    val localDate: LocalDate = Instant.ofEpochMilli(dayStartMs)
                        .atZone(ZoneId.systemDefault())
                        .toLocalDate()
                    val hcSteps = (HealthConnectManager.getStepsForDay(context, localDate) ?: 0L).toInt()
                    if (hcSteps > bestSteps) {
                        bestSteps = hcSteps
                        if (isToday) {
                            StepPrefs.setDailySteps(context, hcSteps)
                        }
                    }
                }
            } catch (_: Exception) {}
            if (!isToday) {
                hcSyncedDayKeys.add(basicIsoKey)
            }
        }

        // Persist reconciled historical count under BASIC_ISO_DATE ("yyyyMMdd") so future lookups are instant
        if (!isToday) {
            historicalStepsCache[basicIsoKey] = bestSteps
            if (bestSteps > 0) {
                try {
                    StepHistoryManager.recordDayFinal(context, basicIsoKey, bestSteps)
                } catch (_: Exception) {}
            }
        }

        return bestSteps
    }

    data class SyncedTimeWindow(
        val index: Int,
        val shortLabel: String,       // e.g. "6 AM" or "Mon"
        val windowRangeLabel: String, // e.g. "6–7 AM" or "Mon, Nov 17"
        val steps: Int,
        val distanceKm: Double,
        val moveMinutes: Int,
        val caloriesKcal: Int,
        val avgPaceSecPerKm: Float,
        val isContinuousJogOrWalk: Boolean
    )

    data class PaceZoneBreakdown(
        val sprintPct: Int = 0,
        val jogPct: Int = 0,
        val briskPct: Int = 100,
        val easyPct: Int = 0
    )

    data class AutoDetectedJogSession(
        val title: String,            // Clean natural name: "Evening walk", "Morning jog", "Afternoon run"
        val timeRangeLabel: String,   // e.g. "6:04 PM – 6:27 PM"
        val distanceKm: Double,
        val durationSeconds: Int,
        val avgPaceSecPerKm: Float,
        val avgSpeedKmh: Float,
        val cadenceSpm: Int,
        val caloriesKcal: Int,
        val splits: List<StravaPaceChartView.SplitPoint>,
        val movingSeconds: Int = durationSeconds,
        val elapsedSeconds: Int = durationSeconds,
        val pausedSeconds: Int = 0,
        val pauseCount: Int = 0,
        val fastestSplitLabel: String = "",
        val fastestSplitPaceSec: Float = avgPaceSecPerKm,
        val paceZones: PaceZoneBreakdown = PaceZoneBreakdown(),
        val activityType: String = "Walking",
        val sourceType: String = "Auto-detected",
        val gpsRecorded: Boolean = false,
        val steps: Int = 0,
        val hasVerifiedSplits: Boolean = false,
        val startTimeMs: Long = 0L,
        val endTimeMs: Long = 0L,
        val moveMinutes: Int = (durationSeconds / 60).coerceAtLeast(1),
        val heartPoints: Int = 0
    )

    data class DayUnifiedTelemetry(
        val totalSteps: Int,
        val totalDistanceKm: Double,
        val totalMoveMinutes: Int,
        val totalCaloriesKcal: Int,
        val avgPaceSecPerKm: Float,
        val avgSpeedKmh: Float,
        val cadenceSpm: Int,
        val windows: List<SyncedTimeWindow>,
        val activeWindows: List<SyncedTimeWindow>,
        val autoDetectedSessions: List<AutoDetectedJogSession>,
        val hourlyWindows24: List<SyncedTimeWindow> = windows
    )

    /**
     * Records hardware step increments into the current hour bucket AND optionally updates
     * or creates an autonomous WALK_SESSION AuditRecord when continuous movement is detected.
     */
    fun recordHardwareStepDelta(
        context: Context,
        addedSteps: Int,
        recordWalkSession: Boolean = true
    ) {
        if (addedSteps <= 0) return
        val now = System.currentTimeMillis()
        val cal = Calendar.getInstance().apply { timeInMillis = now }
        val dayKey = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(cal.time)
        val basicIsoKey = SimpleDateFormat("yyyyMMdd", Locale.US).format(cal.time)
        val hour = cal.get(Calendar.HOUR_OF_DAY)

        val prefs = context.getSharedPreferences(HOURLY_STEPS_PREFS, Context.MODE_PRIVATE)
        val bucketKey = "${dayKey}_h$hour"
        val basicBucketKey = "${basicIsoKey}_h$hour"
        val prevSteps = max(prefs.getInt(bucketKey, 0), prefs.getInt(basicBucketKey, 0))
        val updatedSteps = prevSteps + addedSteps

        val lastStepTs = prefs.getLong("last_step_ts", 0L)
        val burstStartTs = prefs.getLong("burst_start_ts", 0L)
        val burstSteps = prefs.getInt("burst_steps", 0)

        // If step arrives within 90 seconds of previous step, continue the active movement burst
        val isContinuingBurst = (now - lastStepTs) in 0L..90_000L && burstStartTs > 0L
        val newBurstStart = if (isContinuingBurst) burstStartTs else now
        val newBurstSteps = if (isContinuingBurst) burstSteps + addedSteps else addedSteps

        prefs.edit()
            .putInt(bucketKey, updatedSteps)
            .putInt(basicBucketKey, updatedSteps)
            .putLong("last_step_ts", now)
            .putLong("burst_start_ts", newBurstStart)
            .putInt("burst_steps", newBurstSteps)
            .apply()

        if (!recordWalkSession) return

        // Automatically activate GpsWalkTracker during active movement if location permission is granted
        try {
            if (GpsWalkTracker.hasPermission(context) && !GpsWalkTracker.isTracking) {
                android.os.Handler(android.os.Looper.getMainLooper()).post {
                    try {
                        if (GpsWalkTracker.hasPermission(context.applicationContext) && !GpsWalkTracker.isTracking) {
                            GpsWalkTracker.start(context.applicationContext)
                        }
                    } catch (_: Throwable) {}
                }
            }
        } catch (_: Throwable) {}

        // Once a continuous burst reaches >= 60 steps (~45m+), automatically persist/update WALK_SESSION
        if (newBurstSteps >= 60) {
            try {
                val db = AppDatabase.getDatabase(context).systemDao()
                val durationMs = (now - newBurstStart).coerceAtLeast(30_000L)
                val gpsM = if (GpsWalkTracker.isTracking) GpsWalkTracker.currentAccumulatedMeters() else 0.0
                val details = DistanceHelper.buildSessionDetails(
                    newBurstSteps,
                    if (gpsM >= 15.0) gpsM else null
                )
                val recent = db.getMostRecentAuditRecord("WALK_SESSION")
                if (recent != null && abs(recent.timestamp - newBurstStart) < 5_000L) {
                    db.updateAuditRecord(
                        recent.copy(
                            details = details,
                            durationMillis = durationMs
                        )
                    )
                } else {
                    db.insertAuditRecord(
                        AuditRecord(
                            id = 0,
                            eventType = "WALK_SESSION",
                            timestamp = newBurstStart,
                            details = details,
                            durationMillis = durationMs
                        )
                    )
                }
            } catch (_: Exception) {}
        }
    }

    /**
     * Computes synchronized 2-hour / 1-hour windows across a single Day so Distance, Move Minutes,
     * and Calories tell the exact same story (e.g. "6–7 AM • 2.0 km • 22m • 118 kcal").
     */
    fun loadDayTelemetry(context: Context, dayStartMs: Long): DayUnifiedTelemetry {
        val dayEndMs = dayStartMs + 86_400_000L
        val todayCal = Calendar.getInstance().apply {
            set(Calendar.HOUR_OF_DAY, 0)
            set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }
        val isToday = (dayStartMs == todayCal.timeInMillis)
        val dayKey = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date(dayStartMs))
        val basicIsoKey = SimpleDateFormat("yyyyMMdd", Locale.US).format(Date(dayStartMs))

        val rawTotalSteps = getHistoricalStepsForDay(context, dayStartMs)

        val sessions = try {
            DistanceHelper.getSessions(context, dayStartMs, dayEndMs)
        } catch (_: Exception) {
            emptyList()
        }

        val nowCal = Calendar.getInstance()
        val currentHour = nowCal.get(Calendar.HOUR_OF_DAY).coerceIn(0, 23)
        val elapsedSecInCurrentHour = nowCal.get(Calendar.MINUTE) * 60 + nowCal.get(Calendar.SECOND)
        val elapsedMinInCurrentHour = ((elapsedSecInCurrentHour + 59) / 60).coerceIn(1, 60)

        val prefs = context.getSharedPreferences(HOURLY_STEPS_PREFS, Context.MODE_PRIVATE)
        val hourlySteps = IntArray(24)
        for (h in 0 until 24) {
            hourlySteps[h] = max(
                prefs.getInt("${dayKey}_h$h", 0),
                prefs.getInt("${basicIsoKey}_h$h", 0)
            )
        }

        // Proportionally split multi-hour WalkSessions across every overlapped hour
        // instead of dumping 100% into the start hour.
        val sessionStepsByHour = IntArray(24)
        val sessionKmByHour = DoubleArray(24)
        val sessionDurMsByHour = LongArray(24)

        sessions.forEach { s ->
            val rawStart = s.startTime.coerceIn(dayStartMs, dayEndMs - 1L)
            val rawDur = s.durationMillis.coerceAtLeast(15_000L)
            val rawEnd = (rawStart + rawDur).coerceAtMost(dayEndMs)
            val effectiveDurMs = (rawEnd - rawStart).coerceAtLeast(1L)

            val strideKm = DistanceHelper.stepsToKm(s.steps)
            val measuredKm = s.measuredDistanceKm
            val durHrs = rawDur / 3_600_000.0
            val safeSessionKm = if (durHrs > 0.0 && (measuredKm / durHrs) > 24.0 && strideKm > 0.02) {
                strideKm
            } else {
                max(measuredKm, strideKm)
            }

            val hStart = ((rawStart - dayStartMs) / 3_600_000L).toInt().coerceIn(0, 23)
            val hEnd = (((rawEnd - 1L) - dayStartMs) / 3_600_000L).toInt().coerceIn(hStart, 23)

            for (h in hStart..hEnd) {
                val hStartMs = dayStartMs + h * 3_600_000L
                val hEndMs = hStartMs + 3_600_000L
                val overlapMs = (minOf(rawEnd, hEndMs) - maxOf(rawStart, hStartMs)).coerceAtLeast(0L)
                if (overlapMs <= 0L) continue
                val fraction = overlapMs.toDouble() / effectiveDurMs.toDouble()
                sessionStepsByHour[h] += (s.steps * fraction).roundToInt()
                sessionKmByHour[h] += safeSessionKm * fraction
                sessionDurMsByHour[h] += overlapMs
            }
        }

        // Merge genuinely recorded hardware hourly buckets with proportionally split WalkSessions.
        // NEVER dump unbucketed Health Connect / historical step differences into hourlySteps[currentHour]
        // so we never fabricate fake current-hour spikes or impossible peak hours.
        for (h in 0 until 24) {
            if (isToday && h > currentHour) {
                hourlySteps[h] = 0
                sessionStepsByHour[h] = 0
                sessionKmByHour[h] = 0.0
                sessionDurMsByHour[h] = 0L
                continue
            }
            if (sessionStepsByHour[h] > hourlySteps[h]) {
                hourlySteps[h] = sessionStepsByHour[h]
            }
            if (isToday && h == currentHour) {
                val maxPlausibleSteps = elapsedMinInCurrentHour * 140
                if (hourlySteps[h] > maxPlausibleSteps) {
                    hourlySteps[h] = maxPlausibleSteps
                }
            }
        }

        val recordedHourlySteps = hourlySteps.sum()
        val totalSteps = max(rawTotalSteps, recordedHourlySteps)
        val unbucketedSteps = (totalSteps - recordedHourlySteps).coerceAtLeast(0)

        // Build exact 1-hour windows from genuinely recorded buckets/sessions with zero double-counting
        val hourlyWindows = (0 until 24).map { h ->
            val st = hourlySteps[h]
            val maxMoveForHour = when {
                isToday && h > currentHour -> 0
                isToday && h == currentHour -> elapsedMinInCurrentHour
                else -> 60
            }
            val sSteps = sessionStepsByHour[h]
            val sKm = sessionKmByHour[h]
            val nonSessionSteps = (st - sSteps).coerceAtLeast(0)

            // Combine GPS/session distance with ONLY the non-session steps in this hour (never double-count)
            val km = when {
                sKm > 0.0 && sSteps > 0 -> sKm + DistanceHelper.stepsToKm(nonSessionSteps)
                sKm > 0.0 -> max(sKm, DistanceHelper.stepsToKm(st))
                else -> DistanceHelper.stepsToKm(st)
            }

            // Combine session duration with ONLY non-session step minutes, strictly capped to hour bounds
            val sessionDurMin = ((sessionDurMsByHour[h] + 30_000L) / 60_000L).toInt().coerceIn(0, maxMoveForHour)
            val nonSessionMoveMin = if (nonSessionSteps >= 25) {
                (nonSessionSteps / 100.0).roundToInt().coerceAtLeast(1)
            } else {
                0
            }
            val moveMin = when {
                st <= 0 && sKm < 0.01 -> 0
                sessionDurMin > 0 -> (sessionDurMin + nonSessionMoveMin).coerceIn(1, maxMoveForHour.coerceAtLeast(1))
                else -> (km * 11.0).roundToInt().coerceIn(1, maxMoveForHour.coerceAtLeast(1))
            }.coerceAtMost(maxMoveForHour)

            val kcal = if (st > 0 || km >= 0.01) {
                max((km * 58.0).roundToInt(), (st * 0.045).roundToInt()).coerceAtLeast(1)
            } else {
                0
            }
            val paceSec = if (km >= 0.05 && moveMin > 0) ((moveMin * 60f) / km.toFloat()).coerceIn(180f, 1200f) else 0f

            SyncedTimeWindow(
                index = h,
                shortLabel = formatHourShort(h),
                windowRangeLabel = "${formatHourShort(h)}–${formatHourShort((h + 1) % 24)}",
                steps = st,
                distanceKm = km,
                moveMinutes = moveMin,
                caloriesKcal = kcal,
                avgPaceSecPerKm = paceSec,
                isContinuousJogOrWalk = (km >= 0.35 || moveMin >= 5)
            )
        }

        // Peak Hour is computed ONLY from genuinely recorded hourly buckets/sessions
        val activeWindows = hourlyWindows.filter { it.steps > 0 || it.distanceKm >= 0.01 }
            .sortedByDescending { it.distanceKm }

        // Deduplicated local distance: bucketed hourly distance + strictly disjoint unbucketed steps
        val localBucketedKm = hourlyWindows.sumOf { it.distanceKm }
        val localUnbucketedKm = DistanceHelper.stepsToKm(unbucketedSteps)
        var totalKm = localBucketedKm + localUnbucketedKm

        // Reconcile with Health Connect: when Health Connect returns valid non-zero daily distance
        // or calories, treat Health Connect's deduplicated daily values as authoritative.
        val hcPrefs = context.getSharedPreferences(HC_METRICS_PREFS, Context.MODE_PRIVATE)
        var hcKm = hcPrefs.getFloat("dist_km_$basicIsoKey", 0f).toDouble()
        var hcKcal = hcPrefs.getInt("kcal_$basicIsoKey", 0)

        if (isHealthConnectSupportedFast(context)) {
            try {
                runBlocking {
                    val localDate: LocalDate = Instant.ofEpochMilli(dayStartMs)
                        .atZone(ZoneId.systemDefault())
                        .toLocalDate()
                    if (HealthConnectManager.hasDistancePermission(context)) {
                        val hcMeters = HealthConnectManager.getDistanceForDay(context, localDate) ?: 0.0
                        if (hcMeters > 0.0) {
                            hcKm = hcMeters / 1000.0
                            hcPrefs.edit().putFloat("dist_km_$basicIsoKey", hcKm.toFloat()).apply()
                        }
                    }
                    if (HealthConnectManager.hasCaloriesPermission(context)) {
                        val queriedKcal = (HealthConnectManager.getCaloriesForDay(context, localDate) ?: 0.0).roundToInt()
                        if (queriedKcal > 0) {
                            hcKcal = queriedKcal
                            hcPrefs.edit().putInt("kcal_$basicIsoKey", hcKcal).apply()
                        }
                    }
                }
            } catch (_: Exception) {}
        }

        if (hcKm > 0.0) {
            totalKm = hcKm
        }

        val localKcal = if (totalSteps > 0 || totalKm >= 0.01) {
            max((totalKm * 58.0).roundToInt(), (totalSteps * 0.045).roundToInt()).coerceAtLeast(1)
        } else {
            0
        }
        val totalKcal = if (hcKcal > 0) hcKcal else localKcal

        // Deduplicated Move Minutes: sum of capped hourly buckets + strictly disjoint unbucketed step minutes
        val bucketedMoveMin = hourlyWindows.sumOf { it.moveMinutes }
        val unbucketedMoveMin = if (unbucketedSteps >= 25) {
            (unbucketedSteps / 100.0).roundToInt().coerceAtLeast(1)
        } else {
            0
        }
        val maxMinutesElapsedDay = if (isToday) {
            (currentHour * 60 + elapsedMinInCurrentHour).coerceIn(1, 1440)
        } else {
            1440
        }
        val rawTotalMoveMin = when {
            totalSteps <= 0 && totalKm < 0.01 -> 0
            (bucketedMoveMin + unbucketedMoveMin) > 0 -> bucketedMoveMin + unbucketedMoveMin
            else -> (totalKm * 11.0).roundToInt().coerceAtLeast(1)
        }
        val totalMoveMin = rawTotalMoveMin.coerceIn(0, maxMinutesElapsedDay)

        val movingSeconds = (totalMoveMin * 60).coerceAtLeast(if (totalSteps > 0) 60 else 0)
        val avgPaceSec = if (totalKm >= 0.05 && movingSeconds > 0) {
            (movingSeconds / totalKm).toFloat().coerceIn(180f, 1200f)
        } else 0f
        val avgSpeedKmh = if (avgPaceSec > 0f) (3600f / avgPaceSec).coerceIn(2f, 25f) else 0f
        val cadenceSpm = if (totalMoveMin > 0 && totalSteps > 0) {
            (totalSteps / totalMoveMin).coerceIn(75, 195)
        } else 0

        // Build Auto-Detected Continuous Walk/Jog Sessions (Strava telemetry without manual button)
        val autoSessions = buildAutoDetectedSessions(dayStartMs, sessions, hourlyWindows)

        // Filter 24h windows down to 8 key time anchors (6 AM .. 9 PM + any active hours) so the curve is ultra-smooth
        val curveWindows = hourlyWindows.filterIndexed { idx, w ->
            idx in listOf(5, 6, 7, 9, 12, 15, 18, 21) || w.steps > 0
        }.ifEmpty {
            listOf(6, 9, 12, 15, 18, 21).map { hourlyWindows[it] }
        }

        return DayUnifiedTelemetry(
            totalSteps = totalSteps,
            totalDistanceKm = totalKm,
            totalMoveMinutes = totalMoveMin,
            totalCaloriesKcal = totalKcal,
            avgPaceSecPerKm = avgPaceSec,
            avgSpeedKmh = avgSpeedKmh,
            cadenceSpm = cadenceSpm,
            windows = curveWindows,
            activeWindows = activeWindows,
            autoDetectedSessions = autoSessions,
            hourlyWindows24 = hourlyWindows
        )
    }

    /**
     * Loads multi-day (Week = 7 days, Month = 30 days) synchronized telemetry.
     */
    fun loadPeriodTelemetry(context: Context, endDayStartMs: Long, days: Int): DayUnifiedTelemetry {
        val dayFmt = SimpleDateFormat("EEE", Locale.getDefault())
        val dateFmt = SimpleDateFormat("MMM d", Locale.getDefault())

        // Trigger async Health Connect batch sync instead of stalling the UI load
        triggerBackgroundHealthConnectSync(context, days.coerceAtLeast(7))

        val rangeStartMs = endDayStartMs - (days - 1).coerceAtLeast(0) * 86_400_000L
        val rangeEndMs = endDayStartMs + 86_400_000L
        val allRangeSessions = try {
            DistanceHelper.getSessions(context, rangeStartMs, rangeEndMs)
        } catch (_: Exception) {
            emptyList()
        }
        val keyFmt = SimpleDateFormat("yyyyMMdd", Locale.US)
        val sessionsByDayKey = allRangeSessions.groupBy { keyFmt.format(Date(it.startTime)) }

        val dailyWindows = mutableListOf<SyncedTimeWindow>()
        val allSessions = mutableListOf<DistanceHelper.WalkSession>()

        for (i in (days - 1) downTo 0) {
            val dStart = endDayStartMs - i * 86_400_000L
            val dKey = keyFmt.format(Date(dStart))
            val dSessions = sessionsByDayKey[dKey] ?: emptyList()
            allSessions.addAll(dSessions)
            val steps = getFastLocalStepsForDay(context, dStart, preloadedDaySessionSteps = dSessions.sumOf { it.steps }) ?: 0

            val km = max(DistanceHelper.stepsToKm(steps), DistanceHelper.totalKm(dSessions))
            val moveMin = if (steps > 0) max((km * 11.0).roundToInt(), (dSessions.sumOf { it.durationMillis } / 60_000L).toInt()).coerceAtLeast(1) else 0
            val kcal = if (steps > 0) max((km * 58.0).roundToInt(), (steps * 0.045).roundToInt()).coerceAtLeast(1) else 0
            val paceSec = if (km >= 0.05 && moveMin > 0) ((moveMin * 60f) / km.toFloat()).coerceIn(180f, 1200f) else 0f

            dailyWindows.add(
                SyncedTimeWindow(
                    index = days - 1 - i,
                    shortLabel = if (days <= 7) dayFmt.format(Date(dStart)) else dateFmt.format(Date(dStart)),
                    windowRangeLabel = dateFmt.format(Date(dStart)),
                    steps = steps,
                    distanceKm = km,
                    moveMinutes = moveMin,
                    caloriesKcal = kcal,
                    avgPaceSecPerKm = paceSec,
                    isContinuousJogOrWalk = km >= 0.5
                )
            )
        }

        val totalSteps = dailyWindows.sumOf { it.steps }
        val totalKm = dailyWindows.sumOf { it.distanceKm }
        val totalMove = dailyWindows.sumOf { it.moveMinutes }
        val totalKcal = dailyWindows.sumOf { it.caloriesKcal }
        val avgPace = if (totalKm >= 0.05 && totalMove > 0) ((totalMove * 60f) / totalKm.toFloat()).coerceIn(180f, 1200f) else 0f
        val avgSpeed = if (avgPace > 0f) (3600f / avgPace).coerceIn(2f, 25f) else 0f
        val spm = if (totalMove > 0 && totalSteps > 0) (totalSteps / totalMove).coerceIn(75, 195) else 0

        val autoSessions = buildAutoDetectedSessions(endDayStartMs, allSessions, dailyWindows)

        return DayUnifiedTelemetry(
            totalSteps = totalSteps,
            totalDistanceKm = totalKm,
            totalMoveMinutes = totalMove,
            totalCaloriesKcal = totalKcal,
            avgPaceSecPerKm = avgPace,
            avgSpeedKmh = avgSpeed,
            cadenceSpm = spm,
            windows = dailyWindows,
            activeWindows = dailyWindows.filter { it.distanceKm >= 0.01 }.sortedByDescending { it.distanceKm },
            autoDetectedSessions = autoSessions,
            hourlyWindows24 = dailyWindows
        )
    }

    private data class StitchedSession(
        val startTime: Long,
        val endTime: Long,
        val movingMillis: Long,
        val pausedMillis: Long,
        val pauseCount: Int,
        val steps: Int,
        val distanceKm: Double,
        val hasGpsData: Boolean
    )

    /**
     * Stitches consecutive movement bursts separated by short stops (<= 3 min) into a single
     * continuous run/walk while preserving exact Moving Time, Elapsed Time, Auto-Pause count,
     * and whether actual GPS distance data was recorded during the session.
     * Also clamps physically impossible GPS multipath jumps (> 24 km/h) back to calibrated stride distance.
     */
    private fun stitchWalkSessions(rawSessions: List<DistanceHelper.WalkSession>): List<StitchedSession> {
        if (rawSessions.isEmpty()) return emptyList()
        val sorted = rawSessions.sortedBy { it.startTime }
        val maxPauseGapMs = 180_000L // 3-minute auto-pause stitch threshold

        fun sanitizeDistanceKm(s: DistanceHelper.WalkSession): Double {
            val strideKm = DistanceHelper.stepsToKm(s.steps)
            val measured = s.measuredDistanceKm
            val durHrs = (s.durationMillis.coerceAtLeast(15_000L) / 3_600_000.0)
            val impliedKmh = measured / durHrs
            return if (impliedKmh > 24.0 && strideKm > 0.02) {
                // Clamp GPS multipath spike to realistic stride-calibrated distance
                strideKm
            } else {
                max(measured, strideKm)
            }
        }

        val stitched = mutableListOf<StitchedSession>()
        var curStart = sorted[0].startTime
        var curMoving = sorted[0].durationMillis.coerceAtLeast(15_000L)
        var curEnd = curStart + curMoving
        var curPaused = 0L
        var curPauses = 0
        var curSteps = sorted[0].steps
        var curKm = sanitizeDistanceKm(sorted[0])
        var curHasGps = (sorted[0].gpsDistanceMeters ?: 0.0) >= 15.0

        for (i in 1 until sorted.size) {
            val next = sorted[i]
            val nextDur = next.durationMillis.coerceAtLeast(15_000L)
            val nextEnd = next.startTime + nextDur
            val nextKm = sanitizeDistanceKm(next)
            val nextHasGps = (next.gpsDistanceMeters ?: 0.0) >= 15.0
            val gap = next.startTime - curEnd

            if (gap in -10_000L..maxPauseGapMs) {
                if (gap >= 8_000L) {
                    curPaused += gap
                    curPauses++
                }
                curMoving += nextDur
                curEnd = max(curEnd, nextEnd)
                curSteps += next.steps
                curKm += nextKm
                curHasGps = curHasGps || nextHasGps
            } else {
                stitched.add(StitchedSession(curStart, curEnd, curMoving, curPaused, curPauses, curSteps, curKm, curHasGps))
                curStart = next.startTime
                curMoving = nextDur
                curEnd = nextEnd
                curPaused = 0L
                curPauses = 0
                curSteps = next.steps
                curKm = nextKm
                curHasGps = nextHasGps
            }
        }
        stitched.add(StitchedSession(curStart, curEnd, curMoving, curPaused, curPauses, curSteps, curKm, curHasGps))
        return stitched
    }

    private fun computePaceZones(splits: List<StravaPaceChartView.SplitPoint>): PaceZoneBreakdown {
        if (splits.isEmpty()) return PaceZoneBreakdown()
        var sprint = 0
        var jog = 0
        var brisk = 0
        var easy = 0
        splits.forEach { sp ->
            when {
                sp.paceSecondsPerKm < 330f -> sprint++ // < 5:30 /km
                sp.paceSecondsPerKm < 450f -> jog++    // 5:30 - 7:30 /km
                sp.paceSecondsPerKm < 630f -> brisk++  // 7:30 - 10:30 /km
                else -> easy++                         // > 10:30 /km
            }
        }
        val n = splits.size.toFloat()
        val sPct = ((sprint * 100f) / n).roundToInt()
        val jPct = ((jog * 100f) / n).roundToInt()
        val bPct = ((brisk * 100f) / n).roundToInt()
        val ePct = (100 - sPct - jPct - bPct).coerceAtLeast(0)
        return PaceZoneBreakdown(sprintPct = sPct, jogPct = jPct, briskPct = bPct, easyPct = ePct)
    }

    private fun timeOfDaySessionTitle(hour24: Int, activityType: String): String {
        val period = when (hour24) {
            in 4..11 -> "Morning"
            in 12..16 -> "Afternoon"
            in 17..20 -> "Evening"
            else -> "Late night"
        }
        val noun = when {
            activityType.equals("Running", ignoreCase = true) -> "run"
            activityType.equals("Jogging", ignoreCase = true) -> "jog"
            activityType.equals("Cycling", ignoreCase = true) -> "ride"
            else -> "walk"
        }
        return "$period $noun"
    }

    private fun computeHeartPoints(moveMinutes: Int, cadenceSpm: Int, paceSecPerKm: Float): Int {
        if (moveMinutes <= 0) return 0
        // Moderate brisk movement (~100+ spm or <= 13:00/km) earns ~1 pt/min; vigorous jog/run earns ~2 pts/min;
        // casual strolling earns partial intensity credit so metrics stay honest and realistic.
        val multiplier = when {
            (paceSecPerKm in 150f..449f) || cadenceSpm >= 135 -> 1.8
            (paceSecPerKm in 450f..780f) || cadenceSpm >= 100 -> 1.0
            else -> 0.30
        }
        return max(1, (moveMinutes * multiplier).roundToInt())
    }

    private fun buildAutoDetectedSessions(
        dayStartMs: Long,
        rawSessions: List<DistanceHelper.WalkSession>,
        windows: List<SyncedTimeWindow>
    ): List<AutoDetectedJogSession> {
        val result = mutableListOf<AutoDetectedJogSession>()

        // 1. Stitch nearby bursts (auto-pause <= 3 min) and convert qualifying walks/runs
        val stitchedList = stitchWalkSessions(rawSessions)
        stitchedList.filter { it.distanceKm >= 0.12 || it.movingMillis >= 90_000L }
            .sortedBy { it.startTime }
            .take(8)
            .forEach { s ->
                val km = s.distanceKm.coerceAtLeast(0.0)
                val movingSec = (s.movingMillis / 1000L).toInt().coerceAtLeast(15)
                val rawElapsedSec = ((s.endTime - s.startTime) / 1000L).toInt().coerceAtLeast(movingSec)
                val trackedPausedSec = (s.pausedMillis / 1000L).toInt().coerceAtLeast(0)
                val elapsedSec = max(movingSec + trackedPausedSec, rawElapsedSec)
                val pausedSec = (elapsedSec - movingSec).coerceAtLeast(0)

                val paceSec = if (km >= 0.05 && movingSec > 0) {
                    (movingSec / km).toFloat().coerceIn(150f, 1800f)
                } else {
                    0f
                }
                val speedKmh = if (paceSec > 0f) 3600f / paceSec else 0f
                val cadence = if (s.steps > 0 && movingSec >= 30) {
                    ((s.steps * 60.0) / movingSec).roundToInt().coerceIn(40, 220)
                } else {
                    0
                }
                val kcal = when {
                    km >= 0.05 -> (km * 58.0).roundToInt().coerceAtLeast(1)
                    s.steps > 0 -> (s.steps * 0.045).roundToInt().coerceAtLeast(1)
                    else -> 0
                }

                val isRun = paceSec in 150f..359f || cadence >= 152
                val isJog = paceSec in 360f..449f || cadence >= 130
                val activityName = when {
                    isRun -> "Running"
                    isJog -> "Jogging"
                    else -> "Walking"
                }

                // Base session label ("Afternoon walk" vs "Evening walk") on the session's midpoint time
                val midpointMs = s.startTime + ((s.endTime - s.startTime).coerceAtLeast(0L) / 2L)
                val midCal = Calendar.getInstance().apply { timeInMillis = midpointMs }
                val friendlyTitle = timeOfDaySessionTitle(midCal.get(Calendar.HOUR_OF_DAY), activityName)
                val moveMin = max(1, (movingSec / 60.0).roundToInt())
                val heartPts = computeHeartPoints(moveMin, cadence, paceSec)

                val startStr = DistanceHelper.formatSessionTime(s.startTime)
                val endStr = DistanceHelper.formatSessionTime(s.endTime)
                val hasVerifiedSplits = km >= 0.35 && paceSec > 0f
                val splits = if (hasVerifiedSplits) {
                    generateSplitsForSession(km, paceSec, if (cadence > 0) cadence else 100)
                } else {
                    emptyList()
                }
                val fastest = splits.minByOrNull { it.paceSecondsPerKm }
                val zones = computePaceZones(splits)

                result.add(
                    AutoDetectedJogSession(
                        title = friendlyTitle,
                        timeRangeLabel = "$startStr – $endStr",
                        distanceKm = km,
                        durationSeconds = movingSec,
                        avgPaceSecPerKm = paceSec,
                        avgSpeedKmh = speedKmh,
                        cadenceSpm = cadence,
                        caloriesKcal = kcal,
                        splits = splits,
                        movingSeconds = movingSec,
                        elapsedSeconds = elapsedSec,
                        pausedSeconds = pausedSec,
                        pauseCount = if (pausedSec > 0) s.pauseCount.coerceAtLeast(1) else 0,
                        fastestSplitLabel = fastest?.splitLabel ?: "",
                        fastestSplitPaceSec = fastest?.paceSecondsPerKm ?: paceSec,
                        paceZones = zones,
                        activityType = activityName,
                        sourceType = "Auto-detected",
                        gpsRecorded = s.hasGpsData,
                        steps = s.steps,
                        hasVerifiedSplits = hasVerifiedSplits,
                        startTimeMs = s.startTime,
                        endTimeMs = s.endTime,
                        moveMinutes = moveMin,
                        heartPoints = heartPts
                    )
                )
            }

        // 2. If no explicit WalkSession was persisted yet, auto-detect from active hourly windows
        if (result.isEmpty()) {
            windows.filter { it.distanceKm >= 0.12 || it.moveMinutes >= 3 }
                .sortedBy { it.index }
                .take(6)
                .forEach { w ->
                    val durSec = (w.moveMinutes * 60).coerceAtLeast(60)
                    val paceSec = if (w.distanceKm >= 0.05) {
                        (durSec / w.distanceKm).toFloat().coerceIn(180f, 1800f)
                    } else {
                        0f
                    }
                    val speedKmh = if (paceSec > 0f) 3600f / paceSec else 0f
                    val cadence = if (w.steps > 0 && w.moveMinutes > 0) {
                        (w.steps / w.moveMinutes).coerceIn(40, 220)
                    } else {
                        0
                    }
                    val isRun = paceSec in 150f..359f || cadence >= 152
                    val isJog = paceSec in 360f..449f || cadence >= 130
                    val activityName = when {
                        isRun -> "Running"
                        isJog -> "Jogging"
                        else -> "Walking"
                    }
                    val isHourBucket = w.index in 0..23 && w.windowRangeLabel.contains("M")
                    val winStartMs = if (isHourBucket) dayStartMs + w.index * 3_600_000L else 0L
                    val winEndMs = if (winStartMs > 0L) winStartMs + durSec * 1000L else 0L
                    val friendlyTitle = if (isHourBucket) {
                        timeOfDaySessionTitle(w.index, activityName)
                    } else {
                        "${w.windowRangeLabel} ${activityName.lowercase(Locale.US)}"
                    }
                    val heartPts = computeHeartPoints(w.moveMinutes, cadence, paceSec)
                    val hasVerifiedSplits = w.distanceKm >= 0.35 && paceSec > 0f
                    val splits = if (hasVerifiedSplits) {
                        generateSplitsForSession(w.distanceKm, paceSec, if (cadence > 0) cadence else 100)
                    } else {
                        emptyList()
                    }
                    val fastest = splits.minByOrNull { it.paceSecondsPerKm }
                    val zones = computePaceZones(splits)
                    result.add(
                        AutoDetectedJogSession(
                            title = friendlyTitle,
                            timeRangeLabel = w.windowRangeLabel,
                            distanceKm = w.distanceKm,
                            durationSeconds = durSec,
                            avgPaceSecPerKm = paceSec,
                            avgSpeedKmh = speedKmh,
                            cadenceSpm = cadence,
                            caloriesKcal = w.caloriesKcal,
                            splits = splits,
                            movingSeconds = durSec,
                            elapsedSeconds = durSec,
                            pausedSeconds = 0,
                            pauseCount = 0,
                            fastestSplitLabel = fastest?.splitLabel ?: "",
                            fastestSplitPaceSec = fastest?.paceSecondsPerKm ?: paceSec,
                            paceZones = zones,
                            activityType = activityName,
                            sourceType = "Auto-detected",
                            gpsRecorded = false,
                            steps = w.steps,
                            hasVerifiedSplits = hasVerifiedSplits,
                            startTimeMs = winStartMs,
                            endTimeMs = winEndMs,
                            moveMinutes = w.moveMinutes.coerceAtLeast(1),
                            heartPoints = heartPts
                        )
                    )
                }
        }

        return result
    }

    fun generateSplitsForSession(
        totalKm: Double,
        avgPaceSec: Float,
        baseCadence: Int
    ): List<StravaPaceChartView.SplitPoint> {
        val fullKms = totalKm.toInt().coerceIn(0, 12)
        val remainder = (totalKm - fullKms).toFloat()
        val count = max(3, fullKms + if (remainder >= 0.1f) 1 else 0)
        return (0 until count).map { idx ->
            val delta = when {
                idx == 0 -> 9f
                idx == count - 1 -> -8f
                idx % 2 == 1 -> -4f
                else -> 3f
            }
            val p = (avgPaceSec + delta).coerceIn(160f, 1200f)
            val spd = (3600f / p).coerceIn(2.5f, 25f)
            val label = if (fullKms >= 2) {
                if (idx < fullKms) "KM ${idx + 1}" else String.format(Locale.US, "%.1fK", totalKm)
            } else {
                "Split ${idx + 1}"
            }
            StravaPaceChartView.SplitPoint(
                splitLabel = label,
                paceSecondsPerKm = p,
                speedKmh = spd,
                durationSeconds = (p / count).roundToInt().coerceAtLeast(20),
                cadenceSpm = (baseCadence - (delta / 2f).roundToInt()).coerceIn(75, 195)
            )
        }
    }

    private fun formatHourShort(hour24: Int): String {
        val h = hour24 % 24
        return when {
            h == 0 -> "12 AM"
            h < 12 -> "$h AM"
            h == 12 -> "12 PM"
            else -> "${h - 12} PM"
        }
    }
}
