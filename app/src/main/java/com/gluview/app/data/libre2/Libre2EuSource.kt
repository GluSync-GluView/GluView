package com.gluview.app.data.libre2

import android.content.Context
import com.gluview.app.R
import com.gluview.app.data.datastore.AppPreferences
import com.gluview.app.data.repository.GlucoseRepository
import com.gluview.app.data.sensor.ReadingDelta
import com.gluview.app.data.sibionics.SibionicsStatusHolder
import com.gluview.app.notification.NotificationHelper
import com.gluview.app.util.AppLogger
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Glicemias do FreeStyle Libre 2 / 2 Plus EUROPEU ("Gen1", inclui a família 7F) pelo Bluetooth, com o
 * fluxo do Juggluco. O [Libre2Source] passa para cá quando o sensor salvo é europeu (`libre2Gen == 1`);
 * o Gen2 (EUA/Brasil) continua lá, sem mudança.
 *
 * Como no Juggluco:
 *  - o estado do algoritmo da Abbott é o gravado para o sensor (o nativo grava após cada scan, de hora
 *    em hora e ao parar); sem ele não há streaming até um novo NFC;
 *  - cada conexão é desbloqueada com a hora do enable por NFC e um contador ([Libre2EuBleManager]);
 *  - a reconexão é do próprio GATT; aqui só há o aviso por tempo sem glicemia;
 *  - a seta vem da taxa da Abbott ([libre2EuArrow]);
 *  - `bluetoothOn` (streamingIsEnabled) vira 1 a cada glicemia e 0 quando o sensor recusa o streaming;
 *    sensor dado como terminado (`finished`) não é procurado.
 *
 * Sem sensor europeu no projeto: sem teste com sensor real.
 */
@Singleton
class Libre2EuSource @Inject constructor(
    private val ble: Libre2EuBleManager,
    private val repository: GlucoseRepository,
    private val statusHolder: SibionicsStatusHolder,
    private val preferences: AppPreferences,
    private val notificationHelper: NotificationHelper,
    private val appLogger: AppLogger,
    @ApplicationContext private val context: Context,
    private val calibrator: Libre2EuCalibrator,
    private val history: Libre2History
) : Libre2EuBleManager.Listener {

    private companion object {
        const val LOG = "LIBRE2_EU_SRC"
        val PLAUSIBLE_MGDL = 20..600
        /** Prazo para gravar o contador de desbloqueio; passado ele, a conexão segue assim mesmo. */
        const val UNLOCK_SAVE_MS = 1_000L
        /** Sem glicemia por este tempo → aviso de sensor desconectado (o GATT segue tentando). */
        val NO_READING_WARN_MS = TimeUnit.MINUTES.toMillis(60)
        const val MMOL_TO_MGDL = 18.0182
    }

    @Volatile private var scope: CoroutineScope? = null
    @Volatile private var silenceJob: Job? = null
    @Volatile private var currentMac: String? = null
    @Volatile private var stopped = true
    /** Sem endereço salvo: a busca é refeita quando o Bluetooth volta. */
    @Volatile private var searching = false
    private val changes = ReadingDelta()
    // Cópias do que está nas prefs, para não gravar a cada minuto.
    @Volatile private var bluetoothOn = -1
    @Volatile private var finished = false
    @Volatile private var noStateWarned = false
    @Volatile private var rejectionWarned = false

    // Contexto da sessão (carregado no start), lido na thread da GATT callback.
    @Volatile private var uid = ByteArray(0)
    @Volatile private var patchInfo = ByteArray(0)
    @Volatile private var unlockCount = 0

    @Synchronized
    fun start() {
        if (scope != null) return
        stopped = false
        noStateWarned = false
        rejectionWarned = false
        changes.reset()
        val s = CoroutineScope(SupervisorJob() + Dispatchers.IO + appLogger.crashGuard(LOG))
        scope = s

        val nativeOk = Libre2Native.init(appLogger)
        if (nativeOk) Libre2Native.euSetStateDir(File(context.filesDir, Libre2Native.EU_STATE_DIR))
        appLogger.usage(LOG, "Libre 2 europeu: iniciando", mapOf("nativo" to nativeOk))

        s.launch {
            val uidHex   = preferences.libre2Uid.first()
            val piHex    = preferences.libre2PatchInfo.first()
            val savedMac = preferences.libre2Mac.first()
            unlockCount  = preferences.libre2UnlockCount.first()
            bluetoothOn  = preferences.libre2EuBluetoothOn.first()
            finished     = preferences.libre2EuFinished.first()
            val blueStartSec = preferences.libre2BlueStartSec.first()
            val persistedStartMs = preferences.libre2SensorStartMs.first()

            // O holder só vive em memória: sem isso a idade do sensor na Home voltaria para perto de 0.
            // E o início do sensor anterior não pode ficar valendo para este.
            if (persistedStartMs > 0L) statusHolder.adoptSensor("", persistedStartMs)
            if (uidHex.isBlank() || piHex.isBlank()) {
                appLogger.error(LOG, "Sessão Libre 2 ausente — encoste o sensor por NFC em Configurações")
                return@launch
            }
            uid       = runCatching { hexToBytes(uidHex) }.getOrDefault(ByteArray(0))
            patchInfo = runCatching { hexToBytes(piHex) }.getOrDefault(ByteArray(0))
            if (finished) {
                // Juggluco: sensor terminado sai da lista do Bluetooth (setusedsensors).
                appLogger.usage(LOG, "Sensor dado como terminado — Bluetooth não será procurado")
                return@launch
            }
            if (!nativeOk || uid.isEmpty() || patchInfo.isEmpty()) {
                appLogger.error(LOG, "Sem ponte nativa ou sessão inválida — Libre 2 europeu parado",
                    mapOf("nativo" to nativeOk, "uidBytes" to uid.size, "patchInfoBytes" to patchInfo.size))
                return@launch
            }

            // Juggluco getdataptr: a sessão do sensor no nativo, que abre o estado gravado para ele.
            Libre2Native.euSetSession(uid, patchInfo)
            if (!Libre2Native.euHasState()) rebuildStateFromFram(persistedStartMs)
            if (persistedStartMs > 0L) Libre2Native.euSetSensorStart(persistedStartMs / 1000)
            val hasState = Libre2Native.euHasState()
            appLogger.usage(LOG, "Sessão EU no nativo",
                mapOf("estado" to hasState, "bluetoothOn" to bluetoothOn, "blueStart" to blueStartSec,
                      "contador" to unlockCount, "mac" to savedMac))
            if (!hasState) {
                // Sem estado bom do algoritmo o sensor não entra no Bluetooth; só um NFC o recria.
                onNoAlgorithmState()
                return@launch
            }
            if (bluetoothOn == 2) {
                appLogger.usage(LOG, "Sensor sem streaming (bluetoothOn = 2) — só leitura por NFC")
                return@launch
            }
            if (blueStartSec <= 0L) {
                // O desbloqueio de cada conexão usa a hora do enable por NFC: sem ela, só um NFC liga.
                appLogger.error(LOG, "Streaming nunca ligado por NFC — encoste o celular no sensor")
                onNoAlgorithmState()
                return@launch
            }

            ble.euUnlock = {
                // Juggluco unlockKeySensor: a mesma hora do enable + contador que sobe a cada conexão.
                // Gravado antes do uso: com o app fechado no meio, o número repetido faria o sensor recusar a conexão.
                val n = unlockCount++
                runBlocking { withTimeoutOrNull(UNLOCK_SAVE_MS) { preferences.saveLibre2UnlockCount(n + 1) } }
                Libre2Native.euStreamingUnlockPayload(uid, patchInfo, blueStartSec, n)
            }
            if (stopped) return@launch
            ble.setListener(this@Libre2EuSource)
            restartSilenceTimer()
            if (savedMac.isNotBlank()) {
                appLogger.usage(LOG, "Conectando com MAC salvo", mapOf("mac" to savedMac))
                currentMac = savedMac
                ble.connect(savedMac)
            } else {
                search()
            }
        }
    }

    private fun search() {
        appLogger.usage(LOG, "MAC não salvo — buscando o sensor por scan")
        searching = true
        ble.startScan(savedMac = null) { name, mac, _ ->
            ble.stopScan()
            appLogger.usage(LOG, "Sensor encontrado", mapOf("name" to (name ?: "?"), "mac" to mac))
            currentMac = mac
            scope?.launch { preferences.saveLibre2Mac(mac) }
            if (!stopped) ble.connect(mac)
        }
    }

    /**
     * Sem estado gravado (sensor ligado antes desta versão, ou arquivo perdido): refaz o estado a partir
     * da última FRAM lida por NFC, com a hora em que ela foi lida. O Juggluco não tem este caminho (o
     * estado dele sempre existe depois do primeiro scan); sem ele o streaming só voltaria com um NFC.
     */
    private suspend fun rebuildStateFromFram(startMs: Long) {
        val fram = runCatching { hexToBytes(preferences.libre2Fram.first()) }.getOrDefault(ByteArray(0))
        if (fram.size < 344) {
            appLogger.error(LOG, "Sem estado do algoritmo e sem FRAM salva — encoste o celular no sensor")
            return
        }
        val savedAt = preferences.libre2EuFramTimeSec.first()
        val ageMin = (fram[316].toInt() and 0xFF) or ((fram[317].toInt() and 0xFF) shl 8)
        val framTimeSec = when {
            savedAt > 0L -> savedAt
            startMs > 0L -> startMs / 1000 + ageMin * 60L   // a FRAM diz quantos minutos o sensor tinha
            else -> 0L
        }
        if (framTimeSec <= 0L) {
            appLogger.error(LOG, "Sem estado do algoritmo e sem hora da FRAM — encoste o celular no sensor")
            return
        }
        val scan = Libre2Native.euProcessScan(uid, patchInfo, fram, framTimeSec, bluetoothOn.coerceAtLeast(0), false)
        appLogger.usage(LOG, "Estado do algoritmo refeito pela FRAM salva",
            mapOf("codigo" to (scan?.let { "0x%08x".format(it.code) } ?: "null"),
                  "framTimeSec" to framTimeSec, "estado" to Libre2Native.euHasState()))
    }

    @Synchronized
    fun stop() {
        if (scope == null) return
        appLogger.usage(LOG, "Parando Libre 2 europeu")
        stopped = true
        silenceJob?.cancel(); silenceJob = null
        ble.setListener(null)
        ble.stopScan()
        ble.disconnect()
        ble.euUnlock = null
        if (Libre2Native.available) Libre2Native.euSaveState()
        statusHolder.onConnectionChanged(false)
        notificationHelper.cancelSensorWarning()
        scope?.cancel(); scope = null
        changes.reset()
        currentMac = null
        searching = false
    }

    fun checkLink() { if (!stopped) ble.checkLink() }

    // ── Listener ─────────────────────────────────────────────────────────────────

    override fun onConnectionChanged(connected: Boolean) {
        statusHolder.onConnectionChanged(connected)
        if (connected) appLogger.usage(LOG, "Sensor conectado (glicemia ligada)")
        else if (!stopped) appLogger.usage(LOG, "Sensor desconectado — o GATT reconecta", mapOf("mac" to (currentMac ?: "?")))
    }

    override fun onRssi(rssi: Int) {
        statusHolder.onRssi(rssi)
    }

    /** Rádio do sistema religado: enquanto ele esteve desligado o GATT foi fechado; conecta de novo. */
    override fun onBluetoothTurnedOn() {
        if (stopped) return
        val mac = currentMac ?: run { if (searching) search(); return }
        appLogger.usage(LOG, "Bluetooth religado pelo sistema — reconectando", mapOf("mac" to mac))
        ble.connect(mac)
    }

    override fun onReady() {
        appLogger.usage(LOG, "BLE pronto (notificação de f002 ligada) — aguardando pacotes")
    }

    /** Juggluco `Natives.resetbluetooth`: o próximo NFC religa o streaming (8 / 0x85 / 0x87). */
    override fun onStreamingRejected() {
        appLogger.error(LOG, "Sensor recusou o streaming — bluetoothOn = 0; o próximo NFC religa")
        bluetoothOn = 0
        if (!rejectionWarned) {
            rejectionWarned = true
            notificationHelper.showSensorWarning(R.string.libre2_warn_scan_title, R.string.libre2_warn_scan_body)
        }
        scope?.launch { preferences.saveLibre2EuBluetoothOn(0) }
    }

    override fun onNoAlgorithmState() {
        if (noStateWarned) return
        noStateWarned = true
        appLogger.error(LOG, "Sem estado do algoritmo — é preciso encostar o celular no sensor")
        notificationHelper.showSensorWarning(R.string.libre2_warn_scan_title, R.string.libre2_warn_scan_body)
    }

    override fun onReading(reading: Libre2Reading, atMs: Long) {
        scope?.launch { persist(reading, atMs) }
    }

    /** Pontos do histórico do pacote, com a hora real e sem tendência (Juggluco addStreamHistory: trend 0). */
    override fun onHistoricalReadings(entries: List<Pair<Libre2Reading, Long>>) {
        scope?.launch { history.store(entries, currentMac.orEmpty(), calibrator::calibrate) }
    }

    /**
     * Uma glicemia do streaming (o algoritmo da Abbott já aplicou a calibração de fábrica). Como o
     * `glucoseback` do Juggluco: o streaming passa a "ligado" e o sensor deixa de ser terminado.
     */
    private suspend fun persist(reading: Libre2Reading, atMs: Long) {
        // Sem espaço no celular estas duas gravações falham, e a glicemia tem de seguir.
        if (bluetoothOn != 1) { bluetoothOn = 1; runCatching { preferences.saveLibre2EuBluetoothOn(1) } }
        if (finished) { finished = false; runCatching { preferences.saveLibre2EuFinished(false) } }
        restartSilenceTimer()
        notificationHelper.cancelSensorWarning()
        noStateWarned = false
        rejectionWarned = false

        val raw = reading.mgdl
        if (raw !in PLAUSIBLE_MGDL) {
            appLogger.usage(LOG, "Leitura descartada (fora da faixa)", mapOf("mgdl" to raw))
            return
        }
        // Calibração opcional do Juggluco: null quando desligada (aí a do GluView pode entrar no repositório).
        val calibrated = calibrator.calibrate(raw, atMs)
        val mgdl    = calibrated ?: raw
        val startMs = statusHolder.status.value.sensorStartMs.takeIf { it > 0L } ?: libre2OldestStart(atMs)
        val ageMin  = ((atMs - startMs) / 60_000L).toInt().coerceAtLeast(0)
        val delta   = changes.next(currentMac.orEmpty(), atMs, mgdl)?.mgDl ?: 0
        val mmol    = raw / MMOL_TO_MGDL

        statusHolder.onRawMmol(mmol)
        repository.storeExternalReading(
            dateMs       = atMs,
            sgvMgDl      = mgdl.toDouble(),
            arrow        = libre2EuArrow(reading.rate),
            delta        = delta,
            makeCurrent  = true,
            rawMmol      = mmol,       // o valor da Abbott (calibração de fábrica), sem a do Juggluco
            calibFactor  = if (calibrated != null) mgdl.toDouble() / raw else 1.0,
            sensorMac    = currentMac ?: "",
            sensorAgeMin = ageMin,
            confirmed    = null,
            uncalibratedMgDl = calibrated?.let { raw.toDouble() }
        )
        statusHolder.onReading(ageMin, startMs, atMs)
        appLogger.usage(LOG, "Glicemia salva",
            mapOf("mgdl" to mgdl, "bruto" to raw, "rate" to "%.2f".format(reading.rate), "alarm" to reading.alarm))
    }

    /** Aviso de sensor desconectado depois de [NO_READING_WARN_MS] sem glicemia (o GATT segue tentando). */
    private fun restartSilenceTimer() {
        silenceJob?.cancel()
        silenceJob = scope?.launch {
            delay(NO_READING_WARN_MS)
            if (!stopped) {
                appLogger.error(LOG, "Sem glicemia do Libre 2 europeu há 60 min", mapOf("mac" to (currentMac ?: "?")))
                notificationHelper.showSensorWarning(
                    R.string.sensor_warn_disconnected_title, R.string.libre2_warn_disconnected_body)
            }
        }
    }
}
