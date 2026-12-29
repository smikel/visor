package com.macedonga.visor.metaai

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.macedonga.visor.core.assistant.TurnRecord
import com.macedonga.visor.res.*
import com.macedonga.visor.res.Res
import com.macedonga.visor.ui.stringResource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@Composable
internal fun NoteToolsSheet(note: TurnRecord, schedule: suspend (Int) -> Boolean, close: () -> Unit) {
    val lines = remember(note.note?.words) { noteHighlights(note.note?.words.orEmpty()) }
    var minutes by remember { mutableIntStateOf(60) }
    var outcome by remember { mutableStateOf<Boolean?>(null) }
    var busy by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    AlertDialog(
        onDismissRequest = close, title = { Text(stringResource(Res.string.note_tools_title)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (lines.isNotEmpty()) {
                    Text(stringResource(Res.string.note_tools_excerpts))
                    lines.forEach { Text("• $it", maxLines = 4, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis) }
                }
                Text(stringResource(Res.string.note_tools_reminder_info))
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    listOf(15, 60, 1440).forEach { delay ->
                        FilterChip(selected = delay == minutes, enabled = !busy && outcome != true,
                            onClick = { minutes = delay; outcome = null },
                            label = { Text(stringResource(when (delay) {
                                15 -> Res.string.note_tools_15m
                                60 -> Res.string.note_tools_1h
                                else -> Res.string.note_tools_24h
                            })) })
                    }
                }
                outcome?.let { ok -> Text(stringResource(if (ok) Res.string.note_tools_saved else Res.string.note_tools_failed)) }
            }
        },
        confirmButton = {
            if (outcome != true) TextButton(enabled = !busy, onClick = {
                if (!busy) {
                    busy = true
                    scope.launch {
                        try { outcome = schedule(minutes) }
                        catch (e: CancellationException) { throw e }
                        catch (_: Exception) { outcome = false }
                        finally { busy = false }
                    }
                }
            }) { Text(stringResource(Res.string.note_tools_set)) }
        },
        dismissButton = { TextButton(onClick = close) { Text(stringResource(Res.string.close)) } },
    )
}
