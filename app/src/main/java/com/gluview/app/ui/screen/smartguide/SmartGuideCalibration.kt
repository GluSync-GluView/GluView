package com.gluview.app.ui.screen.smartguide

import androidx.compose.foundation.layout.Column
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.stringResource
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.gluview.app.R
import com.gluview.app.data.accuchek.SmartGuideCalibrator
import com.gluview.app.data.datastore.AppPreferences
import com.gluview.app.data.sibionics.SibionicsStatusHolder
import com.gluview.app.ui.components.glucose.FingerstickField
import com.gluview.app.ui.components.glucose.fingerstickMgDl
import com.gluview.app.ui.components.glucose.glucoseInBothUnits
import com.gluview.app.util.GlucoseUnit
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

/** Manda a glicemia de ponta de dedo ao SmartGuide (SOCP `04`); usado pela Home e pela aba Sensor. */
@HiltViewModel
class SmartGuideCalibrationViewModel @Inject constructor(
    private val calibrator: SmartGuideCalibrator,
    preferences: AppPreferences,
    statusHolder: SibionicsStatusHolder
) : ViewModel() {

    /** O sensor aceita calibração agora (bit "calibration not allowed" desligado). */
    val calibrationAllowed = statusHolder.status
        .map { it.calibrationAllowed }
        .stateIn(viewModelScope, SharingStarted.Eagerly, true)

    /** Null até a preferência ser lida: o número digitado só vale na unidade certa. */
    val unit = preferences.glucoseUnit
        .map<String, GlucoseUnit?> { GlucoseUnit.fromString(it) }
        .stateIn(viewModelScope, SharingStarted.Eagerly, null)

    val sending = calibrator.sending

    fun calibrate(mgdl: Int) = calibrator.calibrate(mgdl)
}

/**
 * Janela "Calibrar o SmartGuide": valor do dedo na unidade da pessoa, conferência nas duas unidades (o sensor
 * não deixa corrigir depois) e o resultado real do sensor.
 */
@Composable
fun SmartGuideCalibrationDialog(
    onDismiss: () -> Unit,
    viewModel: SmartGuideCalibrationViewModel = hiltViewModel()
) = SmartGuideCalibrationSteps(onDismiss, viewModel) { body, confirm, dismiss ->
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.settings_smartguide_calibrate_title)) },
        text = body,
        confirmButton = confirm,
        dismissButton = dismiss
    )
}

/** Os passos da janela. [frame] é a janela em volta: nos testes, um campo de texto dentro de um diálogo nunca fica parado. */
@Composable
internal fun SmartGuideCalibrationSteps(
    onDismiss: () -> Unit,
    viewModel: SmartGuideCalibrationViewModel,
    frame: @Composable (body: @Composable () -> Unit, confirm: @Composable () -> Unit, dismiss: @Composable () -> Unit) -> Unit
) {
    val scope = rememberCoroutineScope()
    val allowed by viewModel.calibrationAllowed.collectAsState()
    val chosenUnit by viewModel.unit.collectAsState()
    val sending by viewModel.sending.collectAsState()
    var text by remember { mutableStateOf("") }
    /** Valor lido, esperando a pessoa confirmar. */
    var toSend by remember { mutableStateOf<Int?>(null) }
    val unit = chosenUnit ?: return
    val mgdl = fingerstickMgDl(text, unit)

    fun send(value: Int) {
        val sent = viewModel.calibrate(value) ?: return
        scope.launch { sent.join(); onDismiss() }
    }

    frame(
        {
            Column {
                val checking = toSend
                when {
                    sending -> Text(stringResource(R.string.settings_smartguide_calibrate_sending_body))
                    checking != null -> Text(stringResource(R.string.settings_smartguide_calibrate_check, glucoseInBothUnits(checking, unit)))
                    else -> {
                        Text(stringResource(R.string.settings_smartguide_calibrate_body))
                        if (!allowed) {
                            Text(
                                stringResource(R.string.settings_smartguide_calibrate_not_allowed),
                                color = MaterialTheme.colorScheme.error,
                                style = MaterialTheme.typography.bodySmall
                            )
                        }
                        FingerstickField(text, { text = it }, unit)
                    }
                }
            }
        },
        {
            val checking = toSend
            when {
                sending -> TextButton(enabled = false, onClick = {}) { Text(stringResource(R.string.settings_smartguide_calibrate_sending)) }
                checking != null -> TextButton(onClick = { send(checking) }) { Text(stringResource(R.string.settings_smartguide_calibrate_confirm)) }
                else -> TextButton(enabled = mgdl != null, onClick = { toSend = mgdl }) { Text(stringResource(R.string.setup_continue)) }
            }
        },
        {
            when {
                sending -> TextButton(onClick = onDismiss) { Text(stringResource(R.string.common_close)) }
                toSend != null -> TextButton(onClick = { toSend = null }) { Text(stringResource(R.string.settings_back)) }
                else -> TextButton(onClick = onDismiss) { Text(stringResource(R.string.setup_cancel)) }
            }
        }
    )
}
