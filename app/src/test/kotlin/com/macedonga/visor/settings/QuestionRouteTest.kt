package com.macedonga.visor.settings

import com.macedonga.visor.core.assistant.AssistantConfig
import com.macedonga.visor.core.assistant.NotAllowed
import com.macedonga.visor.core.assistant.Provider
import com.macedonga.visor.core.assistant.sendOneShotOnline
import org.junit.Assert.*
import kotlinx.coroutines.runBlocking
import org.junit.Test

class QuestionRouteTest {
    @Test fun recommendationsPreferLocalForQuickAndNeverOfferRemoteForPhotos() {
        for (local in listOf(false, true)) for (vision in listOf(false, true)) for (online in listOf(false, true)) {
            assertEquals(if (local && vision) RouteAdvice.LOCAL else RouteAdvice.LOCAL_REQUIRED, recommendQuestion(QuestionKind.PHOTO, local, vision, online))
            assertEquals(if (local) RouteAdvice.LOCAL else if (online) RouteAdvice.ONLINE_OFFER else RouteAdvice.UNAVAILABLE,
                recommendQuestion(QuestionKind.QUICK, local, vision, online))
            assertEquals(if (online) RouteAdvice.ONLINE_OFFER else if (local) RouteAdvice.LOCAL else RouteAdvice.UNAVAILABLE,
                recommendQuestion(QuestionKind.REASONING, local, vision, online))
        }
    }

    @Test fun onlineRequiresExactApprovedConfiguredDestination() {
        val configured = AssistantConfig(provider = Provider.OPENAI_COMPATIBLE, baseUrl = "https://example.invalid/v1", model = "checked")
        var count = 0
        fun dispatch(current: AssistantConfig, expected: AssistantConfig, allowed: Boolean, text: String) = runBlocking {
            sendOneShotOnline(current, expected, allowed, text) { destination, q ->
                assertEquals(configured, destination)
                count++
                q
            }
        }
        assertEquals("new text", dispatch(configured, configured, true, " new text "))
        assertThrows(IllegalStateException::class.java) { dispatch(configured.copy(model="changed"), configured, true, "text") }
        assertThrows(IllegalStateException::class.java) { dispatch(configured.copy(baseUrl="https://elsewhere.invalid"), configured, true, "text") }
        assertThrows(NotAllowed::class.java) { dispatch(configured, configured, false, "text") }
        for (p in listOf(Provider.PHONE, Provider.MUSE, Provider.AGENT, Provider.OPENAI)) {
            val unsupported = AssistantConfig(provider=p, onPhone="ready", muse="paired", agent="chosen")
            assertThrows(IllegalStateException::class.java) { dispatch(unsupported, unsupported, true, "text") }
        }
        assertThrows(IllegalStateException::class.java) { dispatch(configured, configured, true, "") }
        assertThrows(IllegalStateException::class.java) { dispatch(configured, configured, true, "x".repeat(6001)) }
        assertEquals(1, count)
        val failure = IllegalArgumentException("simulated provider failure")
        val thrown = assertThrows(IllegalArgumentException::class.java) { runBlocking {
            sendOneShotOnline(configured, configured, true, "test") { _, _ ->
                count++
                throw failure
            }
        } }
        assertSame(failure, thrown)
        assertEquals(2, count)
    }
}
