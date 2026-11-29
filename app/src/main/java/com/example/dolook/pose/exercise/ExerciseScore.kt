package com.example.dolook.pose.exercise

import kotlin.math.roundToInt

/**
 * 动作评分等级。
 *
 * 把 0–100 的得分压缩成四档，供 UI 快速传达「这次做得怎么样」；
 * 分数本身仍然保留，避免只给一个模糊的等级而丢失进步幅度。
 */
enum class ScoreGrade(val label: String) {
    /** 动作幅度、到位程度都很好。 */
    EXCELLENT("优秀"),

    /** 动作基本到位，仍有少量提升空间。 */
    GOOD("良好"),

    /** 完成了动作，但幅度或关键细节不足。 */
    FAIR("及格"),

    /** 动作质量明显不足，建议放慢速度重做。 */
    NEEDS_WORK("待改进");

    companion object {
        /** 及格线。 */
        const val FAIR_MIN = 60

        /** 良好线。 */
        const val GOOD_MIN = 75

        /** 优秀线。 */
        const val EXCELLENT_MIN = 90

        /** 把 0–100 的得分映射为等级。 */
        fun of(score: Int): ScoreGrade = when {
            score >= EXCELLENT_MIN -> EXCELLENT
            score >= GOOD_MIN -> GOOD
            score >= FAIR_MIN -> FAIR
            else -> NEEDS_WORK
        }
    }
}

/**
 * 一次训练中的评分汇总。
 *
 * @param lastRepScore 最近完成的一次动作得分（0–100）。
 * @param averageScore 本次训练所有已评分动作的平均分（0–100）。
 * @param bestScore 本次训练的最高单次得分（0–100）。
 * @param scoredReps 已参与评分的动作次数。
 */
data class ScoreSummary(
    val lastRepScore: Int,
    val averageScore: Int,
    val bestScore: Int,
    val scoredReps: Int,
) {
    /** 最近一次动作的等级。 */
    val lastGrade: ScoreGrade
        get() = ScoreGrade.of(lastRepScore)
}

/**
 * 单次训练的评分器（纯逻辑，可在 JVM 上单元测试）。
 *
 * 检测器在每一帧把「当前帧的动作质量」（0…1）交给 [sample]，评分器只保留
 * 本次重复中的最高质量；一次完整动作结束时调用 [finishRepetition] 归档为
 * 0–100 分。这样评分看的是「这一次动作做到的最好的样子」，而不是某一帧的
 * 瞬时状态，避免关键点抖动拉低整体得分。
 *
 * 未达成计数的动作（例如只下蹲没撑地的波比跳）应调用
 * [discardCurrentRepetition]，不进入评分序列。
 *
 * 所有方法均非线程安全，请与检测器在同一线程上调用。
 */
class RepScorer {

    private val scores = ArrayList<Int>()
    private var peakQuality = 0f

    /** 已参与评分的动作次数。 */
    val scoredReps: Int
        get() = scores.size

    /** 记录一帧的动作质量（0…1），只保留本次重复内的最高值。 */
    fun sample(quality: Float) {
        if (quality > peakQuality) peakQuality = quality.coerceIn(0f, 1f)
    }

    /** 结束一次有效动作：把本次最高质量换算为 0–100 分并归档。 */
    fun finishRepetition() {
        scores += (peakQuality.coerceIn(0f, 1f) * 100f).roundToInt()
        peakQuality = 0f
    }

    /** 丢弃当前这次重复的质量累计（动作未达成计数，不应计入评分）。 */
    fun discardCurrentRepetition() {
        peakQuality = 0f
    }

    /** 当前评分汇总；尚未完成任何一次动作时返回 null。 */
    fun summary(): ScoreSummary? {
        if (scores.isEmpty()) return null
        return ScoreSummary(
            lastRepScore = scores.last(),
            averageScore = (scores.sum().toFloat() / scores.size).roundToInt(),
            bestScore = scores.max(),
            scoredReps = scores.size,
        )
    }

    /** 清空评分记录，用于重置训练或切换动作。 */
    fun reset() {
        scores.clear()
        peakQuality = 0f
    }
}
