package dev.planetarium.sky.plugin.vocab.fsrs

/**
 * FSRS-6 数据模型（纯 Kotlin，无 Android / 第三方依赖）。
 *
 * 语义严格对齐参考实现 open-spaced-repetition/py-fsrs（MIT, v6.3.x）：
 * - 新卡 = [FsrsState.LEARNING] 且 step = 0 且 stability/difficulty 为 null；
 * - 所有时间均为 epoch 毫秒（UTC），"天"按 floor((now - last) / 86_400_000) 计算，与 py-fsrs 的 timedelta.days 一致。
 *
 * 移植来源与许可：算法公式与常量来自 py-fsrs / ts-fsrs（均为 MIT）；本文件不包含上游代码的逐行复制，
 * 但在 plugin-vocab/NOTICE.md 中保留上游 MIT 声明。
 */
enum class FsrsRating(val value: Int) {
    AGAIN(1),
    HARD(2),
    GOOD(3),
    EASY(4);

    companion object {
        fun fromValue(value: Int): FsrsRating =
            entries.firstOrNull { it.value == value }
                ?: throw IllegalArgumentException("Unknown FSRS rating value: $value (expected 1..4)")
    }
}

enum class FsrsState {
    LEARNING,
    REVIEW,
    RELEARNING,
}

/**
 * 卡片的记忆状态快照（不可变）。业务层把它存进 SQLCipher 的 cards 表，每次评分后整体替换。
 */
data class FsrsCard(
    val state: FsrsState = FsrsState.LEARNING,
    /** 学习/重学阶梯当前步数；REVIEW 状态恒为 null。 */
    val step: Int? = 0,
    val stability: Double? = null,
    val difficulty: Double? = null,
    val dueEpochMs: Long,
    val lastReviewEpochMs: Long? = null,
) {
    /** 从未评分过的新卡。 */
    val isNew: Boolean get() = stability == null || difficulty == null

    companion object {
        fun newCard(createdEpochMs: Long): FsrsCard = FsrsCard(dueEpochMs = createdEpochMs)
    }
}

data class FsrsReviewLog(
    val rating: FsrsRating,
    val reviewEpochMs: Long,
    /** 评分前的状态（导出到 fsrs-optimizer 的 review_state 列：0 新卡 / 1 学习 / 2 复习 / 3 重学）。 */
    val stateBefore: FsrsState,
    val wasNew: Boolean,
    val durationMs: Long? = null,
) {
    /** fsrs-optimizer / Anki revlog 兼容的 review_state 编码。 */
    val optimizerState: Int
        get() = when {
            wasNew -> 0
            stateBefore == FsrsState.LEARNING -> 1
            stateBefore == FsrsState.REVIEW -> 2
            else -> 3
        }
}

data class FsrsReviewResult(
    val card: FsrsCard,
    val log: FsrsReviewLog,
    /** 本次排程出的间隔（毫秒），等于 card.dueEpochMs - log.reviewEpochMs。 */
    val intervalMs: Long,
)

/**
 * 21 个 FSRS-6 参数 w0..w20，附带 py-fsrs 的合法区间校验。
 */
class FsrsParameters private constructor(val values: List<Double>) {

    operator fun get(index: Int): Double = values[index]

    /** Anki 偏好设置里可直接粘贴的格式："0.212, 1.2931, ..."。 */
    fun toAnkiString(): String = values.joinToString(", ") { formatParam(it) }

    override fun equals(other: Any?): Boolean = other is FsrsParameters && other.values == values
    override fun hashCode(): Int = values.hashCode()
    override fun toString(): String = "FsrsParameters(${toAnkiString()})"

    companion object {
        const val SIZE: Int = 21
        const val DEFAULT_DECAY: Double = 0.1542
        const val STABILITY_MIN: Double = 0.001
        private const val INITIAL_STABILITY_MAX: Double = 100.0

        /** FSRS-6 默认参数（py-fsrs 6.3 / ts-fsrs 5.x / fsrs-rs 一致）。 */
        val DEFAULT: FsrsParameters = FsrsParameters(
            listOf(
                0.212, 1.2931, 2.3065, 8.2956, 6.4133, 0.8334, 3.0194, 0.001, 1.8722, 0.1666, 0.796,
                1.4835, 0.0614, 0.2629, 1.6483, 0.6014, 1.8729, 0.5425, 0.0912, 0.0658, DEFAULT_DECAY,
            ),
        )

        val LOWER_BOUNDS: List<Double> = listOf(
            STABILITY_MIN, STABILITY_MIN, STABILITY_MIN, STABILITY_MIN,
            1.0, 0.001, 0.001, 0.001, 0.0, 0.0, 0.001, 0.001, 0.001, 0.001, 0.0, 0.0, 1.0, 0.0, 0.0, 0.0, 0.1,
        )

        val UPPER_BOUNDS: List<Double> = listOf(
            INITIAL_STABILITY_MAX, INITIAL_STABILITY_MAX, INITIAL_STABILITY_MAX, INITIAL_STABILITY_MAX,
            10.0, 4.0, 4.0, 0.75, 4.5, 0.8, 3.5, 5.0, 0.25, 0.9, 4.0, 1.0, 6.0, 2.0, 2.0, 0.8, 0.8,
        )

        /**
         * 构造并校验；越界或数量不对时抛出 [IllegalArgumentException]，消息里写明是哪一项、当前值与合法区间，
         * 便于界面直接展示给用户。
         */
        fun of(values: List<Double>): FsrsParameters {
            require(values.size == SIZE) { "FSRS-6 需要 $SIZE 个参数，实际 ${values.size} 个" }
            val problems = values.indices.filter { i ->
                val v = values[i]
                !v.isFinite() || v < LOWER_BOUNDS[i] || v > UPPER_BOUNDS[i]
            }
            require(problems.isEmpty()) {
                problems.joinToString("；") { i ->
                    "w$i = ${values[i]} 超出合法区间 [${LOWER_BOUNDS[i]}, ${UPPER_BOUNDS[i]}]"
                }
            }
            return FsrsParameters(values.toList())
        }

        /**
         * 解析用户粘贴的参数文本。支持 Anki 导出的 "a, b, c" 形式、JSON 数组形式、换行/空格分隔。
         * 兼容 19 个参数（FSRS-5，Anki 23.10–24.11）：按 ts-fsrs 的迁移规则补 w19 = 0、w20 = 0.5。
         * 17 个参数（FSRS-4.5）需用户在 Anki 中重新优化后再粘贴，这里直接返回 null。
         */
        fun parse(text: String): FsrsParameters? {
            val tokens = text.trim()
                .trim('[', ']', '(', ')')
                .split(Regex("[,\\s;]+"))
                .filter { it.isNotBlank() }
            val numbers = tokens.map { it.toDoubleOrNull() ?: return null }
            val full = when (numbers.size) {
                SIZE -> numbers
                19 -> numbers + listOf(0.0, 0.5)
                else -> return null
            }
            return runCatching { of(full) }.getOrNull()
        }

        private fun formatParam(v: Double): String {
            val s = v.toBigDecimal().stripTrailingZeros().toPlainString()
            return if (s.contains('.')) s else "$s.0"
        }
    }
}

/**
 * 调度配置。默认值与 py-fsrs 一致：学习阶梯 1 分钟 / 10 分钟，重学阶梯 10 分钟，最大间隔 36500 天，开启模糊。
 */
data class FsrsConfig(
    val parameters: FsrsParameters = FsrsParameters.DEFAULT,
    val desiredRetention: Double = 0.9,
    val learningStepsSeconds: List<Long> = listOf(60L, 600L),
    val relearningStepsSeconds: List<Long> = listOf(600L),
    val maximumIntervalDays: Int = 36500,
    val enableFuzz: Boolean = true,
) {
    init {
        require(desiredRetention > 0.0 && desiredRetention < 1.0) { "desiredRetention 必须在 (0, 1) 内" }
        require(maximumIntervalDays >= 1) { "maximumIntervalDays 必须 >= 1" }
        require(learningStepsSeconds.all { it > 0 } && relearningStepsSeconds.all { it > 0 }) { "阶梯步长必须为正数秒" }
    }
}
