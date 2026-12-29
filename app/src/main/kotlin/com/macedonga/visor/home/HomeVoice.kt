package com.macedonga.visor.home

/** Deliberately exact: a fragment, a negation, or even "confirm" can never send a service call. */
internal enum class HomeVoice { READ, PREVIEW_ON, PREVIEW_OFF }
internal fun homeVoice(words: String?): HomeVoice? = when (words?.trim()?.lowercase()?.trimEnd('.', '!', '?')) {
    "read state", "check status" -> HomeVoice.READ
    "turn on", "turn light on", "turn the light on" -> HomeVoice.PREVIEW_ON
    "turn off", "turn light off", "turn the light off" -> HomeVoice.PREVIEW_OFF
    else -> null
}
