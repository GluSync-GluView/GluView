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
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.gluview.app.R
import com.gluview.app.data.aaps.clientcontrol.AapsClientControl
import com.gluview.app.data.aaps.clientcontrol.AapsClientService
import com.gluview.app.data.aaps.clientcontrol.AapsSendCoordinator
import com.gluview.app.data.datastore.AppPreferences
import com.gluview.app.data.local.entity.EventLogEntity
import com.gluview.app.ui.components.kit.GluCallout
import com.gluview.app.ui.components.kit.GluCard
import com.gluview.app.ui.components.kit.GluSection
import com.gluview.app.ui.components.kit.Tone
import com.gluview.app.util.TimeFormat
import com.gluview.app.util.formatTime
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.util.Locale
import javax.inject.Inject

// ── Pareamento (ajuste AndroidAPS) ──────────────────────────────────────────────

@HiltViewModel
class AapsPairingViewModel @Inject constructor(
    private val service: AapsClientService,
    preferences: AppPreferences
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

    fun forget() { service.forget(); _pairing.value = null; _result.value = null }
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
}

@Composable
private fun doseText(e: EventLogEntity): String {
    val (insulin, carbs) = AapsSendCoordinator.doseOf(e) ?: (0.0 to 0)
    return if (carbs > 0) stringResource(R.string.aaps_dose_carbs, carbs)
    else stringResource(R.string.aaps_dose_insulin, String.format(Locale.getDefault(), "%.1f", insulin))
}

/**
 * Plano 25, L1.10e — as janelas do envio ao AAPS. Montado uma vez, na raiz do app: aparece depois
 * de salvar carbo ou insulina rápida no diário (de qualquer tela) quando o GluView está pareado.
 */
@Composable
fun AapsSendHost(vm: AapsSendHostViewModel = hiltViewModel()) {
    when (val s = vm.state.collectAsState().value) {
        AapsSendCoordinator.State.Idle -> Unit
        is AapsSendCoordinator.State.Ask -> AlertDialog(
            onDismissRequest = vm::dismiss,
            title = { Text(stringResource(R.string.aaps_send_ask_title)) },
            text = { Text(stringResource(R.string.aaps_send_ask_body, doseText(s.entry), formatTime(s.entry.occurredAt, TimeFormat.H24))) },
            confirmButton = { TextButton(onClick = vm::send) { Text(stringResource(R.string.aaps_send_button)) } },
            dismissButton = { TextButton(onClick = vm::dismiss) { Text(stringResource(R.string.common_cancel)) } }
        )
        is AapsSendCoordinator.State.Working -> AlertDialog(
            onDismissRequest = {},
            title = { Text(stringResource(R.string.aaps_send_working)) },
            text = { CircularProgressIndicator() },
            confirmButton = {}
        )
        is AapsSendCoordinator.State.Confirm -> AlertDialog(
            onDismissRequest = vm::dismiss,
            title = { Text(stringResource(R.string.aaps_send_confirm_title)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    // As linhas são do PRÓPRIO AAPS (no idioma dele): é o que ele vai gravar.
                    s.lines.ifEmpty { listOf(doseText(s.entry)) }.forEach { Text(it, style = MaterialTheme.typography.bodyMedium) }
                }
            },
            confirmButton = { TextButton(onClick = vm::confirm) { Text(stringResource(R.string.aaps_send_confirm_button)) } },
            dismissButton = { TextButton(onClick = vm::dismiss) { Text(stringResource(R.string.common_cancel)) } }
        )
        is AapsSendCoordinator.State.Finished -> AlertDialog(
            onDismissRequest = vm::dismiss,
            title = { Text(stringResource(when {
                s.result is AapsClientService.SendResult.Done -> R.string.aaps_send_done
                s.afterCommit && s.result !is AapsClientService.SendResult.Refused -> R.string.aaps_send_unknown_title
                else -> R.string.aaps_send_failed_title
            })) },
            text = {
                when (val r = s.result) {
                    AapsClientService.SendResult.Done -> Unit
                    is AapsClientService.SendResult.Refused -> Text(stringResource(R.string.aaps_send_refused, r.reason ?: "?"))
                    // Sem resposta DEPOIS de confirmar: o AAPS pode ter gravado. Registrar de novo
                    // duplicaria a dose — manda conferir no AAPS antes.
                    else -> Text(stringResource(if (s.afterCommit) R.string.aaps_send_commit_unknown else R.string.aaps_send_no_answer))
                }
            },
            confirmButton = { TextButton(onClick = vm::dismiss) { Text(stringResource(R.string.common_close)) } }
        )
        AapsSendCoordinator.State.ChangedAfterSent -> AlertDialog(
            onDismissRequest = vm::dismiss,
            title = { Text(stringResource(R.string.aaps_edit_warn_title)) },
            text = { Text(stringResource(R.string.aaps_edit_warn_body)) },
            confirmButton = { TextButton(onClick = vm::dismiss) { Text(stringResource(R.string.common_close)) } }
        )
    }
}
