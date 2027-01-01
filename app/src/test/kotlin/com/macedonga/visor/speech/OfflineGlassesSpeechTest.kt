@file:Suppress("INVISIBLE_REFERENCE", "INVISIBLE_MEMBER") // Test the production internal gate without making it public API.

package com.macedonga.visor.speech

import android.Manifest
import android.app.Application
import android.content.ComponentCallbacks2
import android.os.Bundle
import android.os.Looper
import android.os.ParcelFileDescriptor
import java.io.FileInputStream
import android.speech.RecognitionSupport
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import com.macedonga.visor.core.assistant.GlassesEars
import com.macedonga.visor.core.assistant.OpusDecoder
import com.macedonga.visor.core.assistant.DeviceSpeechPreflight
import java.time.Duration
import java.util.Locale
import org.junit.Assert.*
import org.junit.Test
import org.junit.Before
import org.robolectric.util.ReflectionHelpers
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode
import org.robolectric.shadows.ShadowSpeechRecognizer

/** Real GlassesEars start/recognition/stop entry, replacing only the OS recogniser and Opus hardware. No handset or audio. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, manifest = Config.NONE, sdk = [33])
@LooperMode(LooperMode.Mode.PAUSED)
class OfflineGlassesSpeechTest {
    private val ctx get() = RuntimeEnvironment.getApplication()
    private val main get() = shadowOf(Looper.getMainLooper())
    private var current = true
    private val words = mutableListOf<String>()
    private val errors = mutableListOf<String>()
    private var ended = 0

    @Before fun newApplicationLifetime() {
        ReflectionHelpers.setStaticField(DeviceSpeechPreflight::class.java, "instance", null)
    }

    private fun begin(strict: Boolean = true): GlassesEars {
        shadowOf(ctx).grantPermissions(Manifest.permission.RECORD_AUDIO)
        val ears = GlassesEars(ctx, Locale.US, { text, _, _ -> words += text }, { errors += it }, { ended++ },
            localOnly = strict, routeCurrent = { current }, openOpus = {
                object : OpusDecoder {
                    override fun decode(packet: ByteArray, ptsUs: Long, onDropped: () -> Unit) = emptyList<ShortArray>()
                    override fun drain(ptsUs: Long, onPcm: (ShortArray) -> Unit) = Unit
                    override fun format(): String? = null
                    override fun close() = Unit
                }
            })
        ears.start()
        main.idle()
        return ears
    }

    private fun source() = requireNotNull(ShadowSpeechRecognizer.getLatestSpeechRecognizer())
    private fun pack(lang: String) = RecognitionSupport.Builder().addInstalledOnDeviceLanguage(lang).build()

    @Test fun warmingOpensNoMicAndHandsOnlyAnUnusedLocalClientToTheNextTurn() {
        DeviceSpeechPreflight.warm(ctx, "en-US") { true }; main.idle()
        val r = source(); val os = shadowOf(r)
        os.triggerSupportResult(pack("en-AU")); main.idle()
        assertNull(os.lastRecognizerIntent); assertNull(os.latestModelDownloadIntent)
        val ears = begin()
        assertSame(r, source())
        assertEquals("en-AU", os.lastRecognizerIntent.getStringExtra(RecognizerIntent.EXTRA_LANGUAGE))
        main.idleFor(Duration.ofSeconds(21))
        assertFalse(os.isDestroyed)
        ears.stop(); main.idle(); assertTrue(os.isDestroyed)
    }

    @Test fun idleAndMemoryPressureCloseUnusedClientsAndIgnoreLateReplies() {
        DeviceSpeechPreflight.warm(ctx, "en-US") { true }; main.idle()
        val first = source(); val idle = shadowOf(first)
        main.idleFor(Duration.ofSeconds(21))
        assertTrue(idle.isDestroyed); assertNull(idle.lastRecognizerIntent)
        idle.triggerSupportResult(pack("en-AU")); main.idle()
        DeviceSpeechPreflight.warm(ctx, "en-US") { true }; main.idle()
        val next = source(); assertNotSame(first, next)
        ctx.onTrimMemory(ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW)
        assertTrue(shadowOf(next).isDestroyed); assertNull(shadowOf(next).lastRecognizerIntent)
    }

    @Test fun firstPcmBufferedDuringColdProbeReachesOnlyDevicePipeInOrder() {
        val ears = begin()
        val r = source(); val os = shadowOf(r)
        ears.hearPcm(shortArrayOf(0x1234, -1))
        ears.hearPcm(shortArrayOf(0, 0x4567))
        ears.finish()
        os.triggerSupportResult(pack("en-AU")); main.idle()
        val fd = requireNotNull(os.lastRecognizerIntent.getParcelableExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE, ParcelFileDescriptor::class.java))
        // Robolectric's pipe is a local backing file. The actual production writer runs on a separate thread.
        val expected = byteArrayOf(0x34, 0x12, -1, -1, 0, 0, 0x67, 0x45)
        val input = FileInputStream(fd.fileDescriptor)
        val until = System.nanoTime() + 2_000_000_000L
        while (input.channel.size() < expected.size && System.nanoTime() < until) Thread.sleep(5)
        assertArrayEquals(expected, input.readNBytes(expected.size))
        assertNull(ears.wav(null, null, 0))
        assertSame(r, source()); assertNull(os.latestModelDownloadIntent)
        ears.stop(); main.idle()
    }

    @Test fun australianAndBritishPacksWorkInsteadOfRequiringUS() {
        for (tag in listOf("en-AU", "en-GB")) {
            val ears = begin()
            val r = source()
            val os = shadowOf(r)
            assertNull(os.lastRecognizerIntent) // support query alone cannot open a microphone
            os.triggerSupportResult(pack(tag)); main.idle()
            assertEquals(tag, os.lastRecognizerIntent.getStringExtra(RecognizerIntent.EXTRA_LANGUAGE))
            assertTrue(os.lastRecognizerIntent.hasExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE))
            assertNull(os.latestModelDownloadIntent)
            assertSame(r, source())
            ears.stop(); main.idle()
            assertTrue(os.isDestroyed)
        }
        assertTrue(errors.toString(), errors.isEmpty())
    }

    @Test fun onlyDownloadableOrOnlineEnglishIsNotUsableOffline() {
        begin()
        val r = source(); val os = shadowOf(r)
        os.triggerSupportResult(RecognitionSupport.Builder()
            .addInstalledOnDeviceLanguage("fr-FR").addSupportedOnDeviceLanguage("en-US")
            .addPendingOnDeviceLanguage("en-AU").addOnlineLanguage("en-US").build())
        main.idle()
        assertTrue(os.isDestroyed); assertSame(r, source())
        assertNull(os.lastRecognizerIntent); assertNull(os.latestModelDownloadIntent)
        assertTrue(errors.single().contains("install")); assertEquals(1, ended)
    }

    @Test fun cancelledWhileProbingNeverStartsARecorderOrSendsWords() {
        val ears = begin(); val os = shadowOf(source())
        ears.stop()
        os.triggerSupportResult(pack("en-AU")); main.idle()
        assertNull(os.lastRecognizerIntent); assertTrue(os.isDestroyed); assertEquals(1, ended)
        assertTrue(words.isEmpty()); assertTrue(errors.isEmpty())
    }

    @Test fun lateRecognitionAfterRouteSwitchIsDropped() {
        val ears = begin(); val os = shadowOf(source())
        os.triggerSupportResult(pack("en-GB")); main.idle()
        current = false
        os.triggerOnResults(Bundle().apply { putStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION, arrayListOf("old turn")) })
        ears.stop(); main.idle()
        assertTrue(words.isEmpty()); assertTrue(os.isDestroyed)
    }

    @Test fun silentVendorProbeTimesOutToTheSameDeviceClientOnly() {
        val ears = begin(); val r = source(); val os = shadowOf(r)
        main.idleFor(Duration.ofMillis(1201))
        assertEquals("en-US", os.lastRecognizerIntent.getStringExtra(RecognizerIntent.EXTRA_LANGUAGE))
        os.triggerSupportResult(pack("en-GB")); main.idle()
        assertSame(r, source()); assertEquals("en-US", os.lastRecognizerIntent.getStringExtra(RecognizerIntent.EXTRA_LANGUAGE))
        assertNull(os.latestModelDownloadIntent)
        ears.stop(); main.idle()
    }
}
