package com.focusguardpro.app.insights

import kotlin.math.roundToInt

/**
 * Single authoritative calculation engine for Discipline Insights.
 *
 * Scoring model (100 points total):
 * - Study & Focus:    0–40 points (Study Effort 0–26 + Distraction Hygiene 0–14)
 * - Fitness Tracker:  0–35 points (Daily Steps 0–23 + Genuine Exercise Sets 0–12)
 * - Sleep & Recovery: 0–25 points (Clinical sleep recovery score scaled to 0–25)
 *
 * Reconciliation guarantee:
 * - When sleep data exists for at least one day in the selected period, the period headline
 *   equals `avgStudyScore + avgFitnessScore + avgSleepScore` with zero rounding or denominator drift.
 * - When no sleep records exist in the period, sleep is NOT fabricated (`avgSleepScore = 0`,
 *   `hasSleepData = false`) and the headline explicitly reports the scaled score across the 75
 *   tracked points (`avgStudyScore + avgFitnessScore` out of 75), or `0` when no data exists at all.
 */
object DisciplineScoreCalculator {

    const val STUDY_MAX_POINTS = 40
    const val FITNESS_MAX_POINTS = 35
    const val SLEEP_MAX_POINTS = 25
    const val TRACKED_WITHOUT_SLEEP_MAX_POINTS = STUDY_MAX_POINTS + FITNESS_MAX_POINTS // 75
    const val TOTAL_MAX_POINTS = STUDY_MAX_POINTS + FITNESS_MAX_POINTS + SLEEP_MAX_POINTS // 100
    const val STUDY_TARGET_MINUTES = 360

    data class DayScoreInput(
        val dateStr: String,
        val studyMinutes: Int,
        val distractMinutes: Int,
        val totalScreenMinutes: Int,
        val hasCategorySplit: Boolean,
        val steps: Int,
        val stepGoal: Int,
        val genuineExerciseSets: Int,
        val sleepQualityScore: Int?,
        val hasValidSleep: Boolean
    )

    data class DayScoreResult(
        val dateStr: String,
        val studyScore: Int,
        val fitnessScore: Int,
        val sleepScore: Int,
        val hasSleep: Boolean,
        val hasActivityData: Boolean,
        val totalScore: Int,
        val isScaledWithoutSleep: Boolean
    )

    data class GradeAssessment(
        val grade: String,
        val label: String,
        val guidance: String
    )

    data class PeriodScoreSummary(
        val periodDays: Int,
        val overallScore: Int,
        val studyScore: Int,
        val fitnessScore: Int,
        val sleepScore: Int,
        val trackedSleepNights: Int,
        val hasAnyData: Boolean,
        val isScaledWithoutSleep: Boolean,
        val gradeAssessment: GradeAssessment,
        val reconciliationNote: String,
        val dailyResults: List<DayScoreResult>
    )

    /**
     * Study & Focus pillar (0–40 points).
     * Never fabricates points on days with zero screen/study records.
     */
    fun computeStudyAndFocusScore(
        studyMins: Int,
        distractMins: Int,
        totalScreenMins: Int,
        hasCategorySplit: Boolean
    ): Int {
        val safeStudy = studyMins.coerceAtLeast(0)
        val safeDistract = distractMins.coerceAtLeast(0)
        val safeTotal = totalScreenMins.coerceAtLeast(0)

        if (hasCategorySplit) {
            val studyPts = ((safeStudy.toFloat() / STUDY_TARGET_MINUTES.toFloat()) * 26f)
                .roundToInt()
                .coerceIn(0, 26)
            val distractPts = when {
                safeDistract <= 30 -> 14
                safeDistract <= 60 -> 11
                safeDistract <= 90 -> 8
                safeDistract <= 120 -> 5
                else -> (5 - ((safeDistract - 120) / 20)).coerceIn(0, 5)
            }
            return (studyPts + distractPts).coerceIn(0, STUDY_MAX_POINTS)
        }

        // No category split and no screen-time data recorded at all -> do not fabricate points.
        if (safeTotal <= 0) return 0

        // Legacy fallback (>10 days ago where only total screen time rollup exists).
        return when {
            safeTotal <= 360 -> 30
            safeTotal <= 480 -> 26
            else -> (26 - ((safeTotal - 480) / 30) * 4).coerceIn(8, 26)
        }
    }

    /**
     * Fitness Tracker pillar (0–35 points).
     * Combines Daily Steps (0–23 pts) + Genuine Daily Exercise Sets (0–12 pts).
     */
    fun computeFitnessTrackerScore(
        steps: Int,
        stepGoal: Int,
        genuineExerciseSets: Int
    ): Int {
        val safeSteps = steps.coerceAtLeast(0)
        val safeSets = genuineExerciseSets.coerceAtLeast(0)
        if (safeSteps == 0 && safeSets == 0) return 0

        val safeGoal = stepGoal.coerceAtLeast(1000)
        val stepRatio = safeSteps.toFloat() / safeGoal.toFloat()
        val stepPts = (stepRatio * 23f).roundToInt().coerceIn(0, 23)
        val setPts = when {
            safeSets >= 4 -> 12
            safeSets == 3 -> 10
            safeSets == 2 -> 7
            safeSets == 1 -> 4
            stepRatio >= 1.50f -> 3
            stepRatio >= 1.25f -> 2
            else -> 0
        }
        val total = (stepPts + setPts).coerceIn(0, FITNESS_MAX_POINTS)
        return if (safeSets == 0) total.coerceAtMost(26) else total
    }

    /**
     * Clinical Sleep & Recovery pillar (0–25 points).
     * Returns 0 when sleep is missing/untracked; never fabricates sleep points.
     */
    fun computeSleepRecoveryScore(sleepQualityScore: Int?, hasValidSleep: Boolean): Int {
        if (!hasValidSleep || sleepQualityScore == null || sleepQualityScore <= 0) return 0
        return ((sleepQualityScore.coerceIn(0, 100) * SLEEP_MAX_POINTS.toFloat()) / 100f)
            .roundToInt()
            .coerceIn(1, SLEEP_MAX_POINTS)
    }

    /**
     * Computes a single day's authoritative pillar scores and daily total.
     */
    fun computeDay(input: DayScoreInput): DayScoreResult {
        val studyScore = computeStudyAndFocusScore(
            studyMins = input.studyMinutes,
            distractMins = input.distractMinutes,
            totalScreenMins = input.totalScreenMinutes,
            hasCategorySplit = input.hasCategorySplit
        )
        val fitnessScore = computeFitnessTrackerScore(
            steps = input.steps,
            stepGoal = input.stepGoal,
            genuineExerciseSets = input.genuineExerciseSets
        )
        val sleepScore = computeSleepRecoveryScore(
            sleepQualityScore = input.sleepQualityScore,
            hasValidSleep = input.hasValidSleep
        )
        val hasSleep = input.hasValidSleep && sleepScore > 0
        val hasActivity = input.hasCategorySplit ||
            input.totalScreenMinutes > 0 ||
            input.steps > 0 ||
            input.genuineExerciseSets > 0 ||
            hasSleep

        val dayTotal = when {
            !hasActivity -> 0
            hasSleep -> (studyScore + fitnessScore + sleepScore).coerceIn(0, TOTAL_MAX_POINTS)
            else -> (((studyScore + fitnessScore) * 100f) / TRACKED_WITHOUT_SLEEP_MAX_POINTS.toFloat())
                .roundToInt()
                .coerceIn(0, TOTAL_MAX_POINTS)
        }

        return DayScoreResult(
            dateStr = input.dateStr,
            studyScore = studyScore,
            fitnessScore = fitnessScore,
            sleepScore = sleepScore,
            hasSleep = hasSleep,
            hasActivityData = hasActivity,
            totalScore = dayTotal,
            isScaledWithoutSleep = hasActivity && !hasSleep
        )
    }

    /**
     * Computes one authoritative period summary so headline score, ring progress,
     * component breakdown, and grade ALWAYS reconcile identically.
     */
    fun computePeriodSummary(days: List<DayScoreInput>): PeriodScoreSummary {
        if (days.isEmpty()) {
            val emptyGrade = assessGrade(
                score = 0,
                hasAnyData = false,
                studyScore = 0,
                fitnessScore = 0,
                sleepScore = 0,
                hasSleepData = false
            )
            return PeriodScoreSummary(
                periodDays = 0,
                overallScore = 0,
                studyScore = 0,
                fitnessScore = 0,
                sleepScore = 0,
                trackedSleepNights = 0,
                hasAnyData = false,
                isScaledWithoutSleep = false,
                gradeAssessment = emptyGrade,
                reconciliationNote = "No tracking data recorded for this period yet.",
                dailyResults = emptyList()
            )
        }

        val dailyResults = days.map { computeDay(it) }
        val denom = dailyResults.size.toDouble()
        val hasAnyData = dailyResults.any { it.hasActivityData }

        val avgStudy = (dailyResults.sumOf { it.studyScore } / denom)
            .roundToInt()
            .coerceIn(0, STUDY_MAX_POINTS)
        val avgFitness = (dailyResults.sumOf { it.fitnessScore } / denom)
            .roundToInt()
            .coerceIn(0, FITNESS_MAX_POINTS)

        val sleepDays = dailyResults.filter { it.hasSleep }
        val trackedSleepNights = sleepDays.size
        val hasSleepData = trackedSleepNights > 0
        val avgSleep = if (hasSleepData) {
            (sleepDays.sumOf { it.sleepScore } / trackedSleepNights.toDouble())
                .roundToInt()
                .coerceIn(0, SLEEP_MAX_POINTS)
        } else {
            0
        }

        val isScaledWithoutSleep = hasAnyData && !hasSleepData
        val overallScore = when {
            !hasAnyData -> 0
            hasSleepData -> (avgStudy + avgFitness + avgSleep).coerceIn(0, TOTAL_MAX_POINTS)
            else -> (((avgStudy + avgFitness) * 100f) / TRACKED_WITHOUT_SLEEP_MAX_POINTS.toFloat())
                .roundToInt()
                .coerceIn(0, TOTAL_MAX_POINTS)
        }

        val gradeAssessment = assessGrade(
            score = overallScore,
            hasAnyData = hasAnyData,
            studyScore = avgStudy,
            fitnessScore = avgFitness,
            sleepScore = avgSleep,
            hasSleepData = hasSleepData
        )

        val reconciliationNote = when {
            !hasAnyData ->
                "Start logging study sessions, steps, or sleep to build your ${dailyResults.size}-day score."
            hasSleepData && trackedSleepNights < dailyResults.size ->
                "$avgStudy + $avgFitness + $avgSleep = $overallScore/100 · Sleep avg from $trackedSleepNights/${dailyResults.size} tracked nights"
            hasSleepData ->
                "$avgStudy + $avgFitness + $avgSleep = $overallScore/100 · ${dailyResults.size}-day balanced average"
            else ->
                "${avgStudy + avgFitness}/75 tracked pts scaled to $overallScore/100 · Sleep not logged yet"
        }

        return PeriodScoreSummary(
            periodDays = dailyResults.size,
            overallScore = overallScore,
            studyScore = avgStudy,
            fitnessScore = avgFitness,
            sleepScore = avgSleep,
            trackedSleepNights = trackedSleepNights,
            hasAnyData = hasAnyData,
            isScaledWithoutSleep = isScaledWithoutSleep,
            gradeAssessment = gradeAssessment,
            reconciliationNote = reconciliationNote,
            dailyResults = dailyResults
        )
    }

    /**
     * Preserves standard A/B/C/D/F grade boundaries while replacing discouraging wording
     * with constructive, data-driven guidance pointing to the highest-leverage pillar.
     */
    fun gradeFor(score: Int): String = when {
        score >= 90 -> "A"
        score >= 80 -> "B"
        score >= 70 -> "C"
        score >= 60 -> "D"
        else -> "F"
    }

    fun assessGrade(
        score: Int,
        hasAnyData: Boolean,
        studyScore: Int,
        fitnessScore: Int,
        sleepScore: Int,
        hasSleepData: Boolean
    ): GradeAssessment {
        if (!hasAnyData) {
            return GradeAssessment(
                grade = "—",
                label = "No Data Yet",
                guidance = "Record study time, daily steps, or overnight sleep to calculate your discipline score."
            )
        }

        val grade = gradeFor(score)
        val label = when {
            score >= 90 -> "Peak Consistency"
            score >= 80 -> "Strong Momentum"
            score >= 70 -> "Steady Progress"
            score >= 60 -> "Developing Habit"
            score >= 45 -> "Building Baseline"
            else -> "Early Baseline"
        }

        val studyPct = studyScore.toFloat() / STUDY_MAX_POINTS.toFloat()
        val fitnessPct = fitnessScore.toFloat() / FITNESS_MAX_POINTS.toFloat()
        val sleepPct = if (hasSleepData) sleepScore.toFloat() / SLEEP_MAX_POINTS.toFloat() else Float.MAX_VALUE

        val guidance = when {
            score >= 90 -> "All pillars are performing strongly. Keep your study, movement, and sleep rhythm steady."
            studyPct <= fitnessPct && studyPct <= sleepPct ->
                "Top opportunity: Study & Focus ($studyScore/40). Add a focused study block and keep distracting apps under 30–60m."
            fitnessPct <= studyPct && fitnessPct <= sleepPct ->
                "Top opportunity: Fitness Tracker ($fitnessScore/35). Close your daily step goal or log a short calisthenics set."
            hasSleepData ->
                "Top opportunity: Sleep & Recovery ($sleepScore/25). Aim for 7–9h of consistent, uninterrupted sleep."
            else ->
                "Log overnight sleep in Daily Notebook to unlock the full 100-point three-pillar score."
        }

        return GradeAssessment(grade = grade, label = label, guidance = guidance)
    }

    fun progressPercent(earned: Int, maxPoints: Int): Int {
        if (maxPoints <= 0) return 0
        return ((earned.coerceIn(0, maxPoints) * 100f) / maxPoints.toFloat())
            .roundToInt()
            .coerceIn(0, 100)
    }
}
