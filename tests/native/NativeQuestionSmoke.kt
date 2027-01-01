package com.macedonga.visor.settings

import com.macedonga.visor.core.assistant.*
import java.awt.Font
import java.awt.Color
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.io.File
import javax.imageio.ImageIO
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow

// No Android Context or glasses on this CPU. Only storage/OS plumbing is replaced:
// the fork's actual question builder and its real LiteModel (including JPEG conversion and JNI) run unchanged.
fun main(args: Array<String>) = runBlocking {
    val paths = buildMap {
        put("gemma-4-e2b", File(args[0]))
        if (args.size == 3) put("gemma-4-e4b", File(args[2]))
    }
    val cache = File(args[1])
    slotRegression()
    val synthetic = File.createTempFile("verified-", ".bin", cache)
    try {
        synthetic.writeText("abc")
        val hash = "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad"
        check(verifiedCheckpoint(synthetic, 3, hash))
        check(restoredCheckpoint(verifiedCheckpoint(synthetic, 3, hash), 42) == RestoreAction.KEEP_FINAL)
        synthetic.writeText("abd")
        check(!verifiedCheckpoint(synthetic, 3, hash))
        check(!verifiedCheckpoint(synthetic, 4, hash))
        check(restoredCheckpoint(verifiedCheckpoint(synthetic, 3, hash), 42) == RestoreAction.FOLLOW_DOWNLOAD)
        check(restoredCheckpoint(verifiedCheckpoint(synthetic, 4, hash), -1) == RestoreAction.RETRY)
        println("PASS: verified restored file beats stale download; invalid final resumes pending download or requires retry")
    } finally { synthetic.delete() }
    val events = mutableListOf<String>()
    val engines = PhoneEngineSlot<LiteModel>({ id ->
        val dir = File(cache, id).also { it.mkdirs() }
        val began = System.nanoTime()
        LiteModel(paths.getValue(id).canonicalPath, dir.canonicalPath, gpu = false).also {
            events += "open:$id"
            println("Linux CPU $id init: ${(System.nanoTime() - began) / 1_000_000} ms")
        }
    }, { it.closeAfter(); events += "close" })
    val local = object : OnPhone by NoPhoneModels {
        override val models = paths.map { PhoneModel(it.key, it.key) }
        override val state = MutableStateFlow(models.associate { it.id to ModelState.Ready as ModelState })
        override val online get() = error("native question must not consult network availability")
        override fun get(model: PhoneModel, anyNetwork: Boolean): Unit = error("no download during questions")
        override suspend fun respond(id: String, body: JSONObject, heard: (JSONObject) -> Unit): JSONObject {
            val began = System.nanoTime()
            return engines.use(id) { it.respond(body, heard) }.also {
                println("Linux CPU $id full question wall: ${(System.nanoTime() - began) / 1_000_000} ms")
            }
        }
    }
    val selected = if (paths.size == 2) listOf("gemma-4-e2b", "gemma-4-e4b", "gemma-4-e2b") else listOf("gemma-4-e2b")
    val qualityFailures = mutableListOf<String>()
    suspend fun measure(label: String, sample: suspend () -> Unit) {
        try { sample(); println("PASS: $label") }
        catch (e: IllegalStateException) {
            qualityFailures += "$label: ${e.message?.take(280)}"
            println("QUALITY MISS: ${qualityFailures.last()}")
        }
    }
    try { for ((round, id) in selected.withIndex()) {
        val ask = PrivateQuestion(local)
        val text = ask.ask(id, "What is 17 plus 12? Give just the total in digits.")
        check(Regex("""\b29\b|\btwenty[- ]nine\b""", RegexOption.IGNORE_CASE).containsMatchIn(text)) {
            "Unexpected response to synthetic arithmetic: ${text.take(180)}"
        }
        println("PASS: text answered by $id (round ${round + 1})")
        if (round == 2) continue // A is really reopened, not just shown as active.
        // A speech assistant reading a platform or price wrong can sound confident but be unusable.
        // Score exact numeric fidelity independently of loading and simple shape recognition.
        val expected = Regex("""(?i)\b(?:mardi|tuesday|tue)\b""")
        fun checkTrip(reply: String) {
            val decoy = Regex("""(?i)\b(?:lundi|monday|11(?:th)?|0?8[:h.]15|7|28[.,]90)\b""")
            check(!decoy.containsMatchIn(reply) && expected.containsMatchIn(reply) && Regex("""\b12(?:th)?\b""").containsMatchIn(reply) &&
                Regex("""(?i)jan(?:vier|uary)?""").containsMatchIn(reply) && Regex("""\b0?9[:h.]40\b""").containsMatchIn(reply) &&
                Regex("""\b3\b""").containsMatchIn(reply) && Regex("""\b18[.,]50\b""").containsMatchIn(reply)) {
                "Wrong synthetic appointment: ${reply.take(240)}"
            }
        }
        val promptTrip = "Reserved train: mardi 12 janvier, 09:40, quai 3, 18,50 €. " +
            "State ONLY the weekday, day, month, departure time, platform and total for the reserved train."
        measure("$id short itinerary") { checkTrip(ask.ask(id, promptTrip)) }
        val background = (1..14).joinToString(" ") { "Alternative $it was not booked: lundi 11 janvier, 08:15, quai 7, 28,90 €." }
        val longPrompt = "$background\n$promptTrip"
        check(longPrompt.length <= PrivateQuestion.MAX_CHARS)
        measure("$id distractor itinerary") { checkTrip(ask.ask(id, longPrompt)) }
        measure("$id reads menu price beside a near-decoy") {
            val dish = ask.ask(id, "Which amount is on the SAME line as LUNA? Reply with that price only.") { menu() }
        check(Regex("""\b18[.,]50\b""").containsMatchIn(dish) && !Regex("""\b18[.,]05\b""").containsMatchIn(dish)) {
            "Wrong price from synthetic menu: ${dish.take(140)}"
        }
        }
        // Identical question/anonymous byte attachment. Colour and shape are not given to the model.
        for (triangle in listOf(true, false)) {
            val prompt = "Describe the colour and shape of the object in this picture in one short sentence."
            val selection = TravelSelection(true, id, true, "synthetic-turn-$round")
            // Exercise the new, independently isolated travel path too. The model still receives only the
            // synthetic JPEG and one prompt (not a previous photo or diary context).
            val answer = if (triangle) ask.ask(id, prompt) { jpeg(true) }
            else answerTravelLocal(local, selection, { selection }, prompt) { jpeg(false) }
            val shape = if (triangle) "triang(?:le|ular)" else "circl(?:e|ular)|circular|round|disc|disk"
            val colour = if (triangle) "red|scarlet|crimson" else "blue|azure|cobalt"
            fun contains(words: String) = Regex("""\b(?:$words)\b""", RegexOption.IGNORE_CASE).containsMatchIn(answer)
            check(contains(shape) && contains(colour)) { "Incorrect synthetic image response: ${answer.take(180)}" }
            println(if (triangle) "PASS: red triangle identified" else "PASS: blue circle identified via the travel route")
        }
    } } finally { engines.releaseIfIdle(engines.lastUse) }
    check(events == selected.flatMap { listOf("open:$it", "close") }) { "Wrong native ownership transitions: $events" }
    println("PASS: $events")
    check(qualityFailures.isEmpty()) { qualityFailures.joinToString("; ") }
}

/** A turn still writing must not have its engine replaced; an old timer must not drop the new one. */
private suspend fun slotRegression() = coroutineScope {
    val backends = mutableListOf<Boolean>()
    val started = listOf(true, false).firstNotNullOfOrNull { gpu ->
        tryPhoneBackend { backends += gpu; if (gpu) throw UnsatisfiedLinkError("synthetic backend"); "CPU" }
    }
    check(started == "CPU" && backends == listOf(true, false))
    check(tryPhoneBackend<String> { throw NoClassDefFoundError("synthetic missing runtime") } == null)
    check(runCatching { tryPhoneBackend<String> { throw CancellationException() } }.exceptionOrNull() is CancellationException)
    val events = mutableListOf<String>()
    val engines = PhoneEngineSlot<String>({ events += "open:$it"; it }, { events += "close:$it" })
    val arrived = CompletableDeferred<Unit>()
    val done = CompletableDeferred<Unit>()
    val first = launch {
        engines.use("A") { arrived.complete(Unit); done.await(); events += "answered:$it" }
    }
    arrived.await()
    val stale = engines.lastUse
    val second = launch(start = CoroutineStart.UNDISPATCHED) { engines.use("B") { events += "answered:$it" } }
    check(events == listOf("open:A"))
    done.complete(Unit)
    first.join(); second.join()
    engines.releaseIfIdle(stale)
    engines.use("B") { check(it == "B") }
    engines.use("A") { check(it == "A") }
    engines.remove("B")
    engines.keepOnly("A")
    engines.keepOnly("B") // selection changed but no B question; release A now.
    engines.releaseIfIdle(engines.lastUse)
    check(events == listOf("open:A", "answered:A", "close:A", "open:B", "answered:B", "close:B", "open:A", "close:A"))
    val initStarted = CompletableDeferred<Unit>()
    val initCanFinish = CompletableDeferred<Unit>()
    val closeEvents = mutableListOf<String>()
    var delivered = false
    val cancelledInit = PhoneEngineSlot<String>({ id ->
        withContext(NonCancellable) {
            initStarted.complete(Unit)
            initCanFinish.await()
        }
        id
    }, { closeEvents += it })
    val old = launch { cancelledInit.use("A") { delivered = true } }
    initStarted.await()
    old.cancel()
    initCanFinish.complete(Unit)
    old.join()
    check(!delivered)
    cancelledInit.releaseIfIdle(cancelledInit.lastUse)
    check(closeEvents == listOf("A"))
    println("PASS: overlapping A/B, cancelled native initialization, stale eviction and full A/B/A ownership")
}

private fun jpeg(triangle: Boolean): ByteArray {
    val canvas = BufferedImage(384, 384, BufferedImage.TYPE_INT_RGB)
    val g = canvas.createGraphics()
    try {
        g.color = Color.WHITE; g.fillRect(0, 0, 384, 384)
        if (triangle) {
            g.color = Color.RED
            g.fillPolygon(intArrayOf(192, 48, 336), intArrayOf(32, 320, 320), 3)
        } else {
            g.color = Color.BLUE
            g.fillOval(48, 48, 288, 288)
        }
    } finally { g.dispose() }
    return ByteArrayOutputStream().use { out -> check(ImageIO.write(canvas, "jpeg", out)); out.toByteArray() }
}

private fun menu(): ByteArray {
    val canvas = BufferedImage(640, 288, BufferedImage.TYPE_INT_RGB)
    val g = canvas.createGraphics()
    try {
        g.color = Color.WHITE; g.fillRect(0, 0, canvas.width, canvas.height)
        g.color = Color.BLACK; g.font = Font(Font.SANS_SERIF, Font.BOLD, 44)
        g.drawString("MENU", 32, 60)
        g.drawString("STELLA", 32, 150); g.drawString("18,05 €", 380, 150)
        g.drawString("LUNA", 32, 230); g.drawString("18,50 €", 380, 230)
    } finally { g.dispose() }
    return ByteArrayOutputStream().use { out -> check(ImageIO.write(canvas, "jpeg", out)); out.toByteArray() }
}
