package com.macedonga.visor.core.assistant

import java.nio.file.Files

/** Regression on the real Diary writer, JSON reloader and model context selectors. */
fun main() {
    val root = Files.createTempDirectory("visor-local-history-").toFile()
    try {
        fun open() = Diary(root, java.io.File(root, "legacy.json"), java.io.File(root, "legacy-photos"))
        val diary = open()
        val at = System.currentTimeMillis() - 10_000
        fun turn(id: String, delta: Long, local: Boolean, photo: String = "") =
            TurnRecord(id, at + delta, "question-$id", "answer-$id", conversation = "mixed", localOnly = local, image = photo)
        val ordinary = turn("ordinary", 0, false)
        val privateTurn = turn("sensitive", 100, true, "/private/photo.jpg")
        diary.record(ordinary)
        diary.record(privateTurn)
        // A duplicate protocol record on the public provider cannot downgrade an existing private ID.
        diary.record(privateTurn.copy(localOnly = false))
        diary.record(turn("next-private", 200, true))
        diary.record(turn("next-cloud", 300, false))
        val days = java.io.File(root, "days")
        val end = System.nanoTime() + 8_000_000_000L
        while (days.listFiles().orEmpty().none { it.readText().contains("next-cloud") } && System.nanoTime() < end) Thread.sleep(25)
        val loaded = open()
        val secret = checkNotNull(loaded.turn("sensitive"))
        check(secret.localOnly && secret.question == privateTurn.question && secret.image == privateTurn.image)
        val cloud = checkNotNull(loaded.turn("next-cloud"))
        val privateFollowUp = checkNotNull(loaded.turn("next-private"))
        check(loaded.modelPast(cloud).map { it.interactionId } == listOf("ordinary"))
        check(loaded.modelPast(cloud).none { it.image.isNotEmpty() })
        check(loaded.modelPast(privateFollowUp).last().interactionId == "sensitive")
        check(loaded.modelConversations("other").flatten().map { it.interactionId } == listOf("ordinary", "next-cloud"))
        check(loaded.summaryTurns(secret.date).map { it.interactionId } == listOf("ordinary", "next-cloud"))
        check(loaded.turns.value.size == 4)
        println("Diary reload, local follow-up, cloud context/photo, conversation lookup and daily summary passed")
    } finally { root.deleteRecursively() }
}
