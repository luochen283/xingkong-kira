package dev.planetarium.sky.plugin.vocab.compat

/**
 * open-spaced-repetition/fsrs-optimizer 的复习日志 CSV：
 * `card_id, review_time(毫秒 UTC), review_rating(1-4), review_state(0 新 1 学习 2 复习 3 重学), review_duration(毫秒)`。
 * 用户导出后在电脑上运行 `python -m fsrs_optimizer revlog.csv` 得到个性化参数，再粘贴回设置页。
 */
data class RevlogRow(
    val cardId: Long,
    val reviewMs: Long,
    val rating: Int,
    val optimizerState: Int,
    val durationMs: Long?,
) {
    init {
        require(rating in 1..4) { "rating 必须在 1..4" }
        require(optimizerState in 0..3) { "review_state 必须在 0..3" }
    }
}

object OptimizerRevlogCsv {
    const val HEADER: String = "card_id,review_time,review_rating,review_state,review_duration"

    fun encode(rows: List<RevlogRow>): String {
        val sb = StringBuilder(HEADER).append('\n')
        for (r in rows.sortedWith(compareBy({ it.reviewMs }, { it.cardId }))) {
            sb.append(r.cardId).append(',')
                .append(r.reviewMs).append(',')
                .append(r.rating).append(',')
                .append(r.optimizerState).append(',')
                .append(r.durationMs ?: 0L)
                .append('\n')
        }
        return sb.toString()
    }

    /** 解析我们自己导出的格式（也接受列顺序一致、无表头的文件）。 */
    fun parse(text: String): List<RevlogRow> {
        val lines = text.removePrefix("﻿").lines().map { it.trim() }.filter { it.isNotEmpty() }
        if (lines.isEmpty()) return emptyList()
        val body = if (lines.first().startsWith("card_id", ignoreCase = true)) lines.drop(1) else lines
        return body.mapIndexed { i, line ->
            val parts = line.split(',').map { it.trim() }
            require(parts.size >= 4) { "第 ${i + 1} 行列数不足：$line" }
            RevlogRow(
                cardId = parts[0].toLongOrNull() ?: throw IllegalArgumentException("第 ${i + 1} 行 card_id 无效"),
                reviewMs = parts[1].toLongOrNull() ?: throw IllegalArgumentException("第 ${i + 1} 行 review_time 无效"),
                rating = parts[2].toIntOrNull() ?: throw IllegalArgumentException("第 ${i + 1} 行 review_rating 无效"),
                optimizerState = parts[3].toIntOrNull() ?: throw IllegalArgumentException("第 ${i + 1} 行 review_state 无效"),
                durationMs = parts.getOrNull(4)?.toLongOrNull(),
            )
        }
    }
}
