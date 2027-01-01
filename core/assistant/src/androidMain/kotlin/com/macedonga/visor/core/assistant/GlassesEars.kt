package com.macedonga.visor.core.assistant

import android.content.Context
import android.content.Intent
import android.icu.util.ULocale
import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaFormat
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.speech.RecognitionSupport
import android.speech.RecognitionSupportCallback
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import java.io.FileOutputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Locale
import java.util.concurrent.LinkedBlockingQueue
import kotlin.concurrent.thread

/**
 * The server's ears. When the glasses leave recognition to the server (a follow-up after an answer, or a whole
 * Live AI session) they stream their microphone as Opus on s0; here it is decoded and fed to the phone's speech
 * recogniser as its audio source. One recogniser session runs across utterances until [finish] or [stop]. Each
 * utterance goes to [onUtterance] with when it began and ended on the glasses' audio clock.
 */
class GlassesEars(
    private val context: Context,
    private val locale: Locale,
    private val onUtterance: (text: String, startMs: Long, endMs: Long) -> Unit,
    private val onProblem: (String) -> Unit,
    private val onDone: () -> Unit = {},
    /** The text so far of the utterance being spoken; asked of the recogniser only when given. */
    private val onPartial: ((String) -> Unit)? = null,
    /** The recogniser's confidence in the utterance [onUtterance] gets next, from 0 to 1, when it says. */
    private val onConfidence: (Float) -> Unit = {},
    /** Keep the decoded 16 kHz audio for [wav], even if the phone cannot run speech recognition. */
    private val keepAudio: Boolean = false,
    private val localOnly: Boolean = false,
    /** No more words will come, though the stream goes on. */
    private val onDeaf: () -> Unit = {},
    private val routeCurrent: () -> Boolean = { true },
) : Ears {
    private val main = Handler(Looper.getMainLooper())

    // On-device models go by language and region: the glasses say "en", the phone may hold "en-GB" only.
    private var tag = speechTag(locale)
    private var recognizer: SpeechRecognizer? = null
    private var deviceLanguageChecked = false
    private var deviceTag = tag
    private var supportTimeout: Runnable? = null
    @Volatile
    private var cancelled = false
    private var pipe: Array<ParcelFileDescriptor>? = null
    private var writer: Thread? = null
    private val queue = LinkedBlockingQueue<ShortArray>(800)
    private var decoder: MicOpusDecoder? = null

    private class Piece(val atMs: Long, val samples: ShortArray)
    private val recorded = ArrayDeque<Piece>()
    private var recordedSamples = 0
    private var takenUntilMs = Long.MIN_VALUE

    @Volatile
    private var accepting = false
    @Volatile
    private var recognizing = false
    private var usingOnDevice = false
    // Recognisers that failed in a row, when the last one started, and whether the on-device one failed too often.
    private var failures = 0
    private var listeningSince = 0L
    private var avoidOnDevice = false
    @Volatile
    private var closed = false

    // The glasses' audio clock: the newest packet's time, and where the current utterance began. An ears hears s0 or
    // the headset, never both, so one of the two clocks stays 0.
    @Volatile
    private var headsetMs = 0L
    private val clockMs: Long get() = (decoder?.clockMs ?: 0L) + headsetMs
    @Volatile
    private var speechFrom = 0L
    // When the recogniser last heard speech end, 0 while it is speech or before any.
    @Volatile
    private var quietSince = 0L

    // A noise that ended without words leaves speechFrom set.
    override val talking: Boolean get() = speechFrom > 0 && quietSince == 0L

    /** How long the recogniser has heard no speech after some, or null. */
    override fun quietMs(): Long? = quietSince.takeIf { it > 0 }?.let { SystemClock.elapsedRealtime() - it }

    /** From now on audio is taken; the recogniser starts on the main thread and reads what was queued meanwhile. */
    override fun start() {
        if (accepting || closed || cancelled) return
        if (!routeCurrent()) { main.post { close() }; return }
        fun serviceAvailable() = if (localOnly) SpeechRecognizer.isOnDeviceRecognitionAvailable(context) else SpeechRecognizer.isOnDeviceRecognitionAvailable(context) || SpeechRecognizer.isRecognitionAvailable(context)
        val canRecognize = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            serviceAvailable() &&
            context.checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) == android.content.pm.PackageManager.PERMISSION_GRANTED
        if (!canRecognize) onDeaf()
        if (!canRecognize && !keepAudio) {
            when {
                Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU -> onProblem("hearing the glasses needs Android 13 or newer")
                localOnly && !serviceAvailable() -> onProblem("no on-device speech recogniser; type the question on the phone")
                !serviceAvailable() -> onProblem("this phone has no speech recognition")
                else -> onProblem("speech recognition needs the microphone permission; allow it under Meta AI")
            }
            main.post { close() } // Complete the same recognition lifecycle even without an installed service.
            return
        }
        decoder = runCatching { MicOpusDecoder(MediaOpusDecoder(), onProblem) }.getOrElse {
            if (canRecognize) onDeaf() // Otherwise the unavailable recognizer already reported it.
            onProblem("no Opus decoder: ${it.message}")
            main.post { close() }
            return
        }
        accepting = true
        recognizing = canRecognize
        if (canRecognize) main.post { listen() }
    }

    /** One chunk from the glasses' s0 microphone stream. */
    override fun hear(chunk: ByteArray) {
        if (!accepting) return
        decoder?.decode(chunk, ::take)
    }

    private fun take(samples: ShortArray, ms: Long) {
        if (keepAudio) keep(samples, ms)
        if (recognizing) queue.offer(samples)
    }

    /** 16 kHz 16-bit mono PCM, from the glasses' microphone as a headset rather than from s0. */
    override fun hearPcm(samples: ShortArray) {
        if (!accepting) return
        take(samples, headsetMs)
        headsetMs += samples.size * 1000L / RATE
    }

    /** The stream ended: what is queued still goes to the recogniser, then it hears the end and gives its result. */
    override fun finish() {
        if (!accepting) return
        accepting = false
        decoder?.drain(::take)
        decoder?.reportOdd()
        if (recognizing) queue.offer(END) else main.post { close() }
    }

    /** Everything stops now, results or not. */
    override fun stop() {
        cancelled = true
        accepting = false
        main.post { close() }
    }

    /**
     * The recorded audio as 16 kHz 16-bit mono WAV: from [fromMs] to [toMs] when an utterance's span is given, else
     * everything heard since the last take. Null when shorter than [minMs] or silent.
     */
    override fun wav(fromMs: Long?, toMs: Long?, minMs: Long): ByteArray? {
        val samples = synchronized(recorded) {
            if (recorded.isEmpty()) return null
            val last = recorded.last()
            val end = toMs ?: (last.atMs + last.samples.size * 1000L / RATE)
            val start = when {
                fromMs != null && fromMs < end -> maxOf(takenUntilMs, fromMs - PRE_ROLL_MS)
                fromMs != null -> maxOf(takenUntilMs, end - MAX_UTTERANCE_MS)
                else -> takenUntilMs
            }
            val pieces = recorded.filter { it.atMs + it.samples.size * 1000L / RATE > start && it.atMs <= end }
            val total = pieces.sumOf { it.samples.size }
            if (total < minMs * RATE / 1000) return null
            val all = ShortArray(total).also { out ->
                var at = 0
                for (p in pieces) {
                    p.samples.copyInto(out, at)
                    at += p.samples.size
                }
            }
            val firstLoud = all.indexOfFirst { kotlin.math.abs(it.toInt()) >= SILENCE_FLOOR }
            if (firstLoud < 0) return null
            val trimFrom = if (fromMs == null) (firstLoud - (PRE_ROLL_MS * RATE / 1000).toInt()).coerceAtLeast(0) else 0
            val trimmed = if (trimFrom > 0) all.copyOfRange(trimFrom, all.size) else all
            if (trimmed.size < minMs * RATE / 1000) return null
            takenUntilMs = maxOf(takenUntilMs, end)
            trimmed
        }
        return wav16k(samples)
    }

    private fun keep(samples: ShortArray, ms: Long) {
        if (samples.isEmpty()) return
        synchronized(recorded) {
            recorded.addLast(Piece(ms, samples))
            recordedSamples += samples.size
            while (recordedSamples > MAX_RECORDED_SAMPLES && recorded.size > 1) {
                recordedSamples -= recorded.removeFirst().samples.size
            }
        }
    }

    /** On the main thread: late callbacks from a cancelled turn or replaced recogniser cannot act. */
    private fun current(r: SpeechRecognizer): Boolean {
        if (closed || cancelled || recognizer !== r) return false
        if (!routeCurrent()) {
            close()
            return false
        }
        return true
    }

    private fun listen() {
        if (closed || cancelled) return
        if (!routeCurrent()) return close()
        // Local-only is pinned when the ears are constructed; ordinary mode still prefers the phone.
        val route = recognitionRoute(localOnly, (localOnly || !avoidOnDevice) && SpeechRecognizer.isOnDeviceRecognitionAvailable(context))
        val onDevice = route == RecognitionRoute.DEVICE
        if (route == RecognitionRoute.UNAVAILABLE) {
            onProblem("no on-device recogniser; type the question on the phone")
            return giveUp()
        }
        val r = try {
            if (onDevice) SpeechRecognizer.createOnDeviceSpeechRecognizer(context) else SpeechRecognizer.createSpeechRecognizer(context)
        } catch (_: RuntimeException) {
            onProblem("speech recognition is unavailable; type the question on the phone")
            return giveUp()
        }
        recognizer = r
        usingOnDevice = onDevice
        // Check the installed packs once per initiated turn. No download call or new microphone capture.
        if (onDevice && !deviceLanguageChecked) {
            var pending = true
            fun selected(installed: List<String>?) {
                if (!pending || !current(r)) return
                pending = false
                supportTimeout?.let(main::removeCallbacks)
                supportTimeout = null
                deviceLanguageChecked = true
                // Unknown support is not permission to use a network-capable recogniser in private mode.
                val chosen = if (installed == null) speechTag(locale) else installedSpeechLanguage(speechTag(locale), installed)
                if (chosen == null) {
                    if (localOnly) {
                        onProblem("install the offline speech language in Android settings or type the question; no online recognition was used")
                        giveUp()
                    } else {
                        avoidOnDevice = true
                        relisten()
                    }
                } else {
                    deviceTag = chosen
                    tag = chosen
                    beginRecognition(r)
                }
            }
            val timeout = Runnable { selected(null) }
            supportTimeout = timeout
            main.postDelayed(timeout, SUPPORT_TIMEOUT_MS)
            try {
                r.checkRecognitionSupport(recognizeIntent(speechTag(locale)), context.mainExecutor, object : RecognitionSupportCallback {
                    override fun onSupportResult(support: RecognitionSupport) = selected(support.installedOnDeviceLanguages)
                    override fun onError(error: Int) = selected(null)
                })
            } catch (_: RuntimeException) {
                selected(null)
            }
        } else {
            tag = if (onDevice) deviceTag else speechTag(locale)
            beginRecognition(r)
        }
    }

    private fun beginRecognition(r: SpeechRecognizer) {
        if (!current(r)) return
        r.setRecognitionListener(Listener(r))
        val (read, write) = ParcelFileDescriptor.createPipe().also { pipe = it }
        val intent = recognizeIntent(tag).apply {
            putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE, read)
            putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_ENCODING, AudioFormat.ENCODING_PCM_16BIT)
            putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_CHANNEL_COUNT, 1)
            putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_SAMPLING_RATE, RATE)
            // One session for as long as the pipe is open; each utterance comes back as a segment.
            putExtra(RecognizerIntent.EXTRA_SEGMENTED_SESSION, RecognizerIntent.EXTRA_AUDIO_SOURCE)
            if (onPartial != null) putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
        }
        listeningSince = SystemClock.elapsedRealtime()
        r.startListening(intent)
        val out = FileOutputStream(write.fileDescriptor)
        // The writer of the last pipe would race this one for the queue.
        writer?.interrupt()
        writer = thread(name = "glasses-ears") {
            try {
                while (true) {
                    val chunk = queue.take()
                    if (chunk === END) break
                    val bytes = ByteArray(chunk.size * 2)
                    for (i in chunk.indices) {
                        bytes[i * 2] = chunk[i].toByte()
                        bytes[i * 2 + 1] = (chunk[i].toInt() shr 8).toByte()
                    }
                    out.write(bytes)
                }
            } catch (_: IOException) {
            } catch (_: InterruptedException) {
            } finally {
                // The end of the pipe is the end of the session to the recogniser.
                runCatching { write.close() }
            }
        }
    }

    /** Recognition failed for good: with the audio kept for the model, only the recogniser goes (#196). */
    private fun giveUp() {
        val deaf = accepting && recognizing
        if (keepAudio) stopRecognizing() else close()
        if (deaf) onDeaf()
    }

    /** The recogniser goes and the audio stays, as on a phone without recognition: [finish] closes the rest. */
    private fun stopRecognizing() {
        if (closed || !recognizing) return
        recognizing = false
        queue.clear()
        queue.offer(END)
        writer?.interrupt()
        pipe?.forEach { runCatching { it.close() } }
        pipe = null
        supportTimeout?.let(main::removeCallbacks)
        supportTimeout = null
        recognizer.also { recognizer = null }?.let { r ->
            runCatching { r.stopListening() }
            r.destroy()
        }
        if (!accepting) close()
    }

    private fun close() {
        if (closed) return
        closed = true
        accepting = false
        queue.clear()
        queue.offer(END)
        writer?.interrupt()
        pipe?.forEach { runCatching { it.close() } }
        pipe = null
        supportTimeout?.let(main::removeCallbacks)
        supportTimeout = null
        recognizer.also { recognizer = null }?.let { r ->
            runCatching { r.stopListening() }
            r.destroy()
        }
        decoder?.close()
        decoder = null
        onDone()
    }

    // When the last few sessions began: a recogniser that ends at once every time is not listening.
    private val starts = ArrayDeque<Long>()

    /** Use a fresh client so old Binder callbacks cannot be delivered through its successor's listener. */
    private fun relisten() {
        if (closed || cancelled) return
        if (!routeCurrent()) return close()
        recognizer.also { recognizer = null }?.destroy()
        pipe?.forEach { runCatching { it.close() } }
        listen()
    }

    private inner class Listener(private val source: SpeechRecognizer) : RecognitionListener {
        private var terminal = false
        private fun active() = !terminal && current(source)
        private fun later(wait: Long = 0, action: () -> Unit) {
            main.postDelayed({ if (current(source)) action() }, wait)
        }

        /** A session that ended starts again on a fresh pipe while audio is taken. */
        private fun ended() {
            terminal = true
            later {
                if (!accepting) return@later close()
                val now = System.currentTimeMillis()
                starts.addLast(now)
                while (starts.size > RESTARTS) starts.removeFirst()
                if (starts.size == RESTARTS && now - starts.first() < RESTART_WINDOW_MS) {
                    onProblem("speech recognition keeps ending at once; stopped listening")
                    return@later giveUp()
                }
                relisten()
            }
        }

        override fun onReadyForSpeech(params: Bundle?) = Unit
        override fun onBeginningOfSpeech() {
            if (!active()) return
            speechFrom = clockMs
            quietSince = 0L
        }
        override fun onRmsChanged(rmsdB: Float) = Unit
        override fun onBufferReceived(buffer: ByteArray?) = Unit
        override fun onEndOfSpeech() {
            if (!active()) return
            quietSince = SystemClock.elapsedRealtime()
        }
        override fun onPartialResults(partialResults: Bundle?) {
            if (!active()) return
            val text = partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()?.trim()
            if (!text.isNullOrEmpty()) onPartial?.invoke(text)
        }
        override fun onEvent(eventType: Int, params: Bundle?) = Unit

        override fun onError(error: Int) {
            if (!active()) return
            terminal = true
            speechFrom = 0
            // A missing model never starts an automatic download. Local-only cannot switch services.
            if (usingOnDevice && (error == SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED || error == SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE)) {
                if (localOnly) {
                    onProblem("install the offline speech language in Android settings or type the question; no online recognition was used")
                    later { giveUp() }
                    return
                }
                avoidOnDevice = true
                onProblem("no on-device speech model for ${tag}; using the phone's usual recogniser")
                later { if (accepting) relisten() else close() }
                return
            }
            // Refused for want of the microphone, as with Visor in the background: with direct audio on, the model still
            // gets the recording, so only the recogniser stops.
            if (error == SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS && keepAudio) {
                onProblem("speech recognition for $tag was refused (no microphone in the background); the audio goes to the model")
                later { giveUp() }
                return
            }
            // Silence ends a session and the next one listens on; anything else stops listening for good.
            if (error == SpeechRecognizer.ERROR_NO_MATCH || error == SpeechRecognizer.ERROR_SPEECH_TIMEOUT) return ended()
            if (error !in LASTING && accepting) {
                if (SystemClock.elapsedRealtime() - listeningSince > STEADY_MS) failures = 0
                if (failures < RETRY_MS.size) {
                    // The service dropped its connection, or was still busy with the question before (#275): a fresh
                    // recogniser picks up where it was, and at last the phone's usual one.
                    val wait = RETRY_MS[failures++]
                    avoidOnDevice = avoidOnDevice || (usingOnDevice && failures == RETRY_MS.size)
                    onProblem("speech recognition error $error for $tag; trying again")
                    // What is said meanwhile stays in the queue for it.
                    writer?.interrupt()
                    later(wait) { if (accepting) relisten() else close() }
                    return
                }
            }
            onProblem(when (error) {
                SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED -> "the phone has no speech recognition for $tag; stopped listening"
                SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE -> "speech recognition for $tag is unavailable; download its speech model or check the network"
                else -> "speech recognition error $error for $tag; stopped listening"
            })
            later { giveUp() }
        }

        override fun onResults(results: Bundle?) {
            if (!active()) return
            heard(results)
            ended()
        }

        override fun onSegmentResults(segmentResults: Bundle) {
            if (active()) heard(segmentResults)
        }

        override fun onEndOfSegmentedSession() {
            if (!active()) return
            speechFrom = 0
            ended()
        }
    }

    private fun heard(bundle: Bundle?) {
        val text = bundle?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()?.trim()
        if (!text.isNullOrEmpty()) {
            // Recognisers that do not score send no array, or 0 for every result.
            bundle.getFloatArray(SpeechRecognizer.CONFIDENCE_SCORES)?.firstOrNull()?.takeIf { it > 0f }?.let(onConfidence)
            onUtterance(text, speechFrom.takeIf { it > 0 } ?: clockMs, clockMs)
        }
        speechFrom = 0
    }

    private companion object {
        const val RATE = 16_000
        const val SUPPORT_TIMEOUT_MS = 1_200L
        const val RESTARTS = 5
        const val RESTART_WINDOW_MS = 5_000L
        val RETRY_MS = longArrayOf(200, 800, 1_500)
        // A recogniser that went on this long worked.
        const val STEADY_MS = 10_000L
        // What another try does not change.
        val LASTING = setOf(
            SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS, SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED, SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE,
        )
        const val PRE_ROLL_MS = 500L
        const val MAX_UTTERANCE_MS = 15_000L
        const val MAX_RECORDED_SAMPLES = 30 * RATE
        const val SILENCE_FLOOR = 150
        val END = ShortArray(0)
    }
}

/** A recogniser language tag with a region, which the on-device models need. */
fun speechTag(locale: Locale): String = when {
    locale.country.isNotEmpty() -> locale.toLanguageTag()
    locale.language.isEmpty() -> "en-US"
    else -> ULocale.addLikelySubtags(ULocale.forLocale(locale)).country.let { region ->
        // Filling a missing region must preserve an explicitly requested script (e.g. sr-Latn).
        if (region.isEmpty()) locale.toLanguageTag()
        else Locale.Builder().setLanguageTag(locale.toLanguageTag()).setRegion(region).build().toLanguageTag()
    }
}

internal fun recognizeIntent(tag: String): Intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
    .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
    .putExtra(RecognizerIntent.EXTRA_LANGUAGE, tag)

/** One Opus packet through [opusDecoder], out as 16 kHz mono. A packet with no free input buffer is dropped: [onDropped]. */
internal fun MediaCodec.decode16k(packet: ByteArray, ptsUs: Long, info: MediaCodec.BufferInfo, onDropped: () -> Unit = {}): List<ShortArray> {
    val i = dequeueInputBuffer(5_000)
    if (i >= 0) {
        getInputBuffer(i)!!.apply { clear(); put(packet) }
        queueInputBuffer(i, 0, packet.size, ptsUs, 0)
    } else {
        onDropped()
    }
    val decoded = ArrayList<ShortArray>()
    while (true) {
        val o = dequeueOutputBuffer(info, 0)
        // A format change comes before the first buffer in the new format: read on.
        if (o == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) continue
        if (o < 0) break
        pcm16k(o, info)?.let { decoded += it }
        releaseOutputBuffer(o, false)
    }
    return decoded
}

/**
 * Output buffer [o] as 16 kHz mono 16-bit, from whatever rate, channel count and sample format the codec reports:
 * decoders differ, and one read as the wrong format is noise to the model (#177).
 */
internal fun MediaCodec.pcm16k(o: Int, info: MediaCodec.BufferInfo): ShortArray? {
    val out = getOutputBuffer(o) ?: return null
    if (info.size <= 0) return null
    val format = getOutputFormat(o)
    val rate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE, 48_000)
    val channels = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT, 1).coerceAtLeast(1)
    val float = format.getInteger(MediaFormat.KEY_PCM_ENCODING, AudioFormat.ENCODING_PCM_16BIT) == AudioFormat.ENCODING_PCM_FLOAT
    val b = out.duplicate().order(ByteOrder.nativeOrder())
    val width = if (float) 4 else 2
    val frames = info.size / width / channels
    fun sample(frame: Int, ch: Int): Float {
        val at = info.offset + (frame * channels + ch) * width
        return if (float) b.getFloat(at) * 32767f else b.getShort(at).toFloat()
    }
    // Each 16 kHz sample is the mean of the input frames it covers, all channels mixed.
    val step = rate / 16_000.0
    val n = (frames / step).toInt()
    return ShortArray(n) { k ->
        val from = (k * step).toInt()
        val to = ((k + 1) * step).toInt().coerceIn(from + 1, frames)
        var sum = 0f
        for (f in from until to) for (c in 0 until channels) sum += sample(f, c)
        (sum / ((to - from) * channels)).coerceIn(-32768f, 32767f).toInt().toShort()
    }
}

/** A decoder output format in words, for the log. */
internal fun pcmWords(f: MediaFormat): String {
    val encoding = when (f.getInteger(MediaFormat.KEY_PCM_ENCODING, AudioFormat.ENCODING_PCM_16BIT)) {
        AudioFormat.ENCODING_PCM_FLOAT -> "float"
        AudioFormat.ENCODING_PCM_16BIT -> "16-bit"
        else -> "encoding ${f.getInteger(MediaFormat.KEY_PCM_ENCODING)}"
    }
    return "${f.getInteger(MediaFormat.KEY_SAMPLE_RATE, 0)} Hz, ${f.getInteger(MediaFormat.KEY_CHANNEL_COUNT, 0)} ch, $encoding"
}

/** SILK wideband in an Opus decoder: an OpusHead for one channel at 16 kHz, no pre-skip, the usual pre-roll. */
internal fun opusDecoder(): MediaCodec {
    val head = ByteBuffer.allocate(19).order(ByteOrder.LITTLE_ENDIAN)
        .put("OpusHead".toByteArray()).put(1).put(1).putShort(0).putInt(16_000).putShort(0).put(0)
    head.flip()
    val format = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_OPUS, 48_000, 1).apply {
        setByteBuffer("csd-0", head)
        setByteBuffer("csd-1", ByteBuffer.allocate(8).order(ByteOrder.nativeOrder()).putLong(0).apply { flip() })
        setByteBuffer("csd-2", ByteBuffer.allocate(8).order(ByteOrder.nativeOrder()).putLong(80_000_000).apply { flip() })
        setInteger(MediaFormat.KEY_PCM_ENCODING, AudioFormat.ENCODING_PCM_16BIT)
    }
    return MediaCodec.createDecoderByType(MediaFormat.MIMETYPE_AUDIO_OPUS).apply {
        configure(format, null, null, 0)
        start()
    }
}

/** [opusDecoder] as the packet decoder the microphone's stream and the wake word's recordings go through. */
internal class MediaOpusDecoder : OpusDecoder {
    private val codec = opusDecoder()
    private val info = MediaCodec.BufferInfo()

    override fun decode(packet: ByteArray, ptsUs: Long, onDropped: () -> Unit): List<ShortArray> = codec.decode16k(packet, ptsUs, info, onDropped)

    override fun drain(ptsUs: Long, onPcm: (ShortArray) -> Unit) {
        val i = codec.dequeueInputBuffer(2_000)
        if (i >= 0) codec.queueInputBuffer(i, 0, 0, ptsUs, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
        while (true) {
            val o = codec.dequeueOutputBuffer(info, 1_000)
            if (o == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) continue
            if (o < 0) break
            codec.pcm16k(o, info)?.let(onPcm)
            codec.releaseOutputBuffer(o, false)
            if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) break
        }
    }

    override fun format(): String = pcmWords(codec.outputFormat)

    override fun close() {
        runCatching { codec.stop() }
        codec.release()
    }
}
