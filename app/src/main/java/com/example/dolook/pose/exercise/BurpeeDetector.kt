package com.example.dolook.pose.exercise

import com.example.dolook.pose.PoseLandmarks
import com.example.dolook.pose.PosePoint
import java.util.Locale
import kotlin.math.abs

/** 波比跳所处的动作阶段。 */
enum class BurpeePhase {
    /** 尚未识别到有效姿态。 */
    UNKNOWN,

    /** 身体直立、准备下蹲的起始/结束姿势。 */
    STANDING,

    /** 下蹲或俯身，重心明显降低。 */
    LOW,

    /** 双手撑地、躯干接近水平的平板阶段。 */
    PLANK,
}

/**
 * 一次检测输出：计数、阶段、量化指标与给用户的提示。
 *
 * @param repetitionCount 已完成的完整波比跳次数。
 * @param phase 当前动作阶段。
 * @param legFoldRatio 髋到踝的垂直距离 / 肩宽，用于衡量身体是否降到低位。
 * @param torsoRatio 肩到髋的垂直距离 / 肩宽，用于衡量躯干是否接近水平。
 * @param handsOnFloor 双手是否已撑到膝盖以下且身体处于低位。
 * @param feedback 面向用户的实时提示。
 * @param score 本次训练的评分汇总，尚未完成动作时为 null。
 */
data class BurpeeState(
    override val repetitionCount: Int = 0,
    val phase: BurpeePhase = BurpeePhase.UNKNOWN,
    val legFoldRatio: Float = 0f,
    val torsoRatio: Float = 0f,
    val handsOnFloor: Boolean = false,
    override val feedback: String = "准备开始",
    override val score: ScoreSummary? = null,
) : ExerciseState {

    /** 平板支撑阶段视为动作到位。 */
    override val isActive: Boolean
        get() = phase == BurpeePhase.PLANK

    override val detail: String
        get() = String.format(
            Locale.US,
            "屈腿比例 %.2f · 撑地 %s",
            legFoldRatio,
            if (handsOnFloor) "是" else "否",
        )
}

/**
 * 波比跳动作检测器（纯逻辑，可在 JVM 上单元测试）。
 *
 * 判定思路：
 * - 以肩宽作为尺度归一化基准，消除人物远近造成的差异；
 * - 用「髋到踝的垂直距离 / 肩宽」判断身体是否降到了低位；
 * - 用「双手是否低于膝盖」判断是否双手撑地；
 * - 用「肩到髋的垂直距离 / 肩宽」判断躯干是否接近水平，从而识别平板阶段；
 * - 只有完整经历过一次「双手撑地 → 站直」才计一次数，普通深蹲不会误计数。
 *
 * 状态机：`UNKNOWN/STANDING → LOW → (PLANK) → STANDING`，每次回到直立姿势计数 +1。
 * 采用「连续稳定帧 + 最小相位持续时间」防抖，避免关键点抖动造成误计数。
 *
 * 与 [JumpingJackDetector] 一样，该方法假设人物正面朝向相机；侧身时肩宽测量
 * 不可靠，会暂停判定并提示「请让全身进入画面」。所有方法非线程安全，请在同一个
 * 线程上调用。
 */
class BurpeeDetector(
    /** 关键点可见度低于该值时视为不可用。 */
    private val minVisibility: Float = 0.5f,
    /** 躯干垂直比例达到该值，且腿部伸展，视为直立姿势。 */
    private val standingTorsoRatio: Float = 0.65f,
    /** 腿部伸展比例达到该值，视为直立姿势。 */
    private val standingLegRatio: Float = 1.15f,
    /** 腿部伸展比例低于该值，视为身体降到低位。与 [standingLegRatio] 之间留出回差。 */
    private val lowLegRatio: Float = 1.0f,
    /** 躯干垂直比例低于该值，视为躯干接近水平（平板）。 */
    private val plankTorsoRatio: Float = 0.45f,
    /** 手腕低于膝盖的容差，以肩宽的比例表示。 */
    private val handKneeMarginRatio: Float = 0.10f,
    /** 相邻两次相位切换之间的最小间隔，防止高频抖动。 */
    private val minPhaseDurationMs: Long = 250L,
    /** 需要连续满足判据的帧数，达到后才切换相位。 */
    private val stableFrames: Int = 3,
) : ExerciseDetector {

    override val name: String = "波比跳"

    override var repetitionCount: Int = 0
        private set

    private var phase = BurpeePhase.UNKNOWN
    private var lastPhaseChangeMs: Long? = null
    private var lowStreak = 0
    private var standStreak = 0
    private var floorStreak = 0

    /** 本次低位阶段中是否稳定地出现过「双手撑地」。 */
    private var sawHandsOnFloor = false

    private var legFoldRatio = 0f
    private var torsoRatio = 0f
    private var handsOnFloor = false

    /** 每次动作完成后归档得分，并在本次重复内保留最高质量帧。 */
    private val scorer = RepScorer()

    /** 清空计数与内部状态。 */
    override fun reset() {
        repetitionCount = 0
        phase = BurpeePhase.UNKNOWN
        lastPhaseChangeMs = null
        lowStreak = 0
        standStreak = 0
        floorStreak = 0
        sawHandsOnFloor = false
        legFoldRatio = 0f
        torsoRatio = 0f
        handsOnFloor = false
        scorer.reset()
    }

    /**
     * 用一帧姿态更新检测器。
     *
     * @param points 33 个归一化关键点；数量不足或关键点不可见时返回等待提示。
     * @param timestampMs 该帧的时间戳（毫秒，需单调递增）。
     */
    override fun update(points: List<PosePoint>, timestampMs: Long): BurpeeState {
        val metrics = measure(points)
        if (metrics == null) {
            lowStreak = 0
            standStreak = 0
            floorStreak = 0
            handsOnFloor = false
            return state("请让全身进入画面")
        }

        legFoldRatio = metrics.legFoldRatio
        torsoRatio = metrics.torsoRatio
        handsOnFloor = metrics.handsBelowKnees && metrics.bodyLow
        scorer.sample(qualityOf(metrics))

        val standingPose = metrics.torsoRatio >= standingTorsoRatio &&
            metrics.legFoldRatio >= standingLegRatio &&
            !metrics.handsBelowKnees
        val plankPose = metrics.torsoRatio <= plankTorsoRatio && handsOnFloor

        lowStreak = if (metrics.bodyLow) lowStreak + 1 else 0
        standStreak = if (standingPose) standStreak + 1 else 0
        floorStreak = if (handsOnFloor) floorStreak + 1 else 0
        if (floorStreak >= stableFrames) sawHandsOnFloor = true

        val canTransition = lastPhaseChangeMs
            ?.let { timestampMs - it >= minPhaseDurationMs }
            ?: true
        when (phase) {
            BurpeePhase.UNKNOWN,
            BurpeePhase.STANDING -> when {
                standingPose && standStreak >= stableFrames && canTransition -> {
                    phase = BurpeePhase.STANDING
                    lastPhaseChangeMs = timestampMs
                }

                metrics.bodyLow && lowStreak >= stableFrames && canTransition -> {
                    phase = BurpeePhase.LOW
                    lastPhaseChangeMs = timestampMs
                }
            }

            BurpeePhase.LOW -> when {
                standingPose && standStreak >= stableFrames && canTransition -> {
                    finishRepetition(timestampMs)
                }
            }

            BurpeePhase.PLANK -> when {
                standingPose && standStreak >= stableFrames && canTransition -> {
                    finishRepetition(timestampMs)
                }

                // 双手离开地面但身体仍处于低位：回到下蹲阶段，不计完整次数。
                else -> if (!plankPose && metrics.bodyLow) phase = BurpeePhase.LOW
            }
        }

        // 刚进入低位时若已同时满足平板判据，直接切到 PLANK，避免多等一帧。
        if (phase == BurpeePhase.LOW && plankPose) {
            phase = BurpeePhase.PLANK
        }

        return state(feedbackFor(standingPose, handsOnFloor, plankPose))
    }

    private fun finishRepetition(timestampMs: Long) {
        if (sawHandsOnFloor) {
            repetitionCount++
            scorer.finishRepetition()
        } else {
            // 未撑地、未形成完整波比跳：不计入评分序列。
            scorer.discardCurrentRepetition()
        }
        sawHandsOnFloor = false
        phase = BurpeePhase.STANDING
        lastPhaseChangeMs = timestampMs
    }

    private fun feedbackFor(
        standingPose: Boolean,
        handsOnFloor: Boolean,
        plankPose: Boolean,
    ): String = when (phase) {
        BurpeePhase.UNKNOWN -> "准备开始"
        BurpeePhase.STANDING -> "下蹲，双手撑地"
        BurpeePhase.LOW,
        BurpeePhase.PLANK -> when {
            standingPose -> "站起，完成一次"
            plankPose -> "平板到位，收腿站起"
            !handsOnFloor -> "双手撑到地面"
            else -> "撑地，双脚后跳"
        }
    }

    private fun state(feedback: String) = BurpeeState(
        repetitionCount = repetitionCount,
        phase = phase,
        legFoldRatio = legFoldRatio,
        torsoRatio = torsoRatio,
        handsOnFloor = handsOnFloor,
        feedback = feedback,
        score = scorer.summary(),
    )

    /**
     * 把一帧姿态换算成 0…1 的动作质量。
     *
     * - 平板（50%）：躯干越接近水平、且持续到「双手撑地」的帧，得分越高；
     *   这是区分「完整波比跳」与「下蹲摸地」的关键，因此权重最大；
     * - 下蹲深度（25%）：髋到踝的垂直距离越接近低位阈值，得分越高；
     * - 撑地（15%）：双手是否都落到膝盖以下；
     * - 对称（10%）：左右手腕高度差越小，双手越同步。
     *
     * 权重合计为 1，动作做满（平板到位、撑地、左右对称）时为 100 分。
     */
    private fun qualityOf(metrics: Metrics): Float {
        val depthSpan = (standingLegRatio - lowLegRatio).coerceAtLeast(MIN_SCORE_SPAN)
        val depth = ((standingLegRatio - metrics.legFoldRatio) / depthSpan)
            .coerceIn(0f, 1f)
        val hands = if (metrics.handsBelowKnees && metrics.bodyLow) 1f else 0f
        val plankSpan = (standingTorsoRatio - plankTorsoRatio).coerceAtLeast(MIN_SCORE_SPAN)
        val plank = ((standingTorsoRatio - metrics.torsoRatio) / plankSpan)
            .coerceIn(0f, 1f)
        val symmetry = (1f - metrics.wristYDifference / metrics.shoulderSeparation)
            .coerceIn(0f, 1f)
        return WEIGHT_PLANK * plank +
            WEIGHT_DEPTH * depth +
            WEIGHT_HANDS * hands +
            WEIGHT_SYMMETRY * symmetry
    }

    private fun measure(points: List<PosePoint>): Metrics? {
        if (points.size < PoseLandmarks.COUNT) return null

        val leftShoulder = points[PoseLandmarks.LEFT_SHOULDER]
        val rightShoulder = points[PoseLandmarks.RIGHT_SHOULDER]
        val leftHip = points[PoseLandmarks.LEFT_HIP]
        val rightHip = points[PoseLandmarks.RIGHT_HIP]
        val leftKnee = points[PoseLandmarks.LEFT_KNEE]
        val rightKnee = points[PoseLandmarks.RIGHT_KNEE]
        val leftAnkle = points[PoseLandmarks.LEFT_ANKLE]
        val rightAnkle = points[PoseLandmarks.RIGHT_ANKLE]
        val leftWrist = points[PoseLandmarks.LEFT_WRIST]
        val rightWrist = points[PoseLandmarks.RIGHT_WRIST]

        val required = listOf(
            leftShoulder, rightShoulder,
            leftHip, rightHip,
            leftKnee, rightKnee,
            leftAnkle, rightAnkle,
            leftWrist, rightWrist,
        )
        if (required.any { it.visibility < minVisibility }) return null

        // 用水平间距而非欧氏距离，避免图像宽高比导致的尺度失真。
        val shoulderSeparation = abs(leftShoulder.x - rightShoulder.x)
        if (shoulderSeparation < MIN_SHOULDER_SEPARATION) return null

        val shoulderMidY = (leftShoulder.y + rightShoulder.y) / 2f
        val hipMidY = (leftHip.y + rightHip.y) / 2f
        val ankleMidY = (leftAnkle.y + rightAnkle.y) / 2f

        // 肩到髋的垂直距离：直立时明显为正（y 向下），躯干水平时趋近于 0。
        val torsoRatio = (hipMidY - shoulderMidY) / shoulderSeparation
        // 髋到踝的垂直距离：直立时最大，下蹲/平板时明显缩小。
        val legFoldRatio = (ankleMidY - hipMidY) / shoulderSeparation

        val handKneeMargin = handKneeMarginRatio * shoulderSeparation
        val handsBelowKnees =
            leftWrist.y >= leftKnee.y - handKneeMargin &&
                rightWrist.y >= rightKnee.y - handKneeMargin

        val bodyLow = legFoldRatio <= lowLegRatio
        val wristYDifference = abs(leftWrist.y - rightWrist.y)

        return Metrics(
            torsoRatio = torsoRatio,
            legFoldRatio = legFoldRatio,
            bodyLow = bodyLow,
            handsBelowKnees = handsBelowKnees,
            wristYDifference = wristYDifference,
            shoulderSeparation = shoulderSeparation,
        )
    }

    private data class Metrics(
        val torsoRatio: Float,
        val legFoldRatio: Float,
        val bodyLow: Boolean,
        val handsBelowKnees: Boolean,
        val wristYDifference: Float,
        val shoulderSeparation: Float,
    )

    private companion object {
        /** 肩宽过窄说明人物侧身或距离过远，此时测量不可靠。 */
        const val MIN_SHOULDER_SEPARATION = 0.02f

        /** 平板 / 下蹲深度 / 撑地 / 左右对称在总分中的权重，合计为 1。 */
        const val WEIGHT_PLANK = 0.50f
        const val WEIGHT_DEPTH = 0.25f
        const val WEIGHT_HANDS = 0.15f
        const val WEIGHT_SYMMETRY = 0.10f

        /** 防止阈值配置异常时除以 0。 */
        const val MIN_SCORE_SPAN = 0.01f
    }
}
