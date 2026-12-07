package dev.planetarium.sky.plugin.vocab.session

/**
 * 日界换算。所有"今天学了多少 / 今天到期"统计都用 dayIndex（自 1970-01-01 起、按用户日界切分的天序号），
 * 而不是日历日期，避免跨越凌晨时额度被错误重置（Anki 的 "next day starts at" 语义）。
 *
 * zoneOffsetMs 由适配层传入（`java.util.TimeZone.getDefault().getOffset(nowMs)`），纯逻辑层不读系统时区。
 */
object DayIndex {
    const val DAY_MS: Long = 86_400_000L
    const val HOUR_MS: Long = 3_600_000L

    fun of(epochMs: Long, cutoffHour: Int, zoneOffsetMs: Long): Long {
        require(cutoffHour in 0..23) { "cutoffHour 必须在 0..23" }
        return Math.floorDiv(epochMs + zoneOffsetMs - cutoffHour * HOUR_MS, DAY_MS)
    }

    /** 某个 dayIndex 的起始时刻（epoch 毫秒）。 */
    fun startEpochMs(dayIndex: Long, cutoffHour: Int, zoneOffsetMs: Long): Long =
        dayIndex * DAY_MS + cutoffHour * HOUR_MS - zoneOffsetMs

    /** 下一次日界切换时刻，用于会话内"今日额度"的失效判断。 */
    fun nextCutoffEpochMs(nowMs: Long, cutoffHour: Int, zoneOffsetMs: Long): Long =
        startEpochMs(of(nowMs, cutoffHour, zoneOffsetMs) + 1, cutoffHour, zoneOffsetMs)

    /** 下一次本地 hour:00 的时刻（今天已过则取明天），用于每日提醒排程。 */
    fun nextLocalHourEpochMs(nowMs: Long, hour: Int, zoneOffsetMs: Long): Long {
        require(hour in 0..23) { "hour 必须在 0..23" }
        val localDay = Math.floorDiv(nowMs + zoneOffsetMs, DAY_MS)
        var target = localDay * DAY_MS + hour * HOUR_MS - zoneOffsetMs
        if (target <= nowMs) target += DAY_MS
        return target
    }
}
