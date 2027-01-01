package com.macedonga.visor.core.assistant

import android.icu.util.ULocale

/** Exact regional pack first, then the same language and likely script. Do not infer Chinese dialects. */
internal fun installedSpeechLanguage(wanted: String, installed: List<String>): String? {
    val candidates = installed.filter { it.isNotBlank() && ULocale.forLanguageTag(it).language.isNotBlank() }
    candidates.firstOrNull { it.equals(wanted, ignoreCase = true) }?.let { return it }
    val target = ULocale.addLikelySubtags(ULocale.forLanguageTag(wanted))
    return candidates.firstOrNull {
        val alt = ULocale.addLikelySubtags(ULocale.forLanguageTag(it))
        alt.language == target.language && alt.script == target.script &&
            (target.language != "zh" || target.country == alt.country)
    }
}
