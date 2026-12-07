package dev.planetarium.sky.plugin.vocab.ext

import dev.planetarium.sky.pluginapi.InputPortSpec
import dev.planetarium.sky.pluginapi.OutputPortSpec
import dev.planetarium.sky.pluginapi.PipeValue
import dev.planetarium.sky.pluginapi.PluginPipeProtocols
import dev.planetarium.sky.pluginapi.PortFieldSpec
import dev.planetarium.sky.pluginapi.PortFieldType

/**
 * 拓展区：管道端口声明（VOCAB_PLUGIN_PLAN.md 第 8、13 节）。
 * 只描述自己的输入输出，不引用任何其他插件；连线由系统协议默认汇聚或用户在「连接配置」中建立。本体（core / ui）不引用本文件。
 */
object VocabPorts {

    // ---------------- 输出端口 ----------------

    val CARD_LEARNED = OutputPortSpec(
        portId = "card_learned",
        displayName = "学会一张词卡",
        description = "学习会话中一张卡完成首次评分时发出",
        fields = listOf(
            PortFieldSpec("word", "单词", PortFieldType.TEXT, required = true),
            PortFieldSpec("deck", "词书", PortFieldType.TEXT),
            PortFieldSpec("first_rating", "首次评分（1-4）", PortFieldType.INT, required = true),
            PortFieldSpec("attempts", "补学次数", PortFieldType.INT),
        ),
    )

    val SESSION_FINISHED = OutputPortSpec(
        portId = "session_finished",
        displayName = "会话完成",
        description = "一次学习或复习会话结束时发出",
        fields = listOf(
            PortFieldSpec("kind", "类型（learn / review）", PortFieldType.TEXT, required = true),
            PortFieldSpec("cards", "卡片数", PortFieldType.INT, required = true),
            PortFieldSpec("again_count", "重来次数", PortFieldType.INT),
            PortFieldSpec("duration_sec", "用时（秒）", PortFieldType.INT),
            PortFieldSpec("deck", "词书", PortFieldType.TEXT),
        ),
    )

    val DAILY_GOAL_REACHED = OutputPortSpec(
        portId = "daily_goal_reached",
        displayName = "完成今日目标",
        description = "当日新词额度与到期复习全部完成时发出（每日最多一次）",
        fields = listOf(
            PortFieldSpec("day", "日序号", PortFieldType.INT, required = true),
            PortFieldSpec("learned", "今日学会", PortFieldType.INT),
            PortFieldSpec("reviewed", "今日复习", PortFieldType.INT),
        ),
    )

    val STREAK_UPDATED = OutputPortSpec(
        portId = "streak_updated",
        displayName = "连续天数变化",
        fields = listOf(
            PortFieldSpec("streak_days", "连续天数", PortFieldType.INT, required = true),
            PortFieldSpec("increased", "是否增加", PortFieldType.BOOL),
        ),
    )

    val LEECH_DETECTED = OutputPortSpec(
        portId = "leech_detected",
        displayName = "发现难词",
        fields = listOf(
            PortFieldSpec("word", "单词", PortFieldType.TEXT, required = true),
            PortFieldSpec("lapses", "遗忘次数", PortFieldType.INT, required = true),
        ),
    )

    /**
     * 请求播放发音（第 13 节）：以零堆拷贝加密句柄 `PipeValue.BlobRef` 把词条发音交给符合 `sky.audio.play.v1` 协议的播报端。
     * 默认自动接入系统音频播报接收端，也可在「连接配置」中改连其他模块。
     */
    val PRONOUNCE_OUT = OutputPortSpec(
        portId = "pronounce_out",
        displayName = "请求播放发音",
        description = "需要播放词条自带的发音文件时发出（加密流句柄 BlobRef）；默认自动接入系统音频播报，也可改连其他模块",
        protocolId = PluginPipeProtocols.AUDIO_PLAY_V1,
        fields = listOf(
            PortFieldSpec("clip", "加密音频句柄", PortFieldType.BLOB_REF, required = true),
            PortFieldSpec("label", "显示名（单词）", PortFieldType.TEXT),
            PortFieldSpec("priority", "优先级（interrupt / normal）", PortFieldType.TEXT),
            PortFieldSpec("tag", "关联标识", PortFieldType.TEXT),
        ),
    )

    val OUTPUTS: List<OutputPortSpec> = listOf(CARD_LEARNED, SESSION_FINISHED, DAILY_GOAL_REACHED, STREAK_UPDATED, LEECH_DETECTED, PRONOUNCE_OUT)

    // ---------------- 输入端口 ----------------

    /** 管道投递没有指定词书时使用的默认词书名（拓展区约定，本体不知道它）。 */
    const val INBOX_DECK_NAME: String = "收件箱"

    val ADD_CARD = InputPortSpec(
        portId = "add_card",
        displayName = "添加生词",
        description = "其他模块把一个生词投递到指定词书（默认「收件箱」）；同词书同单词不重复",
        fields = listOf(
            PortFieldSpec("word", "单词", PortFieldType.TEXT, required = true),
            PortFieldSpec("meaning", "释义", PortFieldType.TEXT),
            PortFieldSpec("reading", "读音", PortFieldType.TEXT),
            PortFieldSpec("example", "例句", PortFieldType.TEXT),
            PortFieldSpec("deck", "词书", PortFieldType.TEXT, defaultValue = PipeValue.Text(INBOX_DECK_NAME)),
            PortFieldSpec("tags", "标签（空格分隔）", PortFieldType.TEXT),
        ),
    )

    val ADD_CARDS_TEXT = InputPortSpec(
        portId = "add_cards_text",
        displayName = "批量添加（文本）",
        description = "按 TSV / CSV / Anki 文本格式批量投递，复用导入解析器",
        fields = listOf(
            PortFieldSpec("text", "文本", PortFieldType.TEXT, required = true),
            PortFieldSpec("deck", "词书", PortFieldType.TEXT, defaultValue = PipeValue.Text(INBOX_DECK_NAME)),
        ),
    )

    val ADJUST_DAILY_QUOTA = InputPortSpec(
        portId = "adjust_daily_quota",
        displayName = "调整每日新词额度",
        fields = listOf(
            PortFieldSpec("delta", "增减数量", PortFieldType.INT, defaultValue = PipeValue.IntVal(5)),
            PortFieldSpec("scope", "范围（today / permanent）", PortFieldType.TEXT, defaultValue = PipeValue.Text("today")),
        ),
    )

    val INPUTS: List<InputPortSpec> = listOf(ADD_CARD, ADD_CARDS_TEXT, ADJUST_DAILY_QUOTA)

    /** 单包文本上限（`PipeValue.Text` 的既有惯例）。 */
    const val MAX_PIPE_TEXT: Int = 4096
}
