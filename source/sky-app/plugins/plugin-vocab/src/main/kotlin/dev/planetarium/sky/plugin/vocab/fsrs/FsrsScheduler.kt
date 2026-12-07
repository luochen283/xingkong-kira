package dev.planetarium.sky.plugin.vocab.fsrs

import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.round
import kotlin.random.Random

/**
 * FSRS-6 调度器，纯函数式：输入 (卡片状态, 评分, 评分时刻) → 输出新状态与日志，不做任何 I/O。
 *
 * 行为逐条对齐 py-fsrs `Scheduler.review_card`（见 src/test 的 FsrsSchedulerConformanceTest，
 * 用参考实现生成的 68 条向量逐步比对）。[random] 可注入以便测试模糊区间。
 */
class FsrsScheduler(
    val config: FsrsConfig,
    private val random: () -> Double = { Random.nextDouble() },
) {
    private val w: FsrsParameters = config.parameters
    private val decay: Double = -w[20]
    private val factor: Double = 0.9.pow(1.0 / decay) - 1.0

    /** 当前时刻的可提取性 R ∈ [0, 1]；新卡恒为 0。 */
    fun retrievability(card: FsrsCard, nowEpochMs: Long): Double {
        val last = card.lastReviewEpochMs ?: return 0.0
        val stability = card.stability ?: return 0.0
        val elapsedDays = max(0L, Math.floorDiv(nowEpochMs - last, DAY_MS))
        return (1.0 + factor * elapsedDays / stability).pow(decay)
    }

    /** 四个评分按钮各自的预计间隔（毫秒），不含模糊，供界面像 Anki 一样在按钮上标注。 */
    fun previewIntervals(card: FsrsCard, nowEpochMs: Long): Map<FsrsRating, Long> {
        val dry = if (config.enableFuzz) FsrsScheduler(config.copy(enableFuzz = false)) else this
        return FsrsRating.entries.associateWith { rating -> dry.review(card, rating, nowEpochMs).intervalMs }
    }

    fun review(
        card: FsrsCard,
        rating: FsrsRating,
        reviewEpochMs: Long,
        durationMs: Long? = null,
    ): FsrsReviewResult {
        val daysSinceLast: Long? = card.lastReviewEpochMs?.let { Math.floorDiv(reviewEpochMs - it, DAY_MS) }
        val sameDay = daysSinceLast != null && daysSinceLast < 1
        val retrievabilityBefore = retrievability(card, reviewEpochMs)

        var state = card.state
        var step = card.step
        var stability = card.stability
        var difficulty = card.difficulty
        val intervalMs: Long

        when (card.state) {
            FsrsState.LEARNING -> {
                if (stability == null || difficulty == null) {
                    stability = initialStability(rating)
                    difficulty = initialDifficulty(rating, clamp = true)
                } else if (sameDay) {
                    stability = shortTermStability(stability, rating)
                    difficulty = nextDifficulty(difficulty, rating)
                } else {
                    stability = nextStability(difficulty, stability, retrievabilityBefore, rating)
                    difficulty = nextDifficulty(difficulty, rating)
                }
                val ladder = stepLadder(config.learningStepsSeconds, step ?: 0, rating, stability)
                state = ladder.state
                step = ladder.step
                intervalMs = ladder.intervalMs
            }

            FsrsState.REVIEW -> {
                val s = requireNotNull(stability) { "REVIEW 卡片缺少 stability" }
                val d = requireNotNull(difficulty) { "REVIEW 卡片缺少 difficulty" }
                stability = if (sameDay) shortTermStability(s, rating) else nextStability(d, s, retrievabilityBefore, rating)
                difficulty = nextDifficulty(d, rating)
                if (rating == FsrsRating.AGAIN && config.relearningStepsSeconds.isNotEmpty()) {
                    state = FsrsState.RELEARNING
                    step = 0
                    intervalMs = secondsToMs(config.relearningStepsSeconds[0].toDouble())
                } else {
                    state = FsrsState.REVIEW
                    step = null
                    intervalMs = daysToMs(nextIntervalDays(stability))
                }
            }

            FsrsState.RELEARNING -> {
                val s = requireNotNull(stability) { "RELEARNING 卡片缺少 stability" }
                val d = requireNotNull(difficulty) { "RELEARNING 卡片缺少 difficulty" }
                stability = if (sameDay) shortTermStability(s, rating) else nextStability(d, s, retrievabilityBefore, rating)
                difficulty = nextDifficulty(d, rating)
                val ladder = stepLadder(config.relearningStepsSeconds, step ?: 0, rating, stability)
                state = ladder.state
                step = ladder.step
                intervalMs = ladder.intervalMs
            }
        }

        val finalIntervalMs = if (config.enableFuzz && state == FsrsState.REVIEW) {
            daysToMs(fuzzIntervalDays(msToWholeDays(intervalMs)))
        } else {
            intervalMs
        }

        val updated = FsrsCard(
            state = state,
            step = step,
            stability = stability,
            difficulty = difficulty,
            dueEpochMs = reviewEpochMs + finalIntervalMs,
            lastReviewEpochMs = reviewEpochMs,
        )
        val log = FsrsReviewLog(
            rating = rating,
            reviewEpochMs = reviewEpochMs,
            stateBefore = card.state,
            wasNew = card.isNew,
            durationMs = durationMs,
        )
        return FsrsReviewResult(card = updated, log = log, intervalMs = finalIntervalMs)
    }

    // ------------------------------------------------------------------
    // 学习 / 重学阶梯（与 py-fsrs 的 Learning / Relearning 分支一致）
    // ------------------------------------------------------------------

    private class LadderOutcome(val state: FsrsState, val step: Int?, val intervalMs: Long)

    private fun stepLadder(
        stepsSeconds: List<Long>,
        currentStep: Int,
        rating: FsrsRating,
        stability: Double,
    ): LadderOutcome {
        fun graduate() = LadderOutcome(FsrsState.REVIEW, null, daysToMs(nextIntervalDays(stability)))
        fun stay(state: FsrsState, step: Int, seconds: Double) = LadderOutcome(state, step, secondsToMs(seconds))
        val ladderState = if (stepsSeconds === config.relearningStepsSeconds) FsrsState.RELEARNING else FsrsState.LEARNING

        if (stepsSeconds.isEmpty() || (currentStep >= stepsSeconds.size && rating != FsrsRating.AGAIN)) {
            return graduate()
        }
        return when (rating) {
            FsrsRating.AGAIN -> stay(ladderState, 0, stepsSeconds[0].toDouble())
            FsrsRating.HARD -> {
                val seconds = when {
                    currentStep == 0 && stepsSeconds.size == 1 -> stepsSeconds[0] * 1.5
                    currentStep == 0 && stepsSeconds.size >= 2 -> (stepsSeconds[0] + stepsSeconds[1]) / 2.0
                    else -> stepsSeconds[currentStep].toDouble()
                }
                stay(ladderState, currentStep, seconds)
            }
            FsrsRating.GOOD -> {
                if (currentStep + 1 == stepsSeconds.size) {
                    graduate()
                } else {
                    stay(ladderState, currentStep + 1, stepsSeconds[currentStep + 1].toDouble())
                }
            }
            FsrsRating.EASY -> graduate()
        }
    }

    // ------------------------------------------------------------------
    // FSRS-6 公式
    // ------------------------------------------------------------------

    private fun initialStability(rating: FsrsRating): Double = clampStability(w[rating.value - 1])

    private fun initialDifficulty(rating: FsrsRating, clamp: Boolean): Double {
        val d = w[4] - exp(w[5] * (rating.value - 1)) + 1.0
        return if (clamp) clampDifficulty(d) else d
    }

    /** I = (S / FACTOR) · (r^(1/DECAY) − 1)，四舍五入到整天，限制在 [1, maximumInterval]。 */
    internal fun nextIntervalDays(stability: Double): Int {
        val raw = (stability / factor) * (config.desiredRetention.pow(1.0 / decay) - 1.0)
        var days = round(raw).toInt()
        days = max(days, 1)
        days = min(days, config.maximumIntervalDays)
        return days
    }

    private fun shortTermStability(stability: Double, rating: FsrsRating): Double {
        var increase = exp(w[17] * (rating.value - 3 + w[18])) * stability.pow(-w[19])
        if (rating != FsrsRating.AGAIN) increase = max(increase, 1.0)
        return clampStability(stability * increase)
    }

    private fun nextDifficulty(difficulty: Double, rating: FsrsRating): Double {
        val easyBaseline = initialDifficulty(FsrsRating.EASY, clamp = false)
        val delta = -(w[6] * (rating.value - 3))
        val damped = difficulty + (10.0 - difficulty) * delta / 9.0
        val reverted = w[7] * easyBaseline + (1.0 - w[7]) * damped
        return clampDifficulty(reverted)
    }

    private fun nextStability(difficulty: Double, stability: Double, retrievability: Double, rating: FsrsRating): Double {
        val next = if (rating == FsrsRating.AGAIN) {
            nextForgetStability(difficulty, stability, retrievability)
        } else {
            nextRecallStability(difficulty, stability, retrievability, rating)
        }
        return clampStability(next)
    }

    private fun nextForgetStability(difficulty: Double, stability: Double, retrievability: Double): Double {
        val longTerm = w[11] *
            difficulty.pow(-w[12]) *
            ((stability + 1.0).pow(w[13]) - 1.0) *
            exp((1.0 - retrievability) * w[14])
        val shortTermCap = stability / exp(w[17] * w[18])
        return min(longTerm, shortTermCap)
    }

    private fun nextRecallStability(difficulty: Double, stability: Double, retrievability: Double, rating: FsrsRating): Double {
        val hardPenalty = if (rating == FsrsRating.HARD) w[15] else 1.0
        val easyBonus = if (rating == FsrsRating.EASY) w[16] else 1.0
        return stability * (
            1.0 +
                exp(w[8]) *
                (11.0 - difficulty) *
                stability.pow(-w[9]) *
                (exp((1.0 - retrievability) * w[10]) - 1.0) *
                hardPenalty *
                easyBonus
            )
    }

    /**
     * 模糊区间（py-fsrs `_get_fuzzed_interval`）：间隔 < 2.5 天不模糊；
     * 否则在 [round(d−δ), round(d+δ)] 内均匀取整天，δ = 1 + 0.15·(2.5~7) + 0.1·(7~20) + 0.05·(20~∞)。
     */
    internal fun fuzzIntervalDays(intervalDays: Int): Int {
        if (intervalDays < 2.5) return intervalDays
        var delta = 1.0
        for (range in FUZZ_RANGES) {
            delta += range.factor * max(min(intervalDays.toDouble(), range.end) - range.start, 0.0)
        }
        var minIvl = round(intervalDays - delta).toInt()
        var maxIvl = round(intervalDays + delta).toInt()
        minIvl = max(2, minIvl)
        maxIvl = min(maxIvl, config.maximumIntervalDays)
        minIvl = min(minIvl, maxIvl)
        val fuzzed = floor(random() * (maxIvl - minIvl + 1) + minIvl).toInt()
        return min(fuzzed, config.maximumIntervalDays)
    }

    private fun clampStability(s: Double): Double = max(s, FsrsParameters.STABILITY_MIN)
    private fun clampDifficulty(d: Double): Double = min(max(d, MIN_DIFFICULTY), MAX_DIFFICULTY)

    private class FuzzRange(val start: Double, val end: Double, val factor: Double)

    companion object {
        const val DAY_MS: Long = 86_400_000L
        const val MIN_DIFFICULTY: Double = 1.0
        const val MAX_DIFFICULTY: Double = 10.0

        private val FUZZ_RANGES = listOf(
            FuzzRange(2.5, 7.0, 0.15),
            FuzzRange(7.0, 20.0, 0.10),
            FuzzRange(20.0, Double.POSITIVE_INFINITY, 0.05),
        )

        fun daysToMs(days: Int): Long = days.toLong() * DAY_MS
        fun secondsToMs(seconds: Double): Long = round(seconds * 1000.0).toLong()
        fun msToWholeDays(ms: Long): Int = (ms / DAY_MS).toInt()
    }
}
