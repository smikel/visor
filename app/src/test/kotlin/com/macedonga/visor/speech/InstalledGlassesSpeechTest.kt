package com.macedonga.visor.speech

import android.Manifest
import android.app.Application
import android.media.MediaFormat
import android.os.Bundle
import android.os.Looper
import android.speech.RecognitionSupport
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import com.macedonga.visor.core.assistant.GlassesEars
import java.time.Duration
import java.util.Locale
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode
import org.robolectric.shadows.ShadowMediaCodec
import org.robolectric.shadows.ShadowSpeechRecognizer
import org.robolectric.util.ReflectionHelpers

/** Real GlassesEars lifecycle, with only Android recognition and codec hardware shadowed. No user audio. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, manifest = Config.NONE, sdk = [33])
@LooperMode(LooperMode.Mode.PAUSED)
class InstalledGlassesSpeechTest {
    private val ctx get() = RuntimeEnvironment.getApplication()
    private val main get() = shadowOf(Looper.getMainLooper())
    private var route = 0
    private val words = mutableListOf<String>()
    private val problems = mutableListOf<String>()
    private val ears = mutableListOf<GlassesEars>()
    private var done = 0
    private var deaf = 0

    private fun begin(strict: Boolean = true, locale: Locale = Locale.US): GlassesEars {
        shadowOf(ctx).grantPermissions(Manifest.permission.RECORD_AUDIO)
        val epoch = route
        val e = GlassesEars(ctx, locale, { text, _, _ -> words += text }, { problems += it }, { done++ },
            localOnly = strict, onDeaf = { deaf++ }, routeCurrent = { epoch == route })
        ears += e
        e.start()
        main.idle()
        return e
    }

    private fun onDevice(ears: GlassesEars): Boolean = ReflectionHelpers.getField(ears, "usingOnDevice")
    private fun source() = requireNotNull(ShadowSpeechRecognizer.getLatestSpeechRecognizer())
    private fun packs(vararg langs: String) = RecognitionSupport.Builder().apply { langs.forEach { addInstalledOnDeviceLanguage(it) } }.build()
    private fun transcript(text: String) = Bundle().apply {
        putStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION, arrayListOf(text))
    }

    @After fun cleanUp() {
        ears.forEach { it.stop() }; main.idle()
    }

    @Test fun australianAndBritishInstalledPacksPreferredInPrivateAndOrdinaryTurns() {
        for (strict in listOf(true, false)) for (pack in listOf("en-AU", "en-GB")) {
            val e = begin(strict)
            val r = source(); val os = shadowOf(r)
            assertNull(os.lastRecognizerIntent)
            os.triggerSupportResult(packs(pack)); main.idle()
            assertSame(r, source())
            assertTrue(onDevice(e))
            assertEquals(pack, os.lastRecognizerIntent.getStringExtra(RecognizerIntent.EXTRA_LANGUAGE))
            assertNull(os.latestModelDownloadIntent)
            e.stop(); main.idle()
            assertTrue(os.isDestroyed)
        }
        assertTrue(problems.toString(), problems.isEmpty())
    }

    @Test fun exactRegionalPackPreferredToAlternative() {
        begin(locale = Locale.UK)
        val r = source(); val os = shadowOf(r)
        os.triggerSupportResult(packs("en-US", "en-GB", "en-AU")); main.idle()
        assertEquals("en-GB", os.lastRecognizerIntent.getStringExtra(RecognizerIntent.EXTRA_LANGUAGE))
    }

    @Test fun privateOnlyPendingDownloadableOrOnlinePacksAreNotUsable() {
        begin()
        val r = source(); val os = shadowOf(r)
        os.triggerSupportResult(RecognitionSupport.Builder().addInstalledOnDeviceLanguage("fr-FR")
            .addPendingOnDeviceLanguage("en-AU").addOnlineLanguage("en-US").addSupportedOnDeviceLanguage("en-GB").build())
        main.idle()
        assertSame(r, source())
        assertNull(os.lastRecognizerIntent); assertNull(os.latestModelDownloadIntent); assertTrue(os.isDestroyed)
        assertTrue(problems.single().contains("install"))
        assertEquals(1, done); assertEquals(1, deaf)
    }

    @Test fun ordinaryMayUseExistingUsualServiceWithoutDownloadingLanguage() {
        begin(strict = false)
        val r = source(); val os = shadowOf(r)
        os.triggerSupportResult(packs("fr-FR")); main.idle()
        assertNotSame(r, source()); assertTrue(os.isDestroyed); assertNull(os.latestModelDownloadIntent)
        assertEquals("en-US", shadowOf(source()).lastRecognizerIntent.getStringExtra(RecognizerIntent.EXTRA_LANGUAGE))
    }

    @Test fun ordinaryFallbackRetryDoesNotReturnToKnownMissingDeviceLanguage() {
        val e = begin(strict = false)
        val local = source(); val os = shadowOf(local)
        os.triggerSupportResult(packs("fr-FR")); main.idle()
        val usual = source(); assertNotSame(local, usual); assertFalse(onDevice(e))
        shadowOf(usual).triggerOnError(SpeechRecognizer.ERROR_RECOGNIZER_BUSY)
        main.idleFor(Duration.ofMillis(201))
        val retry = source(); assertNotSame(usual, retry); assertFalse(onDevice(e))
        // The retry must start the usual service immediately, rather than restart the offline probe.
        assertNotNull(shadowOf(retry).lastRecognizerIntent)
        assertEquals("en-US", shadowOf(retry).lastRecognizerIntent.getStringExtra(RecognizerIntent.EXTRA_LANGUAGE))
        assertNull(shadowOf(retry).latestModelDownloadIntent)
    }

    @Test fun cancellationDuringProbeSuppressesLateStartAndDownload() {
        val e = begin()
        val r = source(); val os = shadowOf(r)
        e.stop()
        os.triggerSupportResult(packs("en-GB")); main.idleFor(Duration.ofSeconds(2))
        assertSame(r, source()); assertNull(os.lastRecognizerIntent); assertTrue(os.isDestroyed)
        assertNull(os.latestModelDownloadIntent); assertTrue(words.isEmpty()); assertEquals(1, done)
    }

    @Test fun ordinaryProbeCannotFallBackAfterRouteChanges() {
        begin(strict = false)
        val r = source(); val os = shadowOf(r)
        route += 2 // Switching back to the original provider still changes the epoch.
        os.triggerSupportResult(packs("fr-FR")); main.idle()
        assertSame(r, source()); assertNull(os.lastRecognizerIntent); assertNull(os.latestModelDownloadIntent)
        assertTrue(os.isDestroyed); assertEquals(1, done)
    }

    @Test fun timeoutUsesSameDeviceClientAndCannotBeOverriddenByLateSupport() {
        begin()
        val r = source(); val os = shadowOf(r)
        main.idleFor(Duration.ofMillis(1201))
        assertSame(r, source())
        assertEquals("en-US", os.lastRecognizerIntent.getStringExtra(RecognizerIntent.EXTRA_LANGUAGE))
        os.triggerSupportResult(packs("en-AU")); main.idle()
        assertEquals("en-US", os.lastRecognizerIntent.getStringExtra(RecognizerIntent.EXTRA_LANGUAGE))
        assertNull(os.latestModelDownloadIntent)
    }

    @Test fun finishPreservesTerminalWordsButDuplicateAndRetiredResultsAreIgnored() {
        val e = begin(); val a = source(); val old = shadowOf(a)
        old.triggerSupportResult(packs("en-AU")); main.idle()
        old.triggerOnResults(transcript("first result")); main.idle()
        val b = source(); assertNotSame(a,b); assertTrue(old.isDestroyed)
        val current = shadowOf(b)
        assertEquals("en-AU", current.lastRecognizerIntent.getStringExtra(RecognizerIntent.EXTRA_LANGUAGE))
        old.triggerOnResults(transcript("stale result")); main.idle()
        e.finish()
        current.triggerOnResults(transcript("last result")); main.idle()
        assertEquals(listOf("first result", "last result"), words)
        assertEquals(1, done)
    }

    @Test fun routeSwitchWhileRecognitionActiveRejectsWordsAndRetry() {
        begin(strict = false)
        val first = source(); val os = shadowOf(first)
        os.triggerSupportResult(packs("en-AU")); main.idle()
        os.triggerOnError(SpeechRecognizer.ERROR_RECOGNIZER_BUSY); main.idle()
        route++
        main.idleFor(Duration.ofSeconds(2))
        assertSame(first, source()); assertTrue(os.isDestroyed); assertNull(os.latestModelDownloadIntent)
        assertTrue(words.isEmpty()); assertEquals(1, done)
    }

    @Test fun stoppedActiveRecogniserCannotDeliverPendingWords() {
        val e = begin(); val os = shadowOf(source())
        os.triggerSupportResult(packs("en-AU")); main.idle()
        e.stop()
        os.triggerOnResults(transcript("cancelled words")); main.idle()
        assertTrue(words.isEmpty()); assertEquals(1, done); assertTrue(os.isDestroyed)
    }

    @Test fun strictUnavailableModelDoesNotDownloadOrRetryOnline() {
        begin(); val r = source(); val os = shadowOf(r)
        os.triggerSupportResult(packs("en-AU")); main.idle()
        os.triggerOnError(SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE)
        main.idleFor(Duration.ofSeconds(2))
        assertSame(r, source()); assertTrue(os.isDestroyed); assertNull(os.latestModelDownloadIntent)
        assertEquals(1, deaf)
    }

    @Test fun decoderInitialisationFailureStillReportsDeafOnce() {
        // Fail the existing MediaCodec construction, not a production microphone or packet source.
        ShadowMediaCodec.addDecoder(MediaFormat.MIMETYPE_AUDIO_OPUS, ShadowMediaCodec.CodecConfig(-1, 512) { _, _ -> })
        begin()
        assertEquals(1, deaf); assertEquals(1, done)
        assertTrue(problems.single().contains("no Opus decoder"))
        assertNull(ShadowSpeechRecognizer.getLatestSpeechRecognizer())
        main.idleFor(Duration.ofSeconds(2))
        assertEquals(1, deaf); assertEquals(1, done)
    }

    @Test fun explicitScriptPreservedWhenLanguageHasNoRegion() {
        begin(locale = Locale.forLanguageTag("sr-Latn"))
        val r = source(); val os = shadowOf(r)
        os.triggerSupportResult(packs("sr-Cyrl", "sr-Latn-RS")); main.idle()
        assertSame(r, source())
        assertEquals("sr-Latn-RS", os.lastRecognizerIntent.getStringExtra(RecognizerIntent.EXTRA_LANGUAGE))
    }

    @Test fun differentScriptsAreNotSubstituted() {
        begin(locale = Locale.forLanguageTag("sr-Latn"))
        val r = source(); val os = shadowOf(r)
        os.triggerSupportResult(packs("sr-Cyrl")); main.idle()
        assertSame(r, source()); assertTrue(os.isDestroyed); assertNull(os.lastRecognizerIntent)
    }
}
