package com.macedonga.visor.metaai

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.heightIn
import androidx.compose.runtime.*
import androidx.compose.material3.Text
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.macedonga.visor.core.design.Visor
import com.macedonga.visor.settings.*
import com.macedonga.visor.res.*
import com.macedonga.visor.ui.stringResource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

@Composable
internal fun TravelSheet(model: MetaAi, initialPhoto: String?, onDismiss: () -> Unit) {
    val phone = LocalAssistantPhone.current
    val config by model.config.collectAsStateWithLifecycle()
    val turns by model.turns.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    var saved by remember { mutableStateOf(phone.travelText()) }
    var draft by remember { mutableStateOf(saved) }
    var includePlan by remember { mutableStateOf(false) }
    var photoId by remember { mutableStateOf(initialPhoto) }
    val photo = turns.firstOrNull { it.interactionId == photoId && it.image.isNotBlank() }
    val thumb by rememberDiaryPhoto(photo?.image, 384)
    var question by remember { mutableStateOf("") }
    var answer by remember(config.routeEpoch) { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var job by remember { mutableStateOf<Job?>(null) }
    fun close() { job?.cancel(); onDismiss() }
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) { close() }
    var status by remember { mutableStateOf("") }
    var from by remember { mutableStateOf(phone.travelRate("from").ifBlank { "EUR" }) }
    var to by remember { mutableStateOf(phone.travelRate("to").ifBlank { "AUD" }) }
    var rate by remember { mutableStateOf(phone.travelRate("rate")) }
    var date by remember { mutableStateOf(phone.travelRate("date")) }
    var amount by remember { mutableStateOf("") }
    var savedRate by remember { mutableStateOf(listOf(from, to, rate, date)) }
    val rateSaved = savedRate == listOf(from, to, rate, date) && validTravelRate(from, to, rate, date)
    val savedMessage = stringResource(Res.string.travel_saved)
    val failedMessage = stringResource(Res.string.travel_failed)
    val modelFailed = stringResource(Res.string.travel_model_failed)
    val translate = stringResource(Res.string.travel_translate_prompt)
    val landmark = stringResource(Res.string.travel_landmark_prompt)
    VisorSheet(::close) {
        SheetTitle(stringResource(Res.string.travel_title), stringResource(Res.string.travel_privacy))
        SheetBody {
            SheetTitle(stringResource(Res.string.travel_itinerary), stringResource(Res.string.travel_itinerary_hint))
            SheetField(draft, { draft = it.take(6000); status = "" }, hint = stringResource(Res.string.travel_itinerary), singleLine = false, modifier = Modifier.heightIn(max = 200.dp))
            Row(Modifier.fillMaxWidth().padding(16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                ActionPill(stringResource(Res.string.settings_save), { status = if (phone.saveTravelText(draft)) { saved = draft; savedMessage } else failedMessage })
                ActionPill(stringResource(Res.string.travel_paste), { phone.paste()?.let { draft = it.take(6000) } }, quiet = true)
                ActionPill(stringResource(Res.string.travel_clear), { if (phone.saveTravelText("")) { saved = ""; draft = ""; includePlan = false; status = savedMessage } else status = failedMessage }, quiet = true)
            }
            if (status.isNotBlank()) Text(status, modifier = Modifier.padding(horizontal = 16.dp), color = Visor.colors.textSecondary)
            SheetTitle(stringResource(Res.string.travel_ask), if (config.localOnly) stringResource(Res.string.travel_ai_caveat) else stringResource(Res.string.travel_select_model))
            if (photo != null) {
                thumb?.let { Image(it, stringResource(Res.string.travel_photo), Modifier.fillMaxWidth().heightIn(max = 180.dp).padding(horizontal = 16.dp)) }
                if (!config.vision) Text(stringResource(Res.string.travel_vision_disabled), Modifier.padding(horizontal = 16.dp), color = Visor.colors.textSecondary)
                ActionPill(stringResource(Res.string.travel_remove_photo), { photoId = null }, Modifier.padding(16.dp), quiet = true, enabled = !busy)
            } else if (photoId != null) {
                Text(stringResource(Res.string.travel_missing_photo), Modifier.padding(horizontal = 16.dp), color = Visor.colors.textSecondary)
                ActionPill(stringResource(Res.string.travel_remove_photo), { photoId = null }, Modifier.padding(16.dp), quiet = true)
            }
            Row(Modifier.padding(16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                ActionPill(stringResource(Res.string.travel_translate), { question = translate }, quiet = true)
                ActionPill(stringResource(Res.string.travel_landmark), { question = landmark }, quiet = true)
            }
            if (saved.isNotBlank()) ActionPill(stringResource(if (includePlan) Res.string.travel_plan_included else Res.string.travel_plan_excluded), { includePlan = !includePlan }, Modifier.padding(horizontal = 16.dp), quiet = !includePlan, enabled = !busy)
            SheetField(question, { question = it.take(2000) }, hint = stringResource(Res.string.travel_ask), singleLine = false, modifier = Modifier.heightIn(max = 130.dp))
            WidePill(stringResource(Res.string.travel_local_answer), {
                val epoch = config.routeEpoch // Bind the tap, not a possibly delayed coroutine start.
                val prompt = travelPrompt(question, if (includePlan) saved else "", photo != null)
                val chosenPhoto = photo?.interactionId
                photoId = null // Explicit, one-use attachment: a second question cannot reuse it.
                busy = true
                answer = ""
                job = scope.launch {
                    try {
                        val reply = model.askTravel(prompt, chosenPhoto, epoch)
                        if (model.config.value.routeEpoch == epoch) answer = reply
                    }
                    catch (e: CancellationException) { throw e }
                    catch (_: Exception) { if (model.config.value.routeEpoch == epoch) answer = modelFailed }
                    finally { busy = false }
                }
            }, Modifier.fillMaxWidth().padding(16.dp), enabled = !busy && config.localOnly && config.hasModel && question.isNotBlank() && (photoId == null || (photo != null && config.vision)), busy = busy)
            if (answer.isNotBlank()) Text(answer, Modifier.padding(horizontal = 16.dp, vertical = 8.dp), color = Visor.colors.textPrimary, style = Visor.type.body)
            SheetTitle(stringResource(Res.string.travel_currency), stringResource(Res.string.travel_currency_hint))
            SheetField(from, { from = it.uppercase().take(3) }, hint = stringResource(Res.string.travel_from))
            SheetField(to, { to = it.uppercase().take(3) }, hint = stringResource(Res.string.travel_to))
            SheetField(rate, { rate = it.take(24) }, hint = stringResource(Res.string.travel_rate))
            SheetField(date, { date = it.take(10) }, hint = stringResource(Res.string.travel_date))
            ActionPill(stringResource(Res.string.travel_save_rate), {
                status = if (phone.saveTravelRate(from, to, rate, date)) { savedRate = listOf(from, to, rate, date); savedMessage } else failedMessage
            }, Modifier.padding(16.dp), enabled = validTravelRate(from, to, rate, date))
            SheetField(amount, { amount = it.take(24) }, hint = stringResource(Res.string.travel_amount))
            if (rateSaved) convertTravel(amount, rate)?.let { Text("$amount $from ≈ $it $to ($date)", Modifier.padding(16.dp), color = Visor.colors.textPrimary, style = Visor.type.heading) }
            if (!rateSaved) Text(stringResource(Res.string.travel_rate_not_saved), Modifier.padding(16.dp), color = Visor.colors.textSecondary)
        }
    }
}
