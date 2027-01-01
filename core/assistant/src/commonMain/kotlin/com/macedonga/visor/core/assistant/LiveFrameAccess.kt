package com.macedonga.visor.core.assistant

/** Per-session camera permission. A non-null token covers only one uninterrupted, unpaused interval. */
internal class LiveFrameAccess(
    val snapshot: () -> Any?,
    val commit: (Any, () -> Unit) -> Boolean,
    val acquire: (Any) -> (() -> Unit)?,
) {
    fun permits(token: Any?) = token != null && snapshot() === token

    suspend fun read(token: Any?, capture: suspend () -> ByteArray?): ByteArray? {
        if (!permits(token)) return null
        return capture()?.takeIf { permits(token) }
    }
}
