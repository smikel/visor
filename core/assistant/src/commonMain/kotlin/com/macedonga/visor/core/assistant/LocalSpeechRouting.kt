package com.macedonga.visor.core.assistant

/** Do not treat EXTRA_PREFER_OFFLINE as a privacy control: use the strict Android factory, or no recogniser. */
enum class RecognitionRoute { DEVICE, SYSTEM, UNAVAILABLE }

fun recognitionRoute(localOnly: Boolean, deviceAvailable: Boolean): RecognitionRoute = when {
    deviceAvailable -> RecognitionRoute.DEVICE
    localOnly -> RecognitionRoute.UNAVAILABLE
    else -> RecognitionRoute.SYSTEM
}

/** No automatic retry to a potentially network-backed recogniser, including after a provider change. */
fun mayUseSystemRecognition(startedLocal: Boolean, nowLocal: Boolean) = !startedLocal && !nowLocal

internal fun mayUseCloudVoice(localOnly: Boolean, cloudSelected: Boolean) = !localOnly && cloudSelected
