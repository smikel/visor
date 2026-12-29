package com.macedonga.visor.core.media

import kotlin.math.abs
import kotlin.math.pow

enum class FilmLook { NATURAL, POSTCARD, FADED, MONO }

/** Non-destructive recipe; integer stops/percentages round trip exactly in the gallery index. */
data class PhotoTone(
    val look: FilmLook = FilmLook.NATURAL,
    val brightness: Int = 0, // quarter-stop steps, -4..4
    val contrast: Int = 0,   // -50..50%
    val warmth: Int = 0,     // -50..50
) {
    companion object { val NONE = PhotoTone() }

    /** Row-major RGB + alpha in 0..255, for both native export and Compose preview. */
    fun matrix(): FloatArray {
        val saturation = when (look) {
            FilmLook.POSTCARD -> 1.15f
            FilmLook.FADED -> 0.72f
            FilmLook.MONO -> 0f
            else -> 1f
        }
        val gain = 2.0.pow(brightness.coerceIn(-4, 4) / 4.0).toFloat()
        val slope = (1 + contrast.coerceIn(-50, 50) / 100f) * when (look) {
            FilmLook.FADED -> 0.83f
            FilmLook.MONO -> 1.08f
            else -> 1f
        }
        val temp = warmth.coerceIn(-50, 50) / 250f + when (look) {
            FilmLook.POSTCARD -> 0.04f
            FilmLook.FADED -> 0.025f
            else -> 0f
        }
        val luminance = floatArrayOf(.2126f, .7152f, .0722f)
        return FloatArray(20).apply {
            for (row in 0..2) {
                val white = when (row) { 0 -> 1 + temp; 2 -> 1 - temp; else -> 1f }
                for (col in 0..2) {
                    this[row * 5 + col] = gain * slope * white *
                        ((1 - saturation) * luminance[col] + (if (row == col) saturation else 0f))
                }
                this[row * 5 + 4] = 127.5f * (1 - slope)
            }
            this[18] = 1f // alpha unchanged
        }
    }
}

/** Relative detail score for equal-sized thumbnails of the SAME scene, not a subject or faces judgement. */
fun frameDetail(argb: IntArray, w: Int, h: Int): Double {
    if (w < 3 || h < 3 || argb.size.toLong() < w.toLong() * h) return Double.NEGATIVE_INFINITY
    fun y(i: Int): Int {
        val p = argb[i]
        return (54 * ((p ushr 16) and 255) + 183 * ((p ushr 8) and 255) + 19 * (p and 255)) ushr 8
    }
    var detail = 0L
    var clipped = 0
    var n = 0
    for (row in 1 until h - 1 step 2) for (col in 1 until w - 1 step 2) {
        val i = row * w + col
        val v = y(i)
        detail += abs(4 * v - y(i - 1) - y(i + 1) - y(i - w) - y(i + w)).coerceAtMost(220)
        if (v < 12 || v > 244) clipped++
        n++
    }
    return detail.toDouble() / n * (1 - 0.65 * clipped / n)
}
