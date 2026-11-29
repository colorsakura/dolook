package com.example.dolook.pose.exercise

import com.example.dolook.pose.PoseLandmarks
import com.example.dolook.pose.PosePoint
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BurpeeDetectorTest {

    @Test
    fun `implements generic exercise detector contract`() {
        val detector: ExerciseDetector = newDetector()

        assertEquals("波比跳", detector.name)
        assertEquals(0, detector.repetitionCount)
    }

    @Test
    fun `initial pose is unknown with zero count`() {
        val detector = newDetector()

        val state = detector.update(standingPose(), 0L)

        assertEquals(0, state.repetitionCount)
        assertEquals(BurpeePhase.UNKNOWN, state.phase)
        assertFalse(state.handsOnFloor)
    }

    @Test
    fun `standing phase after stable standing pose`() {
        val detector = newDetector()
        val clock = FrameClock()

        val state = clock.feed(detector, standingPose(), STABLE_FRAMES)

        assertEquals(BurpeePhase.STANDING, state.phase)
        assertEquals(0, state.repetitionCount)
    }

    @Test
    fun `enters low phase after stable crouch`() {
        val detector = newDetector()
        val clock = FrameClock()
        clock.feed(detector, standingPose(), STABLE_FRAMES)

        val state = clock.feed(detector, squatPose(), STABLE_FRAMES)

        assertEquals(BurpeePhase.LOW, state.phase)
        assertFalse(state.handsOnFloor)
        assertTrue(state.legFoldRatio < 1f)
    }

    @Test
    fun `recognizes plank phase when hands are on the floor`() {
        val detector = newDetector()
        val clock = FrameClock()
        clock.feed(detector, standingPose(), STABLE_FRAMES)

        val state = clock.feed(detector, plankPose(), STABLE_FRAMES)

        assertEquals(BurpeePhase.PLANK, state.phase)
        assertTrue(state.handsOnFloor)
        assertTrue(state.isActive)
        assertEquals(0, state.repetitionCount)
    }

    @Test
    fun `counts one repetition after hands on floor and standing up`() {
        val detector = newDetector()
        val clock = FrameClock()

        clock.feed(detector, standingPose(), STABLE_FRAMES)
        clock.feed(detector, handsOnFloorPose(), STABLE_FRAMES)
        clock.feed(detector, plankPose(), STABLE_FRAMES)
        val state = clock.feed(detector, standingPose(), STABLE_FRAMES + 1)

        assertEquals(1, state.repetitionCount)
        assertEquals(BurpeePhase.STANDING, state.phase)
    }

    @Test
    fun `does not count a squat without hands on the floor`() {
        val detector = newDetector()
        val clock = FrameClock()

        clock.feed(detector, standingPose(), STABLE_FRAMES)
        clock.feed(detector, squatPose(), STABLE_FRAMES + 2)
        val state = clock.feed(detector, standingPose(), STABLE_FRAMES + 1)

        assertEquals(0, state.repetitionCount)
        assertEquals(BurpeePhase.STANDING, state.phase)
        assertNull(state.score)
    }

    @Test
    fun `full burpee with plank scores higher than crouch without plank`() {
        val fullDetector = newDetector()
        val fullClock = FrameClock()
        fullClock.feed(fullDetector, standingPose(), STABLE_FRAMES)
        fullClock.feed(fullDetector, handsOnFloorPose(), STABLE_FRAMES)
        fullClock.feed(fullDetector, plankPose(), STABLE_FRAMES)
        val fullState = fullClock.feed(fullDetector, standingPose(), STABLE_FRAMES + 1)

        val shallowDetector = newDetector()
        val shallowClock = FrameClock()
        shallowClock.feed(shallowDetector, standingPose(), STABLE_FRAMES)
        shallowClock.feed(shallowDetector, handsOnFloorPose(), STABLE_FRAMES)
        val shallowState = shallowClock.feed(shallowDetector, standingPose(), STABLE_FRAMES + 1)

        assertEquals(1, fullState.repetitionCount)
        assertEquals(100, fullState.score?.lastRepScore)
        assertEquals(1, shallowState.repetitionCount)
        assertEquals(50, shallowState.score?.lastRepScore)
        assertTrue(
            "平板阶段应显著提高得分",
            (fullState.score?.lastRepScore ?: 0) > (shallowState.score?.lastRepScore ?: 0),
        )
    }

    @Test
    fun `scores multiple repetitions consistently`() {
        val detector = newDetector()
        val clock = FrameClock()

        repeat(2) {
            clock.feed(detector, standingPose(), STABLE_FRAMES)
            clock.feed(detector, handsOnFloorPose(), STABLE_FRAMES)
            clock.feed(detector, plankPose(), STABLE_FRAMES)
            clock.feed(detector, standingPose(), STABLE_FRAMES + 1)
        }

        val state = detector.update(standingPose(), clock.time)
        assertEquals(2, state.score?.scoredReps)
        assertEquals(100, state.score?.averageScore)
    }

    @Test
    fun `does not count when hands touch the floor only briefly`() {
        val detector = newDetector()
        val clock = FrameClock()

        clock.feed(detector, standingPose(), STABLE_FRAMES)
        // 不足 stableFrames 的撑地帧不应被记为完整动作的一部分。
        clock.feed(detector, handsOnFloorPose(), STABLE_FRAMES - 1)
        clock.feed(detector, squatPose(), STABLE_FRAMES)
        val state = clock.feed(detector, standingPose(), STABLE_FRAMES + 1)

        assertEquals(0, state.repetitionCount)
    }

    @Test
    fun `counts multiple repetitions`() {
        val detector = newDetector()
        val clock = FrameClock()

        repeat(3) {
            clock.feed(detector, standingPose(), STABLE_FRAMES)
            clock.feed(detector, handsOnFloorPose(), STABLE_FRAMES)
            clock.feed(detector, plankPose(), STABLE_FRAMES)
            clock.feed(detector, standingPose(), STABLE_FRAMES)
        }

        assertEquals(3, detector.repetitionCount)
    }

    @Test
    fun `low visibility frames are ignored`() {
        val detector = newDetector()

        val invisible = standingPose().map { it.copy(visibility = 0.1f) }
        val state = detector.update(invisible, 0L)

        assertEquals("请让全身进入画面", state.feedback)
        assertEquals(BurpeePhase.UNKNOWN, state.phase)
    }

    @Test
    fun `reset clears count and phase`() {
        val detector = newDetector()
        val clock = FrameClock()

        clock.feed(detector, standingPose(), STABLE_FRAMES)
        clock.feed(detector, handsOnFloorPose(), STABLE_FRAMES)
        clock.feed(detector, standingPose(), STABLE_FRAMES + 1)
        assertEquals(1, detector.repetitionCount)

        detector.reset()

        assertEquals(0, detector.repetitionCount)
        assertEquals(BurpeePhase.UNKNOWN, detector.update(standingPose(), clock.time).phase)
    }

    private fun newDetector() = BurpeeDetector(
        minPhaseDurationMs = 0L,
        stableFrames = STABLE_FRAMES,
    )

    /** 顺序推进时间戳，模拟连续的相机帧。 */
    private class FrameClock {
        var time = 0L
            private set

        fun feed(detector: BurpeeDetector, pose: List<PosePoint>, frames: Int): BurpeeState {
            var state = BurpeeState()
            repeat(frames) {
                state = detector.update(pose, time)
                time += FRAME_INTERVAL_MS
            }
            return state
        }
    }

    /**
     * 直立姿势：肩宽 0.2，肩→髋垂直距离 0.22，髋→踝 0.40，
     * 因此 torsoRatio=1.1、legFoldRatio=2.0；双手自然下垂。
     */
    private fun standingPose(): List<PosePoint> = basePose().apply {
        this[PoseLandmarks.NOSE] = PosePoint(0.50f, 0.10f)
        this[PoseLandmarks.LEFT_SHOULDER] = PosePoint(0.40f, 0.30f)
        this[PoseLandmarks.RIGHT_SHOULDER] = PosePoint(0.60f, 0.30f)
        this[PoseLandmarks.LEFT_HIP] = PosePoint(0.42f, 0.52f)
        this[PoseLandmarks.RIGHT_HIP] = PosePoint(0.58f, 0.52f)
        this[PoseLandmarks.LEFT_KNEE] = PosePoint(0.43f, 0.72f)
        this[PoseLandmarks.RIGHT_KNEE] = PosePoint(0.57f, 0.72f)
        this[PoseLandmarks.LEFT_ANKLE] = PosePoint(0.45f, 0.92f)
        this[PoseLandmarks.RIGHT_ANKLE] = PosePoint(0.55f, 0.92f)
        this[PoseLandmarks.LEFT_WRIST] = PosePoint(0.34f, 0.54f)
        this[PoseLandmarks.RIGHT_WRIST] = PosePoint(0.66f, 0.54f)
    }

    /**
     * 下蹲姿势：肩宽 0.24，肩→髋 0.20，髋→踝 0.22，
     * 因此 torsoRatio≈0.83、legFoldRatio≈0.92；双手仍在胸前。
     */
    private fun squatPose(): List<PosePoint> = basePose().apply {
        this[PoseLandmarks.NOSE] = PosePoint(0.50f, 0.36f)
        this[PoseLandmarks.LEFT_SHOULDER] = PosePoint(0.38f, 0.50f)
        this[PoseLandmarks.RIGHT_SHOULDER] = PosePoint(0.62f, 0.50f)
        this[PoseLandmarks.LEFT_HIP] = PosePoint(0.42f, 0.70f)
        this[PoseLandmarks.RIGHT_HIP] = PosePoint(0.58f, 0.70f)
        this[PoseLandmarks.LEFT_KNEE] = PosePoint(0.45f, 0.82f)
        this[PoseLandmarks.RIGHT_KNEE] = PosePoint(0.55f, 0.82f)
        this[PoseLandmarks.LEFT_ANKLE] = PosePoint(0.47f, 0.92f)
        this[PoseLandmarks.RIGHT_ANKLE] = PosePoint(0.53f, 0.92f)
        this[PoseLandmarks.LEFT_WRIST] = PosePoint(0.36f, 0.60f)
        this[PoseLandmarks.RIGHT_WRIST] = PosePoint(0.64f, 0.60f)
    }

    /** 下蹲撑地：在 [squatPose] 基础上把双手放到膝盖以下。 */
    private fun handsOnFloorPose(): List<PosePoint> = squatPose().toMutableList().apply {
        this[PoseLandmarks.LEFT_WRIST] = PosePoint(0.28f, 0.88f)
        this[PoseLandmarks.RIGHT_WRIST] = PosePoint(0.72f, 0.88f)
    }

    /**
     * 平板支撑：肩宽 0.24，肩→髋 0.04、髋→踝 -0.02，
     * 躯干接近水平（torsoRatio≈0.17），双手撑在肩下。
     */
    private fun plankPose(): List<PosePoint> = basePose().apply {
        this[PoseLandmarks.NOSE] = PosePoint(0.50f, 0.60f)
        this[PoseLandmarks.LEFT_SHOULDER] = PosePoint(0.38f, 0.66f)
        this[PoseLandmarks.RIGHT_SHOULDER] = PosePoint(0.62f, 0.66f)
        this[PoseLandmarks.LEFT_HIP] = PosePoint(0.42f, 0.70f)
        this[PoseLandmarks.RIGHT_HIP] = PosePoint(0.58f, 0.70f)
        this[PoseLandmarks.LEFT_KNEE] = PosePoint(0.45f, 0.72f)
        this[PoseLandmarks.RIGHT_KNEE] = PosePoint(0.55f, 0.72f)
        this[PoseLandmarks.LEFT_ANKLE] = PosePoint(0.47f, 0.68f)
        this[PoseLandmarks.RIGHT_ANKLE] = PosePoint(0.53f, 0.68f)
        this[PoseLandmarks.LEFT_WRIST] = PosePoint(0.30f, 0.88f)
        this[PoseLandmarks.RIGHT_WRIST] = PosePoint(0.70f, 0.88f)
    }

    private fun basePose(): MutableList<PosePoint> =
        MutableList(PoseLandmarks.COUNT) { PosePoint(0.5f, 0.5f) }

    private companion object {
        const val STABLE_FRAMES = 3
        const val FRAME_INTERVAL_MS = 50L
    }
}
