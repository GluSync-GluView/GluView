package com.gluview.app.ui.screen.integrations

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.annotation.StringRes
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.lifecycle.viewModelScope
import com.gluview.app.R
import com.gluview.app.data.aaps.clientcontrol.AapsClientControl
import com.gluview.app.data.aaps.clientcontrol.AapsClientService
import com.gluview.app.data.aaps.clientcontrol.AapsSendCoordinator
import com.gluview.app.data.datastore.AppPreferences
import com.gluview.app.data.local.entity.EventLogEntity
import com.gluview.app.notification.NotificationHelper
import com.gluview.app.ui.components.kit.GluCallout
import com.gluview.app.ui.components.kit.GluCard
import com.gluview.app.ui.components.kit.GluSection
import com.gluview.app.ui.components.kit.SwitchRow
import com.gluview.app.ui.components.kit.Tone
import com.gluview.app.util.TimeFormat
import com.gluview.app.util.dayLabel
import com.gluview.app.util.epochDay
import com.gluview.app.util.formatTime
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.text.NumberFormat
import java.util.Locale
import javax.inject.Inject

// ── Pareamento (ajuste AndroidAPS) ──────────────────────────────────────────────

@HiltViewModel
class AapsPairingViewModel @Inject constructor(
    private val service: AapsClientService,
    private val preferences: AppPreferences,
    private val notifications: NotificationHelper
) : ViewModel() {
    val integration: StateFlow<Boolean> = preferences.aapsIntegration.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), false)
    /** Sem nuvem não há pareamento: ele passa pelo GluSync. */
    val localOnly: StateFlow<Boolean> = preferences.localOnlyMode.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), false)
    private val _pairing = MutableStateFlow(service.pairing())
    val pairing = _pairing.asStateFlow()
    private val _busy = MutableStateFlow(false)
    val busy = _busy.asStateFlow()
    private val _result = MutableStateFlow<AapsClientService.PairResult?>(null)
    val result = _result.asStateFlow()

    fun pair(pin: String) {
        if (_busy.value) return
        _busy.value = true; _result.value = null
        viewModelScope.launch {
            _result.value = service.pair(pin.trim())
            _pairing.value = service.pairing()
            _busy.value = false
        }
    }

    fun forget() {
        service.forget(); _pairing.value = null; _result.value = null
        // Sem pareamento nada vai: pareando de novo depois, perguntaria por doses já registradas no AAPS à mão.
        viewModelScope.launch { preferences.updateAapsOutbox { it.copy(pending = emptyList()) } }
    }

    val queueNotify: StateFlow<Boolean> = preferences.aapsQueueNotify.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), true)
    fun setQueueNotify(on: Boolean) {
        viewModelScope.launch { preferences.saveAapsQueueNotify(on) }
        if (!on) notifications.cancelAapsQueue()
    }
}

internal fun roleLabel(role: String?): Int = when (role) {
    "ReadOnly" -> R.string.aaps_role_readonly
    "Caregiver" -> R.string.aaps_role_caregiver
    "Admin", null -> R.string.aaps_role_admin
    else -> R.string.aaps_role_meal
}

/**
 * Plano 25, L1.10d — parear o GluView como cliente do AAPS (modo reforçado). Só aparece com a
 * integração ligada.
 */
@Composable
internal fun AapsPairingSection(vm: AapsPairingViewModel = hiltViewModel()) {
    val integration by vm.integration.collectAsState()
    val pairing by vm.pairing.collectAsState()
    val busy by vm.busy.collectAsState()
    val result by vm.result.collectAsState()
    val localOnly by vm.localOnly.collectAsState()
    val queueNotify by vm.queueNotify.collectAsState()
    if (!integration || localOnly || !AapsClientControl.available) return
    var pin by remember { mutableStateOf("") }
    GluSection(stringResource(R.string.aaps_pair_title), description = stringResource(R.string.aaps_pair_desc)) {
        GluCard {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                val p = pairing
                if (p != null) {
                    Text(stringResource(R.string.aaps_pair_status, stringResource(roleLabel(p.role)),
                        formatTime(p.pairedAt, TimeFormat.H24)), style = MaterialTheme.typography.bodyMedium)
                    if (!p.keyExchanged) Text(stringResource(R.string.aaps_pair_no_key_exchange), style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                    SwitchRow(stringResource(R.string.aaps_queue_notify), queueNotify, vm::setQueueNotify,
                        description = stringResource(R.string.aaps_queue_notify_desc))
                    OutlinedButton(onClick = vm::forget) { Text(stringResource(R.string.aaps_pair_forget)) }
                } else {
                    OutlinedTextField(
                        value = pin,
                        onValueChange = { v -> pin = v.filter(Char::isDigit).take(8) },
                        label = { Text(stringResource(R.string.aaps_pair_pin_hint)) },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
                        enabled = !busy,
                        modifier = Modifier.fillMaxWidth()
                    )
                    Button(onClick = { vm.pair(pin) }, enabled = !busy && pin.length == 8, modifier = Modifier.fillMaxWidth()) {
                        Text(stringResource(R.string.aaps_pair_button))
                    }
                    if (busy) Text(stringResource(R.string.aaps_pair_working), style = MaterialTheme.typography.bodySmall)
                }
            }
        }
        when (val r = result) {
            is AapsClientService.PairResult.Ok -> GluCallout(stringResource(R.string.aaps_pair_ok, stringResource(roleLabel(r.role))), tone = Tone.Success)
            AapsClientService.PairResult.WrongPin -> GluCallout(stringResource(R.string.aaps_pair_wrong_pin), tone = Tone.Warning)
            AapsClientService.PairResult.Ambiguous -> GluCallout(stringResource(R.string.aaps_pair_ambiguous), tone = Tone.Warning)
            AapsClientService.PairResult.NoConnection -> GluCallout(stringResource(R.string.aaps_pair_no_connection), tone = Tone.Danger)
            null -> Unit
        }
    }
}

// ── Envio ao AAPS (por cima de qualquer tela) ──────────────────────────────────

@HiltViewModel
class AapsSendHostViewModel @Inject constructor(private val coordinator: AapsSendCoordinator) : ViewModel() {
    val state = coordinator.state
    fun send() = coordinator.send()
    fun confirm() = coordinator.confirm()
    fun dismiss() = coordinator.dismiss()
    fun discard() = coordinator.discard()
    fun checked(there: Boolean) = coordinator.checked(there)
    fun onScreen(on: Boolean) = coordinator.onScreen(on)
}

@Composable
private fun doseText(e: EventLogEntity): String {
    val (insulin, carbs) = AapsSendCoordinator.doseOf(e) ?: (0.0 to 0)
    // Até duas casas: com uma só, 1,25 U apareciam como 1,3 U.
    return if (carbs > 0) stringResource(R.string.aaps_dose_carbs, carbs)
    else stringResource(R.string.aaps_dose_insulin,
        NumberFormat.getNumberInstance(Locale.getDefault()).apply { maximumFractionDigits = 2 }.format(insulin))
}

/** Dose e hora; de outro dia, também a data: a pergunta pode vir bem depois do registro. */
@Composable
private fun EntryText(e: EventLogEntity, @StringRes body: Int) {
    val now = System.currentTimeMillis()
    Text(stringResource(body, doseText(e), formatTime(e.occurredAt, TimeFormat.H24)), style = MaterialTheme.typography.bodyMedium)
    if (epochDay(e.occurredAt) != epochDay(now)) {
        Text(stringResource(R.string.aaps_send_day, LocalContext.current.dayLabel(e.occurredAt, now)), style = MaterialTheme.typography.bodyMedium)
    }
}

/**
 * Plano 25, L1.10e — as janelas do envio ao AAPS. Montado uma vez, na raiz do app: aparece depois
 * de salvar carbo ou insulina rápida no diário (de qualquer tela) quando o GluView está pareado.
 */
@Composable
fun AapsSendHost(vm: AapsSendHostViewModel = hiltViewModel()) {
    LifecycleStartEffect(vm) {
        vm.onScreen(true)
        onStopOrDispose { vm.onScreen(false) }
    }
    AapsSendDialog(vm.state.collectAsState().value, vm::send, vm::discard, vm::confirm, vm::checked, vm::dismiss)
}

/** Sem ViewModel: a janela de cada passo. */
@Composable
internal fun AapsSendDialog(
    state: AapsSendCoordinator.State,
    onSend: () -> Unit,
    onDiscard: () -> Unit,
    onConfirm: () -> Unit,
    onChecked: (Boolean) -> Unit,
    onDismiss: () -> Unit
) {
    when (val s = state) {
        AapsSendCoordinator.State.Idle -> Unit
        is AapsSendCoordinator.State.Ask -> AlertDialog(
            onDismissRequest = onDismiss,
            title = { Text(stringResource(R.string.aaps_send_ask_title)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    EntryText(s.entry, R.string.aaps_send_ask_body)
                    if (s.more > 0) Text(pluralStringResource(R.plurals.aaps_send_more, s.more, s.more), style = MaterialTheme.typography.bodySmall)
                }
            },
            confirmButton = { TextButton(onClick = onSend) { Text(stringResource(R.string.aaps_send_button)) } },
            dismissButton = {
                TextButton(onClick = onDiscard) { Text(stringResource(R.string.aaps_send_skip)) }
                TextButton(onClick = onDismiss) { Text(stringResource(R.string.aaps_send_later)) }
            }
        )
        is AapsSendCoordinator.State.Check -> AlertDialog(
            onDismissRequest = onDismiss,
            title = { Text(stringResource(R.string.aaps_send_check_title)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) { EntryText(s.entry, R.string.aaps_send_check_body) }
            },
            confirmButton = { TextButton(onClick = { onChecked(true) }) { Text(stringResource(R.string.aaps_send_check_yes)) } },
            dismissButton = {
                TextButton(onClick = { onChecked(false) }) { Text(stringResource(R.string.aaps_send_check_no)) }
                TextButton(onClick = onDismiss) { Text(stringResource(R.string.aaps_send_later)) }
            }
        )
        is AapsSendCoordinator.State.Working -> AlertDialog(
            onDismissRequest = {},
            title = { Text(stringResource(R.string.aaps_send_working)) },
            text = { CircularProgressIndicator() },
            confirmButton = {}
        )
        is AapsSendCoordinator.State.Confirm -> AlertDialog(
            onDismissRequest = onDismiss,
            title = { Text(stringResource(R.string.aaps_send_confirm_title)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    // As linhas são do PRÓPRIO AAPS (no idioma dele): é o que ele vai gravar.
                    s.lines.ifEmpty { listOf(doseText(s.entry)) }.forEach { Text(it, style = MaterialTheme.typography.bodyMedium) }
                }
            },
            confirmButton = { TextButton(onClick = onConfirm) { Text(stringResource(R.string.aaps_send_confirm_button)) } },
            dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.common_cancel)) } }
        )
        is AapsSendCoordinator.State.Finished -> AlertDialog(
            onDismissRequest = onDismiss,
            title = { Text(stringResource(when {
                s.result is AapsClientService.SendResult.Done -> R.string.aaps_send_done
                s.maybeThere -> R.string.aaps_send_unknown_title
                else -> R.string.aaps_send_failed_title
            })) },
            text = {
                when (val r = s.result) {
                    AapsClientService.SendResult.Done -> Unit
                    is AapsClientService.SendResult.Refused -> Text(stringResource(R.string.aaps_send_refused, r.reason ?: "?"))
                    // Sem resposta DEPOIS de confirmar: o AAPS pode ter gravado. Registrar de novo
                    // duplicaria a dose — manda conferir no AAPS antes.
                    else -> Text(stringResource(if (s.maybeThere) R.string.aaps_send_commit_unknown else R.string.aaps_send_no_answer))
                }
            },
            confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.common_close)) } }
        )
        AapsSendCoordinator.State.ChangedAfterSent -> AlertDialog(
            onDismissRequest = onDismiss,
            title = { Text(stringResource(R.string.aaps_edit_warn_title)) },
            text = { Text(stringResource(R.string.aaps_edit_warn_body)) },
            confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.common_close)) } }
        )
    }
}
