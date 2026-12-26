package com.gluview.app.ui.screen.libre2

import android.content.Context
import android.content.Intent
import android.nfc.Tag
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.gluview.app.alert.AlertManager
import com.gluview.app.data.datastore.AppPreferences
import com.gluview.app.data.libre2.Libre2EuCalibrationEntry
import com.gluview.app.data.libre2.Libre2EuCalibrator
import com.gluview.app.data.libre2.Libre2EuScanOutcome
import com.gluview.app.data.libre2.Libre2History
import com.gluview.app.data.libre2.Libre2Native
import com.gluview.app.data.libre2.Libre2NfcActivator
import com.gluview.app.data.libre2.Libre2Reading
import com.gluview.app.data.libre2.libre2EuArrow
import com.gluview.app.data.libre2.libre2OldestStart
import com.gluview.app.data.libre2.Libre2NfcController
import com.gluview.app.data.repository.GlucoseRepository
import com.gluview.app.data.sensor.BluetoothAccess
import com.gluview.app.data.sibionics.SibionicsSensorStatus
import com.gluview.app.data.sibionics.SibionicsStatusHolder
import com.gluview.app.data.source.DataSourceType
import com.gluview.app.service.GluSyncService
import com.gluview.app.service.ServiceWatchdogWorker
import com.gluview.app.service.restartReadingService
import com.gluview.app.util.GlucoseUnit
import com.gluview.app.util.TimeFormat
import com.gluview.app.util.formatGlucoseWithUnit
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import javax.inject.Inject

data class Libre2ActivationUiState(
    val waitingForTag: Boolean = false,
    val activating: Boolean    = false,
    val activated: Boolean     = false,
    val serial: String         = "",
    val streamingSupported: Boolean = true,
    val savedSerial: String    = "",
    /** Última leitura NFC falhou: fica na tela até tentar de novo (antes um snackbar que sumia).
     *  O texto é o detalhe técnico; a frase traduzida fica na tela. */
    val readFailure: String?    = null,
    /** Libre 2 europeu: o resultado do último encostar (fluxo do Juggluco); fica na tela até o próximo. */
    val euScan: Libre2EuScanUi? = null,
    /** O sensor salvo é europeu (Gen1): a tela mostra a calibração do Juggluco no lugar do atalho para a geral. */
    val isEuSensor: Boolean = false,
    /** Libre 2 europeu: a calibração do Juggluco (opções e pontas de dedo do sensor). */
    val euCalibration: Libre2EuCalibrationUi = Libre2EuCalibrationUi()
)

/** A calibração do Juggluco do Libre 2 europeu, como a tela mostra. */
data class Libre2EuCalibrationUi(
    val active: Boolean = false,
    val slope: Boolean = true,
    /** Pontas de dedo do Diário deste sensor, da mais nova para a mais antiga. */
    val entries: List<Libre2EuCalibrationEntry> = emptyList(),
    val unit: GlucoseUnit = GlucoseUnit.MG_DL,
    val timeFormat: TimeFormat = TimeFormat.H24
)

/** O que a tela mostra depois de encostar um Libre 2 europeu: um [Libre2EuScanOutcome] já formatado. */
data class Libre2EuScanUi(
    val kind: Libre2EuScanOutcome.Kind,
    /** Glicemia na unidade do usuário ("135 mg/dL"), em [Libre2EuScanOutcome.Kind.GLUCOSE]. */
    val glucoseText: String = "",
    /** Com a calibração do Juggluco: o valor sem ela, quando diferente (o Juggluco mostra os dois). */
    val uncalibratedText: String = "",
    /** [Libre2EuScanOutcome.Kind.WARMUP]: minutos até a primeira glicemia. */
    val warmupMinutes: Int = 0,
    /** Código da Abbott em "Troque o sensor" (365 ou 368). */
    val replaceCode: Int = 0,
    /** O Bluetooth do sensor foi ligado agora. */
    val streamingEnabled: Boolean = false,
    /** Tentou ligar o Bluetooth do sensor e ele não confirmou. */
    val streamingFailed: Boolean = false,
    /** O sensor não tem transmissão por Bluetooth. */
    val noStreaming: Boolean = false,
    /** Não é o sensor que o GluView acompanha: a glicemia só aparece aqui. */
    val notFollowed: Boolean = false
)

internal fun Libre2EuScanOutcome.toUi(unit: GlucoseUnit, calibratedMgdl: Int? = null, notFollowed: Boolean = false) = Libre2EuScanUi(
    kind = kind,
    glucoseText = reading?.let { formatGlucoseWithUnit((calibratedMgdl ?: it.mgdl).toDouble(), unit) }.orEmpty(),
    uncalibratedText = reading?.takeIf { calibratedMgdl != null && calibratedMgdl != it.mgdl }
        ?.let { formatGlucoseWithUnit(it.mgdl.toDouble(), unit) }.orEmpty(),
    warmupMinutes = warmupMinutesLeft,
    replaceCode = replaceCode,
    streamingEnabled = streamingEnabled,
    streamingFailed = streamingFailed,
    noStreaming = noStreaming,
    notFollowed = notFollowed
)

/**
 * Ativação por NFC do FreeStyle Libre 2 Plus. A calibração por ponta de dedo é a geral ("Calibração e
 * suavização"); só o europeu tem a do Juggluco aqui. Liga o reader-mode via [Libre2NfcController]; ao encostar o sensor, ativa, salva a
 * sessão, seleciona a fonte LIBRE2_PLUS e (re)inicia o serviço.
 */
@HiltViewModel
class Libre2ActivationViewModel @Inject constructor(
    private val controller: Libre2NfcController,
    private val activator: Libre2NfcActivator,
    private val preferences: AppPreferences,
    private val repository: GlucoseRepository,
    private val statusHolder: SibionicsStatusHolder,
    @ApplicationContext private val context: Context,
    private val euCalibrator: Libre2EuCalibrator,
    private val history: Libre2History,
    private val alertManager: AlertManager
) : ViewModel() {

    private companion object { const val MMOL_TO_MGDL = 18.0182 }

    private val _state = MutableStateFlow(Libre2ActivationUiState())
    val uiState: StateFlow<Libre2ActivationUiState> = _state.asStateFlow()

    private var nfcJob: Job? = null
    /** Libre 2 europeu novo, encostado e ainda não ativado: o próximo toque no botão é a confirmação. */
    private var newSensorUid: String? = null

    init {
        viewModelScope.launch {
            preferences.libre2Serial.collect { s -> _state.update { it.copy(savedSerial = s) } }
        }
        // Libre 2 europeu: calibração do Juggluco (só refeita quando o sensor salvo é europeu).
        viewModelScope.launch {
            preferences.libre2Gen.collect { g ->
                _state.update { it.copy(isEuSensor = g == 1) }
                if (g == 1) withContext(Dispatchers.IO) { euCalibrator.refresh() }
            }
        }
        viewModelScope.launch {
            combine(euCalibrator.state, preferences.glucoseUnit, preferences.timeFormat) { cal, unit, time ->
                Libre2EuCalibrationUi(cal.active, cal.slope, cal.entries, GlucoseUnit.fromString(unit), TimeFormat.fromString(time))
            }.collect { ui -> _state.update { it.copy(euCalibration = ui) } }
        }
    }

    /** Começa a aguardar o encostar do sensor (liga o reader-mode). */
    fun startNfc() {
        // Aparelho 32 bits: a leitura do Libre 2 usa a biblioteca da Abbott, que só existe em
        // arm64. A tela já mostra o aviso no lugar do botão; esta trava só evita armar o NFC à toa
        // (o activate() falharia com o erro técnico da ponte).
        if (!DataSourceType.LIBRE2_PLUS.isUsableOnThisDevice) return
        if (_state.value.waitingForTag || controller.busy) return
        _state.update { it.copy(waitingForTag = true, readFailure = null, activated = false) }
        _state.update { it.copy(euScan = null) }   // resultado do europeu sai ao encostar de novo
        val activateUid = newSensorUid
        newSensorUid = null
        controller.setReaderMode(true)
        nfcJob?.cancel()
        nfcJob = viewModelScope.launch {
            val tag = controller.tags.first()
            // Sair da tela cancela só a espera. Com o sensor já encostado, isto vai até o fim: parar no meio
            // deixaria a sessão nova sem gravar, ou o serviço parado sem ninguém para religar.
            controller.busy = true
            withContext(NonCancellable) {
                try { onTagScanned(tag, activateUid) } finally { Libre2Native.otherSensorOnNfc = false; controller.busy = false }
            }
        }
    }

    /** Arms NFC automatically only when no Libre sensor is saved yet. */
    fun autoStartNfcIfNeeded() {
        viewModelScope.launch {
            if (preferences.libre2Uid.first().isBlank()) startNfc()
        }
    }

    /** A permissão de Bluetooth chegou com a tela aberta. */
    fun onBluetoothAllowed() { viewModelScope.launch { BluetoothAccess.onAllowed(context, preferences) } }

    /** Cancela a espera pelo sensor. Com o sensor já encostado, a leitura vai até o fim e ela mesma desliga o leitor. */
    fun stopNfc() {
        if (controller.busy) return
        nfcJob?.cancel(); nfcJob = null
        controller.setReaderMode(false)
        _state.update { it.copy(waitingForTag = false) }
    }

    private suspend fun onTagScanned(tag: Tag, activateUid: String?) {
        _state.update { it.copy(waitingForTag = false, activating = true) }
        // Mantém o reader mode ativo durante toda a leitura — desabilitar antes do activate()
        // chama disableReaderMode() na MainActivity e mata a sessão NFC imediatamente.
        val result = withContext(Dispatchers.IO) { activator.activate(tag, activateUid) }
        controller.setReaderMode(false)
        result.onSuccess { session ->
            // Libre 2 europeu: o scan (fluxo do Juggluco) já salvou o que precisava.
            session.eu?.let { onEuScan(it, session.history); return@onSuccess }
            val mac = session.bleMac.ifBlank { preferences.libre2Mac.first() }
            preferences.saveLibre2Session(
                // MAC autoritativo vem do enable-streaming (bleAddress); se ausente, preserva o já descoberto.
                mac = mac,
                serial = session.serial,
                uidHex = session.uidHex,
                patchInfoHex = session.patchInfoHex,
                sessionKeyHex = session.streamingAuthHex,
                calibrationJson = session.calibration.toJson(),
                framHex = session.framHex,
                sensorStartMs = session.sensorStartMs,
                framTimeMs = session.framTimeMs
            )
            // Antes da primeira leitura: a idade e o fim do sensor anterior não podem valer para este.
            if (session.sensorStartMs > 0L) statusHolder.adoptSensor("", session.sensorStartMs)
            session.scanReading?.let { reading ->
                if (reading.mgdl in 20..600) {
                    val nowMs = System.currentTimeMillis()
                    val startMs = session.sensorStartMs.takeIf { it > 0L } ?: libre2OldestStart(nowMs)
                    val ageMin = ((nowMs - startMs) / 60_000L).toInt().coerceAtLeast(0)
                    val mmol = reading.mgdl / MMOL_TO_MGDL
                    statusHolder.onRawMmol(mmol)
                    repository.storeExternalReading(
                        dateMs = nowMs,
                        sgvMgDl = reading.mgdl.toDouble(),
                        arrow = libre2EuArrow(reading.rate),
                        delta = 0,
                        makeCurrent = true,
                        rawMmol = mmol,
                        calibFactor = 1.0,
                        sensorMac = mac,
                        sensorAgeMin = ageMin,
                        confirmed = null,
                        deriveFastDrop = false
                    )
                    statusHolder.onReading(ageMin, startMs, nowMs)
                }
            }
            history.store(session.history, mac)
            preferences.saveDataSource(DataSourceType.LIBRE2_PLUS.id)
            _state.update {
                it.copy(
                    activating = false, activated = true,
                    serial = session.serial,
                    // Sem streaming: aviso fixo na tela (streamingSupported), não mais snackbar.
                    streamingSupported = session.streamingEnabled
                )
            }
            restartReadingService(context)
        }.onFailure { e ->
            _state.update {
                it.copy(activating = false, readFailure = e.message ?: e::class.simpleName.orEmpty())
            }
        }
    }

    /**
     * Libre 2 europeu: guarda a glicemia lida, passa a fonte para o Libre 2 quando o sensor é o
     * acompanhado e mostra o resultado (Juggluco ScanNfcV). O serviço só reinicia quando a sessão do
     * Bluetooth mudou.
     */
    internal suspend fun onEuScan(outcome: Libre2EuScanOutcome, points: List<Pair<Libre2Reading, Long>>) {
        newSensorUid = outcome.uidHex.takeIf { outcome.kind == Libre2EuScanOutcome.Kind.NEW_SENSOR }
        val notFollowed = outcome.reading != null && !isFollowed(outcome)
        val calibrated = outcome.reading?.takeUnless { notFollowed }?.let { storeEuScanReading(it, outcome) }
        if (outcome.activeSensor) history.store(points, preferences.libre2Mac.first(), euCalibrator::calibrate)
        val switchSource = outcome.activeSensor &&
            preferences.dataSource.first() != DataSourceType.LIBRE2_PLUS.id
        if (switchSource) preferences.saveDataSource(DataSourceType.LIBRE2_PLUS.id)
        val unit = GlucoseUnit.fromString(preferences.glucoseUnit.first())
        _state.update {
            it.copy(activating = false, serial = outcome.serial, streamingSupported = true,
                euScan = outcome.toUi(unit, calibrated, notFollowed))
        }
        if (outcome.restartService || switchSource) restartReadingService(context)
    }

    /**
     * O sensor encostado é o da pessoa? O de outra pessoa não vira a glicemia atual nem entra no histórico. Um que não
     * transmite por Bluetooth nunca chega a ser o acompanhado: vale quando não há outro.
     */
    private suspend fun isFollowed(outcome: Libre2EuScanOutcome): Boolean = outcome.activeSensor ||
        outcome.noStreaming && preferences.libre2Uid.first().isBlank() &&
        DataSourceType.fromId(preferences.dataSource.first()) in setOf(DataSourceType.GLUSYNC, DataSourceType.LIBRE2_PLUS)

    /**
     * A glicemia do NFC europeu entra no histórico como a atual (Juggluco guarda cada scan). Devolve a
     * glicemia calibrada quando a calibração do Juggluco está ligada (só no sensor acompanhado).
     */
    private suspend fun storeEuScanReading(reading: Libre2Reading, outcome: Libre2EuScanOutcome): Int? {
        if (reading.mgdl !in 20..600) return null
        val nowMs = System.currentTimeMillis()
        val calibrated = if (outcome.activeSensor) euCalibrator.calibrate(reading.mgdl, nowMs) else null
        val mgdl = calibrated ?: reading.mgdl
        val startMs = outcome.sensorStartMs.takeIf { it > 0L } ?: libre2OldestStart(nowMs)
        val ageMin = ((nowMs - startMs) / 60_000L).toInt().coerceAtLeast(0)
        val mmol = reading.mgdl / MMOL_TO_MGDL
        repository.storeExternalReading(
            dateMs = nowMs,
            sgvMgDl = mgdl.toDouble(),
            arrow = libre2EuArrow(reading.rate),
            delta = 0,
            makeCurrent = true,
            rawMmol = mmol,
            calibFactor = if (calibrated != null) mgdl.toDouble() / reading.mgdl else 1.0,
            sensorMac = if (outcome.activeSensor) preferences.libre2Mac.first() else "",
            sensorAgeMin = ageMin,
            confirmed = null,
            uncalibratedMgDl = calibrated?.let { reading.mgdl.toDouble() }
        )
        if (outcome.activeSensor) {
            statusHolder.onRawMmol(mmol)
            statusHolder.onReading(ageMin, startMs, nowMs)
        }
        return calibrated
    }

    /** Libre 2 europeu: liga ou desliga a calibração do Juggluco. */
    fun setEuCalibrationActive(active: Boolean) {
        viewModelScope.launch(Dispatchers.IO) {
            preferences.saveLibre2EuCalActive(active)
            euCalibrator.refresh()
        }
    }

    /** Libre 2 europeu: "Mudar a inclinação" da calibração do Juggluco. */
    fun setEuCalibrationSlope(slope: Boolean) {
        viewModelScope.launch(Dispatchers.IO) {
            preferences.saveLibre2EuCalSlope(slope)
            euCalibrator.refresh()
        }
    }

    /** Libre 2 europeu: tira ou devolve uma ponta de dedo do Diário à calibração. */
    fun setEuCalibrationExcluded(id: String, excluded: Boolean) {
        viewModelScope.launch(Dispatchers.IO) {
            preferences.setLibre2EuCalExcluded(id, excluded)
            euCalibrator.refresh()
        }
    }

    fun forget() {
        viewModelScope.launch {
            val inUse = preferences.dataSource.first() == DataSourceType.LIBRE2_PLUS.id
            preferences.clearLibre2Sensor()
            // Lendo outro sensor, esquecer o Libre 2 não para a leitura nem mexe no estado do que está em uso.
            if (inUse) {
                ServiceWatchdogWorker.cancel(context)
                context.stopService(Intent(context, GluSyncService::class.java))
                alertManager.onReadingStopped()
                statusHolder.set(SibionicsSensorStatus())
            }
            _state.update { Libre2ActivationUiState() }
        }
    }

    override fun onCleared() {
        super.onCleared()
        stopNfc()
    }
}
