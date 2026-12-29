package com.macedonga.visor.metaai

/** Local-only search. No index, query log or second copy of deleted entries. */
internal enum class DiaryKind { ALL, NOTES, PHOTOS, OFFLINE;
    fun accepts(note: Boolean, photo: Boolean, offline: Boolean) = when (this) {
        ALL -> true
        NOTES -> note
        PHOTOS -> photo
        OFFLINE -> offline
    }
}

/** A bounded excerpt centred near a match, including one deep inside a long recording's transcript. */
internal fun diaryExcerpt(value: String, query: String): String {
    val needle = query.trim()
    val at = if (needle.isEmpty()) 0 else value.indexOf(needle, ignoreCase = true).coerceAtLeast(0)
    var start = (at - 24).coerceAtLeast(0)
    var end = maxOf(start + 120, at + needle.length).coerceAtMost(value.length)
    if (start > 0 && value[start].isLowSurrogate()) start--
    if (end < value.length && end > 0 && value[end - 1].isHighSurrogate()) end++
    return (if (start > 0) "…" else "") + value.substring(start, end).replace('\n', ' ').replace('\r', ' ') + (if (end < value.length) "…" else "")
}

internal fun diaryMatches(query: String, question: String, answer: String, words: String): Boolean =
    query.isBlank() || question.contains(query, true) || answer.contains(query, true) || words.contains(query, true)
