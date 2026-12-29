package com.macedonga.visor.metaai

/** A short extract, not a generated summary. Every line is taken from the transcription, in its original order. */
internal fun noteHighlights(words: String): List<String> {
    val matches = words.take(32000).splitToSequence(Regex("""(?<=[.!?])\s+|(?<=[。！？])|[\r\n]+""")).map { it.trim() }
        .filter { it.isNotEmpty() }.distinctBy { it.lowercase() }.take(250).toList()
    val action = Regex("""\b(need|must|remember|book|collect|call|buy|bring|meet|tomorrow|deadline|due)\b""", RegexOption.IGNORE_CASE)
    return matches.withIndex().sortedByDescending {
        (if (action.containsMatchIn(it.value)) 4 else 0) + (if (it.value.any(Char::isDigit)) 2 else 0) + (if (it.index == 0) 1 else 0)
    }.take(3).sortedBy { it.index }.map {
        if (it.value.length <= 180) it.value else it.value.take(177).let { piece ->
            (piece.lastIndexOf(' ').takeIf { space -> space >= 100 }?.let(piece::take) ?: piece).trimEnd { it.isHighSurrogate() }
        } + "…"
    }
}

/** Fixed delays only. The reminder label is built from the note timestamp, never transcript/title/summary. */
internal fun noteReminderAt(now: Long, minutes: Int): Long? =
    if (minutes in setOf(15, 60, 1440)) now + minutes * 60_000L else null

/** Takes only a verified recording timestamp; the notification callback cannot accidentally receive note text. */
internal suspend fun scheduleNoteReminder(
    minutes: Int, now: () -> Long, completedNoteAt: () -> Long?,
    canNotify: suspend () -> Boolean, store: suspend (recordedAt: Long, dueAt: Long) -> Boolean,
): Boolean {
    if (minutes !in setOf(15, 60, 1440) || completedNoteAt() == null || !canNotify()) return false
    val recorded = completedNoteAt() ?: return false
    return store(recorded, noteReminderAt(now(), minutes) ?: return false)
}
