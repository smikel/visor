package com.macedonga.visor.settings

import android.content.Context
import android.os.SystemClock
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.net.Uri
import android.provider.MediaStore
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.macedonga.visor.R
import com.macedonga.visor.core.assistant.OnPhone
import com.macedonga.visor.core.assistant.PhoneModel
import com.macedonga.visor.gallery.Images
import com.macedonga.visor.gallery.PhoneItem
import com.macedonga.visor.gallery.PhoneLibrary
import java.io.ByteArrayOutputStream
import java.text.DateFormat
import java.util.Date
import kotlin.math.max
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** A typed, one-shot phone question, independent of the configured voice assistant and its tools. */
@Composable
internal fun PrivateQuestionEntry(phone: OnPhone, model: PhoneModel?, library: () -> PhoneLibrary) {
    var open by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Button(onClick = { open = true }, enabled = model != null) { Text(stringResource(R.string.local_ask)) }
        Text(stringResource(if (model == null) R.string.local_setup else R.string.local_explainer))
    }
    if (open && model != null) {
        key(model.id) { PrivateQuestionDialog(phone, model, library, close = { open = false }) }
    }
    LaunchedEffect(model?.id) { if (model == null) open = false }
}

@Composable
internal fun PrivateQuestionDialog(phone: OnPhone, model: PhoneModel, library: () -> PhoneLibrary, close: () -> Unit) {
    val context = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    var prompt by remember { mutableStateOf("") }
    var selected by remember { mutableStateOf<PhoneItem?>(null) }
    var choosing by remember { mutableStateOf(false) }
    var answer by remember { mutableStateOf("") }
    var latency by remember { mutableStateOf<Long?>(null) }
    var problem by remember { mutableStateOf<PrivateQuestion.Problem?>(null) }
    var job by remember { mutableStateOf<Job?>(null) }
    // Never place questions, answers or selected image references into the saved-state bundle, diary or logs.
    // Leaving the dialog cancels its composition-scoped coroutine; locking the phone also closes it.
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) { job?.cancel(); close() }
    val runner = remember(phone) { PrivateQuestion(phone) }
    val unchanged = { answer = ""; problem = null; latency = null }
    AlertDialog(
        onDismissRequest = close,
        properties = DialogProperties(securePolicy = SecureFlagPolicy.SecureOn),
        title = { Text(stringResource(R.string.local_ask)) },
        text = {
            Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(stringResource(R.string.local_mode, model.title))
                OutlinedTextField(value = prompt, onValueChange = { if (it.length <= PrivateQuestion.MAX_CHARS) { prompt = it; unchanged() } },
                    label = { Text(stringResource(R.string.local_question)) }, enabled = job == null, maxLines = 4)
                if (model.sees && job == null) {
                    if (selected == null) TextButton(onClick = { choosing = !choosing }) {
                        Text(stringResource(if (choosing) R.string.local_hide else R.string.local_attach))
                    } else {
                        Text(stringResource(R.string.local_attached, timestamp(checkNotNull(selected).takenAt)))
                        TextButton(onClick = { selected = null; unchanged() }) { Text(stringResource(R.string.local_detach)) }
                    }
                    if (choosing) {
                        val album = remember { library() }
                        val all by album.listed.collectAsStateWithLifecycle()
                        val removing by album.leaving.collectAsStateWithLifecycle()
                        val photos = remember(all, removing) { all?.filterNot { it.video || it.uri in removing } }
                        when {
                            photos == null -> Text(stringResource(R.string.local_reading))
                            photos.isEmpty() -> Text(stringResource(R.string.local_no_photos))
                            else -> LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                items(photos, key = { it.uri }) { photo ->
                                    val thumb by produceState<androidx.compose.ui.graphics.ImageBitmap?>(null, photo.uri) {
                                        value = Images.thumb(context, Uri.parse(photo.uri), 144)
                                    }
                                    OutlinedButton(onClick = { selected = photo; choosing = false; unchanged() }) {
                                        Column(Modifier.width(110.dp)) {
                                            thumb?.let { Image(it, null, Modifier.fillMaxWidth().height(80.dp), contentScale = ContentScale.Crop) }
                                            Text(timestamp(photo.takenAt))
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
                if (job != null) Text(stringResource(R.string.local_thinking))
                problem?.let { Text(stringResource(when (it) {
                    PrivateQuestion.Problem.NOT_READY -> R.string.local_setup
                    PrivateQuestion.Problem.INPUT -> R.string.local_bad_input
                    PrivateQuestion.Problem.PHOTO -> R.string.local_bad_photo
                    PrivateQuestion.Problem.ENGINE -> R.string.local_failed
                })) }
                if (answer.isNotBlank()) Text(answer)
                latency?.let { Text(stringResource(R.string.local_measured_time, "%.2f".format(it / 1000.0), answer.length)) }
            }
        },
        confirmButton = {
            if (job == null) TextButton(enabled = prompt.isNotBlank(), onClick = {
                if (job != null) return@TextButton
                val question = prompt
                val photo = selected
                // A still is attached to one question only, never silently carried to a follow-up.
                selected = null
                choosing = false
                unchanged()
                job = scope.launch {
                    try {
                        val started = SystemClock.elapsedRealtime()
                        answer = withContext(Dispatchers.IO) {
                            runner.ask(model.id, question, photo?.let { pick -> suspend { selectedJpeg(context, library(), pick) } })
                        }
                        latency = SystemClock.elapsedRealtime() - started
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: PrivateQuestion.Unavailable) {
                        problem = e.problem
                    } finally {
                        job = null
                    }
                }
            }) { Text(stringResource(R.string.local_submit)) }
            else TextButton(onClick = { job?.cancel() }) { Text(stringResource(R.string.cancel)) }
        },
        dismissButton = { TextButton(onClick = close) { Text(stringResource(R.string.close)) } },
    )
}

private fun timestamp(time: Long): String = DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(time))

/** Recheck the selection immediately before reading, and never open arbitrary document/cloud provider URIs.
 * Re-encoding a bounded, upright bitmap also strips location and other EXIF metadata from the model input. */
private fun selectedJpeg(context: Context, library: PhoneLibrary, photo: PhoneItem): ByteArray {
    require(!photo.video && photo.uri !in library.leaving.value && library.listed.value.orEmpty().any { !it.video && it.uri == photo.uri })
    val uri = Uri.parse(photo.uri)
    require(uri.scheme == "content" && uri.authority == MediaStore.AUTHORITY &&
        uri.pathSegments == listOf(MediaStore.VOLUME_EXTERNAL_PRIMARY, "images", "media", uri.lastPathSegment) &&
        uri.lastPathSegment?.toLongOrNull() != null)
    val image = ImageDecoder.decodeBitmap(ImageDecoder.createSource(context.contentResolver, uri)) { decoder, info, _ ->
        decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
        val ratio = (768.0 / max(info.size.width, info.size.height)).coerceAtMost(1.0)
        decoder.setTargetSize((info.size.width * ratio).toInt().coerceAtLeast(1), (info.size.height * ratio).toInt().coerceAtLeast(1))
    }
    return try {
        ByteArrayOutputStream().use { out ->
            check(image.compress(Bitmap.CompressFormat.JPEG, 82, out))
            out.toByteArray()
        }
    } finally { image.recycle() }
}
