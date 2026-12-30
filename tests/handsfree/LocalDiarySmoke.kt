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
        val phrase = turn("phrase-1", 320, false, context = "phrase")
        diary.record(phrase)
        diary.record(phrase.copy(contextScope = "main")) // Duplicate cannot grant broad sharing.
        diary.record(turn("live-text", 330, false, context = "live-text"))
        diary.record(turn("live-model", 335, false, context = "live-model"))
        diary.record(turn("external", 337, false, context = "external"))
        diary.record(turn("cloud-B", 340, false, epoch = "cloud-B"))
        // A -> B -> A by provider name still has a new scope for the second A.
        diary.record(turn("local-A-second", 350, true, epoch = "local-A2"))
        val days = java.io.File(root, "days")
        val end = System.nanoTime() + 8_000_000_000L
        while (days.listFiles().orEmpty().none { it.readText().contains("local-A-second") } && System.nanoTime() < end) Thread.sleep(25)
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
        check(loaded.modelPast(checkNotNull(loaded.turn("live-text"))).isEmpty())
        check(loaded.modelPast(checkNotNull(loaded.turn("live-model"))).isEmpty())
        check(loaded.modelPast(checkNotNull(loaded.turn("external"))).isEmpty())
        check(checkNotNull(loaded.turn("phrase-1")).contextScope == "phrase")
        check(loaded.modelPast(checkNotNull(loaded.turn("phrase-1"))).isEmpty())
        check(loaded.summaryTurns(secret.date, "cloud-B").map { it.interactionId } == listOf("cloud-B"))
        check(loaded.modelConversations("other", "").isEmpty())
        check(routeMatches("cloud-A", "cloud-A") && !routeMatches("local-A", "cloud-A") && !routeMatches("", "") && !routeMatches("cloud-A", "") && !routeMatches("", "cloud-A"))
        check(staleRoute(null, "cloud-B") && staleRoute("local-A", "cloud-B") && !staleRoute("cloud-B", "cloud-B"))
        check(matchedRouteImage(false, setOf("capture-1"), "capture-1"))
        check(!matchedRouteImage(false, setOf("capture-1"), "capture-old"))
        check(!matchedRouteImage(false, emptySet(), "capture-1"))
        check(!matchedRouteImage(false, setOf(""), ""))
        check(matchedRouteImage(true, emptySet(), ""))
        check(loaded.modelPast(checkNotNull(loaded.turn("local-A-second"))).isEmpty())
        val delivered = mutableListOf<String>()
        // Deliberately release old recognition, camera, model and speech callbacks out of order.
        // This exercises the very route predicates used at those production dispatch/acceptance boundaries,
        // not actual Bluetooth or Android inference callbacks.
        val active = "local-A2"
        listOf("L1-photo", "L2-question", "B-failure", "L1-recognition", "L1-model", "L2-answer", "L1-speech")
            .zip(listOf("local-A", active, "cloud-B", "local-A", "local-A", active, "local-A"))
            .forEach { (event, origin) -> if (routeMatches(origin, active)) delivered += event }
        check(delivered == listOf("L2-question", "L2-answer"))
        check(staleRoute("cloud-B", active) && staleRoute("local-A", active))
        check(loaded.turns.value.size == 11)
        println("Diary reload, local follow-up, cloud context/photo, conversation lookup and daily summary passed")
    } finally { root.deleteRecursively() }
}
