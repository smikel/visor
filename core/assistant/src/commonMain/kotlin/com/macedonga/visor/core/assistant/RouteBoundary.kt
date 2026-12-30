package com.macedonga.visor.core.assistant

/** Unknown legacy origins do not authorize a new request or history transfer. */
internal fun routeMatches(captured: String, active: String): Boolean = captured.isNotBlank() && captured == active
