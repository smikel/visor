package com.macedonga.visor.core.assistant

/** JVM-only smoke for the exact policy used by Android. No microphone, eyewear or inference is simulated. */
fun main() {
    check(recognitionRoute(true, true) == RecognitionRoute.DEVICE)
    check(recognitionRoute(true, false) == RecognitionRoute.UNAVAILABLE)
    check(recognitionRoute(false, true) == RecognitionRoute.DEVICE)
    check(recognitionRoute(false, false) == RecognitionRoute.SYSTEM)
    for (startedLocal in listOf(false, true)) for (nowLocal in listOf(false, true)) {
        check(mayUseSystemRecognition(startedLocal, nowLocal) == (!startedLocal && !nowLocal))
    }
    check(!mayUseCloudVoice(true, true))
    check(!mayUseCloudVoice(true, false))
    check(!mayUseCloudVoice(false, false))
    check(mayUseCloudVoice(false, true))
    println("Local voice route, offline-pack fallback and cloud speech policy passed")
}
