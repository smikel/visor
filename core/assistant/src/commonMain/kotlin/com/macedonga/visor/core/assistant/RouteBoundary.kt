package com.macedonga.visor.core.assistant

/** Unknown legacy origins do not authorize a new request or history transfer. */
internal fun routeMatches(captured: String, active: String): Boolean = captured.isNotBlank() && captured == active

/** A route observer can arrive after a new request started; do not cancel that request. */
internal fun staleRoute(captured: String?, active: String): Boolean = captured == null || !routeMatches(captured, active)

/** Only an exact same-request image ID may accompany an online question; local input can be unbound. */
internal fun matchedRouteImage(unboundLocal: Boolean, ids: Set<String>, offered: String): Boolean =
    unboundLocal || offered.isNotBlank() && offered in ids
