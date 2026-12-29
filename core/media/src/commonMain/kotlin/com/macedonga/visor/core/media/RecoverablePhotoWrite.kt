package com.macedonga.visor.core.media

/**
 * A complete pre-write snapshot already exists. Restore it after an exception
 * (including cancellation); retain the snapshot if restoration itself fails.
 * The caller runs this synchronously, including close/commit, off the UI thread.
 */
internal fun recoverablePhotoWrite(write: () -> Unit, commit: () -> Unit, restore: () -> Unit, complete: () -> Unit) {
    try {
        write()
        commit()
    } catch (failure: Exception) {
        try {
            restore()
            complete()
        } catch (rollbackFailure: Exception) {
            failure.addSuppressed(rollbackFailure)
        }
        throw failure
    }
    complete()
}
