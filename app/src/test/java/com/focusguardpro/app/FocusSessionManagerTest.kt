package com.focusguardpro.app

import android.app.Application
import android.content.Context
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
class FocusSessionManagerTest {

    private lateinit var context: Context
    private var fakeWallMs: Long = 1_770_000_000_000L
    private var fakeElapsedMs: Long = 500_000L

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        context.getSharedPreferences("focus_sessions_engine_prefs", Context.MODE_PRIVATE)
            .edit()
            .clear()
            .commit()
        FocusSessionManager.suppressSideEffectsForTest = true
        FocusSessionManager.wallClockMsProvider = { fakeWallMs }
        FocusSessionManager.elapsedRealtimeMsProvider = { fakeElapsedMs }
        FocusSessionManager.resetInMemoryForTest()
    }

    @After
    fun tearDown() {
        FocusSessionManager.resetInMemoryForTest()
        FocusSessionManager.suppressSideEffectsForTest = false
        FocusSessionManager.wallClockMsProvider = { System.currentTimeMillis() }
        FocusSessionManager.elapsedRealtimeMsProvider = { android.os.SystemClock.elapsedRealtime() }
    }

    @Test
    fun activeSession_survivesProcessDeathAndRestoresExactRemainingTime() {
        FocusSessionManager.startSession(
            context = context,
            durationMinutes = 25,
            intention = "Physics Electrostatics",
            soundMode = AmbientFocusAudioEngine.SoundMode.GAMMA_40HZ
        )
        assertEquals(FocusSessionManager.SessionState.RUNNING, FocusSessionManager.snapshot.value.state)

        // Simulate process death and 10 minutes passing while process was dead
        FocusSessionManager.resetInMemoryForTest()
        assertEquals(FocusSessionManager.SessionState.IDLE, FocusSessionManager.snapshot.value.state)
        fakeWallMs += 10 * 60 * 1000L
        fakeElapsedMs = 12_000L // Simulate reboot resetting elapsedRealtime

        val restored = FocusSessionManager.restoreIfNeeded(context)
        assertEquals(FocusSessionManager.SessionState.RUNNING, restored.state)
        assertEquals("Physics Electrostatics", restored.intention)
        assertEquals(1500, restored.totalSeconds)
        assertEquals(900, restored.remainingSeconds)
        assertEquals(AmbientFocusAudioEngine.SoundMode.GAMMA_40HZ, restored.soundMode)
        assertTrue(FocusSessionManager.isSessionRunning(context))
    }

    @Test
    fun expiredSessionDuringProcessDeath_finalizesOnceAndNeverRestarts() {
        FocusSessionManager.startSession(
            context = context,
            durationMinutes = 10,
            intention = "Organic Mechanisms",
            soundMode = AmbientFocusAudioEngine.SoundMode.SOFT_RAIN
        )

        // Simulate process death + 15 minutes passing (session expired 5 min ago)
        FocusSessionManager.resetInMemoryForTest()
        fakeWallMs += 15 * 60 * 1000L

        val restored = FocusSessionManager.restoreIfNeeded(context)
        assertEquals(FocusSessionManager.SessionState.COMPLETED, restored.state)
        assertEquals(0, restored.remainingSeconds)
        assertFalse(FocusSessionManager.isSessionRunning(context))

        val history = FocusSessionManager.getSessionHistory(context)
        assertEquals(1, history.size)
        assertTrue(history[0].completed)
        assertEquals(10, history[0].durationMinutes)
        assertEquals(1, FocusSessionManager.getTodaySessionsCount(context))
        assertEquals(10, FocusSessionManager.getTodayFocusMinutes(context))

        // Repeated restore after process death must NOT duplicate history or restart session
        FocusSessionManager.resetInMemoryForTest()
        val restoredAgain = FocusSessionManager.restoreIfNeeded(context)
        assertEquals(FocusSessionManager.SessionState.IDLE, restoredAgain.state)
        assertEquals(1, FocusSessionManager.getSessionHistory(context).size)
        assertEquals(1, FocusSessionManager.getTodaySessionsCount(context))
    }

    @Test
    fun pausedSession_restoresPausedRemainingTimeWithoutAutoResuming() {
        FocusSessionManager.startSession(
            context = context,
            durationMinutes = 20,
            intention = "Calculus Integration",
            soundMode = AmbientFocusAudioEngine.SoundMode.BROWN_NOISE
        )
        fakeWallMs += 5 * 60 * 1000L
        fakeElapsedMs += 5 * 60 * 1000L

        FocusSessionManager.pauseSession()
        assertEquals(FocusSessionManager.SessionState.PAUSED, FocusSessionManager.snapshot.value.state)
        assertEquals(900, FocusSessionManager.snapshot.value.remainingSeconds)

        // Simulate process death and 45 minutes elapsing while paused
        FocusSessionManager.resetInMemoryForTest()
        fakeWallMs += 45 * 60 * 1000L

        val restored = FocusSessionManager.restoreIfNeeded(context)
        assertEquals(FocusSessionManager.SessionState.PAUSED, restored.state)
        assertEquals(900, restored.remainingSeconds)
        assertEquals("Calculus Integration", restored.intention)
        assertFalse(FocusSessionManager.isSessionRunning(context))
    }

    @Test
    fun manualStop_clearsPersistedStateAndPreventsResurrection() {
        FocusSessionManager.startSession(
            context = context,
            durationMinutes = 25,
            intention = "Mock Review",
            soundMode = AmbientFocusAudioEngine.SoundMode.OFF
        )
        fakeWallMs += 2 * 60 * 1000L
        fakeElapsedMs += 2 * 60 * 1000L

        FocusSessionManager.stopSession(context, completed = false)
        assertEquals(FocusSessionManager.SessionState.IDLE, FocusSessionManager.snapshot.value.state)

        // Process restart must remain IDLE
        FocusSessionManager.resetInMemoryForTest()
        val restored = FocusSessionManager.restoreIfNeeded(context)
        assertEquals(FocusSessionManager.SessionState.IDLE, restored.state)
        assertFalse(FocusSessionManager.isSessionRunning(context))
    }

    @Test
    fun rapidStartStop_isIdempotentAndPreservesCleanState() {
        repeat(5) { idx ->
            FocusSessionManager.startSession(context, 15, "Sprint $idx")
            FocusSessionManager.stopSession(context, completed = false)
        }
        assertEquals(FocusSessionManager.SessionState.IDLE, FocusSessionManager.snapshot.value.state)
        assertEquals(5, FocusSessionManager.getSessionHistory(context).size)
        // Extra stop while IDLE must not add spurious history rows
        FocusSessionManager.stopSession(context, completed = false)
        assertEquals(5, FocusSessionManager.getSessionHistory(context).size)
    }
}
