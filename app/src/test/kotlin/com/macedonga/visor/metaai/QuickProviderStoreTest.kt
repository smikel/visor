package com.macedonga.visor.metaai

import android.app.Application
import android.content.Context
import com.macedonga.visor.core.assistant.*
import com.macedonga.visor.core.assistant.agents.Agent
import com.macedonga.visor.core.assistant.agents.AgentKind
import com.macedonga.visor.core.assistant.agents.AgentStore
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, manifest = Config.NONE, sdk = [35])
class QuickProviderStoreTest {
    @Test fun savedSlotsAndScopesSurviveRestartAndBackAndForth() {
        val prefs = RuntimeEnvironment.getApplication().getSharedPreferences("quick-provider", Context.MODE_PRIVATE)
        val store = AssistantConfigStore(prefs)
        val initial = store.config.value.routeEpoch
        assertTrue(initial.isNotBlank())
        store.update { it.copy(provider = Provider.OPENAI_COMPATIBLE, apiKey = "fixture-secret", baseUrl = "https://local.example/v1", model = "fixture-model", withoutInternet = true) }
        store.answer(store.config.value.service, true)
        val remote = store.config.value
        assertNotEquals(initial, remote.routeEpoch)
        assertFalse(store.selectQuickProvider(Provider.PHONE, "gemma", phoneReady = false))
        val local = store.previewProvider(Provider.PHONE).copy(onPhone = "gemma")
        assertTrue(store.selectQuickProvider(Provider.PHONE, "gemma", phoneReady = true, expected = local))
        assertTrue(store.config.value.localOnly)
        assertFalse(store.config.value.withoutInternet)
        assertNotEquals(remote.routeEpoch, store.config.value.routeEpoch)
        val afterLocal = AssistantConfigStore(prefs)
        assertEquals(store.config.value.routeEpoch, afterLocal.config.value.routeEpoch)
        val preview = afterLocal.previewProvider(Provider.OPENAI_COMPATIBLE)
        assertEquals(remote.apiKey, preview.apiKey)
        assertEquals(remote.baseUrl, preview.baseUrl)
        assertEquals(remote.model, preview.model)
        assertTrue(afterLocal.selectQuickProvider(Provider.OPENAI_COMPATIBLE, expected = preview))
        assertEquals(remote.apiKey, afterLocal.config.value.apiKey)
        assertFalse(afterLocal.config.value.withoutInternet)
        assertNotEquals(remote.routeEpoch, afterLocal.config.value.routeEpoch)
        assertFalse(afterLocal.config.value.fast)
        assertFalse(afterLocal.selectQuickProvider(Provider.GEMINI))
        assertFalse(afterLocal.selectQuickProvider(Provider.PHONE, "gemma", phoneReady = true, expected = local))
    }

    @Test fun switchingBetweenReadyPhoneModelsKeepsTheExactDestinationAcrossRestart() {
        val prefs = RuntimeEnvironment.getApplication().getSharedPreferences("quick-two-models", Context.MODE_PRIVATE)
        val store = AssistantConfigStore(prefs)
        val a = "gemma-4-e2b"
        val b = "gemma-4-e4b"
        val epochs = mutableSetOf<String>()
        for (next in listOf(a, b, a)) {
            val current = store.config.value
            val preview = store.previewProvider(Provider.PHONE).copy(onPhone = next)
            assertFalse(store.selectQuickProvider(Provider.PHONE, next, phoneReady = false, expected = preview))
            assertEquals(current, store.config.value)
            assertTrue(store.selectQuickProvider(Provider.PHONE, next, phoneReady = true, expected = preview))
            val persisted = AssistantConfigStore(prefs).config.value
            assertEquals(next, persisted.onPhone)
            assertTrue(persisted.localOnly)
            assertFalse(persisted.withoutInternet)
            assertTrue(epochs.add(persisted.routeEpoch))
            assertEquals(store.config.value.routeEpoch, persisted.routeEpoch)
        }
    }

    @Test fun agentChoiceNeedsExactPermissionAndUsesFreshAtomicEpoch() {
        val prefs = RuntimeEnvironment.getApplication().getSharedPreferences("quick-agent", Context.MODE_PRIVATE)
        val s = AssistantConfigStore(prefs)
        assertFalse(s.answerWith("a", "Synthetic agent A", quick = true, generation = "generation-a"))
        s.answer(AiService("agent a", "Synthetic agent A"), true)
        assertTrue(s.answerWith("a", "Synthetic agent A", quick = true, generation = "generation-a"))
        val a = s.config.value
        assertEquals(Provider.AGENT, a.provider)
        assertEquals("a", a.agent)
        assertFalse(s.answerWith("b", "Synthetic agent B", quick = true, generation = "generation-b"))
        assertEquals(a, s.config.value)
        s.answer(AiService("agent b", "Synthetic agent B"), true)
        assertTrue(s.answerWith("b", "Synthetic agent B", quick = true, generation = "generation-b"))
        assertEquals("b", s.config.value.agent)
        assertNotEquals(a.routeEpoch, s.config.value.routeEpoch)
        val prior = s.config.value.routeEpoch
        assertTrue(s.answerWith("b", "Synthetic agent B", quick = true, generation = "changed-endpoint"))
        assertEquals("changed-endpoint", s.config.value.agentGeneration)
        assertNotEquals(prior, s.config.value.routeEpoch)
        assertEquals("changed-endpoint", AssistantConfigStore(prefs).config.value.agentGeneration)
    }

    @Test fun changingAnExistingAgentRequiresFreshReselectionAndPersistsGeneration() {
        val ctx = RuntimeEnvironment.getApplication()
        val agentPrefs = ctx.getSharedPreferences("quick-agent-connection", Context.MODE_PRIVATE)
        val routePrefs = ctx.getSharedPreferences("quick-agent-selection", Context.MODE_PRIVATE)
        val agents = AgentStore(agentPrefs)
        val routes = AssistantConfigStore(routePrefs)
        agents.add(Agent(id = "fixture-agent", kind = AgentKind.CHAT, name = "Fixture", url = "https://first.example/v1", secret = "dummy", model = "test"))
        val first = checkNotNull(agents.get("fixture-agent"))
        routes.answer(AiService("agent fixture-agent", "Fixture"), true)
        assertTrue(routes.answerWith(first.id, first.name, quick = true, generation = first.routeGeneration))
        val oldEpoch = routes.config.value.routeEpoch
        agents.update(first.id) { it.copy(name = "Renamed", session = "next") }
        assertEquals(first.routeGeneration, agents.get(first.id)?.routeGeneration)
        agents.update(first.id) { it.copy(url = "https://other.example/v1") }
        val changed = checkNotNull(AgentStore(agentPrefs).get(first.id))
        assertNotEquals(first.routeGeneration, changed.routeGeneration)
        assertEquals(first.routeGeneration, routes.config.value.agentGeneration)
        assertEquals(oldEpoch, routes.config.value.routeEpoch)
        assertTrue(routes.answerWith(changed.id, changed.name, quick = true, generation = changed.routeGeneration))
        assertNotEquals(oldEpoch, routes.config.value.routeEpoch)
        assertEquals(changed.routeGeneration, AssistantConfigStore(routePrefs).config.value.agentGeneration)
    }
}
