package com.macedonga.visor.metaai

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.macedonga.visor.R
import com.macedonga.visor.core.assistant.*
import com.macedonga.visor.core.assistant.agents.Agent
import com.macedonga.visor.core.design.Visor
import java.net.URI

/** Display-only choice values; no api key, account email or authentication token stored in UI state. */
private data class Choice(val provider: Provider, val key: String, val label: String, val detail: String,
                          val ready: Boolean, val allowed: Boolean, val picked: Boolean, val priority: Boolean = false)

@Composable
internal fun QuickProviderEntry(model: MetaAiModel, onSettings: () -> Unit) {
    val store = model.store
    val config by store.config.collectAsStateWithLifecycle()
    val consent by store.consent.collectAsStateWithLifecycle()
    val phone = model.assistant.onPhone
    val modelStates by phone.state.collectAsStateWithLifecycle()
    val agents by model.assistant.agents.store.agents.collectAsStateWithLifecycle()
    val localTitle = stringResource(R.string.quick_on_phone)
    val online = stringResource(R.string.quick_online)
    val offline = stringResource(R.string.quick_offline)
    val customTitle = stringResource(R.string.quick_custom_server)
    val unavailable = stringResource(R.string.quick_unavailable)
    val permissions = stringResource(R.string.quick_permissions)
    val setup = stringResource(R.string.quick_set_up)
    val priority = stringResource(R.string.quick_priority)
    val selectedDefault = stringResource(R.string.quick_default_model)
    fun label(c: AssistantConfig): String = when (c.provider) {
        Provider.PHONE -> localTitle
        Provider.AGENT -> c.agentName.ifBlank { online }
        Provider.OPENAI_COMPATIBLE -> customTitle
        else -> c.provider.title
    }
    fun displayModel(c: AssistantConfig): String = when (c.provider) {
        Provider.PHONE -> phone.models.firstOrNull { it.id == c.onPhone }?.title ?: selectedDefault
        Provider.AGENT, Provider.MUSE -> ""
        Provider.OPENAI_COMPATIBLE -> listOfNotNull(safeHost(c.baseUrl), c.answerModel.takeIf { it.isNotBlank() }).joinToString(" · ")
        else -> c.answerModel.ifBlank { selectedDefault }
    }
    val choices = buildList {
        phone.models.forEach { m ->
            add(Choice(Provider.PHONE, m.id, "$localTitle · ${m.title}", offline,
                modelStates[m.id] == ModelState.Ready, true, config.localOnly && config.onPhone == m.id))
        }
        Provider.entries.filter { it != Provider.PHONE && it != Provider.AGENT }.forEach { p ->
            val c = store.previewProvider(p)
            // Expose configured slots and the current provider; setup of new credentials remains in existing settings.
            if (quickConfigured(c) || p == config.provider) {
                val detail = listOf(online, displayModel(c), if (c.fast) priority else "").filter { it.isNotBlank() }.joinToString(" · ")
                add(Choice(p, p.name, label(c), detail, quickConfigured(c), consent[c.service.id] == true, config.provider == p, c.fast))
            }
        }
        agents.forEach { a ->
            val service = AiService("agent ${a.id}", a.name)
            val detail = listOfNotNull(online, a.kind.title.takeIf { it.isNotBlank() }, safeHost(a.url), a.model.takeIf { it.isNotBlank() }).joinToString(" · ")
            add(Choice(Provider.AGENT, a.id, a.name, detail,
                a.enabled, consent[service.id] == true, config.provider == Provider.AGENT && config.agent == a.id && config.agentGeneration == a.routeGeneration))
        }
    }
    var opened by remember { mutableStateOf(false) }
    var pending by remember { mutableStateOf<Choice?>(null) }
    var failure by remember { mutableStateOf(false) }
    var openingEpoch by remember { mutableStateOf("") }
    // Held only in memory for equality checking, never saved, displayed or logged.
    var expected by remember { mutableStateOf<AssistantConfig?>(null) }
    var expectedAgent by remember { mutableStateOf<Agent?>(null) }
    fun choose(c: Choice) {
        expected = if (c.provider == Provider.AGENT) null else store.previewProvider(c.provider).let {
            if (c.provider == Provider.PHONE) it.copy(onPhone = c.key) else it
        }
        expectedAgent = if (c.provider == Provider.AGENT) model.assistant.agents.store.get(c.key) else null
        pending = c
        opened = false
        failure = false
    }
    fun closePending() { pending = null; expected = null; expectedAgent = null }

    val activeChoice = choices.firstOrNull { it.picked }
    val status = when {
        !config.enabled -> stringResource(R.string.quick_disabled)
        activeChoice?.ready != true -> unavailable
        !activeChoice.allowed -> permissions
        !config.localOnly && config.withoutInternet -> stringResource(R.string.quick_fallback_enabled)
        config.fast -> priority
        else -> ""
    }
    val active = listOf(label(config), displayModel(config), if (config.localOnly) offline else online, status)
        .filter { it.isNotBlank() }.joinToString(" · ")
    OutlinedButton(onClick = { opened = true; closePending(); failure = false; openingEpoch = config.routeEpoch }, modifier = Modifier.fillMaxWidth()
        .background(Visor.colors.canvas).padding(horizontal = 16.dp, vertical = 4.dp)) {
        Text(stringResource(R.string.quick_active, active), maxLines = 2, overflow = TextOverflow.Ellipsis)
    }
    if (opened) AlertDialog(
        onDismissRequest = { opened = false },
        title = { Text(stringResource(R.string.quick_title)) },
        text = {
            LazyColumn(Modifier.heightIn(max = 410.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                if (failure) item { Text(stringResource(R.string.quick_changed), color = MaterialTheme.colorScheme.error) }
                item { Text(stringResource(R.string.quick_intro)) }
                items(choices, key = { "${it.provider.name}:${it.key}" }) { c ->
                    TextButton(onClick = { choose(c) }, enabled = c.ready && c.allowed && !c.picked, modifier = Modifier.fillMaxWidth()) {
                        Column(Modifier.fillMaxWidth()) {
                            Text(c.label + if (c.picked) " · " + stringResource(R.string.quick_current) else "")
                            Text(c.detail, style = MaterialTheme.typography.bodySmall)
                            if (!c.ready || !c.allowed) Text(if (!c.ready) unavailable else permissions, style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = { opened = false; onSettings() }) { Text(setup) } },
        dismissButton = { TextButton(onClick = { opened = false }) { Text(stringResource(R.string.close)) } },
    )
    pending?.let { choice -> AlertDialog(
        onDismissRequest = { closePending() },
        title = { Text(stringResource(R.string.quick_switch_to, choice.label)) },
        text = { Text(choice.detail + "\n\n" + stringResource(if (choice.provider == Provider.PHONE) R.string.quick_confirm_offline else R.string.quick_confirm_online)) },
        confirmButton = { TextButton(onClick = {
            // Validate again after showing the exact destination. Changes to model/account/endpoint cancel instead of guessing.
            val same = store.config.value.routeEpoch == openingEpoch && choices.any { it == choice }
            val switched = same && when (choice.provider) {
                Provider.PHONE -> store.selectQuickProvider(Provider.PHONE, choice.key, phoneReady = phone.state.value[choice.key] == ModelState.Ready, expected = expected)
                Provider.AGENT -> model.assistant.agents.store.get(choice.key)?.takeIf { it.enabled && it == expectedAgent }?.let { a -> store.answerWith(a.id, a.name, quick = true, generation = a.routeGeneration) } == true
                else -> store.selectQuickProvider(choice.provider, expected = expected)
            }
            closePending()
            if (!switched) { opened = true; failure = true; openingEpoch = store.config.value.routeEpoch }
        }) { Text(stringResource(R.string.quick_switch)) } },
        dismissButton = { TextButton(onClick = { closePending() }) { Text(stringResource(R.string.cancel)) } },
    ) }
}

private fun safeHost(url: String): String? = runCatching {
    val u = URI(url)
    u.host?.let { if (u.port > 0) "$it:${u.port}" else it }
}.getOrNull()
