package com.macedonga.visor.home

import android.speech.SpeechRecognizer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import com.macedonga.visor.R
import com.macedonga.visor.metaai.HeldEars
import com.macedonga.visor.metaai.LocalAssistantPhone
import com.macedonga.visor.metaai.PhoneEars
import kotlinx.coroutines.delay

/** Foreground, bounded listening. Even a recognized write command only fills the review step on this phone. */
@Composable
internal fun HomeVoiceButton(onCommand: (HomeVoice?) -> Unit) {
    val context = LocalContext.current.applicationContext
    if (!remember(context) { SpeechRecognizer.isOnDeviceRecognitionAvailable(context) }) return
    val current by rememberUpdatedState(onCommand)
    val mic = LocalAssistantPhone.current.settingsMic()
    var listening by remember { mutableStateOf(false) }
    var finishedSpeaking by remember { mutableStateOf(false) }
    val ears = remember(context) { PhoneEars(context, object : HeldEars.Listener {
        override fun ready() = Unit
        override fun heard(text: String) = Unit
        override fun level(value: Float) = Unit
        override fun done(text: String?) {
            if (!listening) return
            listening = false; finishedSpeaking = false
            current(homeVoice(text))
        }
    }, localOnly = { true }) }
    DisposableEffect(ears) { onDispose { listening = false; ears.cancel() } }
    LaunchedEffect(listening) {
        if (listening) { delay(6000); if (!finishedSpeaking) { finishedSpeaking = true; ears.stop() } }
    }
    TextButton(enabled = !finishedSpeaking, onClick = {
        if (!mic.allowed) { mic.ask(); return@TextButton }
        if (listening) { finishedSpeaking = true; ears.stop() }
        else {
            listening = true
            try { ears.start("en-US") }
            catch (_: RuntimeException) { listening = false; finishedSpeaking = false; ears.cancel(); current(null) }
        }
    }) { Text(stringResource(if (listening) R.string.ha_voice_finish else R.string.ha_voice_start)) }
    if (listening) Text(stringResource(R.string.ha_voice_help))
}
