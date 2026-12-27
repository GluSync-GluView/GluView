package com.gluview.app.ui.screen.sensorscan

import android.content.Context
import android.content.Intent
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.gluview.app.R
import com.gluview.app.alert.AlertManager
import com.gluview.app.data.datastore.AppPreferences
import com.gluview.app.data.repository.SensorHistoryRepository
import com.gluview.app.data.sensor.SensorCode
import com.gluview.app.data.sensor.SibionicsIdentityMatcher
import com.gluview.app.data.sibionics.FineTuneProposal
import com.gluview.app.data.sibionics.FineTuneRefusal
import com.gluview.app.data.sibionics.FineTuneResult
import com.gluview.app.data.sibionics.SibionicsBleManager
import com.gluview.app.data.sibionics.SibionicsFineTuner
import com.gluview.app.data.sibionics.SibionicsQrParser
import com.gluview.app.data.sibionics.SibionicsStatusHolder
import com.gluview.app.data.source.DataSourceType
import com.gluview.app.service.GluSyncService
import com.gluview.app.service.ServiceWatchdogWorker
import com.gluview.app.service.restartReadingService
import com.gluview.app.util.GlucoseUnit
import com.gluview.app.util.TimeFormat
import com.gluview.app.util.UiText
import com.gluview.app.util.formatGlucoseWithUnit
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import javax.inject.Inject

private const val MMOL_TO_MGDL = 18.0182

data class FoundDevice(val name: String?, val mac: String, val rssi: Int)

data class SensorScanUiState(
    val scanning: Boolean          = false,
    val devices: List<FoundDevice> = emptyList(),
    val serial: String             = "",
    val customerId: String         = "",
    val savedMac: String           = "",
    val savedSerial: String        = "",
    val savedCustomerId: String    = "",
    val saved: Boolean             = false,
    val restarted: Boolean         = false, // a leitura voltou depois de salvar
    val forgotten: Boolean         = false,
    val reconnected: Boolean       = false,
    val scanError: UiText?         = null,
    // Calibração
    val lastRawMmol: Double        = 0.0,   // glicemia bruta do algoritmo (sem calibração)
    val lastRawAtMs: Long          = 0L,    // hora em que ela foi medida
    val calFactor: Double          = 0.0,   // fator atual (0 = não calibrado)
    val calibrated: Boolean        = false, // pulso de UI após calibrar
    val fineTuneProposal: FineTuneProposal? = null, // esperando a pessoa confirmar
    val fineTuneRefusal: UiText?   = null,  // por que o último valor não pôde ser usado
    val unit: GlucoseUnit          = GlucoseUnit.MG_DL,
    val timeFormat: TimeFormat     = TimeFormat.H24,
    val showHelp: Boolean          = false,
    // Vieram da aba Sensor na 1.8.9 (o histórico de sensores fez o caminho contrário): só
    // aparecem com o Sibionics chinês (v1.1.2), o único que tem leitura confirmada e o GS2.
    val dataSource: String         = "",
    /** Modelo escolhido no assistente, ainda não salvo. null = o da fonte atual. */
    val type: DataSourceType?      = null,
    val displayMode: String        = "",
    val reuseTransmitter: Boolean  = false
)

@HiltViewModel
class SensorScanViewModel @Inject constructor(
    private val bleManager: SibionicsBleManager,
    private val preferences: AppPreferences,
    private val statusHolder: SibionicsStatusHolder,
    private val sensorHistory: SensorHistoryRepository,
    private val fineTuner: SibionicsFineTuner,
    private val alertManager: AlertManager,
    @ApplicationContext private val context: Context
) : ViewModel() {

    private val _state = MutableStateFlow(SensorScanUiState())
    val uiState: StateFlow<SensorScanUiState> = _state.asStateFlow()

    init {
        // Pre-popula campos com valores salvos
        viewModelScope.launch {
            val savedS  = preferences.sibionicsSerial.first()
            val savedCid = preferences.sibionicsCustomerId.first()
            _state.update { it.copy(serial = savedS, customerId = savedCid) }
        }
        // Observa MAC/serial/customerId salvos para exibir o "sensor configurado" atual
        viewModelScope.launch {
            combine(
                preferences.sibionicsMac,
                preferences.sibionicsSerial,
                preferences.sibionicsCustomerId
            ) { mac, serial, cid -> Triple(mac, serial, cid) }
            .collect { (mac, serial, cid) ->
                _state.update { it.copy(savedMac = mac, savedSerial = serial, savedCustomerId = cid) }
            }
        }
        // A leitura de fábrica vem do banco, com a hora dela: a da memória não dizia de quando era.
        viewModelScope.launch {
            combine(preferences.sibionicsMac, statusHolder.status.map { it.lastReadingMs }.distinctUntilChanged()) { _, _ -> }
                .collect {
                    val r = fineTuner.latest()
                    _state.update { it.copy(lastRawMmol = (r?.mgDl ?: 0.0) / MMOL_TO_MGDL, lastRawAtMs = r?.atMs ?: 0L) }
                }
        }
        viewModelScope.launch {
            combine(preferences.glucoseUnit, preferences.timeFormat) { u, t -> GlucoseUnit.fromString(u) to TimeFormat.fromString(t) }
                .collect { (unit, format) -> _state.update { it.copy(unit = unit, timeFormat = format) } }
        }
        viewModelScope.launch {
            preferences.sibionicsCalFactor.collect { f ->
                _state.update { it.copy(calFactor = f) }
            }
        }
        viewModelScope.launch {
            combine(
                preferences.dataSource,
                preferences.glucoseDisplayMode,
                preferences.sibionicsReuseTransmitter
            ) { src, mode, reuse -> Triple(src, mode, reuse) }
            .collect { (src, mode, reuse) ->
                _state.update { it.copy(dataSource = src, displayMode = mode, reuseTransmitter = reuse) }
            }
        }
        viewModelScope.launch { sensorHistory.flushPending() }
        // Reenvia períodos que existem só no aparelho — cobre o histórico perdido pelo bug antigo
        // que marcava como sincronizado sem o servidor ter aceitado (ver reconcileWithServer).
        viewModelScope.launch { sensorHistory.reconcileWithServer() }
    }

    fun onDisplayModeChange(id: String) { viewModelScope.launch { preferences.saveGlucoseDisplayMode(id) } }
    fun onReuseTransmitterChange(reuse: Boolean) { viewModelScope.launch { preferences.saveSibionicsReuseTransmitter(reuse) } }

    fun onShowHelp() { _state.update { it.copy(showHelp = true) } }
    fun onDismissHelp() { _state.update { it.copy(showHelp = false) } }

    fun startScan() {
        _state.update { it.copy(scanning = true, devices = emptyList()) }
        val started = bleManager.startScan(
            onFailed = { _state.update { it.copy(scanning = false, scanError = UiText.Res(R.string.sensorscan_scan_failed)) } }
        ) { name, mac, rssi ->
            val found = FoundDevice(name, mac, rssi)
            _state.update { s ->
                val list = s.devices.toMutableList()
                val idx  = list.indexOfFirst { it.mac == mac }
                if (idx >= 0) list[idx] = found else list.add(found)
                s.copy(devices = list.sortedByDescending { it.rssi })
            }
        }
        // L20: Bluetooth desligado — avisa em vez de ficar "procurando" sem procurar nada.
        if (!started) _state.update { it.copy(scanning = false, scanError = UiText.Res(R.string.sensorscan_bluetooth_off)) }
    }

    fun stopScan() {
        bleManager.stopScan()
        _state.update { it.copy(scanning = false) }
    }

    fun onSerialChange(value: String)     { _state.update { it.copy(serial     = value, scanError = null) } }
    fun onCustomerIdChange(value: String) { _state.update { it.copy(customerId = value, scanError = null) } }
    fun clearScanError()                  { _state.update { it.copy(scanError  = null) } }

    fun onScanResult(rawValue: String) {
        val parsed = SibionicsQrParser.parse(rawValue)
        if (parsed != null) {
            _state.update {
                it.copy(
                    customerId = parsed.customerId,
                    serial     = if (parsed.serial.isNotBlank()) parsed.serial else it.serial,
                    scanError  = null
                )
            }
        } else {
            _state.update { it.copy(scanError = UiText.Res(R.string.sensorscan_code_not_recognized)) }
        }
    }

    /** A câmera/leitor do Google nem abriu (antes caía em "código não reconhecido"). */
    fun onScannerUnavailable() { _state.update { it.copy(scanError = UiText.Res(R.string.sensorscan_camera_failed)) } }

    /** Modelo escolhido no assistente, quando a tela veio dele. */
    fun onTypeChosen(id: String?) {
        _state.update { it.copy(type = DataSourceType.fromId(id).takeIf(DataSourceType::isSibionics)) }
    }

    /** A pessoa tocou neste sensor na lista da busca. */
    fun saveSensor(device: FoundDevice) = save(device.mac, device.name)

    /** [radioName]: nome anunciado pelo sensor tocado na lista; null = o endereço já estava salvo. */
    private fun save(mac: String, radioName: String?) {
        viewModelScope.launch {
            val serial     = _state.value.serial.trim()
            val customerId = _state.value.customerId.trim()
            val newCode    = customerId.ifBlank { SibionicsQrParser.connectionCodeFrom(serial) }

            // Detecta sensor DIFERENTE (código mudou) ANTES de sobrescrever.
            val oldSerial = preferences.sibionicsSerial.first()
            val oldCid    = preferences.sibionicsCustomerId.first()
            val oldCode   = oldCid.ifBlank { SibionicsQrParser.connectionCodeFrom(oldSerial) }.trim()

            val type = _state.value.type ?: DataSourceType.fromId(preferences.dataSource.first()).takeIf { it.isSibionics }
            if (type == null) {
                _state.update { it.copy(scanError = UiText.Res(R.string.sensorscan_model_unknown)) }
                return@launch
            }
            // Os campos vêm preenchidos com o código do sensor anterior: tocar num sensor novo sem ler a caixa dele fazia o
            // app medir com a calibração do outro. A regra do nome só é certa no chinês; nos outros vale contra o código antigo.
            val sameBox = radioName.isNullOrBlank() || SibionicsIdentityMatcher().matches(radioName, SensorCode(newCode, serial))
            val leftover = newCode == oldCode && !mac.equals(preferences.sibionicsMac.first(), ignoreCase = true)
            if (!sameBox && (type == DataSourceType.SIBIONICS_CHINES || leftover)) {
                android.util.Log.w("SIBIONICS_SCAN", "saveSensor: '$radioName' não combina com o código $newCode (antigo=$oldCode)")
                _state.update { it.copy(scanError = UiText.Res(R.string.sensorscan_wrong_box)) }
                return@launch
            }

            android.util.Log.d("SIBIONICS_SCAN",
                "saveSensor: mac=$mac nome='$radioName' fonte=${type.id} serial='$serial' customerId='$customerId' code=$newCode (antigo=$oldCode)")
            val isNew = newCode.isNotBlank() && newCode != oldCode
            // oldCode vazio pode ser sensor novo de verdade OU dado local perdido (limpeza de
            // dados/reinstalação) — nesse caso o GluSync ainda tem o sensor "aberto" com o
            // fator de calibração. Reconciliamos antes de decidir se é reset ou reconexão.
            val resumed = if (isNew && oldCode.isBlank()) sensorHistory.findSibionics(newCode) else null

            // Com a leitura parada e numa gravação só: o app fechado no meio não deixa metade de cada sensor.
            var saved = false
            val restarted = restartReadingService(context) {
                when {
                    !isNew          -> Unit
                    // MESMO sensor do servidor — restaura o fator de calibração em vez de zerar.
                    resumed != null -> sensorHistory.adopt(resumed)
                    // Sensor NOVO de verdade → o período dele entra antes da configuração (ver SensorSetupCoordinator).
                    else            -> sensorHistory.startLocal(mac, serial, customerId, type.id)
                }
                // Sensor novo zera o estado do algoritmo e a âncora, para rastrear a deriva desde a
                // ativação (índice ~1) e bater no Sugar Joy nativamente.
                preferences.saveSibionicsSetup(mac, serial, customerId, radioName, type.id, newSensor = isNew,
                    calFactor = resumed?.fineTune ?: 1.0)
                saved = true
                android.util.Log.d("SIBIONICS_SCAN", "saveSensor: gravado (novo=$isNew, fatorDoServidor=${resumed?.fineTune})")
            }.isSuccess

            _state.update {
                if (saved) it.copy(saved = true, restarted = restarted)
                else it.copy(scanError = UiText.Res(R.string.sensorscan_save_failed))
            }
            // Só com a leitura já religada; vai até o fim mesmo que a pessoa saia da tela.
            if (saved && isNew) withContext(NonCancellable) {
                runCatching { sensorHistory.flushPending(); resumed?.let { sensorHistory.correct(it) } }
            }
        }
    }

    fun clearSaved() { _state.update { it.copy(saved = false) } }

    /**
     * Salva o serial/ID digitados (ou escaneados) MANTENDO o MAC já configurado.
     * Resolve o caso em que o sensor já está conectado e some da lista de scan
     * (sensor conectado não faz advertising), impedindo tocar nele de novo.
     */
    fun saveConfig() {
        val mac = _state.value.savedMac
        if (mac.isBlank()) {
            _state.update { it.copy(scanError = UiText.Res(R.string.sensorscan_no_saved_sensor)) }
            return
        }
        save(mac, radioName = null)
    }

    /** Reconecta ao sensor reiniciando o serviço (sem apagar a configuração). */
    fun reconnectSensor() {
        viewModelScope.launch {
            android.util.Log.d("SIBIONICS_SCAN", "reconnectSensor: reiniciando serviço")
            restartReadingService(context)
            _state.update { it.copy(reconnected = true) }
        }
    }

    fun clearReconnected() { _state.update { it.copy(reconnected = false) } }

    /** Esquece todo o sensor configurado e para o serviço — evita ter de limpar o app. */
    fun forgetSensor() {
        viewModelScope.launch {
            android.util.Log.d("SIBIONICS_SCAN", "forgetSensor: limpando MAC/serial/customerId")
            sensorHistory.endActive()
            preferences.clearSibionicsSensor()
            ServiceWatchdogWorker.cancel(context)
            context.stopService(Intent(context, GluSyncService::class.java))
            alertManager.onReadingStopped()
            _state.update {
                it.copy(serial = "", customerId = "", savedMac = "", savedSerial = "",
                        savedCustomerId = "", devices = emptyList(), forgotten = true)
            }
        }
    }

    fun clearForgotten() { _state.update { it.copy(forgotten = false) } }

    /**
     * Ajuste fino OPCIONAL: fator = ponta de dedo ÷ leitura de fábrica, e a glicemia exibida passa a ser a de
     * fábrica × fator. Sem ele o fator é 1,0 (valor de fábrica, como o Sugar Joy). Aqui só calcula: quem grava é
     * [confirmFineTune], depois de a pessoa ver o que muda, ou a tela mostra por que não dá.
     */
    fun calibrate(refMgdl: Int) {
        viewModelScope.launch {
            when (val r = fineTuner.evaluate(refMgdl)) {
                is FineTuneResult.Ready -> _state.update { it.copy(fineTuneProposal = r.proposal, fineTuneRefusal = null) }
                is FineTuneResult.Refused -> _state.update { it.copy(fineTuneProposal = null, fineTuneRefusal = refusalText(r, it.unit)) }
            }
        }
    }

    fun confirmFineTune() {
        val proposal = _state.value.fineTuneProposal ?: return
        _state.update { it.copy(fineTuneProposal = null) }
        viewModelScope.launch { fineTuner.apply(proposal); _state.update { it.copy(calibrated = true) } }
    }

    fun dismissFineTune() { _state.update { it.copy(fineTuneProposal = null) } }

    private fun refusalText(r: FineTuneResult.Refused, unit: GlucoseUnit): UiText = when (r.reason) {
        FineTuneRefusal.NO_RECENT_READING -> UiText.Res(R.string.cal_rej_nosensor)
        FineTuneRefusal.WARMUP -> UiText.Res(R.string.cal_rej_warmup)
        FineTuneRefusal.FEW_READINGS -> UiText.Res(R.string.fine_tune_few_readings)
        FineTuneRefusal.FAST_CHANGE -> UiText.Res(R.string.cal_rej_fast)
        FineTuneRefusal.TOO_DIFFERENT -> UiText.Res(R.string.fine_tune_too_different, formatGlucoseWithUnit(Math.rint(r.reading?.mgDl ?: 0.0), unit))
    }

    fun clearCalibrated() { _state.update { it.copy(calibrated = false) } }

    /** Restaura o valor de fábrica (fator 1.0). */
    fun resetCalibration() {
        viewModelScope.launch {
            fineTuner.reset()
            _state.update { it.copy(calibrated = true, fineTuneRefusal = null) }
        }
    }

    override fun onCleared() {
        super.onCleared()
        bleManager.stopScan()
    }
}
