package com.macedonga.visor.gallery

import android.app.Application
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.net.Uri
import com.macedonga.visor.core.media.CaptureType
import com.macedonga.visor.core.media.Darkroom
import com.macedonga.visor.core.media.Edit
import com.macedonga.visor.core.media.FilmLook
import com.macedonga.visor.core.media.GalleryIndex
import com.macedonga.visor.core.media.Kept
import com.macedonga.visor.core.media.PhotoTone
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import kotlin.math.abs

/** Android gallery save entry used by Editor's Done action, with a synthetic no-HEIC import. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, manifest = Config.NONE, sdk = [35])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PhotoDevelopTest {
    @Test fun gradeCropReopenReEditAndRestoreTheActualFile() = runBlocking {
        val ctx = RuntimeEnvironment.getApplication()
        val file = File.createTempFile("photo", ".jpg", ctx.cacheDir)
        val raw = Bitmap.createBitmap(64, 40, Bitmap.Config.ARGB_8888)
        raw.eraseColor(Color.rgb(150, 65, 20))
        file.outputStream().use { assertTrue(raw.compress(Bitmap.CompressFormat.JPEG, 95, it)) }
        raw.recycle()
        val original = file.readBytes()
        fun sample() = BitmapFactory.decodeFile(file.path).let { image ->
            val px = image.getPixel(image.width / 2, image.height / 2)
            Triple(image.width, image.height, px).also { image.recycle() }
        }
        val (_, _, before) = sample()
        val index = GalleryIndex(ctx)
        val item = Kept("photo-test", Uri.fromFile(file).toString(), CaptureType.PHOTO, 1700000000000)
        val recipe = Edit(crop = listOf(.25f, .25f, .75f, .75f), tone = PhotoTone(FilmLook.MONO, 1, 5))
        val next = Darkroom(ctx, index).apply(item, recipe)
        assertFalse(file.readBytes().contentEquals(original))
        val (w, h, grey) = sample()
        assertEquals(32, w); assertEquals(20, h)
        assertTrue(abs(Color.red(grey) - Color.blue(grey)) <= 3)
        val reopened = GalleryIndex(ctx)
        assertEquals(next, reopened.entries.value[item.handle])
        val room = Darkroom(ctx, reopened)
        room.apply(next, Edit(tone = PhotoTone(brightness = -4)))
        val (fullW, fullH, darker) = sample()
        assertEquals(64, fullW); assertEquals(40, fullH)
        // The second edit uses the retained colour original, not the previously exported grey crop.
        assertTrue(Color.red(darker) - Color.blue(darker) > 40)
        assertTrue(abs(Color.red(darker) - Color.red(before) / 2) <= 5)
        val dark = reopened.entries.value.getValue(item.handle)
        assertTrue(room.apply(dark, Edit()).edit.isOriginal)
        assertArrayEquals(original, file.readBytes())
        assertTrue(GalleryIndex(ctx).entries.value.getValue(item.handle).edit.isOriginal)
    }

    @Test fun refuseToInventAnOriginalForOldAlreadyEditedImports() = runBlocking {
        val ctx = RuntimeEnvironment.getApplication()
        val file = File.createTempFile("legacy", ".jpg", ctx.cacheDir)
        val seed = byteArrayOf(9, 8, 7)
        file.writeBytes(seed)
        val item = Kept("legacy-missing-original", Uri.fromFile(file).toString(), CaptureType.PHOTO, 1700000000000,
            edit = Edit(angle = 3f))
        val result = runCatching { Darkroom(ctx, GalleryIndex(ctx)).apply(item, Edit(tone = PhotoTone(FilmLook.FADED))) }
        assertTrue(result.isFailure)
        assertArrayEquals(seed, file.readBytes())
    }
}
