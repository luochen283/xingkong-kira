package dev.planetarium.sky.plugin.vocab.compat

import dev.planetarium.sky.plugin.vocab.util.MiniJson
import dev.planetarium.sky.plugin.vocab.util.asJsonObject
import dev.planetarium.sky.plugin.vocab.util.bool
import dev.planetarium.sky.plugin.vocab.util.double
import dev.planetarium.sky.plugin.vocab.util.int
import dev.planetarium.sky.plugin.vocab.util.list
import dev.planetarium.sky.plugin.vocab.util.long
import dev.planetarium.sky.plugin.vocab.util.obj
import dev.planetarium.sky.plugin.vocab.util.string

/**
 * JSON 全量备份（计划第 7.3 节）：`{formatVersion, exportedAt, settings, decks[], notes[], cards[], reviewLog[]}`。
 *
 * 为了换机 / 回滚时按 guid 合并，卡片与日志不用数据库自增 id 引用，而用 `note_guid + direction`。
 * 本文件只做编解码，不碰数据库。
 */
object VocabBackupJson {

    const val FORMAT_VERSION: Int = 1
    const val FORMAT_NAME: String = "kira-vocab-backup"

    data class BackupDeck(
        val name: String,
        val description: String = "",
        val sortOrder: Long = 0L,
        val archived: Boolean = false,
        val newPerDay: Int? = null,
        val reviewLimit: Int? = null,
        val desiredRetention: Double? = null,
        val cardDirections: String = "forward",
        val learnOrder: String? = null,
        val reviewOrder: String? = null,
        val fsrsParams: String? = null,
        val createdAtMs: Long = 0L,
        val updatedAtMs: Long = 0L,
    )

    data class BackupNote(
        val deckName: String,
        val guid: String,
        val word: String,
        val reading: String = "",
        val meaning: String = "",
        val example: String = "",
        val note: String = "",
        val tags: String = "",
        val starred: Boolean = false,
        val manualOrder: Long = 0L,
        val source: String = "manual",
        val createdAtMs: Long = 0L,
        val updatedAtMs: Long = 0L,
        /** 图片（MediaRef JSON）与发音（`storage:audio/…`）引用；v0.7 起写入，旧备份缺省为 null。 */
        val imageRef: String? = null,
        val audioRef: String? = null,
    )

    data class BackupCard(
        val noteGuid: String,
        val direction: String,
        val queue: String,
        val state: String,
        val step: Int?,
        val stability: Double?,
        val difficulty: Double?,
        val dueMs: Long,
        val lastReviewMs: Long?,
        val reps: Int = 0,
        val lapses: Int = 0,
        val leech: Boolean = false,
        val learnedDay: Long? = null,
        val buriedUntilDay: Long? = null,
    )

    data class BackupLog(
        val noteGuid: String,
        val direction: String,
        val reviewMs: Long,
        val rating: Int,
        val kind: String,
        val stateBefore: String,
        val optimizerState: Int,
        val scheduledMs: Long,
        val elapsedMs: Long,
        val durationMs: Long?,
        val stabilityAfter: Double?,
        val difficultyAfter: Double?,
        val prevCardJson: String,
    )

    data class Bundle(
        val exportedAtMs: Long,
        val settings: Map<String, String> = emptyMap(),
        val decks: List<BackupDeck> = emptyList(),
        val notes: List<BackupNote> = emptyList(),
        val cards: List<BackupCard> = emptyList(),
        val reviewLog: List<BackupLog> = emptyList(),
    )

    fun encode(bundle: Bundle): String = MiniJson.encode(
        linkedMapOf(
            "format" to FORMAT_NAME,
            "formatVersion" to FORMAT_VERSION,
            "exportedAt" to bundle.exportedAtMs,
            "settings" to bundle.settings,
            "decks" to bundle.decks.map { d ->
                linkedMapOf(
                    "name" to d.name, "description" to d.description, "sortOrder" to d.sortOrder, "archived" to d.archived,
                    "newPerDay" to d.newPerDay, "reviewLimit" to d.reviewLimit, "desiredRetention" to d.desiredRetention,
                    "cardDirections" to d.cardDirections, "learnOrder" to d.learnOrder, "reviewOrder" to d.reviewOrder,
                    "fsrsParams" to d.fsrsParams, "createdAt" to d.createdAtMs, "updatedAt" to d.updatedAtMs,
                )
            },
            "notes" to bundle.notes.map { n ->
                linkedMapOf(
                    "deck" to n.deckName, "guid" to n.guid, "word" to n.word, "reading" to n.reading, "meaning" to n.meaning,
                    "example" to n.example, "note" to n.note, "tags" to n.tags, "starred" to n.starred, "manualOrder" to n.manualOrder,
                    "source" to n.source, "createdAt" to n.createdAtMs, "updatedAt" to n.updatedAtMs,
                    "imageRef" to n.imageRef, "audioRef" to n.audioRef,
                )
            },
            "cards" to bundle.cards.map { c ->
                linkedMapOf(
                    "noteGuid" to c.noteGuid, "direction" to c.direction, "queue" to c.queue, "state" to c.state, "step" to c.step,
                    "stability" to c.stability, "difficulty" to c.difficulty, "due" to c.dueMs, "lastReview" to c.lastReviewMs,
                    "reps" to c.reps, "lapses" to c.lapses, "leech" to c.leech, "learnedDay" to c.learnedDay, "buriedUntilDay" to c.buriedUntilDay,
                )
            },
            "reviewLog" to bundle.reviewLog.map { l ->
                linkedMapOf(
                    "noteGuid" to l.noteGuid, "direction" to l.direction, "review" to l.reviewMs, "rating" to l.rating, "kind" to l.kind,
                    "stateBefore" to l.stateBefore, "optimizerState" to l.optimizerState, "scheduled" to l.scheduledMs, "elapsed" to l.elapsedMs,
                    "duration" to l.durationMs, "stabilityAfter" to l.stabilityAfter, "difficultyAfter" to l.difficultyAfter, "prevCard" to l.prevCardJson,
                )
            },
        ),
    )

    fun decode(json: String): Bundle {
        val o = MiniJson.parse(json).asJsonObject()
        require(o.string("format") == FORMAT_NAME) { "不是词卡学习的备份文件（format=${o.string("format")}）" }
        val version = o.int("formatVersion") ?: 0
        require(version in 1..FORMAT_VERSION) { "备份版本 $version 高于本版本支持的 $FORMAT_VERSION，请先升级应用" }
        val settings = o.obj("settings")?.mapValues { it.value?.toString() ?: "" } ?: emptyMap()
        val decks = o.list("decks").map { it.asJsonObject() }.map { d ->
            BackupDeck(
                name = d.string("name") ?: "",
                description = d.string("description") ?: "",
                sortOrder = d.long("sortOrder") ?: 0L,
                archived = d.bool("archived") ?: false,
                newPerDay = d.int("newPerDay"),
                reviewLimit = d.int("reviewLimit"),
                desiredRetention = d.double("desiredRetention"),
                cardDirections = d.string("cardDirections") ?: "forward",
                learnOrder = d.string("learnOrder"),
                reviewOrder = d.string("reviewOrder"),
                fsrsParams = d.string("fsrsParams"),
                createdAtMs = d.long("createdAt") ?: 0L,
                updatedAtMs = d.long("updatedAt") ?: 0L,
            )
        }.filter { it.name.isNotBlank() }
        val notes = o.list("notes").map { it.asJsonObject() }.map { n ->
            BackupNote(
                deckName = n.string("deck") ?: "",
                guid = n.string("guid") ?: "",
                word = n.string("word") ?: "",
                reading = n.string("reading") ?: "",
                meaning = n.string("meaning") ?: "",
                example = n.string("example") ?: "",
                note = n.string("note") ?: "",
                tags = n.string("tags") ?: "",
                starred = n.bool("starred") ?: false,
                manualOrder = n.long("manualOrder") ?: 0L,
                source = n.string("source") ?: "import:json",
                createdAtMs = n.long("createdAt") ?: 0L,
                updatedAtMs = n.long("updatedAt") ?: 0L,
                imageRef = n.string("imageRef")?.ifBlank { null },
                audioRef = n.string("audioRef")?.ifBlank { null },
            )
        }.filter { it.guid.isNotBlank() && it.word.isNotBlank() }
        val cards = o.list("cards").map { it.asJsonObject() }.map { c ->
            BackupCard(
                noteGuid = c.string("noteGuid") ?: "",
                direction = c.string("direction") ?: "forward",
                queue = c.string("queue") ?: "new",
                state = c.string("state") ?: "LEARNING",
                step = c.int("step"),
                stability = c.double("stability"),
                difficulty = c.double("difficulty"),
                dueMs = c.long("due") ?: 0L,
                lastReviewMs = c.long("lastReview"),
                reps = c.int("reps") ?: 0,
                lapses = c.int("lapses") ?: 0,
                leech = c.bool("leech") ?: false,
                learnedDay = c.long("learnedDay"),
                buriedUntilDay = c.long("buriedUntilDay"),
            )
        }.filter { it.noteGuid.isNotBlank() }
        val logs = o.list("reviewLog").map { it.asJsonObject() }.map { l ->
            BackupLog(
                noteGuid = l.string("noteGuid") ?: "",
                direction = l.string("direction") ?: "forward",
                reviewMs = l.long("review") ?: 0L,
                rating = l.int("rating") ?: 3,
                kind = l.string("kind") ?: "review",
                stateBefore = l.string("stateBefore") ?: "LEARNING",
                optimizerState = l.int("optimizerState") ?: 0,
                scheduledMs = l.long("scheduled") ?: 0L,
                elapsedMs = l.long("elapsed") ?: 0L,
                durationMs = l.long("duration"),
                stabilityAfter = l.double("stabilityAfter"),
                difficultyAfter = l.double("difficultyAfter"),
                prevCardJson = l.string("prevCard") ?: "{}",
            )
        }.filter { it.noteGuid.isNotBlank() && it.rating in 1..4 }
        return Bundle(
            exportedAtMs = o.long("exportedAt") ?: 0L,
            settings = settings,
            decks = decks,
            notes = notes,
            cards = cards,
            reviewLog = logs,
        )
    }
}
