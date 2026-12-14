package com.focusguardpro.app

import android.content.Context
import android.content.SharedPreferences
import android.os.Handler
import android.os.Looper
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID

/**
 * Manages active deep-work focus sessions, durable persistence across process death/reboot,
 * countdown state, intentions, and daily focus session metrics.
 */
object FocusSessionManager {

    private const val PREFS_NAME = "focus_sessions_engine_prefs"
    private const val KEY_TODAY_SESSIONS_COUNT = "today_sessions_count"
    private const val KEY_TODAY_FOCUS_MINUTES = "today_focus_minutes"
    private const val KEY_LAST_DATE = "last_session_date"
    private const val KEY_SESSION_HISTORY_JSON = "session_history_json"

    // Durable active/paused session state keys
    private const val KEY_ACTIVE_SESSION_ID = "active_session_id"
    private const val KEY_ACTIVE_STATE = "active_session_state"
    private const val KEY_ACTIVE_START_WALL_MS = "active_session_start_wall_ms"
    private const val KEY_ACTIVE_END_WALL_MS = "active_session_end_wall_ms"
    private const val KEY_ACTIVE_TOTAL_SECONDS = "active_session_total_seconds"
    private const val KEY_ACTIVE_PAUSED_REMAINING_SECONDS = "active_session_paused_remaining_seconds"
    private const val KEY_ACTIVE_INTENTION = "active_session_intention"
    private const val KEY_ACTIVE_SOUND_MODE = "active_session_sound_mode"
    private const val KEY_ACTIVE_SESSION_TYPE = "active_session_type"

    enum class SessionState {
        IDLE, RUNNING, PAUSED, COMPLETED
    }

    data class SessionRecord(
        val id: String,
        val timestampMs: Long,
        val durationMinutes: Int,
        val elapsedSeconds: Int,
        val intention: String,
        val soundTrack: String,
        val completed: Boolean
    )

    data class SessionSnapshot(
        val state: SessionState = SessionState.IDLE,
        val intention: String = "",
        val totalSeconds: Int = 1500, // Default 25 min
        val remainingSeconds: Int = 1500,
        val soundMode: AmbientFocusAudioEngine.SoundMode = AmbientFocusAudioEngine.SoundMode.OFF
    ) {
        val progress: Float
            get() = if (totalSeconds > 0) (totalSeconds - remainingSeconds).toFloat() / totalSeconds else 0f

        val formattedRemaining: String
            get() {
                val m = remainingSeconds / 60
                val s = remainingSeconds % 60
                return String.format(Locale.US, "%02d:%02d", m, s)
            }
    }

    private val _snapshot = MutableStateFlow(SessionSnapshot())
    val snapshot: StateFlow<SessionSnapshot> = _snapshot.asStateFlow()

    private val mainHandler = Handler(Looper.getMainLooper())
    private var tickerRunnable: Runnable? = null
    private var appContext: Context? = null

    @Volatile
    private var activeSessionId: String? = null
    @Volatile
    private var sessionEndElapsedMs: Long = 0L
    @Volatile
    private var sessionEndWallMs: Long = 0L

    // Testability hooks (default to real Android clocks and side effects in production)
    @Volatile
    internal var wallClockMsProvider: () -> Long = { System.currentTimeMillis() }
    @Volatile
    internal var elapsedRealtimeMsProvider: () -> Long = { android.os.SystemClock.elapsedRealtime() }
    @Volatile
    internal var suppressSideEffectsForTest: Boolean = false

    @Synchronized
    internal fun resetInMemoryForTest() {
        stopTicker()
        activeSessionId = null
        sessionEndElapsedMs = 0L
        sessionEndWallMs = 0L
        _snapshot.value = SessionSnapshot()
    }

    @Synchronized
    fun init(context: Context) {
        appContext = context.applicationContext
        checkAndResetDailyStats()
        restoreIfNeeded(context)
    }

    /**
     * Authoritative check for policy engines (BlockPolicyEngine, FocusNotificationMuteService).
     * Guarantees persisted sessions are restored or expired cleanly before evaluating enforcement.
     */
    @Synchronized
    fun isSessionRunning(context: Context): Boolean {
        restoreIfNeeded(context)
        return _snapshot.value.state == SessionState.RUNNING
    }

    /**
     * Idempotently restores an active or paused session from durable SharedPreferences after
     * process death, service recreation, or device reboot.
     * - Active unexpired sessions resume countdown with exact remaining duration & single ticker.
     * - Expired sessions are finalized once without restarting.
     * - Paused sessions restore paused state and remaining seconds without auto-resuming.
     */
    @Synchronized
    fun restoreIfNeeded(context: Context): SessionSnapshot {
        appContext = context.applicationContext
        checkAndResetDailyStats()

        val p = prefs() ?: return _snapshot.value
        val nowWall = wallClockMsProvider()
        val nowElapsed = elapsedRealtimeMsProvider()

        // If already running in memory, verify it has not expired while process was suspended/dozing
        if (_snapshot.value.state == SessionState.RUNNING && activeSessionId != null) {
            val remainingMs = computeRemainingMs(nowWall, nowElapsed)
            if (remainingMs <= 0L) {
                completeSession()
            } else {
                val remSecs = ((remainingMs + 500L) / 1000L).toInt().coerceIn(1, _snapshot.value.totalSeconds)
                if (remSecs != _snapshot.value.remainingSeconds) {
                    _snapshot.value = _snapshot.value.copy(remainingSeconds = remSecs)
                }
                if (tickerRunnable == null) {
                    startTicker()
                }
            }
            return _snapshot.value
        }

        // If already paused in memory and backed by activeSessionId, keep as-is
        if (_snapshot.value.state == SessionState.PAUSED && activeSessionId != null) {
            return _snapshot.value
        }

        val persistedState = p.getString(KEY_ACTIVE_STATE, null) ?: return _snapshot.value
        val persistedId = p.getString(KEY_ACTIVE_SESSION_ID, null)
        if (persistedId.isNullOrBlank()) {
            clearPersistedActiveSession(p)
            return _snapshot.value
        }

        val totalSecs = p.getInt(KEY_ACTIVE_TOTAL_SECONDS, 1500).coerceAtLeast(60)
        val intention = p.getString(KEY_ACTIVE_INTENTION, null)?.trim().orEmpty().ifBlank { "Deep Work Session" }
        val soundMode = parseSoundMode(p.getString(KEY_ACTIVE_SOUND_MODE, null))

        when (persistedState) {
            SessionState.RUNNING.name -> {
                val endWallMs = p.getLong(KEY_ACTIVE_END_WALL_MS, 0L)
                if (endWallMs <= 0L) {
                    clearPersistedActiveSession(p)
                    return _snapshot.value
                }
                val remainingMs = endWallMs - nowWall
                if (remainingMs <= 0L) {
                    // Session already elapsed during process death / reboot: finalize ONCE, never restart!
                    finalizeExpiredPersistedSession(
                        context = context.applicationContext,
                        prefs = p,
                        sessionId = persistedId,
                        endWallMs = endWallMs,
                        totalSecs = totalSecs,
                        intention = intention,
                        soundMode = soundMode
                    )
                } else {
                    val remSecs = ((remainingMs + 500L) / 1000L).toInt().coerceIn(1, totalSecs)
                    activeSessionId = persistedId
                    sessionEndWallMs = endWallMs
                    sessionEndElapsedMs = nowElapsed + remainingMs
                    _snapshot.value = SessionSnapshot(
                        state = SessionState.RUNNING,
                        intention = intention,
                        totalSeconds = totalSecs,
                        remainingSeconds = remSecs,
                        soundMode = soundMode
                    )
                    startTicker()
                    notifyMonitoringServicesBestEffort(context.applicationContext)
                }
            }

            SessionState.PAUSED.name -> {
                val pausedRem = p.getInt(KEY_ACTIVE_PAUSED_REMAINING_SECONDS, totalSecs)
                    .coerceIn(1, totalSecs)
                activeSessionId = persistedId
                sessionEndWallMs = 0L
                sessionEndElapsedMs = 0L
                stopTicker()
                _snapshot.value = SessionSnapshot(
                    state = SessionState.PAUSED,
                    intention = intention,
                    totalSeconds = totalSecs,
                    remainingSeconds = pausedRem,
                    soundMode = soundMode
                )
            }

            else -> {
                clearPersistedActiveSession(p)
            }
        }
        return _snapshot.value
    }

    private fun computeRemainingMs(nowWall: Long, nowElapsed: Long): Long {
        val byElapsed = if (sessionEndElapsedMs > 0L) sessionEndElapsedMs - nowElapsed else Long.MIN_VALUE
        val byWall = if (sessionEndWallMs > 0L) sessionEndWallMs - nowWall else Long.MIN_VALUE
        return when {
            byElapsed != Long.MIN_VALUE && byWall != Long.MIN_VALUE -> minOf(byElapsed, byWall)
            byElapsed != Long.MIN_VALUE -> byElapsed
            byWall != Long.MIN_VALUE -> byWall
            else -> 0L
        }
    }

    private fun prefs(): SharedPreferences? =
        appContext?.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    @Synchronized
    fun startSession(
        context: Context,
        durationMinutes: Int,
        intention: String,
        soundMode: AmbientFocusAudioEngine.SoundMode = AmbientFocusAudioEngine.SoundMode.OFF
    ) {
        appContext = context.applicationContext
        checkAndResetDailyStats()
        stopTicker()

        val totalSecs = (durationMinutes * 60).coerceAtLeast(60)
        val nowWall = wallClockMsProvider()
        val nowElapsed = elapsedRealtimeMsProvider()
        val endWall = nowWall + totalSecs * 1000L
        val cleanIntention = intention.trim().ifBlank { "Deep Work Session" }
        val sessionId = UUID.randomUUID().toString().take(12)

        activeSessionId = sessionId
        sessionEndWallMs = endWall
        sessionEndElapsedMs = nowElapsed + totalSecs * 1000L

        _snapshot.value = SessionSnapshot(
            state = SessionState.RUNNING,
            intention = cleanIntention,
            totalSeconds = totalSecs,
            remainingSeconds = totalSecs,
            soundMode = soundMode
        )

        persistActiveSession(
            sessionId = sessionId,
            state = SessionState.RUNNING,
            startWallMs = nowWall,
            endWallMs = endWall,
            totalSeconds = totalSecs,
            pausedRemainingSeconds = totalSecs,
            intention = cleanIntention,
            soundMode = soundMode
        )

        if (!suppressSideEffectsForTest) {
            AmbientFocusAudioEngine.setSoundMode(soundMode)
        }
        startTicker()
        notifyMonitoringServicesBestEffort(context.applicationContext)
    }

    @Synchronized
    fun pauseSession() {
        val current = _snapshot.value
        if (current.state == SessionState.RUNNING) {
            val remainingMs = computeRemainingMs(wallClockMsProvider(), elapsedRealtimeMsProvider())
            val rem = ((remainingMs + 500L) / 1000L)
                .toInt()
                .coerceIn(1, current.totalSeconds)
            stopTicker()
            sessionEndElapsedMs = 0L
            sessionEndWallMs = 0L
            if (!suppressSideEffectsForTest) {
                AmbientFocusAudioEngine.stop()
            }
            _snapshot.value = current.copy(state = SessionState.PAUSED, remainingSeconds = rem)

            val sessionId = activeSessionId ?: UUID.randomUUID().toString().take(12).also { activeSessionId = it }
            persistActiveSession(
                sessionId = sessionId,
                state = SessionState.PAUSED,
                startWallMs = prefs()?.getLong(KEY_ACTIVE_START_WALL_MS, wallClockMsProvider()) ?: wallClockMsProvider(),
                endWallMs = 0L,
                totalSeconds = current.totalSeconds,
                pausedRemainingSeconds = rem,
                intention = current.intention,
                soundMode = current.soundMode
            )

            if (!suppressSideEffectsForTest) {
                appContext?.let {
                    try {
                        EliteCommandWidgetProvider.updateAllWidgets(it)
                    } catch (_: Throwable) {}
                }
            }
        }
    }

    @Synchronized
    fun resumeSession() {
        val current = _snapshot.value
        if (current.state == SessionState.PAUSED) {
            val rem = current.remainingSeconds.coerceIn(1, current.totalSeconds)
            val nowWall = wallClockMsProvider()
            val nowElapsed = elapsedRealtimeMsProvider()
            val endWall = nowWall + rem * 1000L

            sessionEndWallMs = endWall
            sessionEndElapsedMs = nowElapsed + rem * 1000L
            _snapshot.value = current.copy(state = SessionState.RUNNING, remainingSeconds = rem)

            val sessionId = activeSessionId ?: UUID.randomUUID().toString().take(12).also { activeSessionId = it }
            persistActiveSession(
                sessionId = sessionId,
                state = SessionState.RUNNING,
                startWallMs = prefs()?.getLong(KEY_ACTIVE_START_WALL_MS, nowWall) ?: nowWall,
                endWallMs = endWall,
                totalSeconds = current.totalSeconds,
                pausedRemainingSeconds = rem,
                intention = current.intention,
                soundMode = current.soundMode
            )

            if (!suppressSideEffectsForTest) {
                AmbientFocusAudioEngine.setSoundMode(current.soundMode)
            }
            startTicker()
            appContext?.let { notifyMonitoringServicesBestEffort(it) }
        }
    }

    @Synchronized
    fun stopSession(context: Context, completed: Boolean = false) {
        appContext = context.applicationContext
        checkAndResetDailyStats()

        val current = _snapshot.value
        val sessionId = activeSessionId
        val wasActive = current.state == SessionState.RUNNING || current.state == SessionState.PAUSED

        stopTicker()
        activeSessionId = null
        sessionEndElapsedMs = 0L
        sessionEndWallMs = 0L
        prefs()?.let { clearPersistedActiveSession(it) }

        if (!suppressSideEffectsForTest) {
            AmbientFocusAudioEngine.stop()
        }

        if (!wasActive) {
            if (!completed) {
                _snapshot.value = SessionSnapshot(state = SessionState.IDLE)
            }
            return
        }

        if (completed && !suppressSideEffectsForTest) {
            try {
                SensoryFeedbackEngine.workoutFinished(context)
            } catch (_: Throwable) {}
        }

        val elapsed = if (completed) {
            current.totalSeconds
        } else {
            (current.totalSeconds - current.remainingSeconds).coerceIn(0, current.totalSeconds)
        }
        val recordId = sessionId ?: UUID.randomUUID().toString().take(12)
        val record = SessionRecord(
            id = recordId,
            timestampMs = wallClockMsProvider(),
            durationMinutes = (current.totalSeconds / 60).coerceAtLeast(1),
            elapsedSeconds = elapsed,
            intention = current.intention,
            soundTrack = current.soundMode.displayName,
            completed = completed
        )
        val inserted = saveSessionToHistoryIfAbsent(record)

        if (completed) {
            if (inserted) {
                val completedMinutes = (current.totalSeconds / 60).coerceAtLeast(1)
                recordCompletedSession(completedMinutes)
            }
            _snapshot.value = current.copy(
                state = SessionState.COMPLETED,
                remainingSeconds = 0
            )
        } else {
            _snapshot.value = SessionSnapshot(state = SessionState.IDLE)
        }

        if (!suppressSideEffectsForTest) {
            try {
                EliteCommandWidgetProvider.updateAllWidgets(context.applicationContext)
            } catch (_: Throwable) {}
        }
    }

    @Synchronized
    fun completeSession() {
        val ctx = appContext
        if (ctx != null) {
            stopSession(ctx, completed = true)
        } else {
            stopTicker()
            activeSessionId = null
            sessionEndElapsedMs = 0L
            sessionEndWallMs = 0L
            if (!suppressSideEffectsForTest) {
                AmbientFocusAudioEngine.stop()
            }
            _snapshot.value = _snapshot.value.copy(
                state = SessionState.COMPLETED,
                remainingSeconds = 0
            )
        }
    }

    private fun finalizeExpiredPersistedSession(
        context: Context,
        prefs: SharedPreferences,
        sessionId: String,
        endWallMs: Long,
        totalSecs: Int,
        intention: String,
        soundMode: AmbientFocusAudioEngine.SoundMode
    ) {
        stopTicker()
        activeSessionId = null
        sessionEndElapsedMs = 0L
        sessionEndWallMs = 0L
        clearPersistedActiveSession(prefs)

        val record = SessionRecord(
            id = sessionId,
            timestampMs = endWallMs,
            durationMinutes = (totalSecs / 60).coerceAtLeast(1),
            elapsedSeconds = totalSecs,
            intention = intention,
            soundTrack = soundMode.displayName,
            completed = true
        )
        val inserted = saveSessionToHistoryIfAbsent(record)
        if (inserted && dayKeyFor(endWallMs) == todayKey()) {
            recordCompletedSession((totalSecs / 60).coerceAtLeast(1))
        }

        _snapshot.value = SessionSnapshot(
            state = SessionState.COMPLETED,
            intention = intention,
            totalSeconds = totalSecs,
            remainingSeconds = 0,
            soundMode = soundMode
        )

        if (!suppressSideEffectsForTest) {
            try {
                EliteCommandWidgetProvider.updateAllWidgets(context)
            } catch (_: Throwable) {}
        }
    }

    private fun persistActiveSession(
        sessionId: String,
        state: SessionState,
        startWallMs: Long,
        endWallMs: Long,
        totalSeconds: Int,
        pausedRemainingSeconds: Int,
        intention: String,
        soundMode: AmbientFocusAudioEngine.SoundMode
    ) {
        val p = prefs() ?: return
        p.edit()
            .putString(KEY_ACTIVE_SESSION_ID, sessionId)
            .putString(KEY_ACTIVE_STATE, state.name)
            .putLong(KEY_ACTIVE_START_WALL_MS, startWallMs)
            .putLong(KEY_ACTIVE_END_WALL_MS, endWallMs)
            .putInt(KEY_ACTIVE_TOTAL_SECONDS, totalSeconds)
            .putInt(KEY_ACTIVE_PAUSED_REMAINING_SECONDS, pausedRemainingSeconds)
            .putString(KEY_ACTIVE_INTENTION, intention)
            .putString(KEY_ACTIVE_SOUND_MODE, soundMode.name)
            .putString(KEY_ACTIVE_SESSION_TYPE, "DEEP_FOCUS")
            .commit()
    }

    private fun clearPersistedActiveSession(p: SharedPreferences) {
        p.edit()
            .remove(KEY_ACTIVE_SESSION_ID)
            .remove(KEY_ACTIVE_STATE)
            .remove(KEY_ACTIVE_START_WALL_MS)
            .remove(KEY_ACTIVE_END_WALL_MS)
            .remove(KEY_ACTIVE_TOTAL_SECONDS)
            .remove(KEY_ACTIVE_PAUSED_REMAINING_SECONDS)
            .remove(KEY_ACTIVE_INTENTION)
            .remove(KEY_ACTIVE_SOUND_MODE)
            .remove(KEY_ACTIVE_SESSION_TYPE)
            .commit()
    }

    private fun parseSoundMode(raw: String?): AmbientFocusAudioEngine.SoundMode {
        if (raw.isNullOrBlank()) return AmbientFocusAudioEngine.SoundMode.OFF
        return try {
            AmbientFocusAudioEngine.SoundMode.valueOf(raw)
        } catch (_: IllegalArgumentException) {
            AmbientFocusAudioEngine.SoundMode.OFF
        }
    }

    private fun notifyMonitoringServicesBestEffort(appCtx: Context) {
        if (suppressSideEffectsForTest) return
        try {
            WatchdogService.start(appCtx)
        } catch (_: Throwable) {}
        try {
            FocusForegroundMonitorService.start(appCtx)
        } catch (_: Throwable) {}
        try {
            FocusNotificationMuteService.triggerSweepIfActive()
        } catch (_: Throwable) {}
        try {
            EliteCommandWidgetProvider.updateAllWidgets(appCtx)
        } catch (_: Throwable) {}
    }

    private fun startTicker() {
        stopTicker()
        val runnable = object : Runnable {
            override fun run() {
                synchronized(this@FocusSessionManager) {
                    if (tickerRunnable !== this) return
                    val current = _snapshot.value
                    if (current.state != SessionState.RUNNING) {
                        tickerRunnable = null
                        return
                    }
                    val remainingMs = computeRemainingMs(wallClockMsProvider(), elapsedRealtimeMsProvider())
                    val nextSecs = ((remainingMs + 500L) / 1000L).toInt()
                    if (nextSecs <= 0) {
                        completeSession()
                    } else {
                        _snapshot.value = current.copy(remainingSeconds = nextSecs.coerceAtMost(current.totalSeconds))
                        if (nextSecs % 15 == 0 && !suppressSideEffectsForTest) {
                            appContext?.let {
                                try {
                                    EliteCommandWidgetProvider.updateAllWidgets(it)
                                } catch (_: Throwable) {}
                            }
                        }
                        mainHandler.postDelayed(this, 1000L)
                    }
                }
            }
        }
        tickerRunnable = runnable
        mainHandler.postDelayed(runnable, 1000L)
    }

    private fun stopTicker() {
        tickerRunnable?.let { mainHandler.removeCallbacks(it) }
        tickerRunnable = null
    }

    private fun todayKey(): String = dayKeyFor(wallClockMsProvider())

    private fun dayKeyFor(wallMs: Long): String =
        SimpleDateFormat("yyyyMMdd", Locale.US).format(Date(wallMs))

    private fun checkAndResetDailyStats() {
        val p = prefs() ?: return
        val today = todayKey()
        val lastDate = p.getString(KEY_LAST_DATE, "")
        if (lastDate != today) {
            p.edit()
                .putString(KEY_LAST_DATE, today)
                .putInt(KEY_TODAY_SESSIONS_COUNT, 0)
                .putInt(KEY_TODAY_FOCUS_MINUTES, 0)
                .apply()
        }
    }

    private fun recordCompletedSession(minutes: Int) {
        checkAndResetDailyStats()
        val p = prefs() ?: return
        val currentCount = p.getInt(KEY_TODAY_SESSIONS_COUNT, 0) + 1
        val currentMins = p.getInt(KEY_TODAY_FOCUS_MINUTES, 0) + minutes
        p.edit()
            .putInt(KEY_TODAY_SESSIONS_COUNT, currentCount)
            .putInt(KEY_TODAY_FOCUS_MINUTES, currentMins)
            .apply()
    }

    private fun saveSessionToHistoryIfAbsent(record: SessionRecord): Boolean {
        val p = prefs() ?: return false
        val list = getSessionHistoryInternal().toMutableList()
        if (list.any { it.id == record.id }) {
            return false
        }
        list.add(0, record)
        val capped = list.take(100) // Keep last 100 sessions
        val arr = JSONArray()
        for (item in capped) {
            val obj = JSONObject().apply {
                put("id", item.id)
                put("timestampMs", item.timestampMs)
                put("durationMinutes", item.durationMinutes)
                put("elapsedSeconds", item.elapsedSeconds)
                put("intention", item.intention)
                put("soundTrack", item.soundTrack)
                put("completed", item.completed)
            }
            arr.put(obj)
        }
        p.edit().putString(KEY_SESSION_HISTORY_JSON, arr.toString()).commit()
        return true
    }

    private fun getSessionHistoryInternal(): List<SessionRecord> {
        val p = prefs() ?: return emptyList()
        val raw = p.getString(KEY_SESSION_HISTORY_JSON, null) ?: return emptyList()
        val result = mutableListOf<SessionRecord>()
        try {
            val arr = JSONArray(raw)
            for (i in 0 until arr.length()) {
                val obj = arr.getJSONObject(i)
                result.add(
                    SessionRecord(
                        id = obj.getString("id"),
                        timestampMs = obj.getLong("timestampMs"),
                        durationMinutes = obj.getInt("durationMinutes"),
                        elapsedSeconds = obj.getInt("elapsedSeconds"),
                        intention = obj.getString("intention"),
                        soundTrack = obj.getString("soundTrack"),
                        completed = obj.getBoolean("completed")
                    )
                )
            }
        } catch (_: Exception) {}
        return result
    }

    fun getSessionHistory(context: Context): List<SessionRecord> {
        init(context)
        return getSessionHistoryInternal()
    }

    fun getTodaySessionsCount(context: Context): Int {
        init(context)
        return prefs()?.getInt(KEY_TODAY_SESSIONS_COUNT, 0) ?: 0
    }

    fun getTodayFocusMinutes(context: Context): Int {
        init(context)
        return prefs()?.getInt(KEY_TODAY_FOCUS_MINUTES, 0) ?: 0
    }
}
