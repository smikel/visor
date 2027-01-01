package com.macedonga.visor.speech

import android.Manifest
import android.app.Application
import android.os.Bundle
import android.os.Looper
import android.speech.RecognitionSupport
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import com.macedonga.visor.core.assistant.GlassesEars
import com.macedonga.visor.core.assistant.OpusDecoder
import java.time.Duration
import java.util.Locale
import org.junit.Assert.*
import org.junit.Test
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

    private fun begin(): GlassesEars {
        shadowOf(ctx).grantPermissions(Manifest.permission.RECORD_AUDIO)
        val ears = GlassesEars(ctx, Locale.US, { text, _, _ -> words += text }, { errors += it }, { ended++ },
            localOnly = true, routeCurrent = { current }, openOpus = {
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
