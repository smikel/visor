@file:OptIn(com.macedonga.visor.kit.protocol.KitInternal::class)
package com.macedonga.visor.programs

import com.macedonga.visor.core.assistant.TurnRecord
import com.macedonga.visor.kit.protocol.HistoryQuery
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Test

class ProgramDiaryPrivacyTest {
    @Test fun historyLimitAndLiveEventsUseTheSamePrivacyBoundary() = runBlocking {
        val ordinary = TurnRecord("public", 1, "synthetic", answer = "first", routeEpoch = "cloud-route")
        val local = ordinary.copy(interactionId = "local", at = 2, localOnly = true)
        val offline = ordinary.copy(interactionId = "offline", at = 3, offline = true)
        val legacy = ordinary.copy(interactionId = "legacy", at = 4, routeEpoch = "")
        val records = MutableStateFlow(listOf(ordinary, local, offline, legacy))
        val reader = ProgramDiary(records)
        assertEquals(listOf("public"), reader.history(HistoryQuery(limit = 1)).map { it.id })
        val sent = mutableListOf<String>()
        val observer = launch(start = CoroutineStart.UNDISPATCHED) { reader.turns().collect { sent += it.id } }
        try {
            records.value = records.value.map { it.copy(answer = "second") }
            yield()
            assertEquals(listOf("public"), sent)
            records.value = records.value + local.copy(interactionId = "new-private", at = 5)
            yield()
            assertEquals(listOf("public"), sent)
        } finally { observer.cancelAndJoin() }
    }
}
