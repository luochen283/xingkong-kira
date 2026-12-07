package dev.planetarium.sky.plugin.vocab.session

/**
 * 拼写模式（剩余清单 B7）的纯逻辑：把用户输入和正确拼写对齐，标出漏掉 / 多打的字符。
 *
 * - 比对前先去首尾空格、压缩连续空白，比较不区分大小写；重音符号等按原字符比较（"café" ≠ "cafe"）。
 * - 对齐用字符级最长公共子序列：期望里没对上的标 MISSING，输入里多出来的标 EXTRA；连续同类字符合并成一段。
 * - 为了有界的时间与内存，超过 [MAX_COMPARE_CHARS] 的部分不参与对齐（词卡的"单词"几乎不会这么长）。
 */
object SpellingCheck {
    const val MAX_COMPARE_CHARS = 200

    enum class Kind { OK, MISSING, EXTRA }

    data class Segment(val text: String, val kind: Kind)

    data class Result(
        val correct: Boolean,
        /** 对齐结果：按顺序拼起来就是"带标记的正确答案"（EXTRA 段是用户多打的）。 */
        val segments: List<Segment>,
        /** 规范化后的期望与输入（保留大小写，只整理空白）。 */
        val expected: String,
        val typed: String,
    )

    fun collapse(s: String): String = s.trim().replace(WHITESPACE, " ")

    fun isCorrect(expected: String, typed: String): Boolean = collapse(expected).equals(collapse(typed), ignoreCase = true)

    fun compare(expected: String, typed: String): Result {
        val e = collapse(expected)
        val t = collapse(typed)
        if (e.equals(t, ignoreCase = true)) {
            return Result(true, if (e.isEmpty()) emptyList() else listOf(Segment(e, Kind.OK)), e, t)
        }
        val a = e.take(MAX_COMPARE_CHARS)
        val b = t.take(MAX_COMPARE_CHARS)
        val n = a.length
        val m = b.length
        val lcs = Array(n + 1) { IntArray(m + 1) }
        for (i in n - 1 downTo 0) {
            for (j in m - 1 downTo 0) {
                lcs[i][j] = if (a[i].equals(b[j], ignoreCase = true)) lcs[i + 1][j + 1] + 1 else maxOf(lcs[i + 1][j], lcs[i][j + 1])
            }
        }
        val segments = ArrayList<Segment>()
        fun emit(c: Char, kind: Kind) {
            val last = segments.lastOrNull()
            if (last != null && last.kind == kind) segments[segments.size - 1] = last.copy(text = last.text + c) else segments += Segment(c.toString(), kind)
        }
        var i = 0
        var j = 0
        while (i < n && j < m) {
            when {
                a[i].equals(b[j], ignoreCase = true) -> { emit(a[i], Kind.OK); i++; j++ }
                lcs[i + 1][j] >= lcs[i][j + 1] -> { emit(a[i], Kind.MISSING); i++ }
                else -> { emit(b[j], Kind.EXTRA); j++ }
            }
        }
        while (i < n) emit(a[i++], Kind.MISSING)
        while (j < m) emit(b[j++], Kind.EXTRA)
        return Result(false, segments, e, t)
    }

    /** 例句里把单词挖空（不区分大小写、整词匹配优先，匹配不到整词时退回子串），供拼写题面做上下文提示。 */
    fun blankOut(text: String, word: String, blank: String = "＿＿"): String {
        val w = collapse(word)
        if (text.isBlank() || w.length < 2) return text
        val whole = Regex("(?<![\\p{L}\\p{N}])" + Regex.escape(w) + "(?![\\p{L}\\p{N}])", RegexOption.IGNORE_CASE)
        if (whole.containsMatchIn(text)) return whole.replace(text, blank)
        return Regex(Regex.escape(w), RegexOption.IGNORE_CASE).replace(text, blank)
    }

    private val WHITESPACE = Regex("\\s+")
}
