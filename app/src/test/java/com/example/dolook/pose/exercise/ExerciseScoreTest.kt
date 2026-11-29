package com.example.dolook.pose.exercise

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ExerciseScoreTest {

    @Test
    fun `maps scores to grades at the documented thresholds`() {
        assertEquals(ScoreGrade.NEEDS_WORK, ScoreGrade.of(0))
        assertEquals(ScoreGrade.NEEDS_WORK, ScoreGrade.of(59))
        assertEquals(ScoreGrade.FAIR, ScoreGrade.of(60))
        assertEquals(ScoreGrade.FAIR, ScoreGrade.of(74))
        assertEquals(ScoreGrade.GOOD, ScoreGrade.of(75))
        assertEquals(ScoreGrade.GOOD, ScoreGrade.of(89))
        assertEquals(ScoreGrade.EXCELLENT, ScoreGrade.of(90))
        assertEquals(ScoreGrade.EXCELLENT, ScoreGrade.of(100))
    }

    @Test
    fun `summary is null before the first scored repetition`() {
        assertNull(RepScorer().summary())
    }

    @Test
    fun `keeps the best frame quality within a repetition`() {
        val scorer = RepScorer()

        scorer.sample(0.4f)
        scorer.sample(0.8f)
        scorer.sample(0.6f)
        scorer.finishRepetition()

        assertEquals(80, scorer.summary()?.lastRepScore)
    }

    @Test
    fun `averages scored repetitions and tracks the best one`() {
        val scorer = RepScorer()

        scorer.sample(1f)
        scorer.finishRepetition()
        scorer.sample(0.5f)
        scorer.finishRepetition()

        val summary = scorer.summary()
        assertEquals(2, summary?.scoredReps)
        assertEquals(50, summary?.lastRepScore)
        assertEquals(75, summary?.averageScore)
        assertEquals(100, summary?.bestScore)
        assertEquals(ScoreGrade.NEEDS_WORK, summary?.lastGrade)
    }

    @Test
    fun `discarded repetition does not enter the score list`() {
        val scorer = RepScorer()

        scorer.sample(0.9f)
        scorer.discardCurrentRepetition()
        scorer.sample(0.6f)
        scorer.finishRepetition()

        val summary = scorer.summary()
        assertEquals(1, summary?.scoredReps)
        assertEquals(60, summary?.lastRepScore)
    }

    @Test
    fun `clamps out of range samples`() {
        val scorer = RepScorer()

        scorer.sample(2f)
        scorer.finishRepetition()
        scorer.sample(-1f)
        scorer.finishRepetition()

        assertEquals(0, scorer.summary()?.lastRepScore)
    }

    @Test
    fun `reset clears scores`() {
        val scorer = RepScorer()

        scorer.sample(0.8f)
        scorer.finishRepetition()
        scorer.reset()

        assertNull(scorer.summary())
        assertEquals(0, scorer.scoredReps)
    }
}
