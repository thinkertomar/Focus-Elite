package com.focusguardpro.app

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.Calendar
import java.util.TimeZone

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class UsageStatsConsistencyTest {

    private lateinit var context: Context
    private var fakeNowMs: Long = 0L
    private var fakeTz: TimeZone = TimeZone.getTimeZone("Asia/Kolkata")

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        context.getSharedPreferences("focus_wellbeing_cache_v3", Context.MODE_PRIVATE)
            .edit()
            .clear()
            .commit()
        UsageStatsHelper.resetIncrementalCheckpoint()
        UsageStatsHelper.clockMsProvider = { fakeNowMs }
        UsageStatsHelper.timeZoneProvider = { fakeTz }
    }

    @After
    fun tearDown() {
        UsageStatsHelper.resetIncrementalCheckpoint()
        UsageStatsHelper.clockMsProvider = { System.currentTimeMillis() }
        UsageStatsHelper.timeZoneProvider = { TimeZone.getDefault() }
    }

    private fun epochFor(year: Int, monthZeroBased: Int, day: Int, hour: Int, minute: Int, tz: TimeZone): Long {
        return Calendar.getInstance(tz).apply {
            set(Calendar.YEAR, year)
            set(Calendar.MONTH, monthZeroBased)
            set(Calendar.DAY_OF_MONTH, day)
            set(Calendar.HOUR_OF_DAY, hour)
            set(Calendar.MINUTE, minute)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }.timeInMillis
    }

    private fun sampleSnapshot(startMs: Long, endMs: Long, totalMs: Long): UsageStatsHelper.WellbeingSnapshot {
        return UsageStatsHelper.WellbeingSnapshot(
            startMs = startMs,
            endMs = endMs,
            totalScreenTimeMs = totalMs,
            yesterdayScreenTimeMs = 0L,
            unlockCount = 5,
            totalAppLaunches = 12,
            studyMs = totalMs,
            improveMs = 0L,
            distractMs = 0L,
            utilityMs = 0L,
            hourlyMinutes = IntArray(24),
            perAppStats = emptyMap(),
            peakHourIndex = 10,
            peakHourMinutes = 30
        )
    }

    @Test
    fun getCachedTodaySnapshot_evictsYesterdaySnapshotAfterMidnightRollover() {
        fakeTz = TimeZone.getTimeZone("Asia/Kolkata")
        fakeNowMs = epochFor(2026, Calendar.APRIL, 10, 23, 55, fakeTz)
        val (day1Start, day1End) = UsageStatsHelper.todayRange()

        val yesterdaySnap = sampleSnapshot(day1Start, day1End, 3_600_000L)
        UsageStatsHelper.seedCachedTodaySnapshotForTest(yesterdaySnap, fakeTz.id, fakeNowMs)

        // Same day: cache hit
        val sameDayHit = UsageStatsHelper.getCachedTodaySnapshot(context)
        assertNotNull(sameDayHit)
        assertEquals(3_600_000L, sameDayHit!!.totalScreenTimeMs)

        // Advance clock past midnight into April 11 00:05
        fakeNowMs = epochFor(2026, Calendar.APRIL, 11, 0, 5, fakeTz)

        // Must return null (never yesterday's 1-hour snapshot!)
        val afterMidnight = UsageStatsHelper.getCachedTodaySnapshot(context)
        assertNull("Stale yesterday snapshot must never be returned after midnight", afterMidnight)
    }

    @Test
    fun getCachedTodaySnapshot_evictsSnapshotWhenTimezoneChanges() {
        fakeTz = TimeZone.getTimeZone("Asia/Kolkata")
        fakeNowMs = epochFor(2026, Calendar.APRIL, 10, 14, 0, fakeTz)
        val (start, end) = UsageStatsHelper.todayRange()

        UsageStatsHelper.seedCachedTodaySnapshotForTest(
            sampleSnapshot(start, end, 1_800_000L),
            fakeTz.id,
            fakeNowMs
        )
        assertNotNull(UsageStatsHelper.getCachedTodaySnapshot(context))

        // Switch timezone while process is alive
        fakeTz = TimeZone.getTimeZone("America/New_York")
        assertNull(
            "Cached snapshot must be invalidated when device timezone changes",
            UsageStatsHelper.getCachedTodaySnapshot(context)
        )
    }

    @Test
    fun dayRangeForDaysAgo_preservesExactDst23HourAnd25HourDays() {
        val nyTz = TimeZone.getTimeZone("America/New_York")

        // 2026-03-08 is US Spring Forward (23-hour day)
        val march9Noon = epochFor(2026, Calendar.MARCH, 9, 12, 0, nyTz)
        val (springStart, springEnd) = UsageStatsHelper.dayRangeForDaysAgo(1, march9Noon, nyTz)
        assertEquals(23 * 3_600_000L - 1L, springEnd - springStart)

        // 2026-11-01 is US Fall Back (25-hour day)
        val nov2Noon = epochFor(2026, Calendar.NOVEMBER, 2, 12, 0, nyTz)
        val (fallStart, fallEnd) = UsageStatsHelper.dayRangeForDaysAgo(1, nov2Noon, nyTz)
        assertEquals(25 * 3_600_000L - 1L, fallEnd - fallStart)
    }

    @Test
    fun distributeIntoHours_mapsLocalWallClockHoursAcrossDstSpringForward() {
        val nyTz = TimeZone.getTimeZone("America/New_York")
        fakeTz = nyTz
        val dayStart = epochFor(2026, Calendar.MARCH, 8, 0, 0, nyTz)
        val segStart = epochFor(2026, Calendar.MARCH, 8, 1, 30, nyTz)
        val segEnd = epochFor(2026, Calendar.MARCH, 8, 3, 30, nyTz) // 02:00-02:59 skipped on DST spring forward

        val hourlyMs = LongArray(24)
        UsageStatsHelper.distributeIntoHours(segStart, segEnd, dayStart, hourlyMs)

        // 30m in hour 1 (01:30-02:00) + 30m in hour 3 (03:00-03:30); total elapsed = 60m
        assertEquals(30 * 60_000L, hourlyMs[1])
        assertEquals(0L, hourlyMs[2])
        assertEquals(30 * 60_000L, hourlyMs[3])
        assertTrue(hourlyMs.sum() == 60 * 60_000L)
    }
}
