package com.macedonga.visor.settings

import com.macedonga.visor.core.assistant.ModelState
import com.macedonga.visor.core.assistant.NoPhoneModels
import com.macedonga.visor.core.assistant.OnPhone
import com.macedonga.visor.core.assistant.PhoneModel
import com.macedonga.visor.core.assistant.chatAnswer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class PrivateQuestionTest {
    private class Local(sees: Boolean = true) : OnPhone by NoPhoneModels {
        override val models = listOf(PhoneModel("model", "Installed", sees = sees))
        override val state = MutableStateFlow(mapOf<String, ModelState>("model" to ModelState.Ready))
        override val online get() = error("private questions must not even consult network status")
        override fun get(model: PhoneModel, anyNetwork: Boolean): Unit = error("must not start network downloads")
        val requests = mutableListOf<JSONObject>()
        var fail: Throwable? = null
        var output: JSONObject = chatAnswer("answer")
        override suspend fun respond(id: String, body: JSONObject, heard: (JSONObject) -> Unit): JSONObject {
            assertEquals("model", id)
            requests.add(body)
            fail?.let { throw it }
            return output
        }
    }

    private fun failure(expected: PrivateQuestion.Problem, body: suspend () -> Unit) = runBlocking {
        try {
            body()
            fail("expected " + expected)
        } catch (e: PrivateQuestion.Unavailable) {
            assertEquals(expected, e.problem)
        }
    }

    @Test fun textAndOneExplicitStill() = runBlocking {
        val engine = Local()
        val entry = PrivateQuestion(engine)
        assertEquals("answer", entry.ask("model", "What is this?") { byteArrayOf(-1,-40,-1) })
        assertEquals("answer", entry.ask("model", "Text only"))
        val photo = engine.requests[0].getJSONArray("messages").getJSONObject(1).getJSONArray("content")
        assertEquals("data:image/jpeg;base64,/9j/", photo.getJSONObject(1).getJSONObject("image_url").getString("url"))
        val text = engine.requests[1]
        assertEquals(2, text.getJSONArray("messages").length())
        val content = text.getJSONArray("messages").getJSONObject(1).getJSONArray("content")
        assertEquals(1, content.length())
        assertEquals("Text only", content.getJSONObject(0).getString("text"))
        assertTrue(engine.requests.all { it.getString("tool_choice") == "none" && !it.has("tools") })
    }

    @Test fun noModelOrGoneDuringLoadNeverCallsEngine() {
        val engine = Local()
        val entry = PrivateQuestion(engine)
        failure(PrivateQuestion.Problem.NOT_READY) { entry.ask("unknown", "why") { error("must not open photo") } }
        failure(PrivateQuestion.Problem.NOT_READY) {
            entry.ask("model", "why") { engine.state.value = mapOf("model" to ModelState.Absent); byteArrayOf(1,2,3) }
        }
        failure(PrivateQuestion.Problem.NOT_READY) { entry.ask("model", "why") { error("must not open photo") } }
        assertTrue(engine.requests.isEmpty())
    }

    @Test fun invalidInputAndImagesNeverRun() {
        val engine = Local()
        val entry = PrivateQuestion(engine)
        failure(PrivateQuestion.Problem.INPUT) { entry.ask("model", "  ") }
        failure(PrivateQuestion.Problem.INPUT) { entry.ask("model", "x".repeat(PrivateQuestion.MAX_CHARS + 1)) }
        failure(PrivateQuestion.Problem.PHOTO) { entry.ask("model", "read") { ByteArray(PrivateQuestion.MAX_JPEG_BYTES + 1) } }
        failure(PrivateQuestion.Problem.PHOTO) { entry.ask("model", "read") { error("deleted") } }
        failure(PrivateQuestion.Problem.PHOTO) { PrivateQuestion(Local(false)).ask("model", "read") { error("must not open") } }
        assertTrue(engine.requests.isEmpty())
    }

    @Test fun noToolsNoRetryOrFallbackOnFailure() {
        val engine = Local()
        val entry = PrivateQuestion(engine)
        engine.output = chatAnswer("", listOf("tool" to JSONObject()))
        failure(PrivateQuestion.Problem.ENGINE) { entry.ask("model", "why") }
        engine.output = chatAnswer(" ")
        failure(PrivateQuestion.Problem.ENGINE) { entry.ask("model", "why") }
        engine.fail = IllegalStateException("driver")
        failure(PrivateQuestion.Problem.ENGINE) { entry.ask("model", "why") }
        engine.fail = UnsatisfiedLinkError("abi")
        failure(PrivateQuestion.Problem.ENGINE) { entry.ask("model", "why") }
        assertEquals(4, engine.requests.size)
    }

    @Test fun cancellationPropagates() = runBlocking {
        val engine = Local()
        val cancelled = CancellationException("leave")
        engine.fail = cancelled
        try { PrivateQuestion(engine).ask("model","stop"); fail("must cancel") }
        catch (e: CancellationException) { assertSame(cancelled, e) }
        assertEquals(1, engine.requests.size)
    }
}
