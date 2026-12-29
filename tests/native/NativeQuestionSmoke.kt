package com.macedonga.visor.settings

import com.macedonga.visor.core.assistant.*
import java.awt.Color
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.io.File
import javax.imageio.ImageIO
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking

// No Android Context or glasses on this CPU. Only storage/OS plumbing is replaced:
// the fork's actual question builder and its real LiteModel (including JPEG conversion and JNI) run unchanged.
fun main(args: Array<String>) = runBlocking {
    val runtime = LiteModel(File(args[0]).canonicalPath, File(args[1]).canonicalPath, gpu = false)
    val local = object : OnPhone by NoPhoneModels {
        override val models = listOf(PhoneModel("pinned", "Gemma 4 E2B"))
        override val state = MutableStateFlow(mapOf<String, ModelState>("pinned" to ModelState.Ready))
        override val online get() = error("native question must not consult network availability")
        override fun get(model: PhoneModel, anyNetwork: Boolean): Unit = error("no download during questions")
        override suspend fun respond(id: String, body: JSONObject, heard: (JSONObject) -> Unit): JSONObject {
            check(id == "pinned")
            return runtime.respond(body, heard)
        }
    }
    try {
        val ask = PrivateQuestion(local)
        val text = ask.ask("pinned", "What is 17 plus 12? Give just the total in digits.")
        check(Regex("""\b29\b|\btwenty[- ]nine\b""", RegexOption.IGNORE_CASE).containsMatchIn(text)) {
            "Unexpected response to synthetic arithmetic: ${text.take(180)}"
        }
        println("PASS: text answered by the real model")
        // Identical question/anonymous byte attachment. Colour and shape are not given to the model.
        for (triangle in listOf(true, false)) {
            val prompt = "Describe the colour and shape of the object in this picture in one short sentence."
            val selection = TravelSelection(true, "pinned", true)
            // Exercise the new, independently isolated travel path too. The model still receives only the
            // synthetic JPEG and one prompt (not a previous photo or diary context).
            val answer = if (triangle) ask.ask("pinned", prompt) { jpeg(true) }
            else answerTravelLocal(local, selection, { selection }, prompt) { jpeg(false) }
            val shape = if (triangle) "triang(?:le|ular)" else "circl(?:e|ular)|circular|round|disc|disk"
            val colour = if (triangle) "red|scarlet|crimson" else "blue|azure|cobalt"
            fun contains(words: String) = Regex("""\b(?:$words)\b""", RegexOption.IGNORE_CASE).containsMatchIn(answer)
            check(contains(shape) && contains(colour)) { "Incorrect synthetic image response: ${answer.take(180)}" }
            println(if (triangle) "PASS: red triangle identified" else "PASS: blue circle identified via the travel route")
        }
    } finally { runtime.closeAfter() }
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
