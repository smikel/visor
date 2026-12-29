package com.macedonga.visor.core.media

import kotlin.math.abs
import kotlin.math.roundToInt

fun main() {
    fun pixels(tone: PhotoTone, r: Int, g: Int, b: Int): List<Int> {
        val m = tone.matrix()
        check(m.slice(15..19) == listOf(0f,0f,0f,1f,0f))
        return (0..2).map { val i = it*5; (m[i]*r + m[i+1]*g + m[i+2]*b + m[i+4]).roundToInt().coerceIn(0,255) }
    }
    check(pixels(PhotoTone.NONE, 14,67,211) == listOf(14,67,211))
    check(pixels(PhotoTone(brightness=4), 50,80,40) == listOf(100,160,80))
    check(pixels(PhotoTone(look=FilmLook.MONO), 200,50,5).distinct().size == 1)
    val warm = pixels(PhotoTone(warmth=50), 90,90,90)
    check(warm[0] > warm[1] && warm[1] > warm[2])
    val faded = pixels(PhotoTone(look=FilmLook.FADED),0,0,0)
    check(faded.all { it > 0 })
    check(!Edit(tone=PhotoTone(look=FilmLook.MONO)).isOriginal && Edit().isOriginal)
    fun band(grey: Int) = -0x1000000 or (grey * 0x010101)
    val sharp = IntArray(64*64) { val x = it % 64; band(if (x/4 % 2 == 0) 48 else 200) }
    val blurred = IntArray(sharp.size) { i ->
        val x = i%64
        band((-3..3).sumOf { dx -> sharp[i-x+(x+dx).coerceIn(0,63)] and 255 }/7)
    }
    val s = frameDetail(sharp,64,64)
    val b = frameDetail(blurred,64,64)
    check(s > b && b > frameDetail(IntArray(sharp.size){band(128)},64,64))
    check(!frameDetail(intArrayOf(0),64,64).isFinite())
    val original = byteArrayOf(1,2,3,4,5,6) // last two bytes stand in for the motion trailer
    var media = original.copyOf()
    var backup = original.copyOf()
    var saved = false
    val error = runCatching {
        recoverablePhotoWrite(
            write = { media = byteArrayOf(9); error("partial write") },
            commit = { saved = true },
            restore = { media = backup.copyOf() },
            complete = { backup = byteArrayOf() },
        )
    }.exceptionOrNull()
    check(error?.message == "partial write" && !saved && media.contentEquals(original) && backup.isEmpty())
    backup = original.copyOf()
    val doubleFailure = runCatching {
        recoverablePhotoWrite(
            write = { media = byteArrayOf(9); error("partial write") },
            commit = { saved = true },
            restore = { error("permission revoked") },
            complete = { backup = byteArrayOf() },
        )
    }.exceptionOrNull()
    check(doubleFailure?.suppressed?.singleOrNull()?.message == "permission revoked")
    check(backup.contentEquals(original) && !saved)
    println("PASS: preview/export matrix identity, exposure, white balance, mono, faded blacks; edit reset and frame detail (sharp=$s blurred=$b)")
}
