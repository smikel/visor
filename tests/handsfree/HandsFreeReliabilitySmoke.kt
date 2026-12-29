package com.macedonga.visor.core.assistant

fun main() {
    val stop = listOf("stop", "be quiet", "enough")
    check(isAssistantStop("Stop!", stop))
    check(isAssistantStop("stop, stop", stop))
    check(isAssistantStop("Be quiet.", stop))
    for (q in listOf("stop the music", "when is the next stop", "unstoppable", "what does enough mean", "")) {
        check(!isAssistantStop(q, stop))
    }
    check(acceptsAssistantChannel(0x8002, 2, 3, setOf(1)))
    check(acceptsAssistantChannel(0x8001, 2, 3, setOf(1)))
    check(!acceptsAssistantChannel(1, 2, 3, setOf(1)))
    // The peer can allocate its own new channel; reused current channel IDs are still valid.
    check(acceptsAssistantChannel(7, 2, 3, setOf(1)))
    check(acceptsAssistantChannel(0x8002, 2, 3, setOf(1,2)))
    check(isLocalAssistantChannel(2, 0x8002, 0x8003))
    check(!isLocalAssistantChannel(0x8002, 0x8002, 0x8003))
    check(!isLocalAssistantChannel(1, 0x8002, 0x8003))
    check(maySpeakReply(true, "current", "current", false))
    check(!maySpeakReply(true, "new", "old", false))
    check(!maySpeakReply(false, "old", "old", false))
    check(!maySpeakReply(true, "old", "old", true))
    check(currentMicrophone(true, 1, 1, "mic", "mic"))
    check(!currentMicrophone(true, 2, 1, "mic", "mic")) // same ID, new recording
    check(!currentMicrophone(true, 1, 1, "new", "mic"))
    check(!currentMicrophone(false, 1, 1, "mic", "mic"))
    println("Stop phrases, peer/local channel isolation, interrupted audio and stale microphone generations passed")
}
