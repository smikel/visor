package com.macedonga.visor.metaai

import kotlinx.coroutines.runBlocking

fun main() = runBlocking {
    val words = "A quiet morning. Small talk. We must collect the tickets at 17:00. " +
        "Bring exactly 12.50 euros. Small talk."
    val recap = noteHighlights(words)
    check(recap == listOf("A quiet morning.", "We must collect the tickets at 17:00.", "Bring exactly 12.50 euros."))
    check(recap.all { words.contains(it) })
    check(recap.all { diaryMatches(it, "", "", words) })
    check(noteHighlights("").isEmpty())
    check(noteHighlights("第一句。下一句！") == listOf("第一句。", "下一句！"))
    val long = "x".repeat(176) + "📸" + "x".repeat(100)
    check(noteHighlights(long).single().length <= 180)
    check(!noteHighlights(long).single().dropLast(1).last().isHighSurrogate())
    val due = mutableListOf<Pair<Long, Long>>()
    suspend fun attempt(minutes: Int, allowed: Boolean = true, note: Long? = 40L) =
        scheduleNoteReminder(minutes, { 100L }, { note }, { allowed }) { ts, at -> due.add(ts to at) }
    check(!attempt(0) && !attempt(10) && !attempt(60, false) && !attempt(60, true, null))
    var deleted = false
    check(!scheduleNoteReminder(60, { 100L }, { if (deleted) null else 40L }, { deleted = true; true }) { _,_ -> error("deleted") })
    check(due.isEmpty())
    for (m in listOf(15, 60, 1440)) check(attempt(m))
    check(due == listOf(40L to 900100L, 40L to 3600100L, 40L to 86400100L))
    check(!scheduleNoteReminder(60, { 100L }, { 40L }, { true }) { _, _ -> false })
    println("Local voice-note excerpts/search and explicit timestamp-only reminder gates passed")
}
