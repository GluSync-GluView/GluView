package com.gluview.app.ui.screen.libre2

import androidx.lifecycle.compose.LifecycleResumeEffect
import android.provider.Settings
import android.nfc.NfcAdapter
import android.content.Intent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Nfc
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import com.gluview.app.R
import com.gluview.app.data.libre2.Libre2EuCaliPara
import com.gluview.app.data.libre2.Libre2EuCalibrationEntry
import com.gluview.app.data.libre2.Libre2EuScanOutcome
import com.gluview.app.data.source.DataSourceType
import com.gluview.app.ui.components.KeepOrientation
import com.gluview.app.ui.components.kit.ConfirmDialog
import com.gluview.app.ui.components.kit.Fact
import com.gluview.app.ui.components.kit.FactList
import com.gluview.app.ui.components.kit.GluCallout
import com.gluview.app.ui.components.kit.GluCard
import com.gluview.app.ui.components.kit.GluSection
import com.gluview.app.ui.components.kit.Page
import com.gluview.app.ui.components.kit.SwitchRow
import com.gluview.app.ui.components.kit.Tone
import com.gluview.app.ui.screen.sensorscan.ForgetButton
import com.gluview.app.ui.screen.sensorsetup.BluetoothPermissionCallout
import com.gluview.app.ui.screen.sensorsetup.rememberBluetoothPermission
import com.gluview.app.ui.theme.Spacing
import com.gluview.app.util.GlucoseUnit
import com.gluview.app.util.formatDateTime
import com.gluview.app.util.formatGlucoseWithUnit
import java.util.Locale

/** Estado do NFC do aparelho — a ativação do Libre 2 depende dele. */
internal enum class NfcAvailability { ON, OFF, MISSING }

@Composable
fun Libre2ActivationScreen(
    onBack: () -> Unit,
    viewModel: Libre2ActivationViewModel = hiltViewModel()
) {
    val state by viewModel.uiState.collectAsState()
    val context = LocalContext.current
    var confirmForget by remember { mutableStateOf(false) }
    // NFC desligado: antes a tela ficava "Encoste o sensor" sem nada acontecer. Reavalia ao voltar
    // dos ajustes do sistema.
    fun readNfc(): NfcAvailability {
        val adapter = NfcAdapter.getDefaultAdapter(context)
        return when {
            adapter == null    -> NfcAvailability.MISSING
            !adapter.isEnabled -> NfcAvailability.OFF
            else               -> NfcAvailability.ON
        }
    }
    var nfc by remember { mutableStateOf(readNfc()) }
    LifecycleResumeEffect(Unit) { nfc = readNfc(); onPauseOrDispose {} }

    val usable = DataSourceType.LIBRE2_PLUS.isUsableOnThisDevice
    // Sem a permissão de Bluetooth o sensor seria ativado e nenhuma leitura chegaria: ela vem antes do NFC.
    val bluetooth = rememberBluetoothPermission(askOnOpen = usable && nfc != NfcAvailability.MISSING, onAllowed = viewModel::onBluetoothAllowed)

    // Ao entrar nesta tela o objetivo já é ler o Libre: arma o reader-mode imediatamente para
    // que o primeiro toque no sensor não dependa de um segundo botão intermediário.
    LaunchedEffect(bluetooth.allowed) { if (bluetooth.allowed) viewModel.autoStartNfcIfNeeded() }
    DisposableEffect(Unit) {
        onDispose { viewModel.stopNfc() }
    }
    KeepOrientation(active = state.waitingForTag || state.activating)

    // Esquecer para o serviço e apaga a sessão do sensor: confirmação (L26).
    if (confirmForget) {
        ConfirmDialog(
            title = stringResource(R.string.sensor_forget_title),
            message = stringResource(R.string.sensor_forget_body),
            confirmLabel = stringResource(R.string.libre2_forget_sensor),
            onConfirm = { confirmForget = false; viewModel.forget() },
            onDismiss = { confirmForget = false }
        )
    }

    Libre2ActivationContent(
        state = state,
        usable = usable,
        nfc = nfc,
        bluetoothAllowed = bluetooth.allowed,
        onAllowBluetooth = bluetooth.ask,
        onOpenNfcSettings = { runCatching { context.startActivity(Intent(Settings.ACTION_NFC_SETTINGS)) } },
        onBack = onBack,
        onStartNfc = viewModel::startNfc,
        onStopNfc = viewModel::stopNfc,
        onForget = { confirmForget = true },
        onEuCalibrationActive = viewModel::setEuCalibrationActive,
        onEuCalibrationSlope = viewModel::setEuCalibrationSlope,
        onEuCalibrationExclude = viewModel::setEuCalibrationExcluded
    )
}

/**
 * FreeStyle Libre 2 Plus (redesign visual, Fase 8): um card de estado com 4 aparências —
 * aguardando (ícone NFC, barra de progresso, Cancelar em largura toda), lendo, ativado (com o
 * que acontece agora; antes só aparecia "Sensor: serial") e falha (fica na tela, sem nome de
 * classe da exceção; antes um snackbar que sumia); aviso fixo quando o sensor não habilita o
 * streaming (antes snackbar, com o texto já existente sem uso); atalho para a calibração geral, que é a
 * que vale para este sensor (o card que havia aqui salvava um fator que nenhuma leitura usava); esquecer no estilo de perigo e com confirmação; título pelo nome do sensor.
 */
@Composable
internal fun Libre2ActivationContent(
    state: Libre2ActivationUiState,
    usable: Boolean,
    onBack: () -> Unit,
    onStartNfc: () -> Unit,
    onStopNfc: () -> Unit,
    onForget: () -> Unit,
    nfc: NfcAvailability = NfcAvailability.ON,
    onOpenNfcSettings: () -> Unit = {},
    bluetoothAllowed: Boolean = true,
    onAllowBluetooth: () -> Unit = {},
    onEuCalibrationActive: (Boolean) -> Unit = {},
    onEuCalibrationSlope: (Boolean) -> Unit = {},
    onEuCalibrationExclude: (String, Boolean) -> Unit = { _, _ -> }
) {
    Page(title = stringResource(DataSourceType.LIBRE2_PLUS.labelRes), onBack = onBack) {
        GluSection(stringResource(R.string.libre2_activate_sensor), description = stringResource(R.string.libre2_activate_desc)) {
            GluCard {
                when {
                    // Aparelho 32 bits (NativeSensorSupport): sem a biblioteca da Abbott.
                    !usable -> GluCallout(stringResource(R.string.libre2_unavailable_on_device), tone = Tone.Danger)
                    nfc == NfcAvailability.MISSING -> GluCallout(stringResource(R.string.libre2_nfc_missing), tone = Tone.Danger)
                    !bluetoothAllowed && !state.activating -> BluetoothPermissionCallout(stringResource(R.string.libre_bluetooth_permission_body), onAllowBluetooth)
                    nfc == NfcAvailability.OFF && !state.activating -> GluCallout(
                        stringResource(R.string.libre2_nfc_off_body), tone = Tone.Warning, announce = true,
                        title = stringResource(R.string.libre2_nfc_off_title),
                        actionLabel = stringResource(R.string.libre2_nfc_open_settings), onAction = onOpenNfcSettings)
                    state.activating -> {
                        NfcStatus(stringResource(R.string.libre2_reading_sensor), stringResource(R.string.libre2_keep_close))
                        LinearProgressIndicator(Modifier.fillMaxWidth())
                    }
                    state.waitingForTag -> {
                        NfcStatus(stringResource(R.string.libre2_tap_sensor_now), stringResource(R.string.libre2_where_to_tap))
                        LinearProgressIndicator(Modifier.fillMaxWidth())
                        OutlinedButton(onClick = onStopNfc, modifier = Modifier.fillMaxWidth()) {
                            Text(stringResource(R.string.settings_cancel))
                        }
                    }
                    else -> {
                        state.readFailure?.let { detail ->
                            GluCallout(stringResource(R.string.libre2_read_failed_body), tone = Tone.Danger, announce = true,
                                title = stringResource(R.string.libre2_read_failed_title))
                            if (detail.isNotBlank()) {
                                Text(stringResource(R.string.common_load_error_detail, detail), style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                        // Libre 2 europeu: o resultado do encostar, com as mensagens do Juggluco.
                        if (state.readFailure == null) state.euScan?.let { EuScanResult(it) }
                        if (state.activated) {
                            GluCallout(stringResource(R.string.libre2_activated_body), tone = Tone.Success, announce = true,
                                title = stringResource(R.string.libre2_activated_title))
                        }
                        Button(onClick = onStartNfc, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                            Icon(Icons.Default.Nfc, null, modifier = Modifier.size(18.dp))
                            Text(stringResource(when {
                                    state.readFailure != null -> R.string.setup_try_again
                                    state.euScan?.kind == Libre2EuScanOutcome.Kind.NEW_SENSOR -> R.string.libre2_activate_this_sensor
                                    state.euScan?.kind in EU_TAP_AGAIN -> R.string.libre2_tap_again
                                    else -> R.string.libre2_tap_sensor_nfc
                                }),
                                modifier = Modifier.padding(start = Spacing.xs))
                        }
                    }
                }
                if (!state.streamingSupported) {
                    GluCallout(stringResource(R.string.libre2_streaming_not_enabled), tone = Tone.Warning)
                }
                val serial = state.serial.ifBlank { state.savedSerial }
                if (serial.isNotBlank()) FactList(listOf(Fact(stringResource(R.string.sensorscan_serial_number), serial)))
            }
        }

        if (state.savedSerial.isNotBlank() && state.isEuSensor) {
            // Libre 2 europeu: a calibração do Juggluco no lugar da geral.
            EuCalibrationCard(state.euCalibration, onEuCalibrationActive, onEuCalibrationSlope, onEuCalibrationExclude)
            ForgetButton(stringResource(R.string.libre2_forget_sensor), onForget)
        }
        if (state.savedSerial.isNotBlank() && !state.isEuSensor) {
            ForgetButton(stringResource(R.string.libre2_forget_sensor), onForget)
        }
    }
}

/** Libre 2 europeu: respostas em que o Juggluco pede para encostar de novo. */
private val EU_TAP_AGAIN = setOf(
    Libre2EuScanOutcome.Kind.ACTIVATED, Libre2EuScanOutcome.Kind.ACTIVATION_FAILED,
    Libre2EuScanOutcome.Kind.INITIALIZED, Libre2EuScanOutcome.Kind.PROCESSING_ERROR
)

/** O resultado do encostar num Libre 2 europeu, com as mensagens do `ScanNfcV` do Juggluco. */
@Composable
private fun EuScanResult(scan: Libre2EuScanUi) {
    val tone: Tone
    val title: String
    val body: String
    when (scan.kind) {
        Libre2EuScanOutcome.Kind.GLUCOSE -> {
            tone = Tone.Success
            title = stringResource(R.string.libre2_scan_glucose_title)
            body = if (scan.uncalibratedText.isBlank()) scan.glucoseText
                else scan.glucoseText + "\n" + stringResource(R.string.libre2_eu_cal_uncalibrated, scan.uncalibratedText)
        }
        Libre2EuScanOutcome.Kind.NEW_SENSOR -> {
            tone = Tone.Warning
            title = stringResource(R.string.libre2_scan_new_title)
            body = stringResource(R.string.libre2_scan_new_body)
        }
        Libre2EuScanOutcome.Kind.ACTIVATED -> {
            tone = Tone.Success
            title = stringResource(R.string.libre2_activated_title)
            body = stringResource(R.string.libre2_scan_activated_body)
        }
        Libre2EuScanOutcome.Kind.ACTIVATION_FAILED -> {
            tone = Tone.Danger
            title = stringResource(R.string.libre2_scan_activation_failed_title)
            body = stringResource(R.string.libre2_read_failed_body)
        }
        Libre2EuScanOutcome.Kind.WARMUP -> {
            tone = Tone.Info
            title = stringResource(R.string.libre2_scan_warmup_title)
            body = pluralStringResource(R.plurals.libre2_scan_warmup_body, scan.warmupMinutes, scan.warmupMinutes)
        }
        Libre2EuScanOutcome.Kind.INITIALIZED -> {
            tone = Tone.Success
            title = stringResource(R.string.libre2_scan_initialized_title)
            body = stringResource(R.string.libre2_scan_initialized_body)
        }
        Libre2EuScanOutcome.Kind.ENDED -> {
            tone = Tone.Warning
            title = stringResource(R.string.libre2_scan_ended_title)
            body = stringResource(R.string.libre2_scan_ended_body)
        }
        Libre2EuScanOutcome.Kind.SENSOR_ERROR -> {
            tone = Tone.Warning
            title = stringResource(R.string.libre2_scan_sensor_error_title)
            body = stringResource(R.string.libre2_scan_sensor_error_body)
        }
        Libre2EuScanOutcome.Kind.REPLACE_SENSOR -> {
            tone = Tone.Danger
            title = stringResource(R.string.libre2_scan_replace_title, scan.replaceCode)
            body = stringResource(R.string.libre2_scan_replace_body)
        }
        Libre2EuScanOutcome.Kind.PROCESSING_ERROR -> {
            tone = Tone.Danger
            title = stringResource(R.string.libre2_scan_processing_error_title)
            body = stringResource(R.string.libre2_read_failed_body)
        }
    }
    GluCallout(body, tone = tone, announce = true, title = title)
    when {
        scan.streamingEnabled -> GluCallout(stringResource(R.string.libre2_scan_streaming_on), tone = Tone.Info)
        scan.streamingFailed -> GluCallout(stringResource(R.string.libre2_scan_streaming_failed), tone = Tone.Warning)
        scan.noStreaming -> GluCallout(stringResource(R.string.libre2_streaming_not_enabled), tone = Tone.Warning)
    }
    if (scan.notFollowed) GluCallout(stringResource(R.string.libre2_scan_not_followed), tone = Tone.Info)
}

/** No máximo estas pontas de dedo na tela (as mais novas). */
private const val EU_CAL_MAX_SHOWN = 20

/**
 * Libre 2 europeu: a calibração opcional do Juggluco. As pontas de dedo vêm do Diário; cada uma mostra a
 * calibração que gerou (a e b) ou por que não gerou, e pode sair da calibração ("Exclude" do Juggluco).
 */
@Composable
private fun EuCalibrationCard(
    cal: Libre2EuCalibrationUi,
    onActive: (Boolean) -> Unit,
    onSlope: (Boolean) -> Unit,
    onExclude: (String, Boolean) -> Unit
) {
    GluSection(stringResource(R.string.libre2_eu_cal_title), description = stringResource(R.string.libre2_eu_cal_desc)) {
        GluCard {
            SwitchRow(stringResource(R.string.libre2_eu_cal_active), cal.active, onActive,
                description = stringResource(R.string.libre2_eu_cal_active_desc))
            SwitchRow(stringResource(R.string.libre2_eu_cal_slope), cal.slope, onSlope,
                description = stringResource(R.string.libre2_eu_cal_slope_desc))
        }
        if (cal.entries.isEmpty()) GluCallout(stringResource(R.string.libre2_eu_cal_empty), tone = Tone.Info)
        cal.entries.take(EU_CAL_MAX_SHOWN).forEach { EuCalibrationEntryCard(it, cal, onExclude) }
    }
}

/** Uma ponta de dedo do Diário na calibração do Juggluco. */
@Composable
private fun EuCalibrationEntryCard(
    entry: Libre2EuCalibrationEntry,
    cal: Libre2EuCalibrationUi,
    onExclude: (String, Boolean) -> Unit
) {
    val stick = entry.fingerstick
    val excluded = entry.status == Libre2EuCalibrationEntry.Status.EXCLUDED
    GluCard {
        Text(formatDateTime(stick.timeSec * 1000L, cal.timeFormat), style = MaterialTheme.typography.titleSmall)
        FactList(buildList {
            add(Fact(stringResource(R.string.libre2_eu_cal_fingerstick), formatGlucoseWithUnit(stick.mgdl, cal.unit)))
            entry.sensorMgdl?.let { add(Fact(stringResource(R.string.libre2_eu_cal_sensor), formatGlucoseWithUnit(it, cal.unit))) }
            entry.calibration?.let { add(Fact(stringResource(R.string.libre2_eu_cal_line), euCalibrationLine(it, cal.unit))) }
        })
        if (entry.calibration == null) {
            Text(stringResource(euCalibrationStatusText(entry.status)), style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        OutlinedButton(onClick = { onExclude(stick.id, !excluded) }, modifier = Modifier.fillMaxWidth()) {
            Text(stringResource(if (excluded) R.string.libre2_eu_cal_include else R.string.libre2_eu_cal_exclude))
        }
    }
}

/** "a = 1,02 · b = −3 mg/dL", com b na unidade do usuário (como o Juggluco mostra a lista). */
@Composable
private fun euCalibrationLine(c: Libre2EuCaliPara, unit: GlucoseUnit): String {
    val locale = Locale.getDefault()
    val b = if (unit == GlucoseUnit.MMOL_L) String.format(locale, "%+.1f", c.b / 18.0182)
        else String.format(locale, "%+.0f", c.b)
    return stringResource(R.string.libre2_eu_cal_line_value, String.format(locale, "%.2f", c.a), b + "\u00A0" + unit.label)
}

/** Por que a ponta de dedo não gerou calibração. */
private fun euCalibrationStatusText(status: Libre2EuCalibrationEntry.Status): Int = when (status) {
    Libre2EuCalibrationEntry.Status.USED -> R.string.libre2_eu_cal_status_used
    Libre2EuCalibrationEntry.Status.EXCLUDED -> R.string.libre2_eu_cal_status_excluded
    Libre2EuCalibrationEntry.Status.BEFORE_SENSOR -> R.string.libre2_eu_cal_status_before_sensor
    Libre2EuCalibrationEntry.Status.NO_SENSOR -> R.string.libre2_eu_cal_status_no_sensor
    Libre2EuCalibrationEntry.Status.UNSTEADY -> R.string.libre2_eu_cal_status_unsteady
    Libre2EuCalibrationEntry.Status.OUT_OF_RANGE -> R.string.libre2_eu_cal_status_out_of_range
}

@Composable
private fun NfcStatus(title: String, body: String) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Spacing.sm)) {
        Box(Modifier.size(48.dp).clip(CircleShape).background(MaterialTheme.colorScheme.primaryContainer), contentAlignment = Alignment.Center) {
            Icon(Icons.Default.Nfc, contentDescription = null, tint = MaterialTheme.colorScheme.onPrimaryContainer)
        }
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleSmall)
            Text(body, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}
