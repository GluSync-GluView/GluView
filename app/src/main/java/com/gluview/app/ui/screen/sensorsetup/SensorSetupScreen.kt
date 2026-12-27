package com.gluview.app.ui.screen.sensorsetup

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.material3.SnackbarHostState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.BluetoothConnected
import androidx.compose.material.icons.filled.BluetoothSearching
import androidx.compose.material.icons.filled.Keyboard
import androidx.compose.material.icons.filled.Password
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.QrCodeScanner
import androidx.compose.material.icons.outlined.NotificationsActive
import androidx.compose.material.icons.outlined.Sensors
import androidx.compose.material.icons.outlined.SettingsInputAntenna
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.TextButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.LifecycleResumeEffect
import com.gluview.app.data.notificationsource.NotificationAccess
import com.gluview.app.data.notificationsource.NotificationAppCatalog
import com.google.mlkit.vision.barcode.common.Barcode
import com.google.mlkit.vision.codescanner.GmsBarcodeScannerOptions
import com.google.mlkit.vision.codescanner.GmsBarcodeScanning
import com.google.mlkit.common.MlKitException
import com.gluview.app.R
import com.gluview.app.data.sensor.BluetoothAccess
import com.gluview.app.data.sensor.FailureReason
import com.gluview.app.data.sensor.NearbySensor
import com.gluview.app.data.sensor.ScanNotice
import com.gluview.app.data.sensor.SetupState
import com.gluview.app.data.sensor.isEco
import com.gluview.app.data.sensor.isRunning
import com.gluview.app.data.sibionics.EcoSensorCode
import com.gluview.app.data.source.DataSourceType
import com.gluview.app.data.source.SensorMaturity
import com.gluview.app.data.source.SensorVariantCatalog
import com.gluview.app.ui.components.label
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import com.gluview.app.ui.components.glucose.factorText
import com.gluview.app.ui.components.kit.GluCallout
import com.gluview.app.ui.components.kit.GluCard
import com.gluview.app.ui.components.kit.GluSection
import com.gluview.app.ui.components.kit.ListSkeleton
import com.gluview.app.ui.components.kit.Page
import com.gluview.app.ui.components.kit.RadioRow
import com.gluview.app.ui.components.kit.StatusBadge
import com.gluview.app.ui.components.kit.Tone
import com.gluview.app.ui.theme.Spacing

/**
 * Fluxo guiado de configuração e troca de sensor.
 *
 * Mesmo caminho para o primeiro sensor e para a troca: escolher o sensor → pegar a caixa →
 * escanear → o app encontra e conecta sozinho. O usuário nunca escolhe um dispositivo Bluetooth,
 * nunca vê endereço de hardware e nunca precisa saber que existe um scan acontecendo.
 *
 * A tela antiga (lista de dispositivos, código/serial manuais, calibração) continua existindo em
 * "Ajustes avançados do sensor" — é a saída de emergência para casos que fujam da regra.
 */
@Composable
fun SensorSetupScreen(
    onDone: () -> Unit,
    onAdvanced: (DataSourceType?) -> Unit,
    onLibre2Activation: () -> Unit = {},
    onLibre3Activation: () -> Unit = {},
    viewModel: SensorSetupViewModel = hiltViewModel()
) {
    val state by viewModel.state.collectAsState()
    val options by viewModel.options.collectAsState()
    val appBridge by viewModel.appBridge.collectAsState()
    val context = LocalContext.current

    // Plano 27, A4: o acesso a notificações e os apps instalados mudam fora do app — relê ao voltar.
    val inAppSource = state is SetupState.AppSource
    LifecycleResumeEffect(inAppSource) {
        if (inAppSource) viewModel.refreshAppBridge()
        onPauseOrDispose { }
    }

    val codeScanner = remember {
        GmsBarcodeScanning.getClient(
            context,
            GmsBarcodeScannerOptions.Builder()
                .setBarcodeFormats(Barcode.FORMAT_DATA_MATRIX, Barcode.FORMAT_QR_CODE)
                .enableAutoZoom()
                .build()
        )
    }

    // L19: cancelar ou falhar a leitura volta ao passo da caixa com o motivo (antes ficava preso
    // em "Lendo o código" sem câmera nenhuma aberta).
    fun openScanner() {
        codeScanner.startScan()
            .addOnSuccessListener { barcode ->
                barcode.rawValue?.let { viewModel.onPackageScanned(it) } ?: viewModel.scanAborted(ScanNotice.SCAN_CANCELLED)
            }
            .addOnCanceledListener { viewModel.scanAborted(ScanNotice.SCAN_CANCELLED) }
            // O leitor do Google entrega o "voltar" do usuário como falha, não como cancelamento.
            .addOnFailureListener { e ->
                android.util.Log.w("SensorSetup", "Leitor de código falhou: ${e.javaClass.name} ${(e as? MlKitException)?.errorCode}", e)
                viewModel.scanAborted(if (e.isScannerCancelled()) ScanNotice.SCAN_CANCELLED else ScanNotice.CAMERA_FAILED)
            }
    }

    // Permissões de Bluetooth são pedidas ANTES de abrir a câmera: descobrir só depois de
    // escanear que faltava permissão obrigaria o usuário a repetir o passo do código.
    val askThenScan = rememberBluetoothRequest { allowed -> if (allowed) openScanner() else viewModel.scanAborted(ScanNotice.PERMISSION_DENIED) }

    fun scanWithPermissions() {
        if (BluetoothAccess.canSearch(context)) openScanner() else askThenScan(true)
    }

    // Tentar de novo com a caixa já lida: pede a permissão que faltar e repete só a busca.
    val askThenRetry = rememberBluetoothRequest { if (viewModel.retry()) scanWithPermissions() }

    // Smart 2.0: sem código de embalagem — a busca começa direto, depois da permissão. Com a recusa, o
    // próprio assistente mostra o que falta e o botão de permitir.
    val askThenSearch = rememberBluetoothRequest { viewModel.searchNearby() }

    // SmartGuide: o PIN é digitado depois da caixa; a busca começa com ele.
    var pendingPinForPerms by remember { mutableStateOf<String?>(null) }
    val askThenPin = rememberBluetoothRequest { pendingPinForPerms?.let(viewModel::onPinEntered); pendingPinForPerms = null }

    fun retry() {
        if ((state as? SetupState.Failed)?.reason == FailureReason.BLUETOOTH_PERMISSION) askThenRetry(true)
        else if (viewModel.retry()) scanWithPermissions()
    }

    LaunchedEffect(Unit) { viewModel.start() }

    // Sair pelo "voltar" do Android para a busca e, no GS1 Eco, desfaz o pedido de início, como a seta da tela: a busca
    // que continuava trocava o sensor depois de a pessoa ter desistido.
    BackHandler(enabled = state.isEco || state.isRunning) { viewModel.cancel(); onDone() }

    val snackbarHostState = remember { SnackbarHostState() }

    SensorSetupContent(
        state = state,
        options = options,
        snackbarHostState = snackbarHostState,
        onBack = { viewModel.cancel(); onDone() },
        // L19: Libre 2 Plus se ativa por NFC — antes o assistente pedia a caixa e a lia como
        // Sibionics ("Este código não é de um sensor compatível").
        onChoose = { option ->
            viewModel.rememberVariant(option)
            when (option.type) {
                DataSourceType.LIBRE2_PLUS -> { viewModel.cancel(); onLibre2Activation() }
                // Libre 3 também se ativa/assume por NFC (PIN e endereço Bluetooth vêm do sensor).
                DataSourceType.LIBRE3 -> { viewModel.cancel(); onLibre3Activation() }
                else -> viewModel.choose(option.type)
            }
        },
        onContinue = { viewModel.readyToScan(); scanWithPermissions() },
        onSearchNearby = {
            if (BluetoothAccess.canSearch(context)) viewModel.searchNearby() else askThenSearch(true)
        },
        onCancel = viewModel::cancel,
        onDone = { viewModel.cancel(); onDone() },
        onRetry = ::retry,
        onBluetoothSettings = {
            runCatching { context.startActivity(android.content.Intent(android.provider.Settings.ACTION_BLUETOOTH_SETTINGS)) }
        },
        onLocationSettings = {
            runCatching { context.startActivity(android.content.Intent(android.provider.Settings.ACTION_LOCATION_SOURCE_SETTINGS)) }
        },
        onAdvanced = { onAdvanced((state as? SetupState.Failed)?.type) },
        onEnterSerial = viewModel::enterSerialManually,
        onSerialEntered = viewModel::onSerialEntered,
        // O PIN dispara a busca por Bluetooth: pede a permissão antes, se faltar.
        onPinEntered = { pin ->
            if (BluetoothAccess.canSearch(context)) viewModel.onPinEntered(pin)
            else { pendingPinForPerms = pin; askThenPin(true) }
        },
        appBridge = appBridge,
        onOpenNotificationAccess = {
            runCatching { context.startActivity(NotificationAccess.settingsIntent(context)) }
                .onFailure { runCatching { context.startActivity(NotificationAccess.generalSettingsIntent()) } }
        },
        onOpenAppInfo = { runCatching { context.startActivity(NotificationAccess.appInfoIntent(context)) } },
        onSelectApp = viewModel::selectApp,
        onFinishAppSource = viewModel::finishAppSource,
        onEcoStartNew = viewModel::ecoStartNew,
        onEcoInUse = viewModel::ecoAlreadyInUse,
        onEcoEndOld = viewModel::ecoEndOld,
        onNearbyChosen = viewModel::onNearbyChosen
    )
}

/**
 * Assistente de sensor (redesign visual, Fase 8): "Passo N de 3" (Escolher · Escanear ·
 * Conectar; antes nada dizia onde se estava); título neutro "Configurar sensor" (dizia "Trocar"
 * também no 1º sensor); disponíveis em linhas com seta e o atual com selo, "Em breve" numa lista
 * compacta que não parece clicável (antes 5 de 7 cards desabilitados dominavam a tela); espera com
 * ícone do passo e barra de progresso (antes um spinner solto); ações secundárias em largura toda.
 */
@Composable
internal fun SensorSetupContent(
    state: SetupState,
    options: List<SensorOption>,
    onBack: () -> Unit,
    onChoose: (SensorOption) -> Unit,
    onContinue: () -> Unit,
    onCancel: () -> Unit,
    onDone: () -> Unit,
    onRetry: () -> Unit,
    onAdvanced: () -> Unit,
    onBluetoothSettings: () -> Unit = {},
    onLocationSettings: () -> Unit = {},
    onEnterSerial: () -> Unit = {},
    onSerialEntered: (String) -> Unit = {},
    onPinEntered: (String) -> Unit = {},
    onSearchNearby: () -> Unit = {},
    snackbarHostState: SnackbarHostState? = null,
    appBridge: AppBridgeUi = AppBridgeUi(),
    onOpenNotificationAccess: () -> Unit = {},
    onOpenAppInfo: () -> Unit = {},
    onSelectApp: (String) -> Unit = {},
    onFinishAppSource: (DataSourceType) -> Unit = {},
    onEcoStartNew: () -> Unit = {},
    onEcoInUse: () -> Unit = {},
    onEcoEndOld: () -> Unit = {},
    onNearbyChosen: (NearbySensor) -> Unit = {},
    /** Pacote do GluView, citado nas instruções do broadcast (o harness passa um fixo). */
    ownPackage: String = LocalContext.current.packageName
) {
    Page(title = stringResource(R.string.setup_title), onBack = onBack, snackbarHostState = snackbarHostState) {
        stepOf(state)?.let { StepIndicator(it) }
        when (state) {
            is SetupState.Idle, is SetupState.ChoosingSensor -> ChooseSensorStep(options, onChoose)
            is SetupState.Instructions ->
                if (state.type == DataSourceType.MEDLEVENSOHN_SMART2) NearbyStep(onSearchNearby, onEnterSerial)
                else InstructionsStep(state.type, state.notice, onContinue, onEnterSerial)
            is SetupState.ReadingPackage -> WaitingStep(Icons.Default.QrCodeScanner,
                stringResource(R.string.setup_scanning_title), stringResource(R.string.setup_scanning_body), onCancel)
            is SetupState.EnteringSerial ->
                if (state.type == DataSourceType.DEXCOM_G7) DexcomCodeStep(state.type, state.invalid, onSerialEntered, onCancel)
                else SerialStep(state.invalid, onSerialEntered, onCancel,
                    medLev = state.type == DataSourceType.MEDLEVENSOHN_SMART2, dexcom = state.type == DataSourceType.DEXCOM_G6)
            is SetupState.EnteringPin -> PinStep(state, onPinEntered, onCancel)
            is SetupState.EcoNewOrInUse -> EcoNewOrInUseStep(state.code.serial, onEcoStartNew, onEcoInUse)
            is SetupState.EcoEndOld -> EcoEndOldStep(state.oldStartSecs, onEcoEndOld, onCancel)
            is SetupState.ChooseNearby -> ChooseNearbyStep(state.found, onNearbyChosen, onSearchNearby, onCancel)
            is SetupState.Searching -> WaitingStep(Icons.Default.BluetoothSearching,
                stringResource(R.string.setup_searching_title), stringResource(R.string.setup_searching_body), onCancel)
            is SetupState.Pairing -> WaitingStep(Icons.Default.BluetoothConnected,
                stringResource(if (state.type.isSibionicsEco) R.string.setup_connecting_title else R.string.setup_pairing_title),
                stringResource(when {
                    state.type == DataSourceType.DEXCOM_G6 -> R.string.setup_pairing_body_g6
                    state.type == DataSourceType.DEXCOM_G7 -> R.string.setup_pairing_body_g7
                    state.type.isSibionicsEco -> R.string.setup_pairing_body_eco
                    else -> R.string.setup_pairing_body
                }), onCancel)
            is SetupState.Connecting -> WaitingStep(Icons.Default.BluetoothSearching,
                stringResource(R.string.setup_connecting_title), stringResource(R.string.setup_connecting_body), null)
            is SetupState.Ready -> ReadyStep(state.warmupMinutes, onDone, connectedOnly = state.connectedOnly,
                measuringNoInterval = state.type == DataSourceType.MEDLEVENSOHN_SMART2, viaApp = state.type.isAppBridge,
                eco = state.type.isSibionicsEco, noGlucose = state.noGlucose, fineTune = state.fineTune)
            is SetupState.AppSource ->
                if (state.type == DataSourceType.NOTIFICATION_APP)
                    NotificationAppStep(appBridge, onOpenNotificationAccess, onOpenAppInfo, onSelectApp,
                        onFinish = { onFinishAppSource(state.type) }, onCancel = onCancel)
                else BroadcastStep(ownPackage, onFinish = { onFinishAppSource(state.type) }, onCancel = onCancel)
            is SetupState.Failed -> FailedStep(state.reason, onRetry,
                // O ajuste manual procura e grava um GS1 ou GS3: não serve para o Eco nem para as outras marcas.
                onAdvanced.takeIf { state.type?.isSibionics != false }, onBluetoothSettings, onLocationSettings)
        }
    }
}

/** Passo só de apresentação: escolher → 1; caixa/câmera → 2; busca/conexão → 3. */
private fun stepOf(state: SetupState): Int? = when (state) {
    is SetupState.Idle, is SetupState.ChoosingSensor -> 1
    is SetupState.Instructions, is SetupState.ReadingPackage, is SetupState.EnteringSerial -> 2
    is SetupState.EcoNewOrInUse, is SetupState.EcoEndOld, is SetupState.ChooseNearby,
    is SetupState.EnteringPin, is SetupState.Searching, is SetupState.Connecting, is SetupState.Pairing -> 3
    is SetupState.Failed -> if (state.reason == FailureReason.INVALID_CODE) 2 else 3
    is SetupState.Ready -> null
    // Pelo app oficial não há caixa nem conexão: os três passos não se aplicam.
    is SetupState.AppSource -> null
}

@Composable
private fun StepIndicator(step: Int) {
    val labels = listOf(R.string.setup_step_choose, R.string.setup_step_scan, R.string.setup_step_connect).map { stringResource(it) }
    val description = stringResource(R.string.setup_step_of, step, labels.size, labels[step - 1])
    Column(Modifier.fillMaxWidth().clearAndSetSemantics { contentDescription = description },
        verticalArrangement = Arrangement.spacedBy(Spacing.xxs)) {
        Text(description, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
        Row(horizontalArrangement = Arrangement.spacedBy(Spacing.xxs)) {
            repeat(labels.size) { i ->
                Box(
                    Modifier.weight(1f).height(4.dp).clip(RoundedCornerShape(2.dp))
                        .background(if (i < step) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant)
                )
            }
        }
    }
}

@Composable
private fun ColumnScope.StepHeader(title: String, body: String) {
    Text(title, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.SemiBold,
        modifier = Modifier.semantics { heading() })
    Text(body, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
private fun ColumnScope.ChooseSensorStep(
    options: List<SensorOption>,
    onChoose: (SensorOption) -> Unit
) {
    StepHeader(stringResource(R.string.setup_choose_title), stringResource(R.string.setup_choose_body))
    // Boa-fé: o GluView complementa, não substitui, o app oficial do fabricante.
    GluCallout(stringResource(R.string.sensor_official_app_notice), tone = Tone.Info)
    if (options.isEmpty()) {
        ListSkeleton(rows = 2)
        return
    }
    val (supported, later) = options.partition { it.isSupported }
    // Plano 27: "pelo app oficial" numa seção própria — não é um sensor que se coloca no corpo.
    val (viaApp, available) = supported.partition { it.type.isAppBridge }
    if (available.isNotEmpty()) {
        GluSection(stringResource(R.string.setup_available)) {
            available.forEach { option ->
                GluCard(onClick = { onChoose(option) }, selected = option.isCurrent) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Spacing.sm),
                        modifier = Modifier.heightIn(min = 40.dp)) {
                        Icon(Icons.Outlined.Sensors, null, tint = MaterialTheme.colorScheme.primary)
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(Spacing.xxs)) {
                            Text(option.variant.label(), style = MaterialTheme.typography.titleMedium)
                            option.variant.region?.let {
                                Text(stringResource(it.nameRes), style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            Row(horizontalArrangement = Arrangement.spacedBy(Spacing.xxs)) {
                                MaturityBadge(option.maturity)
                                if (option.isCurrent) StatusBadge(stringResource(R.string.setup_in_use), tone = Tone.Info)
                            }
                        }
                        Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        }
    }
    if (viaApp.isNotEmpty()) {
        GluSection(stringResource(R.string.setup_via_app), description = stringResource(R.string.setup_via_app_desc)) {
            viaApp.forEach { option ->
                GluCard(onClick = { onChoose(option) }, selected = option.isCurrent) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Spacing.sm),
                        modifier = Modifier.heightIn(min = 40.dp)) {
                        Icon(if (option.type == DataSourceType.NOTIFICATION_APP) Icons.Outlined.NotificationsActive
                            else Icons.Outlined.SettingsInputAntenna, null, tint = MaterialTheme.colorScheme.primary)
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(Spacing.xxs)) {
                            Text(option.variant.label(), style = MaterialTheme.typography.titleMedium)
                            Text(stringResource(if (option.type == DataSourceType.NOTIFICATION_APP) R.string.setup_via_app_notif_desc
                                else R.string.setup_via_app_broadcast_desc),
                                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            Row(horizontalArrangement = Arrangement.spacedBy(Spacing.xxs)) {
                                MaturityBadge(option.maturity)
                                if (option.isCurrent) StatusBadge(stringResource(R.string.setup_in_use), tone = Tone.Info)
                            }
                        }
                        Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        }
    }
    if (later.isNotEmpty()) {
        // Lista compacta, sem cara de clicável: só o que ainda não dá para escolher (protocolo ou
        // passo do assistente não implementado, ou biblioteca nativa que este aparelho não roda).
        // Nenhum sensor depende de liberação/beta (plano de sensores, PT-1).
        GluSection(stringResource(R.string.setup_coming_soon),
            description = stringResource(R.string.setup_coming_soon_desc)) {
            GluCard {
                later.forEach { option -> ComingSoonRow(option) }
            }
        }
    }
}

/** Rótulo honesto de validação (regra 6): "Funciona", "Em teste" ou "Sem teste com sensor real". */
@Composable
internal fun MaturityBadge(maturity: SensorMaturity) {
    StatusBadge(stringResource(maturity.labelRes), tone = when (maturity) {
        SensorMaturity.WORKS    -> Tone.Success
        SensorMaturity.TESTING  -> Tone.Warning
        SensorMaturity.UNTESTED -> Tone.Warning
    })
}

@Composable
private fun ComingSoonRow(option: SensorOption) {
    val name = if (option.unavailableOnDevice)
        stringResource(R.string.setup_label_with_note, option.variant.label(), stringResource(R.string.setup_unavailable_on_device))
    else option.variant.label()
    Row(Modifier.fillMaxWidth().heightIn(min = 40.dp), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Spacing.sm)) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(Spacing.xxs)) {
            Text(name, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
            option.variant.region?.let {
                Text(stringResource(it.nameRes), style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

@Composable
private fun ColumnScope.InstructionsStep(
    type: DataSourceType,
    notice: ScanNotice?,
    onContinue: () -> Unit,
    onEnterSerial: () -> Unit = {}
) {
    val smartGuide = type == DataSourceType.ACCU_CHEK_SMARTGUIDE
    val eco = type.isSibionicsEco
    StepIcon(Icons.Default.QrCodeScanner)
    StepHeader(
        stringResource(when { smartGuide -> R.string.setup_package_title_smartguide; eco -> R.string.setup_package_title_eco; else -> R.string.setup_package_title }),
        stringResource(when { smartGuide -> R.string.setup_package_body_smartguide; eco -> R.string.setup_package_body_eco; else -> R.string.setup_package_body })
    )
    // Sensor ainda não validado em sensor real: dizer antes de parear, não depois (regra 6).
    if (eco) {
        GluCallout(stringResource(R.string.setup_eco_unproven), tone = Tone.Warning)
    } else if (SensorVariantCatalog.defaultFor(type).maturity != SensorMaturity.WORKS) {
        GluCallout(stringResource(R.string.setup_unvalidated_warning), tone = Tone.Warning)
    }
    notice?.let {
        GluCallout(stringResource(when (it) {
            ScanNotice.PERMISSION_DENIED -> R.string.setup_notice_permission
            ScanNotice.SCAN_CANCELLED -> R.string.setup_notice_cancelled
            ScanNotice.CAMERA_FAILED -> R.string.setup_notice_camera
            ScanNotice.ECO_NEEDS_TRANSMITTER -> R.string.setup_notice_eco_needs_transmitter
            ScanNotice.ECO_NEEDS_SENSOR -> R.string.setup_notice_eco_needs_sensor
            ScanNotice.ECO_SENSOR_AGAIN -> R.string.setup_notice_eco_sensor_again
            ScanNotice.ECO_TRANSMITTER_AGAIN -> R.string.setup_notice_eco_transmitter_again
            ScanNotice.ECO_IS_GS1 -> R.string.setup_notice_eco_is_gs1
            ScanNotice.ECO_IS_SIBIONICS_2 -> R.string.setup_notice_eco_is_sibionics2
            ScanNotice.ECO_UNREADABLE -> R.string.setup_notice_eco_unreadable
        }), tone = when (it) {
            ScanNotice.SCAN_CANCELLED, ScanNotice.ECO_NEEDS_TRANSMITTER, ScanNotice.ECO_NEEDS_SENSOR -> Tone.Info
            else -> Tone.Warning
        }, announce = true)
    }
    Button(onClick = onContinue, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
        Text(stringResource(R.string.setup_package_cta), textAlign = TextAlign.Center)
    }
    Text(stringResource(R.string.setup_package_hint), style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant)
    // SmartGuide: o serial impresso (SN) basta para achar o sensor — saída para embalagem ilegível.
    if (smartGuide) {
        TextButton(onClick = onEnterSerial, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
            Text(stringResource(R.string.setup_type_serial_cta), textAlign = TextAlign.Center)
        }
    }
}

/** Smart 2.0: aproximar o celular e procurar (o sensor se identifica pelo nome), ou digitar o serial. */
@Composable
private fun ColumnScope.NearbyStep(onSearchNearby: () -> Unit, onEnterSerial: () -> Unit) {
    StepIcon(Icons.Default.BluetoothSearching)
    StepHeader(stringResource(R.string.setup_nearby_title), stringResource(R.string.setup_nearby_body))
    Button(onClick = onSearchNearby, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
        Text(stringResource(R.string.setup_nearby_cta), textAlign = TextAlign.Center)
    }
    TextButton(onClick = onEnterSerial, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
        Text(stringResource(R.string.setup_type_serial_cta), textAlign = TextAlign.Center)
    }
}

/** Os Smart 2.0 por perto, um botão por número de série: o mais forte pode ser o de outra pessoa. */
@Composable
private fun ColumnScope.ChooseNearbyStep(found: List<NearbySensor>, onChoose: (NearbySensor) -> Unit, onSearchAgain: () -> Unit, onCancel: () -> Unit) {
    StepIcon(Icons.Default.BluetoothSearching)
    StepHeader(stringResource(R.string.setup_nearby_choose_title), stringResource(R.string.setup_nearby_choose_body))
    found.forEach { sensor ->
        Button(onClick = { onChoose(sensor) }, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
            Text(stringResource(R.string.setup_nearby_choose_cta, sensor.serial), textAlign = TextAlign.Center)
        }
    }
    OutlinedButton(onClick = onSearchAgain, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
        Text(stringResource(R.string.setup_nearby_again), textAlign = TextAlign.Center)
    }
    TextButton(onClick = onCancel, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
        Text(stringResource(R.string.settings_cancel), textAlign = TextAlign.Center)
    }
}

@Composable
private fun ColumnScope.SerialStep(
    invalid: Boolean, onSerialEntered: (String) -> Unit, onCancel: () -> Unit,
    medLev: Boolean = false, dexcom: Boolean = false,
) {
    var text by rememberSaveable { mutableStateOf("") }
    StepIcon(Icons.Default.Keyboard)
    StepHeader(stringResource(if (dexcom) R.string.setup_serial_title_g6 else R.string.setup_serial_title),
        stringResource(when { dexcom -> R.string.setup_serial_body_g6; medLev -> R.string.setup_serial_body_medlev; else -> R.string.setup_serial_body }))
    OutlinedTextField(
        value = text,
        onValueChange = { v -> text = v.uppercase().filter { it.isLetterOrDigit() || (!dexcom && it == '-') }.take(if (dexcom) 6 else 23) },
        label = { Text(stringResource(if (dexcom) R.string.setup_serial_label_g6 else R.string.setup_serial_label)) },
        singleLine = true,
        isError = invalid,
        supportingText = if (invalid) { { Text(stringResource(when {
            dexcom -> R.string.setup_serial_invalid_g6; medLev -> R.string.setup_serial_invalid_medlev; else -> R.string.setup_serial_invalid
        })) } } else null,
        keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Characters, keyboardType = KeyboardType.Ascii),
        modifier = Modifier.fillMaxWidth()
    )
    Button(onClick = { onSerialEntered(text) }, enabled = text.isNotBlank(),
        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
        Text(stringResource(R.string.setup_continue))
    }
    OutlinedButton(onClick = onCancel, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.setup_cancel)) }
}

/**
 * PT-3 — Dexcom G7: código de pareamento de 4 dígitos, com o aviso de que o G7 precisa estar
 * pareado pelo app oficial neste celular. (O G6 usa o [SerialStep] com o Transmitter ID.)
 */
@Composable
private fun ColumnScope.DexcomCodeStep(type: DataSourceType, invalid: Boolean, onCode: (String) -> Unit, onCancel: () -> Unit) {
    var text by rememberSaveable(type) { mutableStateOf("") }
    StepIcon(Icons.Default.Keyboard)
    StepHeader(stringResource(R.string.setup_g7_title), stringResource(R.string.setup_g7_body))
    GluCallout(stringResource(R.string.setup_unvalidated_warning), tone = Tone.Warning)
    GluCallout(stringResource(R.string.setup_g7_official_app), tone = Tone.Info)
    OutlinedTextField(
        value = text,
        onValueChange = { v -> text = v.filter(Char::isDigit).take(4) },
        label = { Text(stringResource(R.string.setup_g7_label)) },
        singleLine = true,
        isError = invalid,
        supportingText = if (invalid) { { Text(stringResource(R.string.setup_g7_invalid)) } } else null,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
        modifier = Modifier.fillMaxWidth()
    )
    Button(onClick = { onCode(text) }, enabled = text.isNotBlank(), modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
        Text(stringResource(R.string.setup_continue))
    }
    OutlinedButton(onClick = onCancel, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.setup_cancel)) }
}

/** PIN da tampa do aplicador + aviso de "um celular por vez" (o sensor só aceita um pareamento). */
@Composable
private fun ColumnScope.PinStep(state: SetupState.EnteringPin, onPinEntered: (String) -> Unit, onCancel: () -> Unit) {
    var pin by rememberSaveable { mutableStateOf("") }
    StepIcon(Icons.Default.Password)
    StepHeader(stringResource(R.string.setup_pin_title), stringResource(R.string.setup_pin_body, state.code.serial))
    state.expiry?.takeIf { it.isBefore(LocalDate.now()) }?.let { expiry ->
        GluCallout(stringResource(R.string.setup_pin_expired,
            expiry.format(DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM))), tone = Tone.Warning, announce = true)
    }
    GluCallout(stringResource(R.string.setup_pin_one_phone), tone = Tone.Info)
    OutlinedTextField(
        value = pin,
        onValueChange = { v -> pin = v.filter(Char::isDigit).take(6) },
        label = { Text(stringResource(R.string.setup_pin_label)) },
        singleLine = true,
        isError = state.invalid,
        supportingText = if (state.invalid) { { Text(stringResource(R.string.setup_pin_invalid)) } } else null,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
        modifier = Modifier.fillMaxWidth()
    )
    Button(onClick = { onPinEntered(pin) }, enabled = pin.length == 6,
        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
        Text(stringResource(R.string.setup_pin_cta))
    }
    OutlinedButton(onClick = onCancel, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.setup_cancel)) }
}

@Composable
private fun ColumnScope.WaitingStep(icon: ImageVector, title: String, body: String, onCancel: (() -> Unit)?) {
    StepIcon(icon)
    StepHeader(title, body)
    LinearProgressIndicator(Modifier.fillMaxWidth())
    if (onCancel != null) {
        OutlinedButton(onClick = onCancel, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.setup_cancel)) }
    }
}

/** GS1 Eco: iniciar um sensor novo ou só ler o que já está em uso. */
@Composable
private fun ColumnScope.EcoNewOrInUseStep(sensorCode: String, onStartNew: () -> Unit, onInUse: () -> Unit) {
    StepIcon(Icons.Outlined.Sensors)
    StepHeader(stringResource(R.string.setup_eco_which_title), stringResource(R.string.setup_eco_which_body, sensorCode))
    if (EcoSensorCode.sensitivity(sensorCode) == null) GluCallout(stringResource(R.string.setup_eco_no_sensitivity), tone = Tone.Warning)
    Button(onClick = onStartNew, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
        Text(stringResource(R.string.setup_eco_start_new), textAlign = TextAlign.Center)
    }
    OutlinedButton(onClick = onInUse, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
        Text(stringResource(R.string.setup_eco_in_use), textAlign = TextAlign.Center)
    }
    Text(stringResource(R.string.setup_eco_in_use_hint), style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant)
}

/** GS1 Eco: encerrar o sensor anterior não tem volta, então o botão diz exatamente o que faz. */
@Composable
private fun ColumnScope.EcoEndOldStep(oldStartSecs: Long, onEnd: () -> Unit, onKeep: () -> Unit) {
    StepIcon(Icons.Default.ErrorOutline, tone = Tone.Warning)
    StepHeader(stringResource(R.string.setup_eco_end_title),
        if (oldStartSecs > 0) stringResource(R.string.setup_eco_end_body, Instant.ofEpochSecond(oldStartSecs)
            .atZone(ZoneId.systemDefault()).format(DateTimeFormatter.ofLocalizedDateTime(FormatStyle.MEDIUM, FormatStyle.SHORT)))
        else stringResource(R.string.setup_eco_end_body_unknown))
    Button(onClick = onEnd, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
        colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error, contentColor = MaterialTheme.colorScheme.onError)) {
        Text(stringResource(R.string.setup_eco_end_confirm), textAlign = TextAlign.Center)
    }
    OutlinedButton(onClick = onKeep, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
        Text(stringResource(R.string.setup_eco_end_keep), textAlign = TextAlign.Center)
    }
}

@Composable
private fun ColumnScope.ReadyStep(
    warmupMinutes: Int, onDone: () -> Unit, connectedOnly: Boolean = false,
    /** Sensor cujo intervalo não é de 5 min (Smart 2.0): "já medindo" sem prometer o ritmo. */
    measuringNoInterval: Boolean = false,
    /** Plano 27: a leitura vem de outro app — chega quando ele atualizar. */
    viaApp: Boolean = false,
    /** GS1 Eco: a glicemia só aparece depois do histórico inteiro. */
    eco: Boolean = false,
    /** A etiqueta não deixa calcular: não prometer glicemia. */
    noGlucose: Boolean = false,
    /** Ajuste fino recuperado da conta: muda todas as leituras, então a pessoa precisa saber. */
    fineTune: Double? = null
) {
    StepIcon(Icons.Default.CheckCircle, tone = Tone.Success)
    StepHeader(stringResource(R.string.setup_ready_title),
        when {
            viaApp -> stringResource(R.string.setup_ready_body_app)
            noGlucose -> stringResource(R.string.setup_ready_body_eco_no_glucose)
            eco && warmupMinutes == 0 -> stringResource(R.string.setup_ready_body_eco)
            connectedOnly -> stringResource(R.string.setup_ready_body_connected)
            warmupMinutes > 0 -> stringResource(R.string.setup_ready_body, warmupMinutes)
            measuringNoInterval -> stringResource(R.string.setup_ready_body_measuring)
            else -> stringResource(R.string.setup_ready_body_now)
        })
    fineTune?.let {
        GluCallout(stringResource(R.string.setup_ready_fine_tune_body, factorText(it)), tone = Tone.Info,
            title = stringResource(R.string.setup_ready_fine_tune_title))
    }
    Button(onClick = onDone, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
        Text(stringResource(R.string.setup_ready_cta))
    }
}

@Composable
private fun ColumnScope.FailedStep(
    reason: FailureReason, onRetry: () -> Unit, onAdvanced: (() -> Unit)?, onBluetoothSettings: () -> Unit, onLocationSettings: () -> Unit
) {
    StepIcon(Icons.Default.ErrorOutline, tone = Tone.Danger)
    StepHeader(
        title = stringResource(when (reason) {
            FailureReason.INVALID_CODE          -> R.string.setup_error_code_title
            FailureReason.SENSOR_NOT_FOUND      -> R.string.setup_error_notfound_title
            FailureReason.BLUETOOTH_UNAVAILABLE -> R.string.setup_error_bluetooth_title
            FailureReason.LOCATION_OFF          -> R.string.setup_error_location_title
            FailureReason.BLUETOOTH_PERMISSION  -> R.string.setup_error_permission_title
            FailureReason.PAIRING_FAILED        -> R.string.setup_error_pairing_title
            FailureReason.PAIRING_TIMEOUT       -> R.string.setup_error_pairing_timeout_title
            FailureReason.WRONG_TRANSMITTER_ID  -> R.string.setup_error_g6_id_title
            FailureReason.WRONG_G7_CODE         -> R.string.dexcom_g7_warn_wrong_code_title
            FailureReason.ECO_NOT_FOUND         -> R.string.setup_error_eco_notfound_title
            FailureReason.ECO_REFUSED           -> R.string.setup_error_eco_refused_title
            FailureReason.ECO_START_REFUSED     -> R.string.setup_error_eco_start_title
            FailureReason.ECO_OLD_ENDED         -> R.string.setup_error_eco_ended_title
            FailureReason.ECO_START_EXPIRED     -> R.string.setup_error_eco_expired_title
            FailureReason.G7_NOT_PAIRED         -> R.string.setup_g7_not_paired_title
            FailureReason.UNKNOWN               -> R.string.setup_error_unknown_title
        }),
        body = stringResource(when (reason) {
            FailureReason.INVALID_CODE          -> R.string.setup_error_code_body
            FailureReason.SENSOR_NOT_FOUND      -> R.string.setup_error_notfound_body
            FailureReason.BLUETOOTH_UNAVAILABLE -> R.string.setup_error_bluetooth_body
            FailureReason.LOCATION_OFF          -> R.string.setup_error_location_body
            FailureReason.BLUETOOTH_PERMISSION  -> R.string.setup_error_permission_body
            FailureReason.PAIRING_FAILED        -> R.string.setup_error_pairing_body
            FailureReason.PAIRING_TIMEOUT       -> R.string.setup_error_pairing_timeout_body
            FailureReason.WRONG_TRANSMITTER_ID  -> R.string.setup_error_g6_id_body
            FailureReason.WRONG_G7_CODE         -> R.string.dexcom_g7_warn_wrong_code_body
            FailureReason.ECO_NOT_FOUND         -> R.string.setup_error_eco_notfound_body
            FailureReason.ECO_REFUSED           -> R.string.setup_error_eco_refused_body
            FailureReason.ECO_START_REFUSED     -> R.string.setup_error_eco_start_body
            FailureReason.ECO_OLD_ENDED         -> R.string.setup_error_eco_ended_body
            FailureReason.ECO_START_EXPIRED     -> R.string.setup_error_eco_expired_body
            FailureReason.G7_NOT_PAIRED         -> R.string.setup_g7_not_paired_body
            FailureReason.UNKNOWN               -> R.string.setup_error_unknown_body
        })
    )
    // Bluetooth desligado: atalho para os ajustes do Bluetooth (L19).
    if (reason == FailureReason.BLUETOOTH_UNAVAILABLE) {
        OutlinedButton(onClick = onBluetoothSettings, modifier = Modifier.fillMaxWidth()) {
            Text(stringResource(R.string.setup_open_bluetooth_settings), textAlign = TextAlign.Center)
        }
    }
    if (reason == FailureReason.LOCATION_OFF) {
        OutlinedButton(onClick = onLocationSettings, modifier = Modifier.fillMaxWidth()) {
            Text(stringResource(R.string.setup_open_location_settings), textAlign = TextAlign.Center)
        }
    }
    Button(onClick = onRetry, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
        Text(stringResource(if (reason == FailureReason.BLUETOOTH_PERMISSION) R.string.setup_allow_and_retry else R.string.setup_try_again))
    }
    if (onAdvanced != null) OutlinedButton(onClick = onAdvanced, modifier = Modifier.fillMaxWidth()) {
        Text(stringResource(R.string.setup_advanced_link), textAlign = TextAlign.Center)
    }
}

/** Ilustração do passo: ícone num círculo no tom (primário por padrão). */
@Composable
private fun StepIcon(icon: ImageVector, tone: Tone = Tone.Info) {
    val (bg, fg) = when (tone) {
        Tone.Danger -> MaterialTheme.colorScheme.errorContainer to MaterialTheme.colorScheme.onErrorContainer
        Tone.Success -> MaterialTheme.colorScheme.secondaryContainer to MaterialTheme.colorScheme.onSecondaryContainer
        else -> MaterialTheme.colorScheme.primaryContainer to MaterialTheme.colorScheme.onPrimaryContainer
    }
    Box(Modifier.padding(top = Spacing.xs).size(72.dp).clip(CircleShape).background(bg), contentAlignment = Alignment.Center) {
        Icon(icon, contentDescription = null, modifier = Modifier.size(40.dp), tint = fg)
    }
}

/**
 * O usuário fechou o leitor de código. O Google entrega isso como falha: no S23 FE (18/10/2026,
 * play-services-code-scanner 16.1.0) o "voltar" chega como MlKitException INTERNAL (13, "Failed to
 * scan code"); versões novas usam CODE_SCANNER_CANCELLED (201).
 */
internal fun Exception.isScannerCancelled(): Boolean =
    (this as? MlKitException)?.errorCode.let { it == MlKitException.CODE_SCANNER_CANCELLED || it == MlKitException.INTERNAL }

/**
 * Plano 27, A4 — fonte "App oficial do sensor": 1) liberar o acesso a notificações (com o caminho da
 * "configuração restrita" do Android 13+, que trava quem instalou fora da Play Store); 2) escolher o
 * app oficial entre os instalados da lista fixa. Aviso honesto antes de concluir.
 */
@Composable
private fun ColumnScope.NotificationAppStep(
    ui: AppBridgeUi,
    onOpenAccess: () -> Unit,
    onOpenAppInfo: () -> Unit,
    onSelectApp: (String) -> Unit,
    onFinish: () -> Unit,
    onCancel: () -> Unit
) {
    StepIcon(Icons.Outlined.NotificationsActive)
    StepHeader(stringResource(R.string.setup_app_title), stringResource(R.string.setup_app_body))
    GluCallout(stringResource(R.string.setup_app_disclaimer), tone = Tone.Info)
    if (SensorVariantCatalog.defaultFor(DataSourceType.NOTIFICATION_APP).maturity != SensorMaturity.WORKS) {
        GluCallout(stringResource(R.string.setup_app_testing_warning), tone = Tone.Warning)
    }
    GluSection(stringResource(R.string.setup_app_access_section)) {
        GluCard {
            if (ui.accessGranted) {
                StatusBadge(stringResource(R.string.setup_app_access_granted), tone = Tone.Success, icon = Icons.Default.CheckCircle)
            } else {
                Text(stringResource(R.string.setup_app_access_body), style = MaterialTheme.typography.bodyMedium)
                Button(onClick = onOpenAccess, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                    Text(stringResource(R.string.notif_access_open), textAlign = TextAlign.Center)
                }
                if (NotificationAccess.restrictedSettingsApply) {
                    Text(stringResource(R.string.setup_app_restricted_title), style = MaterialTheme.typography.titleSmall)
                    Text(stringResource(R.string.setup_app_restricted_body), style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                    TextButton(onClick = onOpenAppInfo, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                        Text(stringResource(R.string.setup_app_open_app_info), textAlign = TextAlign.Center)
                    }
                }
            }
        }
    }
    GluSection(stringResource(R.string.setup_app_choose_section)) {
        GluCard {
            when {
                !ui.loaded -> ListSkeleton(rows = 2)
                ui.apps.isEmpty() -> {
                    Text(stringResource(R.string.setup_app_none), style = MaterialTheme.typography.bodyMedium)
                    Text(stringResource(R.string.setup_app_supported, SUPPORTED_FAMILIES), style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                else -> Column(Modifier.selectableGroup()) {
                    ui.apps.forEach { app ->
                        RadioRow(app.label, ui.selected == app.pkg, { onSelectApp(app.pkg) },
                            description = app.family?.display?.takeIf { it != app.label })
                    }
                }
            }
        }
    }
    Button(onClick = onFinish, enabled = ui.accessGranted && ui.selected != null,
        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
        Text(stringResource(R.string.setup_app_finish), textAlign = TextAlign.Center)
    }
    if (!ui.accessGranted || ui.selected == null) {
        Text(stringResource(if (!ui.accessGranted) R.string.setup_app_need_access else R.string.setup_app_need_choice),
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    OutlinedButton(onClick = onCancel, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.setup_cancel)) }
}

/** Plano 27, A7 — Juggluco/xDrip+ mandando o broadcast para o GluView: só instruções e concluir. */
@Composable
private fun ColumnScope.BroadcastStep(ownPackage: String, onFinish: () -> Unit, onCancel: () -> Unit) {
    StepIcon(Icons.Outlined.SettingsInputAntenna)
    StepHeader(stringResource(R.string.setup_broadcast_title), stringResource(R.string.setup_broadcast_body))
    GluCallout(stringResource(R.string.setup_broadcast_untested), tone = Tone.Warning)
    GluSection(stringResource(R.string.setup_broadcast_juggluco_title)) {
        GluCard { Text(stringResource(R.string.setup_broadcast_juggluco_body), style = MaterialTheme.typography.bodyMedium) }
    }
    GluSection(stringResource(R.string.setup_broadcast_xdrip_title)) {
        GluCard { Text(stringResource(R.string.setup_broadcast_xdrip_body, ownPackage), style = MaterialTheme.typography.bodyMedium) }
    }
    Button(onClick = onFinish, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
        Text(stringResource(R.string.setup_app_finish), textAlign = TextAlign.Center)
    }
    OutlinedButton(onClick = onCancel, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.setup_cancel)) }
}

/** Nomes da lista fixa, para quem não tem nenhum app instalado saber o que é aceito. */
private val SUPPORTED_FAMILIES: String =
    NotificationAppCatalog.Family.entries.filter { it != NotificationAppCatalog.Family.SHELL }.joinToString(", ") { it.display }
