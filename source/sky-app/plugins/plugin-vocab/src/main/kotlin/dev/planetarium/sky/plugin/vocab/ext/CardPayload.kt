package dev.planetarium.sky.plugin.vocab.ext

import dev.planetarium.sky.pluginapi.PipeValue
import dev.planetarium.sky.pluginapi.getText

/**
 * `add_card` 端口载荷的解析结果。
 *
 * 抽出来的原因：这段字段提取与默认值填充原来内联在 [VocabExtension] 的处理器里，
 * 混在数据库写入和检查点中间，既没法单测、也容易被后续改动悄悄改了行为
 * （例如把 `deck` 的默认值从"收件箱"改成空串，就会静默写进一个无名词书）。
 * 现在它是一段纯函数：输入端口载荷，输出 [CardFields] 或一句人话错误。
 */
data class CardFields(
    val word: String,
    val deck: String,
    val meaning: String,
    val reading: String,
    val example: String,
    val tags: String,
)

object CardPayloadParser {

    sealed interface Result {
        data class Ok(val fields: CardFields) : Result
        data class Invalid(val reason: String) : Result
    }

    /**
     * @param payload 端口载荷（字段名见 [VocabPorts.ADD_CARD]）。
     * @param inboxDeck 未指定词书时的默认词书（本体不知道这个名字，由拓展区约定）。
     */
    fun parse(payload: Map<String, PipeValue>, inboxDeck: String): Result {
        val word = payload.getText("word")?.trim().orEmpty()
        if (word.isEmpty()) return Result.Invalid("缺少单词")
        val deck = payload.getText("deck")?.trim()?.ifEmpty { null } ?: inboxDeck
        return Result.Ok(
            CardFields(
                word = word,
                deck = deck,
                // 其余字段保持原样（不 trim）：用户可能有意保留换行，例如多义项分行。
                meaning = payload.getText("meaning").orEmpty(),
                reading = payload.getText("reading").orEmpty(),
                example = payload.getText("example").orEmpty(),
                tags = payload.getText("tags").orEmpty(),
            ),
        )
    }
}
