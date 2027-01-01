@file:Suppress("INVISIBLE_MEMBER", "INVISIBLE_REFERENCE", "CANNOT_OVERRIDE_INVISIBLE_MEMBER")

package com.macedonga.visor.core.assistant

import java.util.Locale
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import org.junit.Assert.*
import org.junit.Test

/** The real LiveAi state machine, with synthetic input delivery controlled by the test. */
class LiveAiBoundaryTest {
    private class Input(
        val result: (String, Long, Long) -> Unit, val failed: () -> Unit,
        val strict: Boolean, val keep: Boolean,
    ) : Ears {
        var stopped = false
        var packets = 0
        override fun start() = Unit
        override fun stop() { stopped = true }
        override fun finish() = Unit
        override fun hear(chunk: ByteArray) { packets++ }
        override fun hearPcm(samples: ShortArray) { packets++ }
        override fun quietMs(): Long? = null
        override val talking = false
        override fun wav(fromMs: Long?, toMs: Long?, minMs: Long): ByteArray? = null
    }
    private class Inputs : SpeechIn {
        val installed = CopyOnWriteArrayList<Input>()
        override fun ears(locale: Locale, onUtterance: (String, Long, Long) -> Unit,
            onProblem: (String) -> Unit, onDone: () -> Unit, keepAudio: Boolean,
            strictLocal: Boolean, onDeaf: () -> Unit): Ears =
            Input(onUtterance, onDeaf, strictLocal, keepAudio).also(installed::add)
        override fun prepare(locale: Locale, note: (String) -> Unit) = Unit
        override fun opusDecoder(): OpusDecoder = error("Unexpected remote-mode decoder")
        override suspend fun headsetTake(address: String?, ms: Long, note: (String) -> Unit, peak: (Int) -> Unit): ByteArray? = null
    }
    private class Host : LiveAiHost {
        override var routeEpoch = "first"
        override var strictLocal = true
        override val useLiveModel = false
        override val voiceOnly = false
        var camera = false
        var paused = false
        val answers = CopyOnWriteArrayList<Pair<String,String>>()
        var endAttempts = 0
        var deafAnnouncements = 0
        var ending: suspend (String) -> Boolean = { false }
        override suspend fun event(id: Int, body: ByteArray) = Unit
        override suspend fun answer(subInteraction: String, question: String, audio: ByteArray?, routeEpoch: String) {
            answers += routeEpoch to question
        }
        override fun hush(subInteraction: String) = Unit
        override fun saysStop(text: String) = false
        override fun saysEnd(text: String) = text == "end-test"
        override suspend fun endSession(interaction: String): Boolean { endAttempts++; return ending(interaction) }
        override fun wantAudio() = false
        override suspend fun openLiveSession(locale: Locale, onFailed: () -> Unit): LiveSession? = error("Unexpected online connection")
        override suspend fun sayLiveModelLost() = Unit
        override suspend fun sayDeaf() { deafAnnouncements++ }
        override fun ready() = 0
        override fun cameraOn() { camera = true }
        override fun cameraOff() { camera = false }
        override fun cameraHold(on: Boolean) { paused = on }
        override suspend fun cameraRuns() = false
        override fun note(text: String) = Unit
    }
    private class Fixture(scope: CoroutineScope) {
        val host = Host()
        val inputs = Inputs()
        val live = LiveAi(inputs, scope, host) { false }
        suspend fun start(epoch: String, local: Boolean): Input {
            host.routeEpoch = epoch; host.strictLocal = local
            // Deliberately reuse *both* remote identifiers: wire ID equality is insufficient.
            live.onModeLiveAi("same-session", emptyMap())
            live.onStartInteraction(mapOf(1 to "same-interaction"), Locale.US)
            live.onMic(byteArrayOf(1))
            withTimeout(2_000) { live.phase.first { it == LiveAiPhase.LISTENING } }
            return inputs.installed.last().also { assertEquals(local, it.strict); assertFalse(it.keep) }
        }
        suspend fun waitUntil(check: () -> Boolean) = withTimeout(5_000) { while (!check()) delay(10) }
    }
    private fun exercise(block: suspend Fixture.() -> Unit) = runBlocking {
        val job = SupervisorJob()
        val f = Fixture(CoroutineScope(coroutineContext + job))
        try { f.block() } finally { f.live.end("test complete"); job.cancelAndJoin() }
    }

    @Test fun unrelatedOrUnlabelledPeerCompletionDoesNotCloseActiveStream() = exercise {
        start("first", false)
        live.peerEnded("", "unlabelled"); live.peerEnded("retired-interaction", "old")
        assertTrue(live.active)
        live.peerEnded("same-interaction", "current")
        assertFalse(live.active)
    }

    @Test fun delayedLocalAndOnlineCallbacksNeverMoveToTheReplacementInput() = exercise {
        val a = start("local-1", true)
        live.end("switch"); val b = start("online", false)
        assertTrue(a.stopped)
        a.result("first-fixture", 1, 2); a.result("end-test", 2, 3); a.failed()
        b.result("accepted-online", 3, 4)
        waitUntil { host.answers.isNotEmpty() }
        assertEquals(listOf("online" to "accepted-online"), host.answers.toList())
        assertEquals(0, host.endAttempts); assertEquals(0, host.deafAnnouncements)
        live.end("switch"); val c = start("local-2", true)
        assertTrue(b.stopped)
        a.result("first-fixture", 4, 5); b.result("second-fixture", 5, 6)
        b.result("end-test", 6, 7); b.failed()
        c.result("accepted-local", 7, 8)
        waitUntil { host.answers.size >= 2 }
        assertEquals(listOf("online" to "accepted-online", "local-2" to "accepted-local"), host.answers.toList())
        assertEquals(0, host.endAttempts); assertEquals(0, host.deafAnnouncements)
    }

    @Test fun staleWordsCannotJoinTheNewOnlineQuestion() = exercise {
        val a = start("local-1", true)
        live.end("switch"); val b = start("online", false)
        // No stale stop/deaf callback to discard the pending words before the next utterance.
        a.result("retired-local-input", 1, 2)
        b.result("current-online-input", 3, 4)
        waitUntil { host.answers.isNotEmpty() }
        assertEquals(listOf("online" to "current-online-input"), host.answers.toList())
    }

    @Test fun transportExceptionAlsoReleasesTheCameraLocally() = exercise {
        host.ending = { throw IllegalStateException("synthetic transport loss") }
        val a = start("first", true)
        a.failed()
        waitUntil { !live.active }
        assertTrue(a.stopped); assertFalse(host.camera)
    }

    @Test fun suspendableCaptureCannotReturnToAnOldWindowAfterPauseOrRouteSwitch() = exercise {
        start("first", false)
        val access = live.frameAccess()
        val window = checkNotNull<Any>(access.snapshot.invoke())
        suspend fun assertRejectedAfter(change: suspend () -> Unit) = coroutineScope {
            val entered = CompletableDeferred<Unit>()
            val finish = CompletableDeferred<Unit>()
            val result = async { access.read(window) { entered.complete(Unit); finish.await(); byteArrayOf(47) } }
            entered.await(); change(); finish.complete(Unit)
            assertNull(result.await())
        }
        assertRejectedAfter { live.onState(2); live.onState(3) }
        assertFalse(access.commit.invoke(window) { fail("old image committed") })
        val next = checkNotNull<Any>(access.snapshot.invoke())
        assertNotSame(window, next)
        host.routeEpoch = "local"; host.strictLocal = true
        assertNull(access.snapshot.invoke()); assertNull(access.acquire.invoke(next))
        assertFalse(access.commit.invoke(next) { fail("image committed after switch") })
    }

    @Test fun oldCameraCleanupDoesNotCloseNewOwnerWithReusedWireIds() = exercise {
        start("first", false)
        val a = live.frameAccess()
        val former = checkNotNull<Any>(a.snapshot.invoke())
        val releaseA = checkNotNull<() -> Unit>(a.acquire.invoke(former))
        live.end("replacement")
        start("second", false)
        val b = live.frameAccess()
        val token = checkNotNull<Any>(b.snapshot.invoke())
        val releaseB = checkNotNull<() -> Unit>(b.acquire.invoke(token))
        releaseA(); assertTrue(host.camera)
        assertNull(a.snapshot.invoke()); assertNull(a.acquire.invoke(former))
        assertTrue(b.commit.invoke(token) {})
        releaseB(); assertFalse(host.camera)
    }

    @Test fun ignoredEndAcknowledgementClosesFailedSessionLocally() = exercise {
        val input = start("first", true)
        assertTrue(host.camera)
        input.failed()
        waitUntil { !live.active }
        assertEquals(1, host.endAttempts); assertTrue(input.stopped); assertFalse(host.camera)
    }

    @Test fun oldEndAcknowledgementCannotCloseReplacementEvenWithSameWireIds() = exercise {
        val waiting = CompletableDeferred<Unit>()
        val resume = CompletableDeferred<Unit>()
        host.ending = { waiting.complete(Unit); resume.await(); false }
        val a = start("first", true)
        a.failed()
        withTimeout(5_000) { waiting.await() }
        live.end("replacement"); val b = start("second", false)
        resume.complete(Unit)
        b.result("still-current", 8, 9)
        waitUntil { host.answers.isNotEmpty() }
        assertTrue(live.active); assertTrue(host.camera); assertFalse(b.stopped)
        assertEquals(listOf("second" to "still-current"), host.answers.toList())
    }

    @Test fun pausedSessionIgnoresIncomingAudioAndRecognition() = exercise {
        val a = start("first", true)
        live.onState(2); assertTrue(host.paused)
        val before = a.packets
        live.onMic(byteArrayOf(2)); a.result("paused-fixture", 10, 11)
        a.result("end-test", 12, 13)
        assertEquals(before, a.packets)
        live.onState(3)
        inputs.installed.last().result("resumed", 14, 15)
        waitUntil { host.answers.isNotEmpty() }
        assertEquals(listOf("first" to "resumed"), host.answers.toList())
        assertEquals(0, host.endAttempts)
    }
}
