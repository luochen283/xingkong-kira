package dev.planetarium.sky.plugin.vocab.util

import java.util.UUID

/**
 * 词条稳定标识：导出到 Anki 的 `#guid column`，导回时按 guid 更新而不是重复。
 * 形如 `kira_3f9a1c2e7b0d4a51`（前缀 + 16 位十六进制）。
 */
object VocabGuid {
    const val PREFIX: String = "kira_"

    fun next(): String = PREFIX + UUID.randomUUID().toString().replace("-", "").take(16)

    /** 允许导入任意非空 guid（Anki 的 base91 也可以），只做长度与空白清理。 */
    fun sanitize(raw: String?): String? = raw?.trim()?.takeIf { it.isNotEmpty() && it.length <= 64 && it.none { c -> c.isWhitespace() } }
}
