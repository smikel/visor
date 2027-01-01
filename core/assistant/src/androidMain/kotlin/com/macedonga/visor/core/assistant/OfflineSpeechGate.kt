package com.macedonga.visor.core.assistant

import android.icu.util.ULocale

/** Main-thread-only. The adapter exposes no download, audio capture, or online-recogniser factory. */
internal class OfflineSpeechGate<R : Any>(
    private val open: () -> R?,
    private val probe: (R, String, (List<String>?) -> Unit) -> Unit,
    private val destroy: (R) -> Unit,
    private val after: (Long, () -> Unit) -> (() -> Unit),
) {
    private inner class Slot(val recognizer: R, val tag: String) {
        var waiting = true
        var live = true
        var language: String? = null
        var timer: (() -> Unit)? = null
        var consumer: ((R?, String?) -> Unit)? = null
    }
    private var idle: Slot? = null
    private var expiry: (() -> Unit)? = null

    /** Warm only the binding/support query. No microphone, audio samples, or transcripts exist here. */
    fun warm(tag: String) {
        if (idle?.tag == tag) return
        trim()
        val slot = create(tag) ?: return
        idle = slot
        expiry = after(20_000L) { if (idle === slot) trim() }
    }

    /** Release the speculative client only; never destroy a recogniser handed to an active session. */
    fun trim() {
        expiry?.invoke()
        expiry = null
        idle?.let { drop(it) }
        idle = null
    }

    /** Transfers ownership once; cancel() before delivery suppresses all late results. */
    fun take(tag: String, consumer: (R?, String?) -> Unit): () -> Unit {
        if (idle?.tag != tag) trim()
        val slot = idle ?: create(tag)
        expiry?.invoke()
        expiry = null
        idle = null
        if (slot == null) {
            consumer(null, null)
            return {}
        }
        slot.consumer = consumer
        deliver(slot)
        return { drop(slot) }
    }

    private fun create(tag: String): Slot? {
        val r = open() ?: return null
        val s = Slot(r, tag)
        fun finish(installed: List<String>?) {
            if (!s.live || !s.waiting) return
            s.waiting = false
            s.timer?.invoke()
            s.timer = null
            // Unknown means a vendor cannot answer in time. Try *this on-device service* only.
            s.language = if (installed == null) tag else offlineLanguage(tag, installed)
            deliver(s)
        }
        s.timer = after(1_200L) { finish(null) }
        try { probe(r, tag, ::finish) } catch (_: RuntimeException) { finish(null) }
        return s
    }

    private fun deliver(s: Slot) {
        val consumer = s.consumer ?: return
        if (!s.live || s.waiting) return
        s.consumer = null
        s.live = false
        if (s.language == null) {
            destroy(s.recognizer)
            consumer(null, null)
        } else consumer(s.recognizer, s.language)
    }

    private fun drop(s: Slot) {
        if (!s.live) return
        s.live = false
        s.consumer = null
        s.timer?.invoke()
        s.timer = null
        destroy(s.recognizer)
    }
}

/** Prefer the exact regional pack; substitute only when both language and likely script agree. */
internal fun offlineLanguage(wanted: String, installed: List<String>): String? {
    val candidates = installed.filter { it.isNotBlank() }
    candidates.firstOrNull { it.equals(wanted, ignoreCase = true) }?.let { return it }
    val target = ULocale.addLikelySubtags(ULocale.forLanguageTag(wanted))
    return candidates.firstOrNull {
        val alt = ULocale.addLikelySubtags(ULocale.forLanguageTag(it))
        alt.language == target.language && alt.script == target.script &&
            // Script alone doesn't distinguish all Chinese speech variants. Don't infer a dialect.
            (target.language != "zh" || target.country == alt.country)
    }
}
