package dev.planetarium.sky.plugin.vocab.data

/**
 * SQLCipher 表结构（通过 `context.database.inTransaction { exec(...) }` 执行）。
 * 与 VOCAB_PLUGIN_PLAN.md 附录 B 同步维护；结构变更必须同时提升 DATA_VERSION 并实现 migrateData。
 */
object VocabSchema {
    const val DATA_VERSION: Int = 1

    val CREATE_STATEMENTS: List<String> = listOf(
        """
        CREATE TABLE IF NOT EXISTS vocab_decks (
          id INTEGER PRIMARY KEY AUTOINCREMENT,
          name TEXT NOT NULL,
          description TEXT NOT NULL DEFAULT '',
          sort_order INTEGER NOT NULL DEFAULT 0,
          archived INTEGER NOT NULL DEFAULT 0,
          new_per_day INTEGER,
          review_limit INTEGER,
          desired_retention REAL,
          card_directions TEXT NOT NULL DEFAULT 'forward',
          learn_order TEXT,
          review_order TEXT,
          fsrs_params TEXT,
          created_at_ms INTEGER NOT NULL,
          updated_at_ms INTEGER NOT NULL
        )
        """.trimIndent(),
        """
        CREATE TABLE IF NOT EXISTS vocab_notes (
          id INTEGER PRIMARY KEY AUTOINCREMENT,
          deck_id INTEGER NOT NULL,
          guid TEXT NOT NULL UNIQUE,
          word TEXT NOT NULL,
          reading TEXT NOT NULL DEFAULT '',
          meaning TEXT NOT NULL DEFAULT '',
          example TEXT NOT NULL DEFAULT '',
          note TEXT NOT NULL DEFAULT '',
          tags TEXT NOT NULL DEFAULT '',
          image_ref TEXT,
          audio_ref TEXT,
          starred INTEGER NOT NULL DEFAULT 0,
          manual_order INTEGER NOT NULL DEFAULT 0,
          source TEXT NOT NULL DEFAULT 'manual',
          created_at_ms INTEGER NOT NULL,
          updated_at_ms INTEGER NOT NULL
        )
        """.trimIndent(),
        "CREATE INDEX IF NOT EXISTS idx_vocab_notes_deck ON vocab_notes(deck_id, manual_order, id)",
        "CREATE INDEX IF NOT EXISTS idx_vocab_notes_word ON vocab_notes(word)",
        """
        CREATE TABLE IF NOT EXISTS vocab_cards (
          id INTEGER PRIMARY KEY AUTOINCREMENT,
          note_id INTEGER NOT NULL,
          direction TEXT NOT NULL,
          queue TEXT NOT NULL DEFAULT 'new',
          state TEXT NOT NULL DEFAULT 'LEARNING',
          step INTEGER,
          stability REAL,
          difficulty REAL,
          due_ms INTEGER NOT NULL,
          last_review_ms INTEGER,
          reps INTEGER NOT NULL DEFAULT 0,
          lapses INTEGER NOT NULL DEFAULT 0,
          leech INTEGER NOT NULL DEFAULT 0,
          learned_day INTEGER,
          buried_until_day INTEGER,
          UNIQUE(note_id, direction)
        )
        """.trimIndent(),
        "CREATE INDEX IF NOT EXISTS idx_vocab_cards_queue_due ON vocab_cards(queue, due_ms)",
        "CREATE INDEX IF NOT EXISTS idx_vocab_cards_note ON vocab_cards(note_id)",
        """
        CREATE TABLE IF NOT EXISTS vocab_review_log (
          id INTEGER PRIMARY KEY AUTOINCREMENT,
          card_id INTEGER NOT NULL,
          review_ms INTEGER NOT NULL,
          rating INTEGER NOT NULL,
          kind TEXT NOT NULL,
          state_before TEXT NOT NULL,
          optimizer_state INTEGER NOT NULL,
          scheduled_ms INTEGER NOT NULL,
          elapsed_ms INTEGER NOT NULL,
          duration_ms INTEGER,
          stability_after REAL,
          difficulty_after REAL,
          prev_card_json TEXT NOT NULL
        )
        """.trimIndent(),
        "CREATE INDEX IF NOT EXISTS idx_vocab_log_card ON vocab_review_log(card_id, review_ms)",
        "CREATE INDEX IF NOT EXISTS idx_vocab_log_time ON vocab_review_log(review_ms)",
        """
        CREATE TABLE IF NOT EXISTS vocab_sessions (
          id INTEGER PRIMARY KEY AUTOINCREMENT,
          kind TEXT NOT NULL,
          deck_id INTEGER,
          day_index INTEGER NOT NULL,
          started_ms INTEGER NOT NULL,
          finished_ms INTEGER,
          state_json TEXT NOT NULL
        )
        """.trimIndent(),
    )

    /** 评分日志的 kind 取值。 */
    object LogKind {
        const val LEARN_SESSION = "learn_session"
        const val LEARN = "learn"
        const val REVIEW = "review"
        const val RELEARN = "relearn"
        const val MANUAL = "manual"
    }

    /** 卡片方向。 */
    object Direction {
        const val FORWARD = "forward"
        const val REVERSE = "reverse"
        const val READING = "reading"
        val ALL = listOf(FORWARD, REVERSE, READING)
    }
}
