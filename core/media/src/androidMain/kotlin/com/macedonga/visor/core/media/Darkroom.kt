package com.macedonga.visor.core.media

import android.content.Context
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.system.Os
import java.io.File
import java.io.FileDescriptor
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Makes a photo again from what it was taken as: the glasses' HEIC, or the frame of its clip that was picked, turned
 * and cut as the edit says, and written over the phone copy, still a Motion Photo when it was one. Nothing is lost:
 * the HEIC and the clip stay, so an edit can always be changed or undone.
 */
class Darkroom(private val context: Context, private val index: GalleryIndex) {
    private companion object {
        const val STRIP_HEIGHT = 128
        const val STRIP_BATCH = 6
    }

    private val scratch = File(context.cacheDir, "darkroom")
    private val stripLock = Mutex()
    private val writeLock = Mutex()
    private fun fallback(kept: Kept) = index.originalMedia(kept.handle)

    private fun legacyMedia(kept: Kept) = File(index.originals(kept.handle), "legacy-motion.jpg")
    private fun rollback(kept: Kept) = File(index.originals(kept.handle), "pending-photo-rollback.jpg")

    private fun snapshot(kept: Kept, destination: File) {
        if (destination.isFile) return
        val dir = destination.parentFile!!
        check(dir.isDirectory || dir.mkdirs()) { "Cannot preserve the original photo" }
        val part = File.createTempFile("photo-original-", ".tmp", dir)
        try {
            checkNotNull(context.contentResolver.openInputStream(Uri.parse(kept.uri))).use { input ->
                part.outputStream().use { out ->
                    check(input.copyTo(out) > kept.clipBytes)
                    out.fd.sync()
                }
            }
            check(part.renameTo(destination)) { "Cannot preserve the original photo" }
        } finally { part.delete() }
    }

    // Always retain complete unedited media (including the MP4 trailer), even when
    // a separate HEIC exists. For old edited HEIC imports, retain their clip source
    // separately rather than pretending the previous edited JPEG was pristine.
    private fun preserveStill(kept: Kept) {
        if (fallback(kept).isFile) return
        if (kept.edit.isOriginal) snapshot(kept, fallback(kept))
        else {
            check(File(index.originals(kept.handle), Assembly.STILL).isFile) {
                "Original is unavailable; refusing to overwrite the edited photo"
            }
            if (kept.clipBytes > 0) snapshot(kept, legacyMedia(kept))
        }
    }

    private fun replacePublic(kept: Kept, write: (java.io.OutputStream) -> Unit, commit: () -> Unit) {
        val restore = rollback(kept)
        // Keep the last complete pre-write copy even if rollback itself failed.
        snapshot(kept, restore)
        recoverablePhotoWrite(
            write = { checkNotNull(context.contentResolver.openOutputStream(Uri.parse(kept.uri), "wt")).use(write) },
            commit = commit,
            restore = {
                restore.inputStream().use { input ->
                    checkNotNull(context.contentResolver.openOutputStream(Uri.parse(kept.uri), "wt")).use { out -> input.copyTo(out) }
                }
            },
            complete = { restore.delete() },
        )
    }

    /**
     * Runs [read] on the live photo's clip where it sits, the last [Kept.clipBytes] of its Motion Photo, as a file
     * descriptor, an offset and a length. Nothing is copied out.
     */
    private fun <T> readClip(kept: Kept, read: (FileDescriptor, Long, Long) -> T): T? {
        if (kept.clipBytes <= 0) return null
        return runCatching {
            val retained = listOf(fallback(kept), legacyMedia(kept)).firstOrNull { it.isFile }
            if (retained != null) retained.inputStream().use { input ->
                check(retained.length() > kept.clipBytes)
                read(input.fd, retained.length() - kept.clipBytes, kept.clipBytes)
            } else checkNotNull(context.contentResolver.openFileDescriptor(Uri.parse(kept.uri), "r")).use { pfd ->
                check(pfd.statSize > kept.clipBytes)
                read(pfd.fileDescriptor, pfd.statSize - kept.clipBytes, kept.clipBytes)
            }
        }.getOrNull()
    }

    /** The clip's bytes, for a Motion Photo written again. Read before the file is opened for writing. */
    private fun clipBytes(kept: Kept): ByteArray? = readClip(kept) { fd, offset, length ->
        val bytes = ByteArray(length.toInt())
        var read = 0
        while (read < bytes.size) {
            val n = Os.pread(fd, bytes, read, bytes.size - read, offset + read)
            check(n > 0) { "the clip ended early" }
            read += n
        }
        bytes
    }

    /** The picture an edit starts from, full size: the picked frame of the clip, or the still. */
    suspend fun source(kept: Kept, frameUs: Long?): Bitmap? = withContext(Dispatchers.IO) {
        runCatching {
            if (frameUs != null) readClip(kept) { fd, offset, length -> clipFrame(fd, offset, length, frameUs) }
            else {
                val heic = File(index.originals(kept.handle), Assembly.STILL)
                if (heic.isFile) decodeStill(heic)
                else if (fallback(kept).isFile) ImageDecoder.decodeBitmap(ImageDecoder.createSource(fallback(kept))) { d, _, _ -> d.allocator = ImageDecoder.ALLOCATOR_SOFTWARE }
                else ImageDecoder.decodeBitmap(ImageDecoder.createSource(context.contentResolver, Uri.parse(kept.uri))) { d, _, _ -> d.allocator = ImageDecoder.ALLOCATOR_SOFTWARE }
            }
        }.getOrNull()
    }

    /** Every frame's time in the clip, for the editor's strip. */
    suspend fun frameTimes(kept: Kept): List<Long> = withContext(Dispatchers.IO) { readClip(kept) { fd, offset, length -> frameTimesUs(fd, offset, length) } }.orEmpty()

    /** The clip's frames, small, for the editor's strip: decoded a few at a time from the start, in one pass. */
    suspend fun strip(kept: Kept): List<Bitmap> = stripLock.withLock {
        withContext(Dispatchers.IO) {
            readClip(kept) { fd, offset, length -> stripFrames(fd, offset, length) }.orEmpty()
        }
    }

    private fun stripFrames(fd: FileDescriptor, offset: Long, length: Long): List<Bitmap> {
        val count = frameTimesUs(fd, offset, length).size
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(fd, offset, length)
            val params = MediaMetadataRetriever.BitmapParams().apply { preferredConfig = Bitmap.Config.RGB_565 }
            val out = ArrayList<Bitmap>(count)
            var at = 0
            while (at < count) {
                val batch = retriever.getFramesAtIndex(at, minOf(STRIP_BATCH, count - at), params)
                for (frame in batch) {
                    out += Bitmap.createScaledBitmap(frame, STRIP_HEIGHT * frame.width / frame.height, STRIP_HEIGHT, true)
                    frame.recycle()
                }
                at += batch.size.coerceAtLeast(1)
            }
            out
        } catch (_: Exception) {
            emptyList()
        } finally {
            retriever.release()
        }
    }

    /** Writes [kept] again with [edit], in place. The photo keeps its name, its time and its clip. */
    suspend fun apply(kept: Kept, edit: Edit): Kept = writeLock.withLock {
        withContext(Dispatchers.IO) {
            preserveStill(kept)
            if (edit.isOriginal && fallback(kept).isFile) {
                val next = kept.copy(edit = edit)
                replacePublic(kept, { out -> fallback(kept).inputStream().use { it.copyTo(out) } }, { index.put(next) })
                fallback(kept).delete()
                legacyMedia(kept).delete()
                return@withContext next
            }
            val clip = if (kept.clipBytes > 0) checkNotNull(clipBytes(kept)) { "the live photo's clip could not be read" } else null
            val source = checkNotNull(source(kept, edit.frameUs)) { "the photo's source could not be read" }
            val developed = develop(source, edit)
            val heic = File(index.originals(kept.handle), Assembly.STILL).takeIf { it.isFile }
            val place = if (kept.lat != null && kept.lon != null) Place(kept.takenAt, kept.lat, kept.lon, 0f) else null
            val jpeg = try {
                jpegWithExif(developed, heic, kept.takenAt, place, File(scratch, kept.handle + ".jpg"))
            } finally {
                if (developed !== source) developed.recycle()
                source.recycle()
            }
            val bytes = if (clip != null) motionPhoto(jpeg, clip, edit.frameUs ?: kept.keyFrameUs) else jpeg
            val next = kept.copy(edit = edit)
            replacePublic(kept, { it.write(bytes) }, { index.put(next) })
            if (edit.isOriginal) legacyMedia(kept).delete()
            next
        }
    }
}
