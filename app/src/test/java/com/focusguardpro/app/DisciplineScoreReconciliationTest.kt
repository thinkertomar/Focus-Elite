package com.focusguardpro.app

import android.app.Application
import android.content.Context
import android.view.LayoutInflater
import android.widget.ProgressBar
import android.widget.RadioButton
import android.widget.TextView
import androidx.test.core.app.ApplicationProvider
import com.focusguardpro.app.insights.DisciplineScoreCalculator
import com.focusguardpro.app.insights.DisciplineScoreCalculator.DayScoreInput
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class DisciplineScoreReconciliationTest {

    @Test
    fun sevenDayPartialSleepScenario_headlineReconcilesExactlyToComponentSum49() {
        // Reproduces the reported screenshot bug where partial sleep nights in a 7-day period
        // produced component scores 8/40, 20/35, and 21/25 (sum = 49) while legacy averaging
        // drifted to 47/100 due to mixed denominators and per-day rescaling.
        val days = listOf(
            // 3 days WITH sleep (~84% recovery -> 21/25)
            DayScoreInput("2026-12-08", studyMinutes = 60, distractMinutes = 140, totalScreenMinutes = 200, hasCategorySplit = true, steps = 5200, stepGoal = 6000, genuineExerciseSets = 0, sleepQualityScore = 84, hasValidSleep = true),
            DayScoreInput("2026-12-09", studyMinutes = 60, distractMinutes = 140, totalScreenMinutes = 200, hasCategorySplit = true, steps = 5200, stepGoal = 6000, genuineExerciseSets = 0, sleepQualityScore = 84, hasValidSleep = true),
            DayScoreInput("2026-12-10", studyMinutes = 60, distractMinutes = 140, totalScreenMinutes = 200, hasCategorySplit = true, steps = 5200, stepGoal = 6000, genuineExerciseSets = 0, sleepQualityScore = 84, hasValidSleep = true),
            // 4 days WITHOUT sleep tracked
            DayScoreInput("2026-12-11", studyMinutes = 60, distractMinutes = 140, totalScreenMinutes = 200, hasCategorySplit = true, steps = 5200, stepGoal = 6000, genuineExerciseSets = 0, sleepQualityScore = null, hasValidSleep = false),
            DayScoreInput("2026-12-12", studyMinutes = 60, distractMinutes = 140, totalScreenMinutes = 200, hasCategorySplit = true, steps = 5200, stepGoal = 6000, genuineExerciseSets = 0, sleepQualityScore = null, hasValidSleep = false),
            DayScoreInput("2026-12-13", studyMinutes = 60, distractMinutes = 140, totalScreenMinutes = 200, hasCategorySplit = true, steps = 5200, stepGoal = 6000, genuineExerciseSets = 0, sleepQualityScore = null, hasValidSleep = false),
            DayScoreInput("2026-12-14", studyMinutes = 60, distractMinutes = 140, totalScreenMinutes = 200, hasCategorySplit = true, steps = 5200, stepGoal = 6000, genuineExerciseSets = 0, sleepQualityScore = null, hasValidSleep = false)
        )

        val summary = DisciplineScoreCalculator.computePeriodSummary(days)

        assertEquals(8, summary.studyScore)
        assertEquals(20, summary.fitnessScore)
        assertEquals(21, summary.sleepScore)
        assertEquals(
            "Headline score must ALWAYS equal Study + Fitness + Sleep when sleep data is tracked",
            summary.studyScore + summary.fitnessScore + summary.sleepScore,
            summary.overallScore
        )
        assertEquals(49, summary.overallScore)
        assertEquals(3, summary.trackedSleepNights)
        assertFalse(summary.isScaledWithoutSleep)
        assertTrue(summary.reconciliationNote.contains("8 + 20 + 21 = 49/100"))
        assertTrue(summary.reconciliationNote.contains("3/7"))
    }

    @Test
    fun thirtyDayMixedWindow_alwaysReconcilesWithoutRoundingDrift() {
        val days = (0 until 30).map { i ->
            DayScoreInput(
                dateStr = String.format("2026-11-%02d", (i % 28) + 1),
                studyMinutes = 90 + (i % 5) * 45,
                distractMinutes = 25 + (i % 4) * 20,
                totalScreenMinutes = 240,
                hasCategorySplit = true,
                steps = 3000 + (i % 6) * 1100,
                stepGoal = 6000,
                genuineExerciseSets = i % 4,
                sleepQualityScore = if (i % 2 == 0) 68 + (i % 5) * 6 else null,
                hasValidSleep = (i % 2 == 0)
            )
        }

        val summary = DisciplineScoreCalculator.computePeriodSummary(days)

        assertEquals(30, summary.periodDays)
        assertEquals(15, summary.trackedSleepNights)
        assertEquals(
            summary.studyScore + summary.fitnessScore + summary.sleepScore,
            summary.overallScore
        )
        assertTrue(summary.studyScore in 0..40)
        assertTrue(summary.fitnessScore in 0..35)
        assertTrue(summary.sleepScore in 0..25)
        assertTrue(summary.overallScore in 0..100)
    }

    @Test
    fun zeroActivityWindow_doesNotFabricateScoresAndShowsEmptyState() {
        val days = (1..7).map { d ->
            DayScoreInput(
                dateStr = "2026-12-0$d",
                studyMinutes = 0,
                distractMinutes = 0,
                totalScreenMinutes = 0,
                hasCategorySplit = false,
                steps = 0,
                stepGoal = 6000,
                genuineExerciseSets = 0,
                sleepQualityScore = null,
                hasValidSleep = false
            )
        }

        val summary = DisciplineScoreCalculator.computePeriodSummary(days)

        assertFalse(summary.hasAnyData)
        assertEquals(0, summary.overallScore)
        assertEquals(0, summary.studyScore)
        assertEquals(0, summary.fitnessScore)
        assertEquals(0, summary.sleepScore)
        assertEquals("—", summary.gradeAssessment.grade)
        assertEquals("No Data Yet", summary.gradeAssessment.label)
    }

    @Test
    fun missingSleepAcrossEntirePeriod_neverFabricatesSleepAndScalesTransparentlyFrom75() {
        val days = (1..7).map { d ->
            DayScoreInput(
                dateStr = "2026-12-0$d",
                studyMinutes = 360,
                distractMinutes = 20,
                totalScreenMinutes = 380,
                hasCategorySplit = true,
                steps = 6000,
                stepGoal = 6000,
                genuineExerciseSets = 4,
                sleepQualityScore = null,
                hasValidSleep = false
            )
        }

        val summary = DisciplineScoreCalculator.computePeriodSummary(days)

        assertTrue(summary.hasAnyData)
        assertTrue(summary.isScaledWithoutSleep)
        assertEquals(0, summary.trackedSleepNights)
        assertEquals(0, summary.sleepScore)
        assertEquals(40, summary.studyScore)
        assertEquals(35, summary.fitnessScore)
        // 75/75 tracked points -> 100/100 scaled, explicitly disclosed
        assertEquals(100, summary.overallScore)
        assertTrue(summary.reconciliationNote.contains("75/75 tracked pts"))
        assertTrue(summary.reconciliationNote.contains("Sleep not logged yet"))
    }

    @Test
    fun missingFitnessOnly_computesZeroFitnessWithoutAffectingOtherPillars() {
        val days = listOf(
            DayScoreInput(
                dateStr = "2026-12-14",
                studyMinutes = 360,
                distractMinutes = 15,
                totalScreenMinutes = 375,
                hasCategorySplit = true,
                steps = 0,
                stepGoal = 6000,
                genuineExerciseSets = 0,
                sleepQualityScore = 80,
                hasValidSleep = true
            )
        )

        val summary = DisciplineScoreCalculator.computePeriodSummary(days)

        assertEquals(40, summary.studyScore)
        assertEquals(0, summary.fitnessScore)
        assertEquals(20, summary.sleepScore)
        assertEquals(60, summary.overallScore)
        assertEquals("D", summary.gradeAssessment.grade)
        assertTrue(summary.gradeAssessment.guidance.contains("Fitness Tracker"))
    }

    @Test
    fun midnightAndYearBoundaryDates_preserveChronologicalDailyResults() {
        val days = listOf(
            DayScoreInput("2026-12-30", 180, 30, 210, true, 4000, 6000, 1, 76, true),
            DayScoreInput("2026-12-31", 240, 20, 260, true, 6000, 6000, 2, 84, true),
            DayScoreInput("2027-01-01", 300, 10, 310, true, 7500, 6000, 3, 92, true)
        )

        val summary = DisciplineScoreCalculator.computePeriodSummary(days)

        assertEquals(listOf("2026-12-30", "2026-12-31", "2027-01-01"), summary.dailyResults.map { it.dateStr })
        assertEquals(summary.studyScore + summary.fitnessScore + summary.sleepScore, summary.overallScore)
        for (day in summary.dailyResults) {
            assertEquals(day.studyScore + day.fitnessScore + day.sleepScore, day.totalScore)
        }
    }

    @Test
    fun gradeThresholdsAndConstructiveMessaging_matchSpecification() {
        assertEquals("A", DisciplineScoreCalculator.gradeFor(100))
        assertEquals("A", DisciplineScoreCalculator.gradeFor(90))
        assertEquals("B", DisciplineScoreCalculator.gradeFor(89))
        assertEquals("B", DisciplineScoreCalculator.gradeFor(80))
        assertEquals("C", DisciplineScoreCalculator.gradeFor(79))
        assertEquals("C", DisciplineScoreCalculator.gradeFor(70))
        assertEquals("D", DisciplineScoreCalculator.gradeFor(69))
        assertEquals("D", DisciplineScoreCalculator.gradeFor(60))
        assertEquals("F", DisciplineScoreCalculator.gradeFor(59))
        assertEquals("F", DisciplineScoreCalculator.gradeFor(0))

        val lowAssessment = DisciplineScoreCalculator.assessGrade(
            score = 49,
            hasAnyData = true,
            studyScore = 8,
            fitnessScore = 20,
            sleepScore = 21,
            hasSleepData = true
        )
        assertEquals("F", lowAssessment.grade)
        assertFalse(
            "Discouraging legacy copy must be replaced with constructive framing",
            lowAssessment.label.contains("Needs Focus Reset", ignoreCase = true)
        )
        assertTrue(lowAssessment.guidance.contains("Study & Focus"))
    }

    @Test
    fun progressPercentages_scaleEachPillarToItsOwnMaximum() {
        assertEquals(20, DisciplineScoreCalculator.progressPercent(8, 40))
        assertEquals(57, DisciplineScoreCalculator.progressPercent(20, 35))
        assertEquals(84, DisciplineScoreCalculator.progressPercent(21, 25))
        assertEquals(0, DisciplineScoreCalculator.progressPercent(0, 40))
        assertEquals(100, DisciplineScoreCalculator.progressPercent(40, 40))
    }

    @Test
    fun insightsDashboardLayout_containsReconciledScoreViewsAndRangeSelector() {
        val context: Context = ApplicationProvider.getApplicationContext()
        val root = LayoutInflater.from(context).inflate(R.layout.activity_insights_dashboard, null)

        assertNotNull(root.findViewById<TextView>(R.id.tv_synergy_score))
        assertNotNull(root.findViewById<TextView>(R.id.tvSynergyGradeBadge))
        assertNotNull(root.findViewById<TextView>(R.id.tvSynergyGradeExplanation))
        assertNotNull(root.findViewById<TextView>(R.id.tvScoreReconciliationNote))
        assertNotNull(root.findViewById<RadioButton>(R.id.rb_7_days))
        assertNotNull(root.findViewById<RadioButton>(R.id.rb_30_days))
        assertNotNull(root.findViewById<ProgressBar>(R.id.pbPillarScreen))
        assertNotNull(root.findViewById<ProgressBar>(R.id.pbPillarStep))
        assertNotNull(root.findViewById<ProgressBar>(R.id.pbPillarWorkout))
    }
}
