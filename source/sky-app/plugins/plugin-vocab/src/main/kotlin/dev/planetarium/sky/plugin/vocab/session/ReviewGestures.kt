package dev.planetarium.sky.plugin.vocab.session

import dev.planetarium.sky.plugin.vocab.fsrs.FsrsRating
import kotlin.math.abs

/**
 * 复习页手势 / 按键到动作的纯映射（计划附录 A、剩余清单 B12）。页面只负责采集位移与按键，这里决定做什么。
 *
 * - 正面：任何有效滑动或音量键 → 显示答案。
 * - 背面：← 重来 · 良好 → · ↑ 简单 · ↓ 困难（取位移更大的那个轴）；抽查模式只有左右（← 不认识 · 认识 →），上下忽略。
 * - 音量键：上 = 良好 / 认识，下 = 重来 / 不认识。
 */
object ReviewGestures {
    sealed interface Action {
        data object ShowAnswer : Action
        data class Grade(val rating: FsrsRating) : Action
    }

    /** 滑动结束时的动作；位移不足阈值或该模式下不接受的方向返回 null。 */
    fun onSwipe(dx: Float, dy: Float, thresholdPx: Float, answerShown: Boolean, practice: Boolean): Action? {
        val horizontal = abs(dx) >= abs(dy)
        val distance = if (horizontal) abs(dx) else abs(dy)
        if (distance < thresholdPx) return null
        if (!answerShown) return Action.ShowAnswer
        return when {
            horizontal && dx < 0 -> Action.Grade(FsrsRating.AGAIN)
            horizontal -> Action.Grade(FsrsRating.GOOD)
            practice -> null
            dy < 0 -> Action.Grade(FsrsRating.EASY)
            else -> Action.Grade(FsrsRating.HARD)
        }
    }

    /** 点一下卡面：只在正面有意义（显示答案）；背面不响应，避免误评分。 */
    fun onTap(answerShown: Boolean): Action? = if (answerShown) null else Action.ShowAnswer

    /** 音量键：[volumeUp] = true 为音量上。 */
    fun onVolumeKey(volumeUp: Boolean, answerShown: Boolean): Action =
        if (!answerShown) Action.ShowAnswer else Action.Grade(if (volumeUp) FsrsRating.GOOD else FsrsRating.AGAIN)

    fun swipeHint(practice: Boolean): String =
        if (practice) "手势：点一下显示答案；← 不认识 · 认识 →" else "手势：点一下显示答案；← 重来 · 良好 → · ↑ 简单 · ↓ 困难"

    const val VOLUME_HINT: String = "音量键：任一键显示答案；上 = 良好 / 认识，下 = 重来 / 不认识（复习页内不再调节音量）"
}
