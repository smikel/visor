package com.macedonga.visor.metaai

// No phone, model or example diary needed. Compile beside the actual DiaryLookup.kt, then run its jar.
fun main() {
    for (note in listOf(false, true)) for (photo in listOf(false, true)) for (offline in listOf(false, true)) {
        check(DiaryKind.ALL.accepts(note, photo, offline))
        check(DiaryKind.NOTES.accepts(note, photo, offline) == note)
        check(DiaryKind.PHOTOS.accepts(note, photo, offline) == photo)
        check(DiaryKind.OFFLINE.accepts(note, photo, offline) == offline)
    }
    val transcript = "a".repeat(300) + " Dinner reservation at 19:00." + " b".repeat(150)
    for (fields in listOf(listOf(transcript, "", ""), listOf("", transcript, ""), listOf("", "", transcript))) {
        check(diaryMatches("RESERVATION", fields[0], fields[1], fields[2]))
        check(!diaryMatches("airline", fields[0], fields[1], fields[2]))
        check(diaryMatches("", fields[0], fields[1], fields[2]))
    }
    val preview = diaryExcerpt(transcript, "RESERVATION")
    check(preview.startsWith("…") && preview.endsWith("…") && "Dinner reservation at 19:00" in preview && preview.length <= 122)
    check(diaryExcerpt("short\ntext", "") == "short text")
    check(diaryExcerpt("", "anything").isEmpty())
    val emoji = "🍩"
    check(diaryExcerpt("a".repeat(119) + emoji + "a".repeat(20), "").endsWith(emoji + "…"))
    check(diaryExcerpt("xxx" + emoji + "a".repeat(23) + "match", "match").startsWith("…" + emoji))
    println("Diary filters, transcript matches, context and Unicode boundaries passed")
}
