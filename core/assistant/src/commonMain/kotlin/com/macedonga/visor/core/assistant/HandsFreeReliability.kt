package com.macedonga.visor.core.assistant

/** Only an entire stop phrase (possibly repeated) may be consumed. A question containing "stop" is still a question. */
internal fun isAssistantStop(text: String, phrases: List<String>): Boolean {
    val words = text.filter(Char::isLetterOrDigit).lowercase()
    return words.isNotEmpty() && phrases.any { phrase ->
        val stop = phrase.filter(Char::isLetterOrDigit).lowercase()
        stop.isNotEmpty() && words.replace(stop, "").isEmpty()
    }
}

/** Ignore delayed service messages from a superseded registration sharing the same socket. */
internal fun acceptsAssistantChannel(received: Int, messageChannel: Int?, streamChannel: Int?, retired: Set<Int>): Boolean {
    // ChannelRegistry uses distinct local and peer namespaces. Inbound with the originator bit set is peer-opened,
    // so it can have the same masked numeric ID as a retired local channel without being stale.
    if (received and 0x8000 != 0) return true
    val channel = received and 0x7FFF
    return channel !in retired || listOfNotNull(messageChannel, streamChannel).any { channel == (it and 0x7FFF) }
}

/** Inbound close and error events name raw channel IDs just like ordinary inbound service messages. */
internal fun isLocalAssistantChannel(received: Int, messageChannel: Int?, streamChannel: Int?): Boolean =
    received and 0x8000 == 0 && listOfNotNull(messageChannel, streamChannel).any { (received and 0x7FFF) == (it and 0x7FFF) }

/** The active turn alone may send audio and finish the response. */
internal fun maySpeakReply(currentLink: Boolean, voiced: String, interaction: String, cut: Boolean): Boolean =
    currentLink && voiced == interaction && !cut

/** Capture the generation at recognizer creation and verify it after any asynchronous wait. */
internal fun currentMicrophone(currentLink: Boolean, generation: Int, expectedGeneration: Int, activeId: String?, expectedId: String): Boolean =
    currentLink && generation == expectedGeneration && activeId == expectedId
