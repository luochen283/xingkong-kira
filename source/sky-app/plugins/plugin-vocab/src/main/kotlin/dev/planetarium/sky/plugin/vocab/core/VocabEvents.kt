package dev.planetarium.sky.plugin.vocab.core

import dev.planetarium.sky.plugin.vocab.data.Note

/*
 * 插件本体与拓展区的边界（AGENTS.md 红线 1「管道流优先解耦」）：
 *
 * - 本体（core / data / session / compat / ui）只使用宿主能力（PluginContext），不知道管道、连线与其他插件的存在；
 *   它通过下面两个纯接口向外报告事件、向外请求播放。
 * - 拓展区（ext/）实现这两个接口：用 OutputPortSpec / context.pipes.emit 发事件，
 *   用 `pronounce_out`（`sky.audio.play.v1` + `BlobRef` 零堆拷贝句柄）把发音交给播报接收端。
 * - 没有拓展区时一切照常：默认实现是空操作 / 不可用。
 */

/** 本体向外报告的业务事件（去哪、给谁，本体不关心）。 */
interface VocabEvents {
    /** 学习会话中一张卡完成首次评分。 */
    suspend fun cardLearned(word: String, deck: String, firstRating: Int, attempts: Int) {}

    /** 一次学习 / 复习会话结束。[kind] 为 learn / review。 */
    suspend fun sessionFinished(kind: String, cards: Int, againCount: Int, durationSec: Long, deck: String) {}

    /** 当日新词额度与到期复习全部完成（每日最多一次）。 */
    suspend fun dailyGoalReached(day: Long, learned: Int, reviewed: Int) {}

    /** 连续学习天数变化。 */
    suspend fun streakUpdated(streakDays: Int, increased: Boolean) {}

    /** 卡片达到难词阈值。 */
    suspend fun leechDetected(word: String, lapses: Int) {}

    /** 累计学会数增加（供扩展观察）。 */
    suspend fun learnedTotalIncreased(by: Long) {}

    object None : VocabEvents
}

/** 发音播放的优先级：换卡即停上一条，或排在后面。 */
enum class PlayPriority { INTERRUPT, NORMAL }

/**
 * 发音播放出口：本体负责"这个词条有没有受限加密存储内的发音文件"，出口负责签发零堆拷贝句柄并投递给播报方。
 * 默认不可用：没有拓展区或出口无有效接收端时页面不显示播放按钮。
 */
interface PronunciationPlayer {
    fun isAvailable(): Boolean = false

    /** 页面用的状态说明（就绪 / 如何接入），由实现方提供文案。 */
    fun statusHint(): String = "发音播放未接入：本体不包含播放能力。"

    /** 返回 true 表示已交给播放方（不等播完）。 */
    suspend fun play(
        note: Note,
        relativePath: String,
        mime: String,
        byteSize: Long = -1L,
        tag: String,
        priority: PlayPriority,
    ): Boolean = false

    object None : PronunciationPlayer
}
