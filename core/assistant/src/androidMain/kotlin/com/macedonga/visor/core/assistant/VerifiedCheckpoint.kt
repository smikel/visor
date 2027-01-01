package com.macedonga.visor.core.assistant

import java.security.MessageDigest

internal suspend fun verifiedCheckpoint(file: java.io.File, bytes: Long, expected: String): Boolean {
    if (!file.isFile || file.length() != bytes) return false
    val digest = MessageDigest.getInstance("SHA-256")
    val buffer = ByteArray(1 shl 20)
    file.inputStream().use { input ->
        while (true) {
            kotlinx.coroutines.yield()
            val n = input.read(buffer)
            if (n < 0) break
            digest.update(buffer, 0, n)
        }
    }
    return digest.digest().joinToString("") { "%02x".format(it) } == expected
}
