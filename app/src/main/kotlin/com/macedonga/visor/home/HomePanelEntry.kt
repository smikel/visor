package com.macedonga.visor.home

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import com.macedonga.visor.R
import com.macedonga.visor.metaai.LocalAssistantPhone
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun HomePanelEntry() {
    var open by remember { mutableStateOf(false) }
    val lan = LocalAssistantPhone.current.localNetwork { open = true }
    OutlinedButton(onClick = { if (lan.allowed) open = true else lan.ask() },
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp)) { Text(stringResource(R.string.ha_title)) }
    if (open && lan.allowed) HomeDialog { open = false }
}

@Composable
private fun HomeDialog(close: () -> Unit) {
    // All details live in this dialog only; nothing is sent to the assistant or written to saved-state/backup/logs.
    var address by remember { mutableStateOf("") }
    var token by remember { mutableStateOf("") }
    var entity by remember { mutableStateOf("") }
    var panel by remember { mutableStateOf<HomePanel?>(null) }
    var state by remember { mutableStateOf<HomePanel.State?>(null) }
    var pending by remember { mutableStateOf<HomePanel.Change?>(null) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableIntStateOf(0) }
    val scope = rememberCoroutineScope()
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) { close() }
    fun clear() { pending = null; panel = null; state = null; error = 0 }
    fun runRequest(write: Boolean, action: () -> Pair<HomePanel, HomePanel.State>) {
        if (busy) return
        busy = true
        clear()
        scope.launch {
            try {
                val (session, info) = withContext(Dispatchers.IO) { action() }
                panel = session; state = info
            } catch (e: CancellationException) { throw e }
            catch (_: IllegalArgumentException) { error = R.string.ha_bad_input }
            catch (_: Exception) { error = if (write) R.string.ha_uncertain else R.string.ha_failed }
            finally { busy = false }
        }
    }
    AlertDialog(
        onDismissRequest = close,
        properties = DialogProperties(securePolicy = SecureFlagPolicy.SecureOn),
        title = { Text(stringResource(R.string.ha_title)) },
        text = {
            Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(stringResource(R.string.ha_intro))
                OutlinedTextField(address, { address = it; token = ""; clear() }, enabled = !busy, singleLine = true,
                    label = { Text(stringResource(R.string.ha_origin)) }, placeholder = { Text("https://home.example.net:8123") })
                OutlinedTextField(token, { token = it; clear() }, enabled = !busy, singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                    label = { Text(stringResource(R.string.ha_token)) })
                OutlinedTextField(entity, { entity = it; clear() }, enabled = !busy, singleLine = true,
                    label = { Text(stringResource(R.string.ha_entity)) }, placeholder = { Text("light.kitchen") })
                Button(enabled = !busy && address.isNotBlank() && token.isNotBlank() && entity.isNotBlank(), onClick = {
                    val url = address; val bearer = token; val id = entity.trim()
                    runRequest(false) { val session = HomePanel(url, bearer); session to session.read(id) }
                }) { Text(stringResource(R.string.ha_read)) }
                if (busy) Text(stringResource(R.string.ha_wait))
                if (error != 0) Text(stringResource(error))
                val current = state
                val session = panel
                if (current != null && session != null) {
                    Text("${current.entity}: ${current.state} ${current.unit}".trim())
                    if (pending == null) key(session) { HomeVoiceButton { command ->
                        error = 0
                        when (command) {
                            HomeVoice.READ -> runRequest(false) { session to session.read(current.entity) }
                            HomeVoice.PREVIEW_ON, HomeVoice.PREVIEW_OFF -> {
                                pending = runCatching { session.propose(command == HomeVoice.PREVIEW_ON) }.getOrNull()
                                if (pending == null) error = R.string.ha_voice_not_applicable
                            }
                            null -> error = R.string.ha_voice_unheard
                        }
                    } }
                    if (current.entity.startsWith("light.") && current.state in setOf("on", "off") && pending == null) {
                        val on = current.state == "off"
                        OutlinedButton(onClick = { pending = session.propose(on) }) {
                            Text(stringResource(if (on) R.string.ha_preview_on else R.string.ha_preview_off))
                        }
                    }
                    val command = pending
                    if (command != null) {
                        Text(stringResource(if (command.on) R.string.ha_confirm_on else R.string.ha_confirm_off, command.entity, session.host))
                        Row {
                            TextButton(onClick = { session.cancel(); pending = null }) { Text(stringResource(android.R.string.cancel)) }
                            Button(onClick = { runRequest(true) { session to session.confirm(command) } }) { Text(stringResource(R.string.ha_send)) }
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = close) { Text(stringResource(R.string.close)) } },
    )
}
