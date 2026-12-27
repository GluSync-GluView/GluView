package com.gluview.app.ui.screen.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CloudQueue
import androidx.compose.material.icons.outlined.NotificationsActive
import androidx.compose.material.icons.outlined.Sensors
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.LifecycleResumeEffect
import com.gluview.app.data.notificationsource.NotificationAccess
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.hilt.navigation.compose.hiltViewModel
import com.gluview.app.R
import com.gluview.app.data.sibionics.EcoGlucoseState
import com.gluview.app.data.sibionics.EcoStatus
import com.gluview.app.data.sibionics.GlucoseDisplayMode
import com.gluview.app.data.source.DataSourceType
import com.gluview.app.data.source.SensorVariantCatalog
import com.gluview.app.ui.components.kit.Fact
import com.gluview.app.ui.components.kit.FactList
import com.gluview.app.ui.components.kit.GluCallout
import com.gluview.app.ui.components.kit.GluCard
import com.gluview.app.ui.components.kit.GluSection
import com.gluview.app.ui.components.kit.Page
import com.gluview.app.ui.components.kit.RowGroup
import com.gluview.app.ui.components.kit.SliderRow
import com.gluview.app.ui.components.kit.StatusBadge
import com.gluview.app.ui.components.kit.SwitchRow
import com.gluview.app.ui.components.kit.Tone
import com.gluview.app.ui.components.label
import com.gluview.app.ui.screen.sensorsetup.BluetoothPermissionCallout
import com.gluview.app.ui.screen.sensorsetup.rememberBluetoothPermission
import com.gluview.app.ui.theme.Spacing
import com.gluview.app.util.TimeFormat
import com.gluview.app.util.formatDateTime

/** Estado do Sensor (para o harness desenhar sem ViewModel). */
internal data class SensorUi(
    val dataSource: String,
    val warnEnabled: Boolean,
    val agingDays: Int,
    val noSignalMin: Int,
    /** Variante escolhida/detectada (modelo + região); "" = padrão da fonte. */
    val sensorVariantId: String = "",
    /** Serial do Accu-Chek SmartGuide configurado ("" = nenhum). */
    val smartGuideSerial: String = "",
    /** Serial do Smart 2.0 configurado ("" = nenhum). */
    val medLevSerial: String = "",
    val sibionicsGs3AccountId: String = "",
    /** Serial do sensor em uso, qualquer fonte ("" = sem serial ainda → o card mostra a região). */
    val currentSerial: String = "",
    /** Plano 27, A4: nome do app oficial lido pela notificação ("" = nenhum). */
    val appBridgeLabel: String = "",
    /** Fonte pela notificação sem o "Acesso a notificações" liberado: nada chega. */
    val appBridgeAccessMissing: Boolean = false,
    /** Fonte por Bluetooth sem a permissão: nada chega. */
    val bluetoothMissing: Boolean = false,
    /** Sensores usados neste aparelho (3 meses), o atual primeiro; veio dos ajustes avançados na 1.8.9. */
    val sensorHistory: List<com.gluview.app.data.local.entity.SensorHistoryEntity> = emptyList(),
    /** Avisar antes do prazo do fabricante. */
    val endReminder: Boolean = true,
    /** GS1 Eco: andamento da leitura experimental. */
    val eco: EcoStatus = EcoStatus(),
    val timeFormat: TimeFormat = TimeFormat.H24,
    /** Broadcast do xDrip+: de qual app a glicemia vem. */
    val xdripOrigin: XdripOriginUi = XdripOriginUi()
)

internal data class SensorActions(
    val onWarnEnabled: (Boolean) -> Unit,
    val onAgingDays: (Int) -> Unit,
    val onNoSignalMin: (Int) -> Unit,
    /** Abre o assistente — o único lugar onde se escolhe o sensor (plano 15). */
    val onSensorSetup: () -> Unit,
    val onSensorScanner: () -> Unit,
    val onLibre2Activation: () -> Unit,
    val onEndReminder: (Boolean) -> Unit = {},
    /** Volta a ler só do GluSync (pede confirmação antes). */
    val onStopSensor: () -> Unit = {},
    /** SmartGuide: desfaz o pareamento e abre o assistente para parear de novo com o PIN. */
    val onSmartGuideRepair: () -> Unit = {},
    /** SmartGuide: esquece o sensor configurado (serial, PIN, pareamento). */
    val onSmartGuideForget: () -> Unit = {},
    val onDexcomForget: () -> Unit = {},
    /** SmartGuide: manda a glicemia de ponta de dedo ao sensor. */
    val onSmartGuideCalibrate: () -> Unit = {},
    /** Smart 2.0: desparear (libera o sensor para outro celular). */
    val onMedLevUnpair: () -> Unit = {},
    val onSibionicsGs3AccountIdChange: (String) -> Unit = {},
    /** Libre 3: ativar/assumir por NFC. */
    val onLibre3Activation: () -> Unit = {},
    /** Plano 27, A4: abre o "Acesso a notificações" do Android. */
    val onNotificationAccess: () -> Unit = {},
    /** Falta a permissão de Bluetooth: pede. */
    val onAllowBluetooth: () -> Unit = {},
    val onXdripOrigin: (String) -> Unit = {},
    val onXdripOriginConfirm: () -> Unit = {}
)

/**
 * Aba principal "Sensor" da barra inferior — o sensor em uso e os ajustes dele (BLE/NFC, aviso de
 * saúde). Separado de Sincronização (envio ao GluSync, intervalo de polling, retenção), que é outra
 * tela em Ajustes.
 * Só existe pra quem tem sensor próprio (não aparece pra conta seguidor-apenas, checado no
 * chamador via isFollowerOnly).
 */
@Composable
fun SensorSettingsScreen(
    onBack: (() -> Unit)? = null,
    onSensorSetup: () -> Unit,
    onSensorScanner: () -> Unit,
    onLibre2Activation: () -> Unit,
    onLibre3Activation: () -> Unit = {},
    viewModel: SettingsViewModel = hiltViewModel(),
    xdripOrigin: XdripOriginViewModel = hiltViewModel()
) {
    val dataSource         by viewModel.dataSource.collectAsState()
    val xdripOriginUi by xdripOrigin.ui.collectAsState()
    val sensorVariantId    by viewModel.sensorVariantId.collectAsState()
    val sensorWarnEnabled  by viewModel.sensorWarnEnabled.collectAsState()
    val sensorAgingDays    by viewModel.sensorAgingDays.collectAsState()
    val sensorNoSignalMin  by viewModel.sensorNoSignalMin.collectAsState()
    val sensorEndReminder  by viewModel.sensorEndReminder.collectAsState()
    val smartGuideSerial by viewModel.smartGuideSerial.collectAsState()
    val medLevSerial by viewModel.medLevSerial.collectAsState()
    val ecoStatus by viewModel.ecoStatus.collectAsState()
    val uiState by viewModel.uiState.collectAsState()
    val sensorHistory by viewModel.sensorHistory.collectAsState()
    val sibionicsGs3AccountId by viewModel.sibionicsGs3AccountId.collectAsState()
    val currentSerial by viewModel.currentSensorSerial.collectAsState()
    val notificationAppLabel by viewModel.notificationAppLabel.collectAsState()
    var confirmMedLevUnpair by remember { mutableStateOf(false) }
    var confirmForgetSmartGuide by remember { mutableStateOf(false) }
    var calibrateSmartGuide by remember { mutableStateOf(false) }
    var confirmStopSensor by remember { mutableStateOf(false) }
    var confirmForgetDexcom by remember { mutableStateOf(false) }
    val context = LocalContext.current
    // O acesso a notificações muda fora do app (Ajustes do Android): confere de novo ao voltar.
    var notificationAccess by remember { mutableStateOf(NotificationAccess.isGranted(context)) }
    LifecycleResumeEffect(Unit) {
        notificationAccess = NotificationAccess.isGranted(context)
        xdripOrigin.refresh()
        onPauseOrDispose { }
    }

    val bluetooth = rememberBluetoothPermission(askOnOpen = false, onAllowed = viewModel::onBluetoothAllowed)

    SensorContent(
        ui = SensorUi(dataSource, sensorWarnEnabled, sensorAgingDays, sensorNoSignalMin,
            sensorVariantId, smartGuideSerial, medLevSerial, sibionicsGs3AccountId, currentSerial,
            appBridgeLabel = notificationAppLabel,
            sensorHistory = sensorHistory,
            endReminder = sensorEndReminder,
            eco = ecoStatus,
            timeFormat = uiState.timeFormat,
            xdripOrigin = xdripOriginUi,
            appBridgeAccessMissing = DataSourceType.fromId(dataSource) == DataSourceType.NOTIFICATION_APP && !notificationAccess,
            bluetoothMissing = DataSourceType.fromId(dataSource).usesBluetooth && !bluetooth.allowed),
        actions = SensorActions(viewModel::onSensorWarnEnabledChange,
            viewModel::onSensorAgingDaysChange, viewModel::onSensorNoSignalMinChange,
            onSensorSetup, onSensorScanner, onLibre2Activation,
            onLibre3Activation = onLibre3Activation,
            onEndReminder = viewModel::onSensorEndReminderChange,
            onNotificationAccess = {
                runCatching { context.startActivity(NotificationAccess.settingsIntent(context)) }
                    .onFailure { runCatching { context.startActivity(NotificationAccess.generalSettingsIntent()) } }
            },
            onAllowBluetooth = bluetooth.ask,
            onXdripOrigin = xdripOrigin::choose,
            onXdripOriginConfirm = xdripOrigin::confirmChange,
            onStopSensor = { confirmStopSensor = true },
            onSmartGuideRepair = {
                viewModel.forgetSmartGuidePairing { ok ->
                    if (ok) onSensorSetup()
                    else runCatching { context.startActivity(android.content.Intent(android.provider.Settings.ACTION_BLUETOOTH_SETTINGS)) }
                }
            },
            onSmartGuideForget = { confirmForgetSmartGuide = true },
            onDexcomForget = { confirmForgetDexcom = true },
            onSmartGuideCalibrate = { calibrateSmartGuide = true },
            onMedLevUnpair = { confirmMedLevUnpair = true },
            onSibionicsGs3AccountIdChange = viewModel::onSibionicsGs3AccountIdChange),
        onBack = onBack
    )

    if (confirmStopSensor) {
        AlertDialog(
            onDismissRequest = { confirmStopSensor = false },
            title = { Text(stringResource(R.string.settings_stop_sensor_title)) },
            text = { Text(stringResource(R.string.settings_stop_sensor_body)) },
            confirmButton = {
                TextButton(onClick = { confirmStopSensor = false; viewModel.stopUsingSensor() }) {
                    Text(stringResource(R.string.settings_stop_sensor_confirm))
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmStopSensor = false }) { Text(stringResource(R.string.setup_cancel)) }
            }
        )
    }

    if (confirmMedLevUnpair) {
        AlertDialog(
            onDismissRequest = { confirmMedLevUnpair = false },
            title = { Text(stringResource(R.string.settings_medlev_unpair_title)) },
            text = { Text(stringResource(R.string.settings_medlev_unpair_body)) },
            confirmButton = {
                TextButton(onClick = { confirmMedLevUnpair = false; viewModel.unpairMedLev() }) {
                    Text(stringResource(R.string.settings_medlev_unpair_confirm))
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmMedLevUnpair = false }) { Text(stringResource(R.string.setup_cancel)) }
            }
        )
    }

    if (calibrateSmartGuide) {
        com.gluview.app.ui.screen.smartguide.SmartGuideCalibrationDialog(onDismiss = { calibrateSmartGuide = false })
    }

    if (confirmForgetDexcom) {
        AlertDialog(
            onDismissRequest = { confirmForgetDexcom = false },
            title = { Text(stringResource(R.string.sensor_forget_title)) },
            text = { Text(stringResource(R.string.sensor_forget_body)) },
            confirmButton = {
                TextButton(onClick = { confirmForgetDexcom = false; viewModel.forgetDexcom() }) {
                    Text(stringResource(R.string.settings_smartguide_forget_confirm))
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmForgetDexcom = false }) { Text(stringResource(R.string.setup_cancel)) }
            }
        )
    }

    if (confirmForgetSmartGuide) {
        AlertDialog(
            onDismissRequest = { confirmForgetSmartGuide = false },
            title = { Text(stringResource(R.string.settings_smartguide_forget_title)) },
            text = { Text(stringResource(R.string.settings_smartguide_forget_body)) },
            confirmButton = {
                TextButton(onClick = { confirmForgetSmartGuide = false; viewModel.forgetSmartGuide() }) {
                    Text(stringResource(R.string.settings_smartguide_forget_confirm))
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmForgetSmartGuide = false }) { Text(stringResource(R.string.setup_cancel)) }
            }
        )
    }
}

/** Rótulo traduzido do modo de leitura (o enum guarda só o id e um rótulo em pt). */
@Composable
internal fun displayModeLabel(mode: GlucoseDisplayMode): String = stringResource(when (mode) {
    GlucoseDisplayMode.ALL              -> R.string.settings_display_mode_all
    GlucoseDisplayMode.CONFIRMED_ONLY   -> R.string.settings_display_mode_confirmed
    GlucoseDisplayMode.ALL_WITH_MARKERS -> R.string.settings_display_mode_markers
})

/**
 * Sensor. Plano 15 (07/11/2026): o dropdown "Fonte de dados" saiu — ele trocava a fonte na hora,
 * sem parear nada, e repetia a lista do assistente. Agora a aba só MOSTRA o sensor atual (um card
 * com nome + região e as ações próprias de cada sensor) e "Trocar de sensor" / "Configurar sensor"
 * abre o assistente, único lugar de escolha (inclusive candidatura de beta dos "Em breve").
 * Seguem Aviso de saúde (Sibionics) e o Histórico de sensores (Modo de leitura e GS2 ficam nos avançados, 1.8.9).
 */
@Composable
internal fun SensorContent(ui: SensorUi, actions: SensorActions, onBack: (() -> Unit)?, snackbarHostState: SnackbarHostState? = null) {
    val currentSource = DataSourceType.fromId(ui.dataSource)

    // Aba principal da barra inferior: sem seta (o voltar do sistema continua).
    Page(title = stringResource(R.string.settings_sensor_section_title), onBack = onBack, snackbarHostState = snackbarHostState) {
        GluSection(stringResource(R.string.settings_current_sensor_section)) {
            CurrentSensorCard(ui, currentSource)
            if (ui.bluetoothMissing) BluetoothPermissionCallout(stringResource(R.string.settings_bluetooth_permission_body), actions.onAllowBluetooth)
            CurrentSensorActions(ui, currentSource, actions)
        }

        if (currentSource == DataSourceType.XDRIP_BROADCAST_IN) XdripOriginSection(ui.xdripOrigin, actions.onXdripOrigin, actions.onXdripOriginConfirm)

        if (currentSource.isSibionicsEco) EcoReadingSection(ui.eco, ui.timeFormat)

        if (currentSource.hasKnownLife) {
            GluSection(stringResource(R.string.sensor_end_section)) {
                GluCard {
                    SwitchRow(stringResource(R.string.sensor_end_toggle), ui.endReminder, actions.onEndReminder,
                        description = stringResource(R.string.sensor_end_toggle_desc))
                }
            }
        }

        // Vale para qualquer origem: é o prazo da tela, da notificação, dos widgets, do carro e dos relógios.
        GluSection(stringResource(R.string.settings_no_signal_section), description = stringResource(R.string.settings_no_signal_desc)) {
            GluCard {
                val minutesText = stringResource(R.string.settings_minutes_value, ui.noSignalMin)
                SliderRow(
                    title = stringResource(R.string.settings_no_signal_after),
                    value = ui.noSignalMin.toFloat(), valueRange = 5f..60f, step = 1f,
                    valueText = { minutesText },
                    onValueChange = { actions.onNoSignalMin(it.toInt()) }
                )
            }
        }

        if (currentSource.isSibionics) {
            GluSection(stringResource(R.string.settings_sensor_health_warning)) {
                GluCard {
                    SwitchRow(stringResource(R.string.settings_sensor_health_warning_toggle), ui.warnEnabled, actions.onWarnEnabled,
                        description = stringResource(R.string.settings_sensor_health_warning_desc))
                    if (ui.warnEnabled) {
                        // O texto do valor acompanha o estado (o slider é controlado: value = estado).
                        val daysText = pluralStringResource(R.plurals.settings_days_value, ui.agingDays, ui.agingDays)
                        SliderRow(
                            title = stringResource(R.string.settings_sensor_aging_after),
                            value = ui.agingDays.toFloat(), valueRange = 7f..60f, step = 1f,
                            valueText = { daysText },
                            onValueChange = { actions.onAgingDays(it.toInt()) }
                        )
                    }
                }
            }
        }

        // 1.8.9 (pedido do Felipe): "Modo de leitura" e "Transmissor reaproveitado (GS2)" foram
        // para os ajustes avançados do sensor; o histórico de sensores veio de lá para cá — é de
        // qualquer sensor (Sibionics, Libre, Accu-Chek, Smart 2.0), não só do Sibionics.
        if (ui.sensorHistory.isNotEmpty()) {
            GluSection(stringResource(R.string.sensorscan_history_title)) {
                GluCard {
                    RowGroup(ui.sensorHistory.take(20).map { entry ->
                        { com.gluview.app.ui.screen.sensorscan.SensorHistoryRow(entry) }
                    })
                }
            }
        }

        if (currentSource == DataSourceType.SIBIONICS_GS3) {
            GluSection(stringResource(R.string.settings_sibionics_gs3_account_title),
                description = stringResource(R.string.settings_sibionics_gs3_account_desc)) {
                GluCard {
                    Column(Modifier.fillMaxWidth().padding(Spacing.md)) {
                        OutlinedTextField(
                            value = ui.sibionicsGs3AccountId,
                            onValueChange = actions.onSibionicsGs3AccountIdChange,
                            label = { Text(stringResource(R.string.settings_sibionics_gs3_account_title)) },
                            placeholder = { Text(stringResource(R.string.settings_sibionics_gs3_account_hint)) },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                }
            }
        }
    }
}

/** GS1 Eco: sem glicemia para mostrar, é aqui que se vê se os registros estão chegando. */
@Composable
private fun EcoReadingSection(eco: EcoStatus, timeFormat: TimeFormat) {
    GluSection(stringResource(R.string.eco_section)) {
        GluCallout(stringResource(R.string.setup_eco_unproven), tone = Tone.Warning)
        GluCard {
            FactList(listOf(
                Fact(stringResource(R.string.eco_state), stringResource(when (eco.phase) {
                    EcoStatus.Phase.IDLE -> R.string.eco_state_idle
                    EcoStatus.Phase.CONNECTING -> R.string.eco_state_connecting
                    EcoStatus.Phase.AUTHENTICATING -> R.string.eco_state_authenticating
                    EcoStatus.Phase.RECEIVING -> if (eco.pending > 0) R.string.eco_state_history else R.string.eco_state_receiving
                    EcoStatus.Phase.REFUSED -> R.string.eco_state_refused
                    EcoStatus.Phase.WRONG_CLOCK -> R.string.eco_state_wrong_clock
                    EcoStatus.Phase.STARTED -> R.string.eco_state_started
                    EcoStatus.Phase.BUSY -> R.string.eco_state_busy
                    EcoStatus.Phase.START_REFUSED -> R.string.eco_state_start_refused
                    EcoStatus.Phase.START_EXPIRED -> R.string.eco_state_start_expired
                })),
                Fact(stringResource(R.string.eco_glucose), stringResource(when (eco.glucose) {
                    EcoGlucoseState.WAITING -> R.string.eco_glucose_waiting
                    EcoGlucoseState.PREPARING -> R.string.eco_glucose_preparing
                    EcoGlucoseState.READING -> R.string.eco_glucose_reading
                    EcoGlucoseState.BAD_SIGNAL -> R.string.eco_glucose_bad_signal
                    EcoGlucoseState.NO_HISTORY -> R.string.eco_glucose_no_history
                    EcoGlucoseState.NO_CODE -> R.string.eco_glucose_no_code
                    EcoGlucoseState.NO_SENSITIVITY -> R.string.eco_glucose_no_sensitivity
                    EcoGlucoseState.FAILED -> R.string.eco_glucose_failed
                })),
                Fact(stringResource(R.string.eco_stored), eco.stored.toString()),
                Fact(stringResource(R.string.eco_missing), maxOf(eco.pending, eco.missing).toString()),
                Fact(stringResource(R.string.eco_last_record), formatDateTime(eco.lastRecordSecs * 1000, timeFormat))
            ))
        }
    }
}

/** Nome + região do sensor em uso (ou "nenhum sensor", lendo só do GluSync) e o serial, se houver. */
@Composable
private fun CurrentSensorCard(ui: SensorUi, source: DataSourceType) {
    val noSensor = source == DataSourceType.GLUSYNC
    val variant = SensorVariantCatalog.resolve(ui.sensorVariantId, ui.dataSource)
    // Serial no lugar da região (pedido 22/11/2026); sem serial ainda (não pareado) volta a região.
    val serial = ui.currentSerial.ifBlank {
        when (source) {
            DataSourceType.ACCU_CHEK_SMARTGUIDE -> ui.smartGuideSerial
            DataSourceType.MEDLEVENSOHN_SMART2  -> ui.medLevSerial
            else -> ""
        }
    }
    GluCard {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Spacing.sm)) {
            Icon(when {
                noSensor -> Icons.Outlined.CloudQueue
                source.isAppBridge -> Icons.Outlined.NotificationsActive
                else -> Icons.Outlined.Sensors
            }, null,
                tint = MaterialTheme.colorScheme.primary)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(Spacing.xxs)) {
                if (noSensor) {
                    Text(stringResource(R.string.settings_no_sensor_title), style = MaterialTheme.typography.titleMedium)
                    Text(stringResource(R.string.settings_no_sensor_body), style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                } else {
                    Text(variant.label(), style = MaterialTheme.typography.titleMedium)
                    if (source == DataSourceType.NOTIFICATION_APP) {
                        Text(if (ui.appBridgeLabel.isBlank()) stringResource(R.string.settings_app_bridge_none)
                            else stringResource(R.string.settings_app_bridge_reading_from, ui.appBridgeLabel),
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        if (ui.appBridgeAccessMissing) StatusBadge(stringResource(R.string.settings_app_bridge_no_access), tone = Tone.Warning)
                    } else if (source == DataSourceType.XDRIP_BROADCAST_IN) {
                        Text(stringResource(R.string.settings_app_bridge_broadcast), style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                    } else if (serial.isNotBlank()) {
                        Text(stringResource(R.string.settings_current_sensor_serial, serial), style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                    } else variant.region?.let {
                        Text(stringResource(it.nameRes), style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    if (!source.isUsableOnThisDevice) {
                        StatusBadge(stringResource(R.string.setup_unavailable_on_device), tone = Tone.Warning)
                    }
                }
            }
        }
    }
}

/**
 * Ações do sensor em uso. Todo sensor (e "nenhum") tem o caminho para o assistente — antes GluSync
 * e Libre só trocavam pelo dropdown. As ações próprias de cada um continuam como eram.
 */
@Composable
private fun CurrentSensorActions(ui: SensorUi, source: DataSourceType, actions: SensorActions) {
    val usable = source.isUsableOnThisDevice
    when {
        source == DataSourceType.GLUSYNC -> {
            Button(onClick = actions.onSensorSetup, modifier = Modifier.fillMaxWidth()) {
                Text(stringResource(R.string.settings_setup_sensor))
            }
        }
        source == DataSourceType.NOTIFICATION_APP -> {
            if (ui.appBridgeAccessMissing) {
                Button(onClick = actions.onNotificationAccess, modifier = Modifier.fillMaxWidth()) {
                    Text(stringResource(R.string.notif_access_open))
                }
            }
            OutlinedButton(onClick = actions.onSensorSetup, modifier = Modifier.fillMaxWidth()) {
                Text(stringResource(R.string.settings_change_sensor))
            }
        }
        source == DataSourceType.LIBRE2_PLUS && usable -> {
            // Todo Libre novo (14 dias) passa pela ativação NFC — fica como ação principal.
            Button(onClick = actions.onLibre2Activation, modifier = Modifier.fillMaxWidth()) {
                Text(stringResource(R.string.settings_activate_sensor_nfc))
            }
            OutlinedButton(onClick = actions.onSensorSetup, modifier = Modifier.fillMaxWidth()) {
                Text(stringResource(R.string.settings_change_sensor))
            }
        }
        source == DataSourceType.LIBRE3 && usable -> {
            Button(onClick = actions.onLibre3Activation, modifier = Modifier.fillMaxWidth()) {
                Text(stringResource(R.string.settings_activate_sensor_nfc))
            }
            OutlinedButton(onClick = actions.onSensorSetup, modifier = Modifier.fillMaxWidth()) {
                Text(stringResource(R.string.settings_change_sensor))
            }
        }
        source.isSibionics && usable -> {
            // Caminho principal: escanear a caixa e deixar o app achar o sensor.
            Button(onClick = actions.onSensorSetup, modifier = Modifier.fillMaxWidth()) {
                Text(stringResource(R.string.settings_change_sensor))
            }
            // Saída de emergência: lista de dispositivos, código/serial manuais, calibração.
            TextButton(onClick = actions.onSensorScanner, modifier = Modifier.fillMaxWidth()) {
                Text(stringResource(R.string.settings_sensor_advanced))
            }
        }
        source == DataSourceType.ACCU_CHEK_SMARTGUIDE -> {
            // Assistente: ler a embalagem (ou digitar o serial), PIN da tampa, parear.
            Button(onClick = actions.onSensorSetup, modifier = Modifier.fillMaxWidth()) {
                Text(stringResource(if (ui.smartGuideSerial.isBlank()) R.string.settings_smartguide_setup else R.string.settings_change_sensor))
            }
            if (ui.smartGuideSerial.isNotBlank()) {
                OutlinedButton(onClick = actions.onSmartGuideCalibrate, modifier = Modifier.fillMaxWidth()) {
                    Text(stringResource(R.string.settings_smartguide_calibrate))
                }
                // Sensor levado a outro celular (ou pareamento corrompido): desfaz e pareia de novo.
                OutlinedButton(onClick = actions.onSmartGuideRepair, modifier = Modifier.fillMaxWidth()) {
                    Text(stringResource(R.string.settings_smartguide_repair))
                }
                TextButton(onClick = actions.onSmartGuideForget, modifier = Modifier.fillMaxWidth()) {
                    Text(stringResource(R.string.settings_smartguide_forget))
                }
            }
        }
        source == DataSourceType.MEDLEVENSOHN_SMART2 -> {
            Button(onClick = actions.onSensorSetup, modifier = Modifier.fillMaxWidth()) {
                Text(stringResource(if (ui.medLevSerial.isBlank()) R.string.settings_medlev_setup else R.string.settings_change_sensor))
            }
            if (ui.medLevSerial.isNotBlank()) {
                OutlinedButton(onClick = actions.onMedLevUnpair, modifier = Modifier.fillMaxWidth()) {
                    Text(stringResource(R.string.settings_medlev_unpair))
                }
            }
        }
        // Dexcom (só com a liberação de desenvolvimento) e sensor de .so num aparelho 32 bits.
        else -> {
            Button(onClick = actions.onSensorSetup, modifier = Modifier.fillMaxWidth()) {
                Text(stringResource(R.string.settings_change_sensor))
            }
            if (source.isDexcom) TextButton(onClick = actions.onDexcomForget, modifier = Modifier.fillMaxWidth()) {
                Text(stringResource(R.string.settings_smartguide_forget))
            }
        }
    }
    if (source.isLocalSensor) {
        TextButton(onClick = actions.onStopSensor, modifier = Modifier.fillMaxWidth()) {
            Text(stringResource(R.string.settings_stop_sensor), color = MaterialTheme.colorScheme.error)
        }
    }
}
