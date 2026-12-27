package com.gluview.app.data.medlevensohn

import android.content.Context
import com.gluview.app.data.sensor.ReadingDelta
import com.gluview.app.data.sensor.SteadyOffset
import com.gluview.app.data.sensor.LongWait
import com.gluview.app.data.sensor.retryUntilConnected
import com.gluview.app.R
import com.gluview.app.data.accuchek.cgm.SmartGuideRules
import com.gluview.app.data.datastore.AppPreferences
import com.gluview.app.data.repository.GlucoseRepository
import com.gluview.app.data.repository.SensorHistoryRepository
import com.gluview.app.data.sibionics.SibionicsSensorStatus
import com.gluview.app.data.sibionics.SibionicsStatusHolder
import com.gluview.app.data.source.DataSourceType
import com.gluview.app.data.source.GlucoseSource
import com.gluview.app.domain.model.ReadingQuality
import com.gluview.app.notification.NotificationHelper
import com.gluview.app.service.restartReadingService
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
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Fonte de glicemia do Smart 2.0 (MedLevensohn) / AiDEX X / LinX / Lumi.
 *
 * - Horário: início do sensor vindo do próprio sensor (0x121, [MedLevState.startSec]) + minutos da
 *   leitura; sem hora conhecida não grava (Juggluco `saveGlucose`).
 * - Histórico: a sessão pede e pagina sozinha ([MedLevensohnSession]); aqui só grava.
 * - Seta: tendência do sensor (décimos de mg/dL/min) com os cortes do Juggluco.
 * - Sensor encerrado (tipo 3): "Sensor expirado" na Home + notificação.
 * - Estado (chave-mestra, início, último minuto) persistido a cada mudança.
 *
 * Até o teste de campo, segue "Em breve" (doc `Projeto DM1/GluView/13_medlevensohn_sibionics_sa_lacunas.md`).
 */
@Singleton
class MedLevensohnSource @Inject constructor(
    @ApplicationContext private val context: Context,
    private val ble: MedLevensohnBleManager,
    private val repository: GlucoseRepository,
    private val statusHolder: SibionicsStatusHolder,
    private val preferences: AppPreferences,
    private val sensorHistory: SensorHistoryRepository,
    private val notificationHelper: NotificationHelper,
    private val appLogger: AppLogger
) : MedLevensohnBleManager.Listener, GlucoseSource {

    private companion object {
        const val LOG = "MEDLEV_SRC"
        private const val RELEASE_SETTLE_MS = 500L
        /** A ativação desconecta de propósito algumas vezes; depois disto, cair sem trazer leitura é recusa. */
        const val QUICK_DROPS = 3
        const val MMOL_TO_MGDL = 18.0182
        val LIVE_MAX_AGE_MS = TimeUnit.MINUTES.toMillis(6)
        /** Primeira tentativa rápida: a sessão desconecta de propósito (ex.: para voltar já pareada). */
        val RECONNECT_SCHEDULE_MS = buildList {
            add(TimeUnit.SECONDS.toMillis(5))
            repeat(4) { add(TimeUnit.MINUTES.toMillis(1)) }
            repeat(3) { add(TimeUnit.MINUTES.toMillis(5)) }
            repeat(4) { add(TimeUnit.MINUTES.toMillis(10)) }
        }
        const val GATT_HANDSHAKE_MS = 30_000L
        const val SAME_MINUTE_MS = 60_000L
        /** A hora gravada pode diferir um pouco da calculada agora (leitura limitada à hora atual). */
        const val STORED_SLACK_MS = 10 * 60_000L
        val RECONNECT_STEADY_MS = TimeUnit.MINUTES.toMillis(10)
    }

    @Volatile private var scope: CoroutineScope? = null
    @Volatile private var reconnectJob: Job? = null
    @Volatile private var stopped = false
    @Volatile private var serial = ""
    @Volatile private var mac = ""
    /** A leitura de agora chega antes do histórico: cada um tem a sua variação. */
    private val liveChanges = ReadingDelta()
    private val historyChanges = ReadingDelta()
    @Volatile private var knownStartSec = 0L
    /** Hora deste celular − hora do sensor (ver [MedLevState.clockOffsetSec]). */
    @Volatile private var clockOffsetSec = 0L
    private val steadyOffset = SteadyOffset()
    private val pause = LongWait()
    /** O sensor informou o fim: não é mais procurado, até outro sensor ou a fonte ser ligada de novo. */
    @Volatile private var ended = false
    @Volatile private var warned = false
    @Volatile private var dropsWithoutReading = 0
    /** O sensor confirmou o desparear/limpar: o aviso "liberado" fica na tela mesmo com a fonte parando. */
    @Volatile private var released = false
    private val mutex = Mutex()

    override fun start(type: DataSourceType) {
        if (scope != null) return
        stopped = false
        released = false
        ended = false; warned = false
        dropsWithoutReading = 0
        val s = CoroutineScope(SupervisorJob() + Dispatchers.IO + appLogger.crashGuard(LOG))
        scope = s
        s.launch {
            serial = preferences.medLevensohnSerial.first()
            mac = preferences.medLevensohnMac.first()
            val persisted = MedLevState(
                hasTime = preferences.medLevensohnHasTime.first(),
                startSec = preferences.medLevensohnStartSec.first(),
                clockOffsetSec = preferences.medLevensohnClockOffsetSec.first(),
                lastReceivedId = preferences.medLevensohnLastId.first()
            )
            knownStartSec = persisted.startSec
            clockOffsetSec = persisted.clockOffsetSec
            if (persisted.startSec > 0) statusHolder.restoreAnchor(serial, persisted.phoneStartSec * 1000) else statusHolder.resetForNewSensor(serial)
            ble.setListener(this@MedLevensohnSource)
            appLogger.usage(LOG, "Iniciando Smart 2.0 (MedLevensohn)", mapOf(
                "serialSalvo" to serial.isNotBlank(), "enderecoSalvo" to mac.isNotBlank(),
                "horaConhecida" to persisted.hasTime, "ultimoMinuto" to persisted.lastReceivedId
            ))
            if (serial.isNotBlank() && mac.isNotBlank()) {
                ble.configure(serial, preferences.medLevensohnMasterKey.first().ifBlank { null }, persisted)
                ble.connect(mac)
            } else {
                findAndConnect(persisted)
            }
        }
    }

    /** Sem sensor salvo: busca o primeiro da família, guarda serial (10 últimos do nome) e endereço. */
    private fun findAndConnect(persisted: MedLevState) {
        appLogger.usage(LOG, "Sensor não configurado — procurando AiDEX X/LinX/Lumi/Smart")
        ble.startScan(serial.ifBlank { null }) { name, foundMac, _ ->
            ble.stopScan()
            val found = MedLevensohnGatt.extractSerial(name)
            appLogger.usage(LOG, "Sensor encontrado", mapOf("nome" to name))
            val isNew = found != serial
            serial = found; mac = foundMac
            scope?.launch {
                preferences.saveMedLevensohnSensor(found, foundMac)
                val state = if (isNew) MedLevState() else persisted
                if (isNew) { knownStartSec = 0; clockOffsetSec = 0; statusHolder.resetForNewSensor(found) }
                ble.configure(found, if (isNew) null else preferences.medLevensohnMasterKey.first().ifBlank { null }, state)
                ble.connect(foundMac)
            }
        }
    }

    override fun stop() {
        appLogger.usage(LOG, "Parando Smart 2.0 (MedLevensohn)")
        stopped = true
        reconnectJob?.cancel(); reconnectJob = null
        ble.setListener(null)
        ble.disconnect()
        statusHolder.onConnectionChanged(false)
        if (!released) notificationHelper.cancelSensorWarning()
        scope?.cancel(); scope = null
        liveChanges.reset()
        historyChanges.reset()
    }

    // ── Listener ─────────────────────────────────────────────────────────────────────────────────

    override fun onConnectionChanged(connected: Boolean) {
        statusHolder.onConnectionChanged(connected)
        if (connected) {
            reconnectJob?.cancel(); reconnectJob = null
            scope?.launch { registerSensorPeriodIfNeeded() }
        } else if (!stopped && stillWanted && reconnectJob?.isActive != true) {
            startReconnect(skip = (++dropsWithoutReading - QUICK_DROPS).coerceIn(0, RECONNECT_SCHEDULE_MS.size))
        }
    }

    /** O sensor que acabou só é procurado para cumprir o pedido de desparear ou limpar. */
    private val stillWanted get() = !ended || ble.state.unpairPending || ble.state.clearPending

    override suspend fun checkLink() {
        if (stopped) return
        pause.wakeIfDue()
        ble.checkLink()
    }

    private fun warn(titleRes: Int, bodyRes: Int) {
        warned = true
        notificationHelper.showSensorWarning(titleRes, bodyRes)
    }

    override fun onMasterKey(masterKeyHex: String) {
        scope?.launch { preferences.saveMedLevensohnMasterKey(masterKeyHex) }
    }

    override fun onStateChanged(state: MedLevState) {
        val s = scope ?: return
        s.launch {
            preferences.saveMedLevensohnProgress(state.startSec, state.lastReceivedId, state.hasTime)
            if (state.startSec > 0 && state.startSec != knownStartSec) {
                appLogger.usage(LOG, "Início do sensor definido pelo sensor", mapOf("inicioSec" to state.startSec, "anterior" to knownStartSec))
                knownStartSec = state.startSec
                statusHolder.moveAnchor((state.startSec + clockOffsetSec) * 1000)
            }
        }
    }

    override fun onNotice(notice: MedLevNotice) {
        when (notice) {
            MedLevNotice.SENSOR_ENDED -> {
                ended = true
                reconnectJob?.cancel(); reconnectJob = null
                statusHolder.onSensorLifetime(sessionEnded = true)
                warn(R.string.medlev_warn_ended_title, R.string.medlev_warn_ended_body)
            }
            MedLevNotice.UNPAIRED, MedLevNotice.CLEARED -> {
                notificationHelper.showSensorWarning(R.string.medlev_warn_unpaired_title, R.string.medlev_warn_unpaired_body)
                releaseSensor()
            }
            MedLevNotice.UNPAIR_FAILED, MedLevNotice.CLEAR_FAILED -> warn(
                R.string.medlev_warn_unpair_failed_title, R.string.medlev_warn_unpair_failed_body)
            MedLevNotice.ACTIVATION_REFUSED -> warn(
                R.string.medlev_warn_activation_refused_title, R.string.medlev_warn_activation_refused_body)
            MedLevNotice.START_TIME_OLDER -> {
                appLogger.error(LOG, "O sensor informou um início mais antigo que o guardado — leituras recusadas")
                scope?.launch {
                    if (preferences.sensorWarnEnabled.first()) warn(R.string.medlev_warn_start_older_title, R.string.medlev_warn_start_older_body)
                }
            }
            MedLevNotice.START_TIME_CHANGED -> Unit
        }
    }

    override fun onRssi(rssi: Int) { statusHolder.onRssi(rssi) }

    override fun onBluetoothTurnedOn() {
        if (stopped || !stillWanted || mac.isBlank()) return
        reconnectJob?.cancel(); reconnectJob = null
        ble.connect(mac)
    }

    override fun onReadings(readings: List<MedLevReading>, state: MedLevState) {
        val s = scope ?: return
        dropsWithoutReading = 0
        // Só uma leitura prova que o sensor voltou: apagado ao conectar, o aviso de recusa piscava a cada tentativa.
        if (warned && !ended) { warned = false; notificationHelper.cancelSensorWarning() }
        s.launch { mutex.withLock { persist(readings, state) } }
    }

    // ── Persistência ─────────────────────────────────────────────────────────────────────────────

    private suspend fun persist(readings: List<MedLevReading>, state: MedLevState) {
        if (state.startSec <= 0) return
        val now = System.currentTimeMillis()
        val newestId = readings.maxOf { it.id }
        readings.lastOrNull { it.live }?.let { r ->
            steadyOffset.observe(r.id, now - (state.startSec + clockOffsetSec + r.id * 60L) * 1000L)
                ?.let { moveClock(state.startSec, clockOffsetSec + it / 1000) }
        }
        @Suppress("NAME_SHADOWING") val state = state.copy(clockOffsetSec = clockOffsetSec)
        val stored = repository.storedSensorMinutes(mac, MedLevensohnSession.readingTimeMs(state, readings.minOf { it.id }, now) - STORED_SLACK_MS,
            MedLevensohnSession.readingTimeMs(state, newestId, now) + STORED_SLACK_MS)
        for (r in readings.sortedBy { it.id }) {
            val atMs = MedLevensohnSession.readingTimeMs(state, r.id, now)
            // Na primeira hora o valor ainda não vale: vai para o histórico marcado, e não vira o atual nem alarma.
            val settling = r.id < SibionicsSensorStatus.WARMUP_MINUTES
            val isCurrent = r.live && !settling && r.id == newestId && now - atMs <= LIVE_MAX_AGE_MS
            if (r.id in stored) {
                if (isCurrent) statusHolder.onReading(r.id, state.phoneStartSec * 1000, atMs)
                continue
            }
            val change = (if (r.live) liveChanges else historyChanges).next(mac, atMs, r.mgdl)?.mgDl
            val mmol = r.mgdl / MMOL_TO_MGDL
            repository.storeExternalReading(
                dateMs       = atMs,
                sgvMgDl      = r.mgdl.toDouble(),
                arrow        = r.trendTenths?.let { SmartGuideRules.arrowFor(it / 10f) } ?: change?.let(::arrowFromDelta) ?: "",
                delta        = change ?: 0,
                makeCurrent  = isCurrent,
                rawMmol      = mmol,
                calibFactor  = 1.0,
                sensorMac    = mac,
                sensorAgeMin = r.id,
                confirmed    = null,
                quality      = if (settling) ReadingQuality.UNSETTLED else ReadingQuality.NORMAL
            )
            if (isCurrent) {
                statusHolder.onRawMmol(mmol)
                statusHolder.onReading(r.id, state.phoneStartSec * 1000, atMs)
            }
        }
        appLogger.usage(LOG, "Leituras gravadas", mapOf("quantidade" to readings.size, "ultimoMinuto" to newestId))
    }

    override suspend fun onWallClockJump(jumpMs: Long) = mutex.withLock {
        if (knownStartSec > 0) moveClock(knownStartSec, clockOffsetSec + jumpMs / 1000)
    }

    /** Leva o início e as leituras já gravadas para a hora atual do celular. Com o [mutex] na mão. */
    private suspend fun moveClock(startSec: Long, offsetSec: Long) {
        val oldStartMs = (startSec + clockOffsetSec) * 1000
        val newStartMs = (startSec + offsetSec) * 1000
        clockOffsetSec = offsetSec
        ble.setClockOffset(offsetSec)
        preferences.saveMedLevensohnClockOffset(offsetSec)
        statusHolder.moveAnchor(newStartMs)
        liveChanges.reset(); historyChanges.reset()
        val moved = repository.realignSensorReadings(mac, newStartMs, SAME_MINUTE_MS, oldStartMs)
        appLogger.usage(LOG, "Hora do celular mudou — início do sensor ajustado",
            mapOf("ajusteMin" to (newStartMs - oldStartMs) / 60_000, "diferencaS" to offsetSec, "leiturasReacertadas" to moved))
    }

    /** Período no histórico de sensores (Room + GluSync) quando o ativo não é este sensor. */
    private suspend fun registerSensorPeriodIfNeeded() {
        val active = sensorHistory.observeActive().first()
        val source = DataSourceType.MEDLEVENSOHN_SMART2.id
        if (active != null && active.source == source && active.serial == serial) return
        runCatching { sensorHistory.startNew(mac, serial.ifBlank { null }, null, source) }
            .onFailure { appLogger.error(LOG, "Falha ao registrar sensor no histórico") }
    }

    private fun arrowFromDelta(delta: Int): String = when {
        delta >= 15 -> "↑↑"; delta >= 7 -> "↑"; delta >= 3 -> "↗"
        delta > -3 -> "→"; delta > -7 -> "↘"; delta > -15 -> "↓"; else -> "↓↓"
    }

    // ── Reconexão ────────────────────────────────────────────────────────────────────────────────

    /** [skip]: os primeiros intervalos da grade que já não valem, quando o sensor atende e desiste repetidas vezes. */
    private fun startReconnect(skip: Int = 0) {
        reconnectJob?.cancel()
        reconnectJob = scope?.launch {
            retryUntilConnected(RECONNECT_SCHEDULE_MS.drop(skip), RECONNECT_STEADY_MS, onScheduleOver = {
                appLogger.error(LOG, "Sensor não reconectou — seguindo tentando")
                if (preferences.sensorWarnEnabled.first()) warn(R.string.medlev_warn_disconnected_title, R.string.medlev_warn_disconnected_body)
            }, pause = pause) { n ->
                if (ble.isConnected) return@retryUntilConnected true
                appLogger.usage(LOG, "Tentativa de reconexão", mapOf("tentativa" to n))
                if (mac.isNotBlank()) ble.connect(mac)
                pause.wait(GATT_HANDSHAKE_MS)
                ble.isConnected
            }
        }
    }

    /**
     * Desparear/limpar confirmado pelo sensor: ele esqueceu este celular, então o GluView para de usá-lo
     * (Juggluco: `finishSensor()` + `sensorEnded()`). Sem isto a fonte reconectava em 5 s e seguia
     * lendo — o contrário do que a confirmação promete (achado no sensor virtual, plano 14_, V2,
     * 15/11/2026). Esquece o sensor salvo, volta a fonte para o GluSync e reinicia o serviço.
     * Escopo próprio: parar o serviço cancela o escopo desta fonte no meio do reinício.
     */
    private fun releaseSensor() {
        appLogger.usage(LOG, "Sensor liberado — deixando de usar e voltando ao GluSync", mapOf("serial" to serial))
        stopped = true
        released = true
        reconnectJob?.cancel(); reconnectJob = null
        CoroutineScope(SupervisorJob() + Dispatchers.Main).launch {
            delay(RELEASE_SETTLE_MS) // deixa gravar o estado da última mensagem antes de apagar o sensor
            preferences.clearMedLevensohnSensor()
            if (preferences.dataSource.first() == DataSourceType.MEDLEVENSOHN_SMART2.id) {
                preferences.saveDataSource(DataSourceType.GLUSYNC.id)
            }
            restartReadingService(context).onFailure { e ->
                appLogger.error(LOG, "Falha ao reiniciar o serviço depois de liberar o sensor",
                    mapOf("erro" to (e.message ?: e::class.simpleName.orEmpty())))
            }
        }
    }

    /** Desparear o sensor (para usar em outro celular): o comando vai na próxima conexão. */
    fun requestUnpair() {
        ble.requestUnpair(clear = false)
        if (!ble.isConnected && mac.isNotBlank()) ble.connect(mac) else ble.disconnect()
    }
}
