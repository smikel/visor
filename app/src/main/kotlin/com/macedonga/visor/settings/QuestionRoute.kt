package com.macedonga.visor.settings

/** Decide from public task metadata, never from a private transcript, still or answer. */
internal enum class QuestionKind { QUICK, PHOTO, REASONING }
internal enum class RouteAdvice { LOCAL, ONLINE_OFFER, LOCAL_REQUIRED, UNAVAILABLE }

internal fun recommendQuestion(kind: QuestionKind, local: Boolean, vision: Boolean, online: Boolean): RouteAdvice = when (kind) {
    QuestionKind.PHOTO -> if (local && vision) RouteAdvice.LOCAL else RouteAdvice.LOCAL_REQUIRED
    QuestionKind.QUICK -> if (local) RouteAdvice.LOCAL else if (online) RouteAdvice.ONLINE_OFFER else RouteAdvice.UNAVAILABLE
    QuestionKind.REASONING -> if (online) RouteAdvice.ONLINE_OFFER else if (local) RouteAdvice.LOCAL else RouteAdvice.UNAVAILABLE
}
