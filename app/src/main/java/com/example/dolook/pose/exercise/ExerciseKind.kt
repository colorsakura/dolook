package com.example.dolook.pose.exercise

/**
 * 训练页支持的动作。
 *
 * 新增动作时在这里登记并实现对应的 [ExerciseDetector]，相机与 UI 层通过
 * [createDetector] 多态创建检测器，无需感知具体实现。
 */
enum class ExerciseKind(val label: String) {
    /** 开合跳。 */
    JUMPING_JACK("开合跳") {
        override fun createDetector(): ExerciseDetector = JumpingJackDetector()
    },

    /** 波比跳。 */
    BURPEE("波比跳") {
        override fun createDetector(): ExerciseDetector = BurpeeDetector()
    };

    /** 创建一个全新的、未开始计数的检测器。 */
    abstract fun createDetector(): ExerciseDetector

    companion object {
        /** 默认动作。 */
        val DEFAULT: ExerciseKind = JUMPING_JACK

        /** 从保存的名称恢复动作，未知名称回退到 [DEFAULT]。 */
        fun fromName(name: String?): ExerciseKind =
            entries.firstOrNull { it.name == name } ?: DEFAULT
    }
}
