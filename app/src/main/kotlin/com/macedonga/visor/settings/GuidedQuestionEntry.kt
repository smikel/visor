package com.macedonga.visor.settings

import android.app.ActivityManager
import android.os.StatFs
import android.os.SystemClock
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import com.macedonga.visor.R
import com.macedonga.visor.core.assistant.AssistantConfig
import com.macedonga.visor.core.assistant.OnPhone
import com.macedonga.visor.core.assistant.PhoneModel
import com.macedonga.visor.core.assistant.service
import com.macedonga.visor.gallery.PhoneLibrary
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun GuidedQuestionEntry(
    phone: OnPhone, ready: PhoneModel?, library: () -> PhoneLibrary, config: AssistantConfig,
    online: Boolean, allowed: Boolean, askOnline: suspend (AssistantConfig, String) -> String,
) {
    var kind by remember { mutableStateOf(QuestionKind.QUICK) }
    var onlineSession by remember { mutableStateOf<AssistantConfig?>(null) }
    val canSend = config.supportsOneShotOnline && online && allowed
    val advice = recommendQuestion(kind, ready != null, ready?.sees == true, canSend)
    // A rapid A→B→A may be delivered in one recomposition. Do not retain a private
    // dialog or its in-flight result merely because the final model ID matches A again.
    key(config.routeEpoch) { PrivateQuestionEntry(phone, ready, library) }
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(stringResource(R.string.route_title), style = MaterialTheme.typography.titleMedium)
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(5.dp)) {
            listOf(QuestionKind.QUICK to R.string.route_quick, QuestionKind.PHOTO to R.string.route_photo, QuestionKind.REASONING to R.string.route_reasoning).forEach { (k, label) ->
                FilterChip(selected = kind == k, onClick = { kind = k }, label = { Text(stringResource(label)) })
            }
        }
        Text(stringResource(when (advice) {
            RouteAdvice.LOCAL -> R.string.route_local
            RouteAdvice.ONLINE_OFFER -> R.string.route_remote_offer
            RouteAdvice.LOCAL_REQUIRED -> R.string.route_needs_vision
            RouteAdvice.UNAVAILABLE -> R.string.route_unavailable
        }))
        if (ready != null && kind == QuestionKind.REASONING && !canSend)
            Text(stringResource(R.string.route_local_limit))
        if (kind != QuestionKind.PHOTO && canSend) {
            TextButton(onClick = { onlineSession = config }) { Text(stringResource(R.string.route_new_online)) }
        } else if (kind != QuestionKind.PHOTO && !canSend) {
            Text(stringResource(R.string.route_setup_remote))
        }
        DeviceCapacity(ready)
    }
    onlineSession?.let { frozen ->
        OnlineQuestionDialog(frozen, canSend && frozen == config, askOnline) { onlineSession = null }
    }
}

@Composable
private fun DeviceCapacity(ready: PhoneModel?) {
    val context = LocalContext.current.applicationContext
    var memory by remember { mutableStateOf<ActivityManager.MemoryInfo?>(null) }
    var disk by remember { mutableStateOf<Long?>(null) }
    var refresh by remember { mutableIntStateOf(0) }
    LaunchedEffect(refresh) {
        val readings = withContext(Dispatchers.IO) {
            val info = ActivityManager.MemoryInfo()
            context.getSystemService(ActivityManager::class.java).getMemoryInfo(info)
            val storage = runCatching { context.getExternalFilesDir("models")?.let { StatFs(it.path).availableBytes } }.getOrNull()
            info to storage
        }
        memory = readings.first
        disk = readings.second
    }
    Text(stringResource(R.string.route_capacity), style = MaterialTheme.typography.titleSmall)
    fun gb(bytes: Long) = "%.1f".format(bytes / 1e9)
    memory?.let { Text(stringResource(R.string.route_ram, gb(it.totalMem), gb(it.availMem))) }
    disk?.let { Text(stringResource(R.string.route_storage, gb(it))) }
    ready?.let { Text(stringResource(R.string.route_installed, it.title, gb(it.bytes))) }
    if (memory?.lowMemory == true) Text(stringResource(R.string.route_low_memory))
    TextButton(onClick = { refresh++ }) { Text(stringResource(R.string.route_refresh)) }
}

/** A fresh, separate text field. Can't import, copy or receive a local question programmatically. */
@Composable
private fun OnlineQuestionDialog(
    frozen: AssistantConfig, permitted: Boolean, askOnline: suspend (AssistantConfig, String) -> String, close: () -> Unit,
) {
    var text by remember { mutableStateOf("") }
    var answer by remember { mutableStateOf("") }
    var failed by remember { mutableStateOf(false) }
    var job by remember { mutableStateOf<Job?>(null) }
    var latency by remember { mutableStateOf<Long?>(null) }
    val scope = rememberCoroutineScope()
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) { job?.cancel(); close() }
    LaunchedEffect(permitted) { if (!permitted) job?.cancel() }
    AlertDialog(
        title = { Text(stringResource(R.string.route_new_online)) },
        onDismissRequest = close,
        properties = DialogProperties(securePolicy = SecureFlagPolicy.SecureOn),
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(stringResource(R.string.route_recipient, frozen.service.name, frozen.answerModel.ifBlank { stringResource(R.string.route_default_model) }))
                Text(stringResource(R.string.route_remote_privacy))
                if (!permitted) Text(stringResource(R.string.route_changed))
                OutlinedTextField(text, { if(it.length <= 6_000) { text = it; answer = ""; failed = false; latency = null } },
                    label = { Text(stringResource(R.string.local_question)) }, enabled = permitted && job == null, maxLines = 6)
                if (job != null) Text(stringResource(R.string.route_thinking))
                if (failed) Text(stringResource(R.string.route_failed))
                if (answer.isNotBlank()) Text(answer)
                latency?.let { Text(stringResource(R.string.local_measured_time, "%.2f".format(it/1000.0), answer.length)) }
            }
        },
        confirmButton = {
            if (job == null) TextButton(enabled = permitted && text.isNotBlank(), onClick = {
                if (job != null) return@TextButton
                val q = text
                failed = false; answer = ""; latency = null
                job = scope.launch {
                    val started = SystemClock.elapsedRealtime()
                    try {
                        answer = askOnline(frozen, q)
                        latency = SystemClock.elapsedRealtime() - started
                    } catch (e: CancellationException) { throw e }
                    catch (_: Exception) { failed = true }
                    finally { job = null }
                }
            }) { Text(stringResource(R.string.route_send)) }
            else TextButton(onClick = { job?.cancel() }) { Text(stringResource(R.string.cancel)) }
        },
        dismissButton = { TextButton(onClick = close) { Text(stringResource(R.string.close)) } },
    )
}
