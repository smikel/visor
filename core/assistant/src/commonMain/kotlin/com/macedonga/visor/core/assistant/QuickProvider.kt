package com.macedonga.visor.core.assistant

import com.macedonga.visor.core.assistant.mcp.toHttpUrlOrNull

/** Only compare active destination details; do not log or publish credentials. A change starts fresh history. */
internal fun sameAnswerDestination(a: AssistantConfig, b: AssistantConfig): Boolean {
    if (a.provider != b.provider) return false
    return when (a.provider) {
        Provider.PHONE -> a.onPhone == b.onPhone
        Provider.AGENT -> a.agent == b.agent && a.agentGeneration == b.agentGeneration
        Provider.MUSE -> a.muse == b.muse && a.museOneChat == b.museOneChat
        Provider.CHATGPT -> a.chatGpt == b.chatGpt && a.model == b.model
        else -> a.apiKey == b.apiKey && a.api == b.api && a.model == b.model && a.linesModel == b.linesModel
    } && a.phraseBaseUrl == b.phraseBaseUrl && a.phraseApiKey == b.phraseApiKey && a.phraseModel == b.phraseModel &&
        a.liveProvider == b.liveProvider &&
        (a.liveProvider == null || (a.effectiveLiveApi == b.effectiveLiveApi && a.effectiveLiveKey == b.effectiveLiveKey &&
            a.effectiveLiveModel == b.effectiveLiveModel && a.effectiveLiveVoice == b.effectiveLiveVoice)) &&
        a.tts == b.tts && (a.tts != TtsPath.CLOUD || (a.ttsBaseUrl == b.ttsBaseUrl && a.ttsApiKey == b.ttsApiKey &&
            a.ttsModel == b.ttsModel && a.ttsVoice == b.ttsVoice))
}

/** A custom server with merely default placeholder fields isn't a configured quick choice. */
fun quickConfigured(c: AssistantConfig): Boolean =
    c.hasModel && (c.provider != Provider.OPENAI_COMPATIBLE ||
        (c.model.isNotBlank() && c.baseUrl.toHttpUrlOrNull() != null))
