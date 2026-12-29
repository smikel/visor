package com.macedonga.visor.settings

import com.macedonga.visor.core.assistant.ModelState
import com.macedonga.visor.core.assistant.OnPhone
import java.util.Base64
import kotlinx.coroutines.CancellationException
import org.json.JSONArray
import org.json.JSONObject

/** The only backend this entry point can call is the installed phone runtime. No diary, tools or fallback. */
internal class PrivateQuestion(private val phone: OnPhone) {
    enum class Problem { NOT_READY, INPUT, PHOTO, ENGINE }

    class Unavailable(val problem: Problem) : Exception()

    suspend fun ask(id: String, prompt: String, photo: (suspend () -> ByteArray)? = null): String {
        val question = prompt.trim()
        if (question.isEmpty() || question.length > MAX_CHARS) throw Unavailable(Problem.INPUT)
        val model = phone.models.firstOrNull { it.id == id } ?: throw Unavailable(Problem.NOT_READY)
        fun checkReady() {
            if (phone.state.value[id] != ModelState.Ready) throw Unavailable(Problem.NOT_READY)
        }
        checkReady()
        if (photo != null && !model.sees) throw Unavailable(Problem.PHOTO)
        val parts = JSONArray().put(JSONObject().put("type", "text").put("text", question))
        if (photo != null) {
            val bytes = try {
                photo()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                throw Unavailable(Problem.PHOTO)
            }
            if (bytes.size !in 3..MAX_JPEG_BYTES) throw Unavailable(Problem.PHOTO)
            val url = "data:image/jpeg;base64," + Base64.getEncoder().encodeToString(bytes)
            parts.put(JSONObject().put("type", "image_url").put("image_url", JSONObject().put("url", url)))
        }
        val messages = JSONArray()
            .put(JSONObject().put("role", "system").put("content", "Answer the question briefly. If you cannot tell, say so."))
            .put(JSONObject().put("role", "user").put("content", parts))
        val request = JSONObject().put("messages", messages).put("tool_choice", "none").put("max_tokens", 320)
        checkReady()
        try {
            val result = phone.respond(id, request) {}.getJSONArray("choices").getJSONObject(0).getJSONObject("message")
            if (!result.isNull("tool_calls") || result.isNull("content")) throw Unavailable(Problem.ENGINE)
            return result.getString("content").trim().takeIf(String::isNotEmpty) ?: throw Unavailable(Problem.ENGINE)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            throw Unavailable(Problem.ENGINE)
        } catch (_: LinkageError) {
            // Unsupported native library/ABI: no remote-provider retry.
            throw Unavailable(Problem.ENGINE)
        }
    }

    companion object {
        const val MAX_CHARS = 1400
        const val MAX_JPEG_BYTES = 900_000
    }
}
