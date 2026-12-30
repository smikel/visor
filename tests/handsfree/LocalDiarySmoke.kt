package com.macedonga.visor.core.assistant

import java.nio.file.Files

/** Regression on the real Diary writer, JSON reloader and model context selectors. */
fun main() {
    val root = Files.createTempDirectory("visor-local-history-").toFile()
    try {
        fun open() = Diary(root, java.io.File(root, "legacy.json"), java.io.File(root, "legacy-photos"))
        val diary = open()
        val at = System.currentTimeMillis() - 10_000
        fun turn(id: String, delta: Long, local: Boolean, photo: String = "", epoch: String = if(local) "local-A" else "cloud-A", context: String = "main") =
            TurnRecord(id, at + delta, "question-$id", "answer-$id", conversation = "mixed", localOnly = local, image = photo, routeEpoch = epoch, contextScope = context)
        val ordinary = turn("ordinary", 0, false)
        val privateTurn = turn("sensitive", 100, true, "/private/photo.jpg")
        diary.record(ordinary)
        diary.record(privateTurn)
        // A duplicate protocol record on the public provider cannot downgrade an existing private ID.
        diary.record(privateTurn.copy(localOnly = false, routeEpoch = "cloud-B"))
        diary.record(turn("next-private", 200, true))
        diary.record(turn("next-cloud", 300, false))
        diary.record(turn("legacy", 310, false, epoch = ""))
        diary.record(turn("phrase-1", 320, false, context = "phrase"))
        diary.record(turn("live-1", 330, false, context = "live"))
        diary.record(turn("cloud-B", 340, false, epoch = "cloud-B"))
        val days = java.io.File(root, "days")
        val end = System.nanoTime() + 8_000_000_000L
        while (days.listFiles().orEmpty().none { it.readText().contains("cloud-B") } && System.nanoTime() < end) Thread.sleep(25)
        val loaded = open()
        val secret = checkNotNull(loaded.turn("sensitive"))
        check(secret.localOnly && secret.routeEpoch == "local-A" && secret.question == privateTurn.question && secret.image == privateTurn.image)
        val cloud = checkNotNull(loaded.turn("next-cloud"))
        val privateFollowUp = checkNotNull(loaded.turn("next-private"))
        check(loaded.modelPast(cloud).map { it.interactionId } == listOf("ordinary"))
        check(loaded.modelPast(cloud).none { it.image.isNotEmpty() })
        check(loaded.modelPast(privateFollowUp).last().interactionId == "sensitive")
        check(loaded.modelConversations("other", "cloud-A").flatten().map { it.interactionId } == listOf("ordinary", "next-cloud"))
        check(loaded.summaryTurns(secret.date, "cloud-A").map { it.interactionId } == listOf("ordinary", "next-cloud"))
        check(loaded.modelPast(checkNotNull(loaded.turn("cloud-B"))).isEmpty())
        check(loaded.modelPast(checkNotNull(loaded.turn("live-1"))).isEmpty())
        check(loaded.modelPast(checkNotNull(loaded.turn("phrase-1"))).isEmpty())
        check(loaded.summaryTurns(secret.date, "cloud-B").map { it.interactionId } == listOf("cloud-B"))
        check(loaded.modelConversations("other", "").isEmpty())
        check(routeMatches("cloud-A", "cloud-A") && !routeMatches("local-A", "cloud-A") && !routeMatches("", ""))
        check(loaded.turns.value.size == 8)
        println("Diary reload, local follow-up, cloud context/photo, conversation lookup and daily summary passed")
    } finally { root.deleteRecursively() }
}
