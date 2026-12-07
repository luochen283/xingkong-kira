package dev.planetarium.sky.plugin.vocab.data

import dev.planetarium.sky.plugin.vocab.fsrs.FsrsConfig
import dev.planetarium.sky.plugin.vocab.fsrs.FsrsParameters
import dev.planetarium.sky.plugin.vocab.session.LearnOrder
import dev.planetarium.sky.plugin.vocab.session.ListColumn
import dev.planetarium.sky.plugin.vocab.session.MaskMode
import dev.planetarium.sky.plugin.vocab.session.ReviewOrder
import dev.planetarium.sky.pluginapi.PluginKeyValueStore

/** 学习毕业模式（计划第 4.4 节）。 */
enum class LearnMode { DIRECT, ANKI_STEPS }

/** 达到难词阈值后的动作（计划第 5.3 节）。 */
enum class LeechAction { SUSPEND, TAG_ONLY }

/**
 * 全局设置快照（计划第 2.4 节的 KV 键）。字段默认值即出厂值。
 */
data class VocabSettingsSnapshot(
    val newPerDay: Int = 20,
    /** 0 表示不限。 */
    val reviewLimit: Int = 200,
    val desiredRetention: Double = 0.90,
    val learnMode: LearnMode = LearnMode.DIRECT,
    /** 仅在 [LearnMode.ANKI_STEPS] 下生效。 */
    val learningStepsSeconds: List<Long> = listOf(60L, 600L),
    val relearningStepsSeconds: List<Long> = listOf(600L),
    val maxIntervalDays: Int = 36500,
    val fuzz: Boolean = true,
    val fsrsParams: FsrsParameters = FsrsParameters.DEFAULT,
    val dayCutoffHour: Int = 4,
    val batchSize: Int = 7,
    val defaultMask: MaskMode = MaskMode.NONE,
    val listColumns: Set<ListColumn> = setOf(ListColumn.MEANING),
    val learnOrder: LearnOrder = LearnOrder.DECK_ORDER,
    val reviewOrder: ReviewOrder = ReviewOrder.DUE_FIRST,
    val leechThreshold: Int = 8,
    val leechAction: LeechAction = LeechAction.SUSPEND,
    val reminderEnabled: Boolean = false,
    val reminderHour: Int = 20,
    /** 上次学习 / 复习选择的词书。 */
    val lastDeckId: Long? = null,
    /** 显示词卡时自动播放发音（只在「请求播放发音」端口有连线、且词条带发音文件时生效）。 */
    val autoPlayAudio: Boolean = false,
    /** 复习页：点一下 / 滑动卡面显示答案与评分（← 重来 · 良好 → · ↑ 简单 · ↓ 困难；抽查：← 不认识 · 认识 →）。 */
    val gestureGrading: Boolean = false,
    /** 复习页：音量键翻面与评分（任一键显示答案；音量上 = 良好 / 认识，音量下 = 重来 / 不认识）。 */
    val volumeKeyGrading: Boolean = false,
    /** 拼写模式：所有卡片按「看释义写单词」出题，核对后再评分（评分仍记在原卡片上）。 */
    val typingMode: Boolean = false,
    /** 听写：拼写模式下，词条有发音且能播放时只听发音、不看释义。 */
    val typingDictation: Boolean = false,
) {
    val effectiveLearningSteps: List<Long>
        get() = if (learnMode == LearnMode.DIRECT) emptyList() else learningStepsSeconds

    /** 合并词书覆盖项后的调度配置。词书参数文本非法时回退到全局参数。 */
    fun fsrsConfig(deck: Deck? = null): FsrsConfig = FsrsConfig(
        parameters = deck?.fsrsParams?.let { FsrsParameters.parse(it) } ?: fsrsParams,
        desiredRetention = (deck?.desiredRetention ?: desiredRetention).coerceIn(MIN_RETENTION, MAX_RETENTION),
        learningStepsSeconds = effectiveLearningSteps,
        relearningStepsSeconds = relearningStepsSeconds,
        maximumIntervalDays = maxIntervalDays.coerceAtLeast(1),
        enableFuzz = fuzz,
    )

    /** 新词额度 = min(全局, 词书覆盖)（计划第 3.3 节）。 */
    fun newQuotaFor(deck: Deck?): Int = deck?.newPerDay?.let { minOf(it, newPerDay) } ?: newPerDay

    /** 复习上限；null 表示不限。 */
    fun reviewLimitFor(deck: Deck?): Int? = (deck?.reviewLimit ?: reviewLimit).takeIf { it > 0 }

    fun learnOrderFor(deck: Deck?): LearnOrder = deck?.learnOrder ?: learnOrder
    fun reviewOrderFor(deck: Deck?): ReviewOrder = deck?.reviewOrder ?: reviewOrder

    companion object {
        const val MIN_RETENTION: Double = 0.70
        const val MAX_RETENTION: Double = 0.97
        const val MIN_BATCH: Int = 3
        const val MAX_BATCH: Int = 20
    }
}

/**
 * `context.kv` 上的设置读写。读取对缺失 / 非法值一律回退默认，保证旧版本数据不会让页面崩溃。
 */
class VocabSettings(private val kv: PluginKeyValueStore) {

    suspend fun load(): VocabSettingsSnapshot {
        val d = VocabSettingsSnapshot()
        return VocabSettingsSnapshot(
            newPerDay = kv.getLong(KEY_NEW_PER_DAY)?.toInt()?.coerceIn(0, 500) ?: d.newPerDay,
            reviewLimit = kv.getLong(KEY_REVIEW_LIMIT)?.toInt()?.coerceIn(0, 9999) ?: d.reviewLimit,
            desiredRetention = kv.getString(KEY_DESIRED_RETENTION)?.toDoubleOrNull()
                ?.takeIf { it in VocabSettingsSnapshot.MIN_RETENTION..VocabSettingsSnapshot.MAX_RETENTION } ?: d.desiredRetention,
            learnMode = kv.getString(KEY_LEARN_MODE)?.let { enumOrNull<LearnMode>(it) } ?: d.learnMode,
            learningStepsSeconds = kv.getString(KEY_LEARNING_STEPS)?.let { parseSteps(it) } ?: d.learningStepsSeconds,
            relearningStepsSeconds = kv.getString(KEY_RELEARNING_STEPS)?.let { parseSteps(it) } ?: d.relearningStepsSeconds,
            maxIntervalDays = kv.getLong(KEY_MAX_INTERVAL)?.toInt()?.takeIf { it >= 1 } ?: d.maxIntervalDays,
            fuzz = kv.getBoolean(KEY_FUZZ) ?: d.fuzz,
            fsrsParams = kv.getString(KEY_FSRS_PARAMS)?.let { FsrsParameters.parse(it) } ?: d.fsrsParams,
            dayCutoffHour = kv.getLong(KEY_DAY_CUTOFF)?.toInt()?.takeIf { it in 0..23 } ?: d.dayCutoffHour,
            batchSize = kv.getLong(KEY_BATCH_SIZE)?.toInt()
                ?.coerceIn(VocabSettingsSnapshot.MIN_BATCH, VocabSettingsSnapshot.MAX_BATCH) ?: d.batchSize,
            defaultMask = kv.getString(KEY_DEFAULT_MASK)?.let { enumOrNull<MaskMode>(it) } ?: d.defaultMask,
            listColumns = kv.getString(KEY_LIST_COLUMNS)?.split(',')
                ?.mapNotNull { enumOrNull<ListColumn>(it.trim()) }?.toSet()?.ifEmpty { null } ?: d.listColumns,
            learnOrder = kv.getString(KEY_LEARN_ORDER)?.let { enumOrNull<LearnOrder>(it) } ?: d.learnOrder,
            reviewOrder = kv.getString(KEY_REVIEW_ORDER)?.let { enumOrNull<ReviewOrder>(it) } ?: d.reviewOrder,
            leechThreshold = kv.getLong(KEY_LEECH_THRESHOLD)?.toInt()?.takeIf { it >= 1 } ?: d.leechThreshold,
            leechAction = kv.getString(KEY_LEECH_ACTION)?.let { enumOrNull<LeechAction>(it) } ?: d.leechAction,
            reminderEnabled = kv.getBoolean(KEY_REMINDER_ENABLED) ?: d.reminderEnabled,
            reminderHour = kv.getLong(KEY_REMINDER_HOUR)?.toInt()?.takeIf { it in 0..23 } ?: d.reminderHour,
            lastDeckId = kv.getLong(KEY_LAST_DECK),
            autoPlayAudio = kv.getBoolean(KEY_AUTO_PLAY_AUDIO) ?: d.autoPlayAudio,
            gestureGrading = kv.getBoolean(KEY_GESTURE_GRADING) ?: d.gestureGrading,
            volumeKeyGrading = kv.getBoolean(KEY_VOLUME_KEY_GRADING) ?: d.volumeKeyGrading,
            typingMode = kv.getBoolean(KEY_TYPING_MODE) ?: d.typingMode,
            typingDictation = kv.getBoolean(KEY_TYPING_DICTATION) ?: d.typingDictation,
        )
    }

    /** 整体写回（设置页“保存”）。每个键单独写入，写入发生在用户操作当下。 */
    suspend fun save(s: VocabSettingsSnapshot) {
        kv.putLong(KEY_NEW_PER_DAY, s.newPerDay.toLong())
        kv.putLong(KEY_REVIEW_LIMIT, s.reviewLimit.toLong())
        kv.putString(KEY_DESIRED_RETENTION, s.desiredRetention.toString())
        kv.putString(KEY_LEARN_MODE, s.learnMode.name)
        kv.putString(KEY_LEARNING_STEPS, formatSteps(s.learningStepsSeconds))
        kv.putString(KEY_RELEARNING_STEPS, formatSteps(s.relearningStepsSeconds))
        kv.putLong(KEY_MAX_INTERVAL, s.maxIntervalDays.toLong())
        kv.putBoolean(KEY_FUZZ, s.fuzz)
        kv.putString(KEY_FSRS_PARAMS, s.fsrsParams.toAnkiString())
        kv.putLong(KEY_DAY_CUTOFF, s.dayCutoffHour.toLong())
        kv.putLong(KEY_BATCH_SIZE, s.batchSize.toLong())
        kv.putString(KEY_DEFAULT_MASK, s.defaultMask.name)
        kv.putString(KEY_LIST_COLUMNS, s.listColumns.joinToString(",") { it.name })
        kv.putString(KEY_LEARN_ORDER, s.learnOrder.name)
        kv.putString(KEY_REVIEW_ORDER, s.reviewOrder.name)
        kv.putLong(KEY_LEECH_THRESHOLD, s.leechThreshold.toLong())
        kv.putString(KEY_LEECH_ACTION, s.leechAction.name)
        kv.putBoolean(KEY_REMINDER_ENABLED, s.reminderEnabled)
        kv.putLong(KEY_REMINDER_HOUR, s.reminderHour.toLong())
        if (s.lastDeckId != null) kv.putLong(KEY_LAST_DECK, s.lastDeckId) else kv.remove(KEY_LAST_DECK)
        kv.putBoolean(KEY_AUTO_PLAY_AUDIO, s.autoPlayAudio)
        kv.putBoolean(KEY_GESTURE_GRADING, s.gestureGrading)
        kv.putBoolean(KEY_VOLUME_KEY_GRADING, s.volumeKeyGrading)
        kv.putBoolean(KEY_TYPING_MODE, s.typingMode)
        kv.putBoolean(KEY_TYPING_DICTATION, s.typingDictation)
    }

    suspend fun putNewPerDay(value: Int) = kv.putLong(KEY_NEW_PER_DAY, value.coerceIn(0, 500).toLong())

    suspend fun putLastDeck(deckId: Long?) {
        if (deckId == null) kv.remove(KEY_LAST_DECK) else kv.putLong(KEY_LAST_DECK, deckId)
    }

    companion object {
        const val KEY_NEW_PER_DAY = "settings.new_per_day"
        const val KEY_REVIEW_LIMIT = "settings.review_limit"
        const val KEY_DESIRED_RETENTION = "settings.desired_retention"
        const val KEY_LEARN_MODE = "settings.learn_mode"
        const val KEY_LEARNING_STEPS = "settings.learning_steps"
        const val KEY_RELEARNING_STEPS = "settings.relearning_steps"
        const val KEY_MAX_INTERVAL = "settings.max_interval_days"
        const val KEY_FUZZ = "settings.fuzz"
        const val KEY_FSRS_PARAMS = "settings.fsrs_params"
        const val KEY_DAY_CUTOFF = "settings.day_cutoff_hour"
        const val KEY_BATCH_SIZE = "settings.batch_size"
        const val KEY_DEFAULT_MASK = "settings.default_mask"
        const val KEY_LIST_COLUMNS = "settings.list_columns"
        const val KEY_LEARN_ORDER = "settings.learn_order"
        const val KEY_REVIEW_ORDER = "settings.review_order"
        const val KEY_LEECH_THRESHOLD = "settings.leech_threshold"
        const val KEY_LEECH_ACTION = "settings.leech_action"
        const val KEY_REMINDER_ENABLED = "settings.reminder_enabled"
        const val KEY_REMINDER_HOUR = "settings.reminder_hour"
        const val KEY_LAST_DECK = "settings.last_deck_id"
        const val KEY_AUTO_PLAY_AUDIO = "settings.auto_play_audio"
        const val KEY_GESTURE_GRADING = "settings.gesture_grading"
        const val KEY_VOLUME_KEY_GRADING = "settings.volume_key_grading"
        const val KEY_TYPING_MODE = "settings.typing_mode"
        const val KEY_TYPING_DICTATION = "settings.typing_dictation"

        /** 解析 "60,600" / "1m 10m" / "1m,10m,1h" 形式的阶梯；无法解析返回 null。 */
        fun parseSteps(text: String): List<Long>? {
            val tokens = text.split(',', ' ', ';', '\n').map { it.trim() }.filter { it.isNotEmpty() }
            if (tokens.isEmpty()) return emptyList()
            val out = ArrayList<Long>(tokens.size)
            for (t in tokens) {
                val unit = t.last()
                val seconds: Long = when {
                    unit.isDigit() -> t.toLongOrNull() ?: return null
                    unit == 's' -> t.dropLast(1).toLongOrNull() ?: return null
                    unit == 'm' -> (t.dropLast(1).toLongOrNull() ?: return null) * 60L
                    unit == 'h' -> (t.dropLast(1).toLongOrNull() ?: return null) * 3600L
                    unit == 'd' -> (t.dropLast(1).toLongOrNull() ?: return null) * 86400L
                    else -> return null
                }
                if (seconds <= 0L) return null
                out += seconds
            }
            return out
        }

        fun formatSteps(steps: List<Long>): String = steps.joinToString(",")

        /** 人类可读的阶梯文本：60 → 1m，600 → 10m，3600 → 1h。 */
        fun describeSteps(steps: List<Long>): String = if (steps.isEmpty()) "（无）" else steps.joinToString(" ") { s ->
            when {
                s % 86400L == 0L -> "${s / 86400L}d"
                s % 3600L == 0L -> "${s / 3600L}h"
                s % 60L == 0L -> "${s / 60L}m"
                else -> "${s}s"
            }
        }

        private inline fun <reified E : Enum<E>> enumOrNull(name: String): E? =
            enumValues<E>().firstOrNull { it.name == name }
    }
}

/** 非设置类的 KV 指针（活动会话、连续天数）。 */
object VocabKeys {
    const val ACTIVE_LEARN_SESSION = "session.active_learn_id"
    const val ACTIVE_REVIEW_SESSION = "session.active_review_id"
    const val TODAY_EXTRA_QUOTA_DAY = "session.today_extra_quota_day"
    const val TODAY_EXTRA_QUOTA = "session.today_extra_quota"
    const val STREAK_DAYS = "stats.streak_days"
    const val STREAK_LAST_DAY = "stats.streak_last_day"
    const val DAILY_GOAL_EMITTED_DAY = "stats.daily_goal_emitted_day"

    // 自定义学习（第 5.6 节）上次使用的参数
    const val CUSTOM_AHEAD_DAYS = "custom.ahead_days"
    const val CUSTOM_FORGOTTEN_DAYS = "custom.forgotten_days"
    const val CUSTOM_PRACTICE_COUNT = "custom.practice_count"
    const val CUSTOM_PRACTICE_STARRED = "custom.practice_starred"
    const val CUSTOM_PRACTICE_TAG = "custom.practice_tag"

    /** 每日提醒：上次真正发出通知的日界日（同一天只发一次）；已排的下一次提醒时刻。 */
    const val REMINDER_LAST_DAY = "reminder.last_day"
    const val REMINDER_NEXT_AT = "reminder.next_at"
}
