package com.gluview.app.data.libre3

import android.os.SystemClock
import com.gluview.app.R
import com.gluview.app.data.datastore.AppPreferences
import com.gluview.app.data.repository.GlucoseRepository
import com.gluview.app.data.sensor.LongWait
import com.gluview.app.data.sensor.ReadingDelta
import com.gluview.app.data.sensor.SteadyOffset
import com.gluview.app.data.sibionics.SibionicsStatusHolder
import com.gluview.app.data.source.DataSourceType
import com.gluview.app.data.source.GlucoseSource
import com.gluview.app.notification.NotificationHelper
import com.gluview.app.util.AppLogger
import com.gluview.app.domain.model.SensorRangeMark
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import java.util.BitSet
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Fonte FreeStyle Libre 3 (plano 21, F6.1 refeita em 21/11/2026): liga a sessão salva na ativação
 * NFC ([Libre3NfcActivator]) ao Bluetooth ([Libre3BleManager]) e grava as leituras no mesmo caminho
 * das outras fontes (`storeExternalReading` + [SibionicsStatusHolder]).
 *
 * Linha do tempo = hora da ativação + lifeCount minutos (Juggluco `lifeCount2time`). A leitura do
 * minuto usa a hora de chegada se estiver a até 15 s da esperada (Juggluco `save3current`); senão,
 * a esperada. Histórico (5 em 5 min) e dados clínicos (backfill de 1 min) entram sem virar "atual".
 *
 * Contadores do backfill seguem o "consecutivo" do Juggluco: o último minuto só avança se o
 * anterior já estava salvo — um buraco fica para o pedido de dados clínicos preencher.
 */
@Singleton
class Libre3Source @Inject constructor(
    private val ble: Libre3BleManager,
    private val repository: GlucoseRepository,
    private val statusHolder: SibionicsStatusHolder,
    private val preferences: AppPreferences,
    private val notificationHelper: NotificationHelper,
    private val appLogger: AppLogger
) : GlucoseSource, Libre3BleManager.Listener, Libre3BleManager.Counters {

    private companion object {
        /** Folga entre a hora de chegada e a esperada para o mesmo minuto. */
        const val SAME_MINUTE_MS = 60_000L
        const val LOG = "LIBRE3_SRC"
        /**
         * Na hora, com o celular ainda acordado pelo aviso da queda: a conexão fica esperando o sensor. Depois 5, 10, 20 s
         * e a cada 60 s (Juggluco: recuo 5→10→20 s; sensor manda 1 leitura/min).
         */
        val RETRY_MS = listOf(0L, 5_000L, 10_000L, 20_000L)
        const val RETRY_STEADY_MS = 60_000L
        /** O sensor atende e não aceita este celular: a autorização nova é tentada logo; depois disso só um NFC resolve. */
        val REFUSED_MS = listOf(5_000L, 60_000L, 5 * 60_000L, 15 * 60_000L)
        /** Também o ritmo com o sensor encerrado. */
        const val SLOWEST_MS = 30 * 60_000L
        const val COUNTERS_MS = 5_000L
        const val WARN_REFUSALS = 3
        const val WARN_AFTER_MS = 30 * 60_000L
        /** Estados em que o sensor não mede mais: inserção falhou, venceu, encerrado, encerrado por erro. */
        val OVER = setOf(3, 5, 6, 8)
    }

    @Volatile private var scope: CoroutineScope? = null
    @Volatile private var reconnectJob: Job? = null
    @Volatile private var stopped = true

    @Volatile private var mac = ""
    @Volatile private var pin = ByteArray(4)
    @Volatile private var startMs = 0L
    private val changes = ReadingDelta()
    private val steadyOffset = SteadyOffset()
    private val pause = LongWait()
    /** No relógio que anda com o celular dormindo. */
    @Volatile private var lastPacketMs = 0L
    @Volatile private var noLinkWarned = false
    @Volatile private var lastQuality: String? = null
    /** O sensor informou que acabou. */
    @Volatile private var over = false
    private val failures = AtomicInteger(0)
    private val refusals = AtomicInteger(0)
    /** Os testes trocam: a biblioteca nativa não roda fora do celular. */
    internal var loadNative: () -> Boolean = { Libre3Native.init(appLogger) }
    private val lastLife = AtomicInteger(0)
    private val lastHistoric = AtomicInteger(0)
    private val lastEvent = AtomicInteger(0)

    override fun start(type: DataSourceType) {
        if (scope != null) return
        stopped = false
        failures.set(0); refusals.set(0)
        over = false; noLinkWarned = false
        lastPacketMs = SystemClock.elapsedRealtime()
        val s = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        scope = s
        s.launch {
            if (!loadNative()) {
                appLogger.error(LOG, "Libre 3 indisponível: biblioteca nativa não carregou neste aparelho")
                return@launch
            }
            val serial = preferences.libre3Serial.first()
            mac = preferences.libre3Mac.first()
            pin = hexToBytes(preferences.libre3Pin.first())
            startMs = preferences.libre3SensorStartMs.first()
            lastLife.set(preferences.libre3LastLifeCount.first())
            lastHistoric.set(preferences.libre3LastHistoric.first())
            lastEvent.set(preferences.libre3LastEvent.first())
            if (serial.isBlank() || mac.isBlank() || pin.size != 4 || startMs <= 0L) {
                appLogger.error(LOG, "Sem sessão do Libre 3: encoste o celular no sensor (ativação por NFC)")
                return@launch
            }
            statusHolder.adoptSensor(serial, startMs)
            loadStoredLives()
            if (stopped) return@launch
            ble.setListener(this@Libre3Source, this@Libre3Source)
            connectNow()
        }
    }

    override fun stop() {
        stopped = true
        reconnectJob?.cancel(); reconnectJob = null
        ble.setListener(null, null)
        ble.disconnect()
        statusHolder.onConnectionChanged(false)
        notificationHelper.cancelSensorWarning()
        scope?.cancel(); scope = null
        changes.reset()
        steadyOffset.reset()
        synchronized(storedLives) { storedLives.clear() }
        savingCounters.set(false)
        lastQuality = null
    }

    private suspend fun connectNow() {
        val kAuthHex = preferences.libre3SavedAuth.first()
        val kAuth = kAuthHex.takeIf { it.length == Libre3Native.LEN_SAVED_AUTHORIZATION * 2 }?.let(::hexToBytes)
        if (!stopped) ble.connect(mac, pin, kAuth)
    }

    private fun scheduleReconnect(refused: Boolean = false) {
        if (stopped) return
        val wait = when {
            over -> SLOWEST_MS
            refused -> REFUSED_MS.getOrElse(refusals.getAndIncrement()) { SLOWEST_MS }
            else -> RETRY_MS.getOrElse(failures.getAndIncrement()) { RETRY_STEADY_MS }
        }
        if (refused && refusals.get() == WARN_REFUSALS)
            notificationHelper.showSensorWarning(R.string.libre3_warn_refused_title, R.string.libre3_warn_refused_body)
        reconnectJob?.cancel()
        reconnectJob = scope?.launch { pause.wait(wait); connectNow() }
    }

    override suspend fun checkLink() {
        if (stopped || mac.isBlank()) return
        pause.wakeIfDue()
        ble.checkLink()
        if (!noLinkWarned && !over && refusals.get() < WARN_REFUSALS && SystemClock.elapsedRealtime() - lastPacketMs >= WARN_AFTER_MS) {
            noLinkWarned = true
            notificationHelper.showSensorWarning(R.string.libre3_warn_no_link_title, R.string.libre3_warn_no_link_body)
        }
    }

    // ------------------------------------------------------------------ Listener
    override fun onConnectionChanged(connected: Boolean) {
        statusHolder.onConnectionChanged(connected)
        if (connected) {
            refusals.set(0)
            noLinkWarned = false
            reconnectJob?.cancel(); reconnectJob = null
            notificationHelper.cancelSensorWarning()
        } else scheduleReconnect()
    }

    override fun onBluetoothTurnedOn() {
        if (stopped || mac.isBlank()) return
        failures.set(0)
        reconnectJob?.cancel()
        reconnectJob = scope?.launch { connectNow() }
    }

    override fun onFailure(reason: String, refused: Boolean) {
        appLogger.error(LOG, "Libre 3: $reason", mapOf("recusado" to refused))
        scheduleReconnect(refused)
    }

    override fun onRssi(rssi: Int) = statusHolder.onRssi(rssi)

    override fun onAuthorized(kAuth: ByteArray) {
        scope?.launch {
            preferences.saveLibre3SavedAuth(bytesToHex(kAuth))
            preferences.saveLibre3StreamingValid(true)
        }
    }

    override fun onSavedAuthorizationRejected() {
        appLogger.error(LOG, "O sensor recusou a autorização salva; a próxima conexão faz autorização nova")
        scope?.launch { preferences.saveLibre3SavedAuth("") }
    }

    override fun onMinute(minute: Libre3Protocol.OneMinute, receivedAtMs: Long) {
        failures.set(0)
        lastPacketMs = SystemClock.elapsedRealtime()
        scope?.launch {
            steadyOffset.observe(minute.lifeCount, receivedAtMs - timeOf(minute.lifeCount))?.let { moveStart(startMs + it) }
            val expected = timeOf(minute.lifeCount)
            val at = if (receivedAtMs - expected > 15_000L) expected else receivedAtMs
            val mgdl = minute.currentMgDl
            if (mgdl != null) {
                persist(mgdl, at, minute.lifeCount, arrowFor(minute), makeCurrent = true, mark = minute.currentMark)
            } else {
                appLogger.usage(LOG, "Minuto sem glicemia válida (aquecimento ou erro do sensor)",
                    mapOf("lifeCount" to minute.lifeCount, "valor" to minute.uncappedCurrentMgDl))
            }
            advanceLife(minute.lifeCount)
            minute.historicMgDl?.let { persist(it, timeOf(minute.historicalLifeCount), minute.historicalLifeCount, "", makeCurrent = false,
                mark = minute.historicMark) }
            if (minute.historicalLifeCount > 0) advanceHistoric(minute.historicalLifeCount)
            saveCountersSoon()
        }
        if (minute.quality != lastQuality) {
            lastQuality = minute.quality
            appLogger.usage(LOG, "Qualidade informada pelo sensor", mapOf("lifeCount" to minute.lifeCount, "bits" to minute.quality))
        }
    }

    override fun onHistory(points: List<Libre3Protocol.Point>) {
        scope?.launch {
            for (p in points) {
                storePast(p)
                advanceHistoricMax(p.lifeCount)
            }
            saveCountersSoon()
        }
    }

    private suspend fun storePast(p: Libre3Protocol.Point) =
        persist(p.mgDl, timeOf(p.lifeCount), p.lifeCount, "", makeCurrent = false, mark = p.mark)

    override fun onClinical(fast: Libre3Protocol.FastData) {
        scope?.launch {
            fast.current?.let { storePast(it) }
            if (fast.lifeCount >= 0) advanceLifeMax(fast.lifeCount)
            fast.historic?.let { storePast(it); advanceHistoric(it.lifeCount) }
            saveCountersSoon()
        }
    }

    override fun onPatchStatus(status: Libre3Protocol.PatchStatus) {
        appLogger.usage(LOG, "Status do sensor", mapOf(
            "estado" to status.patchState, "lifeCount" to status.currentLifeCount, "eventos" to status.index + 1))
        val isOver = status.patchState in OVER
        statusHolder.onSensorLifetime(sessionEnded = isOver)
        if (isOver == over) return
        over = isOver
        if (isOver) notificationHelper.showSensorWarning(R.string.libre3_warn_over_title, R.string.libre3_warn_over_body)
    }

    override fun onEvents(lastIndex: Int) {
        lastEvent.set(lastIndex)
        scope?.launch { preferences.saveLibre3Counters(lastEvent = lastIndex) }
    }

    // ------------------------------------------------------------------ Counters (thread do BLE)
    override fun nextLifeCountWanted(): Int = lastLife.get() + 1
    override fun lastHistoricLifeCount(): Int = lastHistoric.get()
    override fun lastEventReceived(): Int = lastEvent.get()

    /** Minuto ao vivo: só avança se for o seguinte (Juggluco `consecutivelifecount`, começa em 0). */
    private fun advanceLife(life: Int) {
        lastLife.updateAndGet { cur -> if (life == cur + 1) life else cur }
    }
    /** Dado clínico do backfill: avança pelo máximo (Juggluco `fastupdatelifecount`). */
    private fun advanceLifeMax(life: Int) {
        lastLife.updateAndGet { cur -> maxOf(cur, life) }
    }
    /** Histórico do minuto: consecutivo de 5 em 5 (Juggluco `consecutivehistorylifecount`). */
    private fun advanceHistoric(life: Int) {
        lastHistoric.updateAndGet { cur -> if (life == cur + Libre3Protocol.HISTORY_INTERVAL_MIN) life else cur }
    }
    /** Lote de histórico pedido: avança pelo máximo (Juggluco `updateHistorylifecount`). */
    private fun advanceHistoricMax(life: Int) {
        lastHistoric.updateAndGet { cur -> maxOf(cur, life) }
    }

    private val savingCounters = AtomicBoolean(false)
    /**
     * Um dia de histórico chega em uns 1.440 pacotes: os contadores vão para o disco uma vez a cada [COUNTERS_MS], não a cada
     * um. O que se perder se o app fechar antes é só pedido de novo, e [firstTime] não deixa gravar duas vezes.
     */
    private fun saveCountersSoon() {
        if (savingCounters.getAndSet(true)) return
        scope?.launch {
            delay(COUNTERS_MS)
            savingCounters.set(false)
            preferences.saveLibre3Counters(lastLife.get(), lastHistoric.get())
        }
    }

    // ------------------------------------------------------------------ gravação
    private fun timeOf(lifeCount: Int): Long = startMs + lifeCount * 60_000L

    override suspend fun onWallClockJump(jumpMs: Long) = moveStart(startMs + jumpMs)

    /** O início guardado foi medido com outra hora do celular: ele e as leituras já gravadas deste sensor vão para a hora certa. */
    private suspend fun moveStart(newStartMs: Long) {
        val old = startMs
        if (old <= 0L) return
        startMs = newStartMs
        preferences.moveLibre3SensorStart(newStartMs)
        statusHolder.moveAnchor(newStartMs)
        changes.reset()
        val moved = repository.realignSensorReadings(mac, newStartMs, SAME_MINUTE_MS, old)
        appLogger.usage(LOG, "Hora do celular mudou — início do sensor ajustado",
            mapOf("ajusteMin" to (newStartMs - old) / 60_000, "inicioMs" to newStartMs, "leiturasReacertadas" to moved))
    }

    /**
     * Um lifeCount = uma leitura (no Juggluco cada minuto tem uma posição só). Sem isto, o mesmo
     * minuto entrava duas vezes — com a hora de chegada (ao vivo) e com a hora esperada (reenvio
     * depois de reconectar, ou backfill que cobre um minuto já recebido). Achado com o simulador.
     * Começa pelos já gravados: sem eles, o app reaberto gravava de novo o que o sensor reenviava.
     */
    private val storedLives = BitSet()
    private fun firstTime(lifeCount: Int): Boolean = synchronized(storedLives) {
        if (lifeCount < 0 || storedLives[lifeCount]) return false
        storedLives.set(lifeCount)
        true
    }

    private suspend fun loadStoredLives() {
        val stored = runCatching { repository.storedSensorMinutes(mac, 0L, Long.MAX_VALUE) }.getOrElse { e ->
            if (e is CancellationException) throw e
            emptySet()
        }
        synchronized(storedLives) { stored.forEach { if (it >= 0) storedLives.set(it) } }
    }

    private suspend fun persist(mgdl: Int, atMs: Long, lifeCount: Int, arrow: String, makeCurrent: Boolean, mark: SensorRangeMark? = null) {
        if (!firstTime(lifeCount)) return
        val ageMin = lifeCount.coerceAtLeast(0)
        val delta = if (makeCurrent) changes.next(mac, atMs, mgdl.takeIf { mark == null })?.mgDl ?: 0 else 0
        repository.storeExternalReading(
            dateMs = atMs,
            sgvMgDl = mgdl.toDouble(),
            arrow = arrow,
            delta = delta,
            makeCurrent = makeCurrent,
            rawMmol = if (mark == null) mgdl / 18.0182 else null,
            calibFactor = 1.0,
            sensorMac = mac,
            sensorAgeMin = ageMin,
            confirmed = null,
            rangeMark = mark,
            onNotStored = { synchronized(storedLives) { storedLives.clear(lifeCount) } }
        )
        if (makeCurrent) statusHolder.onReading(ageMin, startMs, atMs)
    }

    /** Seta do próprio sensor (1..5, a mesma escala de `trend2rate` do Juggluco); sem ela, pela taxa. */
    private fun arrowFor(m: Libre3Protocol.OneMinute): String = when (m.trend) {
        1 -> "↓"
        2 -> "↘"
        3 -> "→"
        4 -> "↗"
        5 -> "↑"
        else -> m.rateMgDlPerMin?.let { r ->
            when { r <= -2 -> "↓"; r <= -1 -> "↘"; r < 1 -> "→"; r < 2 -> "↗"; else -> "↑" }
        } ?: ""
    }

    private fun hexToBytes(hex: String): ByteArray =
        if (hex.length % 2 != 0) ByteArray(0) else ByteArray(hex.length / 2) { hex.substring(2 * it, 2 * it + 2).toInt(16).toByte() }

    private fun bytesToHex(b: ByteArray) = b.joinToString("") { "%02x".format(it) }
}
