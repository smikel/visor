package com.macedonga.visor.core.assistant

import kotlin.io.encoding.Base64

/** A fresh, deliberately narrow local inference path: no Brain prompt, memory, history, tools or remote fallback. */
internal data class TravelSelection(val local: Boolean, val model: String, val vision: Boolean, val epoch: String)

internal suspend fun answerTravelLocal(
    phone: OnPhone,
    selected: TravelSelection,
    current: () -> TravelSelection,
    question: String,
    photo: (suspend () -> ByteArray)? = null,
): String {
    require(question.isNotBlank() && question.length <= 9000)
    val model = phone.models.firstOrNull { it.id == selected.model && selected.local && selected.epoch.isNotBlank() }
        ?: error("Select a downloaded phone model")
    fun checkReady() {
        check(current() == selected && phone.state.value[model.id] == ModelState.Ready) { "Local model selection changed or is not ready" }
    }
    checkReady()
    val parts = JSONArray().put(JSONObject().put("type", "text").put("text", question))
    if (photo != null) {
        check(selected.vision && model.sees) { "Selected model does not support enabled vision" }
        val image = photo()
        require(image.size in 3..2_000_000) { "Selected photo size is unsupported" }
        parts.put(JSONObject().put("type", "image_url").put("image_url", JSONObject().put("url", "data:image/jpeg;base64," + Base64.encode(image))))
    }
    val messages = JSONArray()
        .put(JSONObject().put("role", "system").put("content", "Answer as a private offline travel guide. No tools, live data, or other memories are available. Be clear about uncertainty."))
        .put(JSONObject().put("role", "user").put("content", parts))
    val body = JSONObject().put("messages", messages).put("tool_choice", "none").put("max_tokens", 512)
    checkReady()
    val answer = phone.respond(model.id, body) { }
    checkReady()
    val choice = answer.getJSONArray("choices").getJSONObject(0)
    val message = choice.getJSONObject("message")
    check(!message.has("tool_calls") && !message.has("function_call") && choice.optString("finish_reason") != "tool_calls") { "Local travel model attempted a tool" }
    return (message.opt("content") as? String)?.trim()?.takeIf(String::isNotEmpty) ?: error("Local travel model returned no text")
}
