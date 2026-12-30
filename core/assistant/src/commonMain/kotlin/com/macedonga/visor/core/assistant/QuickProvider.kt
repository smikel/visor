package com.macedonga.visor.core.assistant

/** Only compare active destination details; do not log or publish credentials. A change starts fresh history. */
internal fun sameAnswerDestination(a: AssistantConfig, b: AssistantConfig): Boolean {
    if (a.provider != b.provider) return false
    return when (a.provider) {
        Provider.PHONE -> a.onPhone == b.onPhone
        Provider.AGENT -> a.agent == b.agent
        Provider.MUSE -> a.muse == b.muse && a.museOneChat == b.museOneChat
        Provider.CHATGPT -> a.chatGpt == b.chatGpt && a.model == b.model
        else -> a.apiKey == b.apiKey && a.api == b.api && a.model == b.model && a.linesModel == b.linesModel
    } && a.phraseBaseUrl == b.phraseBaseUrl && a.phraseApiKey == b.phraseApiKey && a.phraseModel == b.phraseModel
}

/** A custom server with merely default placeholder fields isn't a configured quick choice. */
fun quickConfigured(c: AssistantConfig): Boolean =
    c.hasModel && (c.provider != Provider.OPENAI_COMPATIBLE ||
        (c.model.isNotBlank() && (c.baseUrl.startsWith("http://") || c.baseUrl.startsWith("https://"))))
