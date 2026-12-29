package com.macedonga.visor.core.assistant

/** Re-read current settings before any network call. The immutable snapshot named in the dialog must still match. */
suspend fun sendOneShotOnline(
    current: AssistantConfig, expected: AssistantConfig, allowed: Boolean, text: String,
    send: suspend (AssistantConfig, String) -> String,
): String {
    check(current == expected && current.supportsOneShotOnline) { "Selected provider changed or is unavailable" }
    if (!allowed) throw NotAllowed(current.service)
    val question = text.trim().also { check(it.isNotBlank() && it.length <= 6_000) { "Enter a shorter question" } }
    // A single call, with the frozen settings that the person approved. No alternative provider handles failure.
    return send(current, question)
}
