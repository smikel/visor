package com.macedonga.visor.core.assistant

import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow

private class Phone : OnPhone by NoPhoneModels {
    override val models = listOf(PhoneModel("local", "Installed", sees = true), PhoneModel("text", "Text", sees = false))
    override val state = MutableStateFlow<Map<String, ModelState>>(mapOf("local" to ModelState.Ready, "text" to ModelState.Ready))
    var calls = 0
    var response = chatAnswer("A local response")
    var route: (suspend () -> Unit)? = null
    override suspend fun respond(id: String, body: JSONObject, heard: (JSONObject) -> Unit): JSONObject {
        calls++
        check(id == "local")
        check(!body.has("tools") && body.getString("tool_choice") == "none")
        val messages = body.getJSONArray("messages")
        check(messages.length() == 2 && messages.getJSONObject(0).getString("role") == "system")
        val user = messages.getJSONObject(1).getJSONArray("content")
        check(user.getJSONObject(0).getString("text") == "Translate")
        if (user.length() == 2) check(user.getJSONObject(1).getJSONObject("image_url").getString("url") == "data:image/jpeg;base64,AQID")
        route?.invoke()
        return response
    }
}
fun main() = runBlocking {
    val phone = Phone()
    val local = TravelSelection(true, "local", true, "A1")
    var selected = local
    suspend fun ask(photo: (suspend () -> ByteArray)? = null) = answerTravelLocal(phone, selected, { selected }, "Translate", photo)
    check(ask() == "A local response")
    check(ask { byteArrayOf(1,2,3) } == "A local response")
    check(phone.calls == 2)
    selected = local.copy(local = false)
    check(runCatching { ask() }.isFailure)
    selected = local.copy(model = "absent")
    check(runCatching { ask() }.isFailure)
    selected = local.copy(model = "text")
    check(runCatching { ask { error("Must not read photo") } }.isFailure)
    selected = local
    phone.state.value = emptyMap()
    check(runCatching { ask() }.isFailure)
    phone.state.value = mapOf("local" to ModelState.Ready)
    check(runCatching { ask { selected = local.copy(local = false); byteArrayOf(1,2,3) } }.isFailure)
    check(phone.calls == 2)
    selected = local
    phone.response = chatAnswer("Do not return this", listOf("remember" to JSONObject()))
    check(runCatching { ask() }.isFailure)
    phone.response = JSONObject().put("choices", JSONArray())
    check(runCatching { ask() }.isFailure)
    phone.response = chatAnswer("")
    check(runCatching { ask() }.isFailure)
    phone.response = chatAnswer("A response from a changed model")
    phone.route = { selected = local.copy(model = "text") }
    check(runCatching { ask() }.isFailure)
    // A1 and A2 share the same model/provider/vision values. A delayed image must not even
    // enter the backend; an already-running A1 inference must not publish into A2.
    val second = local.copy(model = "text", epoch = "B")
    val returned = local.copy(epoch = "A2")
    selected = local
    phone.route = null
    val before = phone.calls
    val photoStarted = CompletableDeferred<Unit>()
    val photoMayFinish = CompletableDeferred<Unit>()
    val stalePhoto = async(start = CoroutineStart.UNDISPATCHED) {
        runCatching { ask { photoStarted.complete(Unit); photoMayFinish.await(); byteArrayOf(1,2,3) } }
    }
    photoStarted.await()
    selected = second; selected = returned
    photoMayFinish.complete(Unit)
    check(stalePhoto.await().isFailure && phone.calls == before)
    selected = local
    val engineStarted = CompletableDeferred<Unit>()
    val engineMayFinish = CompletableDeferred<Unit>()
    phone.route = { engineStarted.complete(Unit); engineMayFinish.await() }
    val staleAnswer = async(start = CoroutineStart.UNDISPATCHED) { runCatching { ask() } }
    engineStarted.await()
    selected = second; selected = returned
    engineMayFinish.complete(Unit)
    check(staleAnswer.await().isFailure && phone.calls == before + 1)
    phone.response = chatAnswer("Fresh A2 answer"); phone.route = null
    check(ask() == "Fresh A2 answer" && phone.calls == before + 2)
    println("PASS: delayed travel photo blocked before inference; delayed A1 answer rejected; fresh A2 accepted")
    println("Production travel route: private text/photo, no tools/history, missing models, invalid answers, selection races passed")
}
