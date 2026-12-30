package com.macedonga.visor.metaai

import android.app.Application
import android.content.Context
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
class AgentGenerationTest {
    @Test fun endpointChangesInvalidateOldSelectionButSessionAndNameDoNot() {
        val prefs = RuntimeEnvironment.getApplication().getSharedPreferences("agent-generation", Context.MODE_PRIVATE)
        val store = AgentStore(prefs)
        val initial = Agent(kind = AgentKind.CHAT, name = "Fixture", url = "https://example.test/v1", secret = "synthetic-key", model = "model-a")
        store.add(initial)
        val id = initial.id
        fun current() = requireNotNull(store.get(id))
        val first = current().routeGeneration
        assertTrue(first.isNotBlank())
        assertEquals(first, AgentStore(prefs).get(id)?.routeGeneration)
        store.update(id) { it.copy(name = "Fixture updated", session = "server-session", readAloud = true) }
        assertEquals(first, current().routeGeneration)
        val edits: List<(Agent) -> Agent> = listOf(
            { it.copy(url = "https://different.test/v1") }, { it.copy(secret = "replacement-synthetic") },
            { it.copy(model = "model-b") }, { it.copy(seed = "synthetic-seed") }, { it.copy(dot = "fixture-dot") },
            { it.copy(account = "fixture-account") }, { it.copy(kind = AgentKind.DOT) }, { it.copy(enabled = false) },
            { it.copy(enabled = true) },
        )
        for (change in edits) {
            val prior = current().routeGeneration
            store.update(id, change)
            assertNotEquals(prior, current().routeGeneration)
            assertEquals(current().routeGeneration, AgentStore(prefs).get(id)?.routeGeneration)
        }
        val prior = current().routeGeneration
        store.add(current().copy(url = "https://third.test/v1"))
        assertNotEquals(prior, current().routeGeneration)
    }

    @Test fun legacyGenerationIsMigratedOnlyOnce() {
        val prefs = RuntimeEnvironment.getApplication().getSharedPreferences("agent-legacy-generation", Context.MODE_PRIVATE)
        prefs.edit().putString("agents", """[{"id":"legacy","kind":"CHAT","name":"Synthetic","url":"https://example.test/v1"}]""").commit()
        val first = requireNotNull(AgentStore(prefs).get("legacy")).routeGeneration
        assertTrue(first.isNotBlank())
        assertEquals(first, AgentStore(prefs).get("legacy")?.routeGeneration)
    }
}
