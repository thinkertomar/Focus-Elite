package com.focusguardpro.app

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.focusguardpro.app.db.AppDatabase
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class RecurringTaskGenerationTest {

    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        AppDatabase.closeDatabase()
        context.deleteDatabase("focusguard_fitness_db")
        FocusGuardApp.ensureRoomMainThreadQueries(context)
    }

    @After
    fun tearDown() {
        AppDatabase.closeDatabase()
        context.deleteDatabase("focusguard_fitness_db")
    }

    @Test
    fun computeNextRecurrenceDate_handlesDailyWeekdaysWeeklyAndMonthlyLeapYearClamping() {
        // Daily
        assertEquals(
            "20260402",
            DisciplineDataRepository.computeNextRecurrenceDate("20260401", DisciplineDataRepository.TaskRecurrence.DAILY)
        )
        // Weekdays: Friday 2026-04-03 -> Monday 2026-04-06
        assertEquals(
            "20260406",
            DisciplineDataRepository.computeNextRecurrenceDate("20260403", DisciplineDataRepository.TaskRecurrence.WEEKDAYS)
        )
        // Weekly
        assertEquals(
            "20260408",
            DisciplineDataRepository.computeNextRecurrenceDate("20260401", DisciplineDataRepository.TaskRecurrence.WEEKLY)
        )
        // Monthly with anchor day 31 in leap year 2024: Jan 31 -> Feb 29 -> Mar 31 -> Apr 30 -> May 31
        val feb2024 = DisciplineDataRepository.computeNextRecurrenceDate(
            "20240131", DisciplineDataRepository.TaskRecurrence.MONTHLY, anchorDayOfMonth = 31
        )
        assertEquals("20240229", feb2024)
        val mar2024 = DisciplineDataRepository.computeNextRecurrenceDate(
            feb2024, DisciplineDataRepository.TaskRecurrence.MONTHLY, anchorDayOfMonth = 31
        )
        assertEquals("20240331", mar2024)
        val apr2024 = DisciplineDataRepository.computeNextRecurrenceDate(
            mar2024, DisciplineDataRepository.TaskRecurrence.MONTHLY, anchorDayOfMonth = 31
        )
        assertEquals("20240430", apr2024)
        val may2024 = DisciplineDataRepository.computeNextRecurrenceDate(
            apr2024, DisciplineDataRepository.TaskRecurrence.MONTHLY, anchorDayOfMonth = 31
        )
        assertEquals("20240531", may2024)

        // Monthly with anchor day 31 in non-leap year 2025: Jan 31 -> Feb 28 -> Mar 31
        val feb2025 = DisciplineDataRepository.computeNextRecurrenceDate(
            "20250131", DisciplineDataRepository.TaskRecurrence.MONTHLY, anchorDayOfMonth = 31
        )
        assertEquals("20250228", feb2025)
        val mar2025 = DisciplineDataRepository.computeNextRecurrenceDate(
            feb2025, DisciplineDataRepository.TaskRecurrence.MONTHLY, anchorDayOfMonth = 31
        )
        assertEquals("20250331", mar2025)
    }

    @Test
    fun toggleTaskDone_deduplicatesBySeriesIdNotByTitle() {
        // Two independent DAILY series sharing the exact same title on 20260401
        val taskA = DisciplineDataRepository.createTask(
            context = context,
            dateKey = "20260401",
            title = "Revise Organic Chemistry",
            recurrence = DisciplineDataRepository.TaskRecurrence.DAILY
        )
        val taskB = DisciplineDataRepository.createTask(
            context = context,
            dateKey = "20260401",
            title = "Revise Organic Chemistry",
            recurrence = DisciplineDataRepository.TaskRecurrence.DAILY
        )
        assertNotNull(taskA.meta.seriesId)
        assertNotNull(taskB.meta.seriesId)
        assertNotEquals(taskA.meta.seriesId, taskB.meta.seriesId)

        // Complete taskA -> must generate next day occurrence for series A
        val (_, nextA) = DisciplineDataRepository.toggleTaskDone(context, taskA.item.id, true)
        assertEquals("20260402", nextA)

        // Complete taskB (same title, DIFFERENT seriesId) -> MUST also generate its own next-day occurrence!
        val (_, nextB) = DisciplineDataRepository.toggleTaskDone(context, taskB.item.id, true)
        assertEquals("20260402", nextB)

        val nextDayTasks = DisciplineDataRepository.getTasksForDate(context, "20260402")
        assertEquals(2, nextDayTasks.size)
        assertEquals(setOf(taskA.meta.seriesId, taskB.meta.seriesId), nextDayTasks.map { it.meta.seriesId }.toSet())
    }

    @Test
    fun toggleTaskDone_repeatedToggleIsIdempotentAndDoesNotDuplicate() {
        val monthlyTask = DisciplineDataRepository.createTask(
            context = context,
            dateKey = "20250131",
            title = "Monthly Review",
            recurrence = DisciplineDataRepository.TaskRecurrence.MONTHLY
        )

        val (_, firstNext) = DisciplineDataRepository.toggleTaskDone(context, monthlyTask.item.id, true)
        assertEquals("20250228", firstNext)

        // Uncheck and re-check -> must NOT create a duplicate on 20250228
        DisciplineDataRepository.toggleTaskDone(context, monthlyTask.item.id, false)
        val (_, secondNext) = DisciplineDataRepository.toggleTaskDone(context, monthlyTask.item.id, true)
        assertNull("Repeated completion must not duplicate next occurrence", secondNext)

        val febTasks = DisciplineDataRepository.getTasksForDate(context, "20250228")
        assertEquals(1, febTasks.size)
        assertEquals(31, febTasks[0].meta.seriesAnchorDay)
    }
}
