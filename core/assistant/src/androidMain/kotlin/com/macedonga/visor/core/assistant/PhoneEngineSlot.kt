package com.macedonga.visor.core.assistant

import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** One checkpoint may occupy native memory. A lease covers inference AND callbacks, not just initialization. */
internal class PhoneEngineSlot<T : Any>(
    private val open: suspend (String) -> T,
    private val close: suspend (T) -> Unit,
) {
    private val gate = Mutex()
    private var current: T? = null
    private var currentId: String? = null
    @Volatile var lastUse = 0L
        private set

    suspend fun <R> use(id: String, operation: suspend (T) -> R): R = gate.withLock {
        lastUse++
        if (currentId != id) {
            drop()
            current = open(id)
            currentId = id
        }
        operation(checkNotNull(current))
    }

    suspend fun keepOnly(id: String?) = gate.withLock { if (currentId != id) drop() }
    suspend fun remove(id: String) = gate.withLock { if (currentId == id) drop() }
    suspend fun releaseIfIdle(token: Long) = gate.withLock { if (lastUse == token) drop() }

    // Keep ownership if native teardown fails; never open a second engine over a failed teardown.
    private suspend fun drop() {
        current?.let { withContext(NonCancellable) { close(it) } }
        current = null
        currentId = null
    }
}
