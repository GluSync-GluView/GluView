package com.gluview.app.data.dexcom

import android.content.Context
import android.os.PowerManager
import android.os.SystemClock
import com.gluview.app.R
import com.gluview.app.data.accuchek.cgm.SmartGuideRules
import com.gluview.app.data.datastore.AppPreferences
import com.gluview.app.data.repository.GlucoseRepository
import com.gluview.app.data.sensor.LongWait
import com.gluview.app.data.sensor.ReadingDelta
import com.gluview.app.data.sibionics.SibionicsStatusHolder
import com.gluview.app.data.source.DataSourceType
import com.gluview.app.data.source.GlucoseSource
import com.gluview.app.domain.model.ReadingQuality
import com.gluview.app.notification.NotificationHelper
import com.gluview.app.util.AppLogger
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Orquestrador da leitura direta do Dexcom G6 — mesmo papel do
 * [com.gluview.app.data.accuchek.AccuChekSource]/[com.gluview.app.data.medlevensohn.MedLevensohnSource].
 *
 * Precisa do **Transmitter ID** (6 caracteres impressos no transmissor), digitado no assistente
 * ([AppPreferences.dexcomG6TransmitterId]). O G6 entrega uma leitura a cada 5 min numa conexão curta
 * ([DexcomG6BleManager]); depois de cada uma a fonte volta a esperar o próximo anúncio.
 *
 * Revisado contra o xDrip em 15/11/2026 (plano 14_, V3): hora real da leitura pelo relógio do
 * transmissor (não pelo início da sessão), estado de calibração (aquecimento, fim, falha), tendência em
 * décimos de mg/dL/min e backfill de furos de até 3 h. Validado no transmissor virtual; ainda sem
 * transmissor real.
 */
@Singleton
class DexcomG6Source @Inject constructor(
    @ApplicationContext private val context: Context,
    private val ble: DexcomG6BleManager,
    private val repository: GlucoseRepository,
    private val statusHolder: SibionicsStatusHolder,
    private val preferences: AppPreferences,
    private val notificationHelper: NotificationHelper,
    private val appLogger: AppLogger
) : DexcomG6BleManager.Listener, GlucoseSource {

    private companion object {
        /** A idade gravada é em minutos inteiros. */
        const val SAME_START_MS = 2 * 60_000L
        const val LOG = "DEXCOM_G6_SRC"
        const val MMOL_TO_MGDL = 18.0182
        /** O xDrip pergunta a hora a cada 2 h (e sempre no aquecimento ou sem sessão conhecida). */
        const val TIME_QUERY_EVERY_MS = 2 * 60 * 60_000L
        /**
         * Espera para voltar a aguardar o anúncio depois de um ciclo sem leitura nova. Rearmar na hora reconectava em
         * milissegundos no mesmo link e virava laço (achado no transmissor virtual com o ID errado); o
         * transmissor só volta a anunciar no próximo ciclo (~5 min).
         */
        const val REARM_DELAY_MS = 30_000L
        /** O Android recusou a conexão ou a busca (sem permissão, Bluetooth desligado): espera antes de tentar de novo. */
        const val REFUSED_RETRY_MS = 2 * 60_000L
        /** Sem ciclo nenhum nesse tempo (dois perdidos), a tela passa a "Desconectado". */
        const val OFFLINE_AFTER_MS = 11 * 60_000L
        /** Três ciclos sem o transmissor aparecer: avisa, e a busca é refeita neste ritmo (o Android corta as longas). */
        const val SEARCH_ROUND_MS = 15 * 60_000L
        const val WARN_BOND_LOSSES = 2
        /** Uma hora de pedidos sem o histórico chegar: o transmissor não o tem. */
        const val MAX_GAP_TRIES = 12
        const val WARMUP_MIN = 120
    }

    @Volatile private var scope: CoroutineScope? = null
    @Volatile private var currentMac: String? = null
    @Volatile private var stopped = false
    private val changes = ReadingDelta()
    @Volatile private var txStartMs = 0L
    @Volatile private var lastStoredMs = 0L
    @Volatile private var lastTimeQueryMs = 0L
    @Volatile private var lastState: DexcomCalibrationState? = null
    @Volatile private var warnedWrongId = false
    /** Leitura que chegou antes da hora do transmissor (1º ciclo): gravada quando a hora chega. */
    @Volatile private var pendingCurrent: DexcomGlucose? = null
    @Volatile private var lastSequence = -1
    /** Também conta as sem glicemia (aquecimento): a mesma de novo = o transmissor ainda está no ciclo que já foi lido. */
    @Volatile private var lastDeliveredSequence = -1
    @Volatile private var rearmJob: kotlinx.coroutines.Job? = null
    private val pause = LongWait()
    /** Segura o celular acordado na espera curta entre ciclos: dormindo, ela passaria do próximo anúncio. */
    private val awake by lazy {
        context.getSystemService(PowerManager::class.java)?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "GluView:g6")?.apply { setReferenceCounted(false) }
    }
    /** O ciclo que está terminando trouxe leitura nova. */
    @Volatile private var delivered = false
    // Horas no relógio que anda com o celular dormindo; 0 = não vale.
    @Volatile private var lastCycleMs = 0L
    @Volatile private var searchSinceMs = 0L
    @Volatile private var searchWarned = false
    @Volatile private var bondLosses = 0
    /** O endereço em uso já aceitou o ID: só assim ele é salvo. */
    @Volatile private var addressProven = false
    /** Mesmo final de nome, outro transmissor: não aceitaram o ID. */
    private val refusedMacs = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
    /** Desde quando falta histórico (0 = nada falta). Fica gravado: a conexão pode cair antes de ele chegar. */
    @Volatile private var gapFromMs = 0L
    @Volatile private var gapTries = 0
    @Volatile private var battery = DexcomBattery.OK
    /** Os testes encurtam. */
    @Volatile internal var refusedRetryMs = REFUSED_RETRY_MS

    override fun start(type: DataSourceType) {
        if (scope != null) return
        stopped = false
        val s = CoroutineScope(SupervisorJob() + Dispatchers.IO + appLogger.crashGuard(LOG))
        scope = s

        s.launch {
            val transmitterId = preferences.dexcomG6TransmitterId.first()
            val savedMac = preferences.dexcomG6Mac.first()
            txStartMs = preferences.dexcomG6TxStartMs.first()
            // Gravada com a hora do celular adiantada, faria as leituras de agora parecerem velhas.
            lastStoredMs = minOf(preferences.dexcomG6LastReadingMs.first(), System.currentTimeMillis())
            lastTimeQueryMs = 0L
            lastState = null
            warnedWrongId = false
            pendingCurrent = null
            lastSequence = -1
            delivered = false
            lastCycleMs = 0L
            searchSinceMs = 0L
            searchWarned = false
            bondLosses = 0
            addressProven = savedMac.isNotBlank()
            refusedMacs.clear()
            gapFromMs = preferences.dexcomGapFrom(savedMac); gapTries = 0
            battery = DexcomBattery.OK

            if (!DexcomGatt.isValidTransmitterId(transmitterId)) {
                appLogger.error(LOG, "Transmitter ID ausente ou inválido — configure o G6 no assistente")
                return@launch
            }
            if (stopped) return@launch
            ble.configure(transmitterId)
            ble.setListener(this@DexcomG6Source)
            statusHolder.restoreAnchor(transmitterId, 0L)
            statusHolder.onSensorLifetime(warmupMinutes = WARMUP_MIN)
            appLogger.usage(LOG, "Iniciando Dexcom G6", mapOf("macSalvo" to savedMac.isNotBlank(), "relogioConhecido" to (txStartMs > 0)))

            if (savedMac.isNotBlank()) {
                currentMac = savedMac
                waitForTransmitter(savedMac, 0L)
            } else search()
        }
    }

    /** Ainda sem endereço: procura; se o Android recusar a busca, insiste até ele aceitar. */
    private fun search(afterMs: Long = 0L) {
        searchSinceMs = SystemClock.elapsedRealtime()
        rearmJob?.cancel()
        rearmJob = scope?.launch {
            pause.wait(afterMs)
            while (!stopped && !startSearch()) pause.wait(refusedRetryMs)
            if (stopped) ble.stopScan() // parou enquanto a busca abria
        }
    }

    private fun startSearch(): Boolean = ble.startScan(relaxed = searchWarned, onFailed = { if (!stopped && currentMac == null) search(refusedRetryMs) }) { _, mac, _ ->
        if (mac !in refusedMacs) {
            ble.stopScan()
            currentMac = mac
            if (!ble.connect(mac, waitForAdvert = false)) waitForTransmitter(mac, REARM_DELAY_MS)
        }
    }

    /** Espera o próximo anúncio, sem prazo; se o Android recusar a conexão, insiste até ele aceitar. */
    private fun waitForTransmitter(mac: String, afterMs: Long) {
        rearmJob?.cancel()
        rearmJob = scope?.launch {
            if (afterMs > 0L) runCatching { awake?.acquire(afterMs + 5_000L) }
            pause.wait(afterMs)
            while (!stopped && !ble.connect(mac, waitForAdvert = true)) pause.wait(refusedRetryMs)
        }
    }

    override suspend fun checkLink() {
        if (stopped) return
        pause.wakeIfDue()
        ble.checkLink()
        val now = SystemClock.elapsedRealtime()
        if (lastCycleMs > 0L && now - lastCycleMs >= OFFLINE_AFTER_MS) {
            lastCycleMs = 0L
            appLogger.usage(LOG, "Sem ciclo do transmissor há 11 min")
            statusHolder.onConnectionChanged(false)
        }
        if (currentMac == null && searchSinceMs > 0L && now - searchSinceMs >= SEARCH_ROUND_MS) {
            appLogger.error(LOG, "O transmissor não apareceu na busca — procurando de novo")
            if (!searchWarned && !warnedWrongId) notificationHelper.showSensorWarning(R.string.dexcom_warn_not_found_title, R.string.dexcom_warn_not_found_body)
            searchWarned = true
            search()
        }
    }

    override fun stop() {
        appLogger.usage(LOG, "Parando Dexcom G6")
        stopped = true
        ble.setListener(null)
        ble.stopScan()
        rearmJob?.cancel(); rearmJob = null
        runCatching { awake?.release() }
        ble.disconnect()
        statusHolder.onConnectionChanged(false)
        notificationHelper.cancelSensorWarning()
        scope?.cancel(); scope = null
        changes.reset()
        currentMac = null
    }

    // ── Listener ─────────────────────────────────────────────────────────────────────────────

    override fun onConnectionChanged(connected: Boolean) {
        // O G6 desconecta a cada leitura: "conectado" na tela = os ciclos estão chegando (ver onGlucose).
        if (connected || stopped) return
        val mac = currentMac ?: return
        // Ciclo normal: já deixa a próxima conexão esperando, antes que o celular volte a dormir.
        val again = delivered
        delivered = false
        if (!again || !ble.connect(mac, waitForAdvert = true)) waitForTransmitter(mac, REARM_DELAY_MS)
    }

    override fun onBondLost() {
        if (++bondLosses == WARN_BOND_LOSSES)
            notificationHelper.showSensorWarning(R.string.dexcom_warn_bond_title, R.string.dexcom_warn_bond_body)
    }

    override fun onAuthenticated() {
        warnedWrongId = false
        appLogger.usage(LOG, "Autenticado — pedindo a glicemia")
        val mac = currentMac
        if (addressProven || mac == null) return
        addressProven = true
        scope?.launch { preferences.saveDexcomG6Mac(mac) }
    }

    override fun onWrongTransmitterId() {
        if (!addressProven) currentMac?.let { mac ->
            appLogger.usage(LOG, "Este transmissor não é o do ID — procurando outro", mapOf("mac" to mac))
            refusedMacs += mac
            currentMac = null
            search(REARM_DELAY_MS)
        }
        if (warnedWrongId) return
        warnedWrongId = true
        notificationHelper.showSensorWarning(R.string.dexcom_warn_wrong_id_title, R.string.dexcom_warn_wrong_id_body)
    }

    override fun onRssi(rssi: Int) {
        statusHolder.onRssi(rssi)
    }

    override fun onBluetoothTurnedOn() {
        if (stopped) return
        val mac = currentMac ?: run { search(); return }
        appLogger.usage(LOG, "Bluetooth religado — voltando a esperar o transmissor", mapOf("mac" to mac))
        waitForTransmitter(mac, 0L)
    }

    override fun onGlucose(reading: DexcomGlucose): DexcomG6BleManager.FollowUp {
        val now = System.currentTimeMillis()
        val state = reading.calibrationState
        appLogger.usage(LOG, "Glicemia do transmissor", mapOf(
            "mgdl" to reading.mgdl, "estado" to state.name, "seq" to reading.sequence, "tendencia" to reading.trend))
        lastCycleMs = SystemClock.elapsedRealtime()
        statusHolder.onConnectionChanged(true)
        if (searchWarned || bondLosses >= WARN_BOND_LOSSES) notificationHelper.cancelSensorWarning()
        searchWarned = false
        bondLosses = 0
        delivered = reading.sequence != lastDeliveredSequence
        lastDeliveredSequence = reading.sequence
        if (state != lastState) onStateChanged(state)
        lastState = state
        checkBattery(DexcomBattery.of(reading.status))
        // Backfill só com o sensor medindo (`readyForBackfill` do xDrip); a mesma leitura entregue de novo
        // (duas conexões no mesmo ciclo) não grava.
        backfillAllowed = state.usable
        if (state.usable && reading.sequence != lastSequence) {
            if (txStartMs > 0L) storeCurrent(reading, now)
            else pendingCurrent = reading // sem relógio ainda: a hora é pedida agora (askTime) e grava em seguida
        }
        val askTime = txStartMs <= 0L || now - lastTimeQueryMs > TIME_QUERY_EVERY_MS ||
            state.warmingUp || statusHolder.status.value.sensorStartMs <= 0L
        return DexcomG6BleManager.FollowUp(askTime)
    }

    override fun onTransmitterTime(time: TransmitterTime) {
        val now = System.currentTimeMillis()
        lastTimeQueryMs = now
        txStartMs = DexcomG6Clock.transmitterStartMs(now, time.currentTimeSec)
        val sessionStart = DexcomG6Clock.sessionStartMs(txStartMs, time)
        appLogger.usage(LOG, "Hora do transmissor", mapOf(
            "segundos" to time.currentTimeSec, "sessaoEmAndamento" to time.sessionInProgress, "inicioSessao" to (sessionStart ?: 0L)))
        scope?.launch { preferences.saveDexcomG6TxStartMs(txStartMs) }
        if (sessionStart != null) statusHolder.moveAnchor(sessionStart)
        pendingCurrent?.let { pendingCurrent = null; storeCurrent(it, now) }
    }

    /**
     * Grava a leitura atual com a hora real (relógio do transmissor). Decidido aqui, na hora: a janela de
     * backfill é pedida logo em seguida nesta mesma conexão e depende da última leitura antes desta.
     */
    private fun storeCurrent(reading: DexcomGlucose, now: Long) {
        val atMs = DexcomG6Clock.readingTimeMs(txStartMs, reading.timestampSec, now)
        lastSequence = reading.sequence
        if (gapFromMs == 0L && (lastStoredMs <= 0L || atMs - lastStoredMs > DexcomG6Backfill.GAP_MS))
            setGap(maxOf(lastStoredMs, now - DexcomG6Backfill.MAX_PERIOD_MS))
        if (atMs > lastStoredMs) lastStoredMs = atMs
        scope?.launch { persist(reading.mgdl, atMs, reading.trendPerMinute, current = true, displayOnly = reading.displayOnly) }
    }

    override fun backfillWindow(): Pair<Int, Int>? {
        if (gapTries >= MAX_GAP_TRIES) setGap(0L)
        if (!backfillAllowed || gapFromMs <= 0L) return null
        return DexcomG6Backfill.window(gapFromMs, System.currentTimeMillis(), txStartMs)?.also { gapTries++ }
    }

    @Volatile private var backfillAllowed = false

    private fun setGap(fromMs: Long) {
        gapFromMs = fromMs; gapTries = 0
        val mac = currentMac ?: return
        scope?.launch { preferences.saveDexcomGap(mac, fromMs) }
    }

    override fun onBackfill(records: List<DexcomBackfillRecord>, complete: Boolean) {
        if (txStartMs <= 0L) return
        val now = System.currentTimeMillis()
        val start = txStartMs
        scope?.launch {
            val missed = records.sortedBy { it.dexTimeSec }.count { r ->
                !persist(r.mgdl, DexcomG6Clock.readingTimeMs(start, r.dexTimeSec, now),
                    if (r.trend == 127) null else r.trend / 10f, current = false, displayOnly = r.displayOnly)
            }
            appLogger.usage(LOG, "Backfill gravado", mapOf("leituras" to records.size, "recusadas" to missed, "completo" to complete))
            if (complete && missed == 0) setGap(0L)
        }
    }

    /** Avisa quando a bateria do transmissor enfraquece ou acaba. */
    private fun checkBattery(now: DexcomBattery) {
        if (now == battery || now == DexcomBattery.UNKNOWN) return
        battery = now
        appLogger.usage(LOG, "Bateria do transmissor", mapOf("estado" to now.name))
        if (now == DexcomBattery.OK) return
        scope?.launch {
            if (preferences.sensorWarnEnabled.first())
                notificationHelper.showSensorWarning(R.string.dexcom_warn_battery_title, R.string.dexcom_warn_battery_body)
        }
    }

    private fun onStateChanged(state: DexcomCalibrationState) {
        appLogger.usage(LOG, "Estado do sensor mudou", mapOf("estado" to state.name))
        when {
            state.ended -> {
                statusHolder.onSensorLifetime(sessionEnded = true)
                notificationHelper.showSensorWarning(R.string.dexcom_warn_ended_title, R.string.dexcom_warn_ended_body)
            }
            state.failed -> {
                statusHolder.onSensorLifetime(sessionEnded = true)
                notificationHelper.showSensorWarning(R.string.dexcom_warn_failed_title, R.string.dexcom_warn_failed_body)
            }
            else -> {
                statusHolder.onSensorLifetime(sessionEnded = false)
                if (state.usable) notificationHelper.cancelSensorWarning()
            }
        }
    }

    // ── Persistência ─────────────────────────────────────────────────────────────────────────

    override suspend fun onWallClockJump(jumpMs: Long) {
        if (txStartMs > 0L) {
            txStartMs += jumpMs
            preferences.saveDexcomG6TxStartMs(txStartMs)
            lastTimeQueryMs = 0L // confere com o transmissor na próxima conexão
            if (gapFromMs > 0L) setGap(gapFromMs + jumpMs)
        }
        val mac = currentMac ?: return
        val start = statusHolder.status.value.sensorStartMs.takeIf { it > 0L } ?: return
        statusHolder.moveAnchor(start + jumpMs)
        changes.reset()
        val moved = repository.realignSensorReadings(mac, start + jumpMs, SAME_START_MS, null)
        if (moved > 0 || jumpMs < 0) {
            lastStoredMs += jumpMs
            preferences.saveDexcomG6LastReadingMs(lastStoredMs)
        }
        appLogger.usage(LOG, "Hora do celular mudou", mapOf("puloS" to jumpMs / 1000, "leiturasReacertadas" to moved))
    }

    /** False = o banco recusou, e a leitura continua faltando. */
    private suspend fun persist(mgdl: Int, atMs: Long, trendPerMin: Float?, current: Boolean, displayOnly: Boolean): Boolean {
        val mark = DexcomRange.markOf(mgdl)
        if (mgdl !in DexcomRange.MEASURABLE && mark == null) {
            appLogger.usage(LOG, "Leitura descartada (fora da faixa)", mapOf("mgdl" to mgdl))
            return true
        }
        val sessionStart = statusHolder.status.value.sensorStartMs
        val ageMin = if (sessionStart > 0L) ((atMs - sessionStart) / 60_000L).toInt().coerceAtLeast(0) else 0
        // A mesma leitura volta no histórico, ou depois de reabrir o app, com alguns segundos de diferença na hora.
        val again = repository.storedReadingTimes(currentMac.orEmpty(), atMs - SAME_READING_MS, atMs + SAME_READING_MS)
        if (again.isNotEmpty()) {
            if (current) statusHolder.onReading(ageMin, sessionStart.takeIf { it > 0L } ?: atMs, again.max())
            return true
        }
        // "LO"/"HI" não é um número: não há variação para ele nem a partir dele.
        val change = if (current) changes.next(currentMac.orEmpty(), atMs, mgdl.takeIf { mark == null }) else null
        val mmol = mgdl / MMOL_TO_MGDL
        var stored = true
        repository.storeExternalReading(
            dateMs       = atMs,
            sgvMgDl      = (mark?.storedMgDl ?: mgdl).toDouble(),
            // Sem tendência do transmissor (127): pela variação desde a última leitura; depois de um buraco, sem seta.
            arrow        = SmartGuideRules.arrowFor(trendPerMin) ?: SmartGuideRules.arrowFor(change?.ratePerMin?.toFloat()) ?: "",
            delta        = change?.mgDl ?: 0,
            makeCurrent  = current,
            rawMmol      = mmol.takeIf { mark == null },
            calibFactor  = 1.0, // algoritmo do próprio transmissor (calibração de fábrica)
            sensorMac    = currentMac ?: "",
            sensorAgeMin = ageMin,
            confirmed    = null,
            rangeMark    = mark,
            quality      = if (displayOnly) ReadingQuality.DISPLAY_ONLY else ReadingQuality.NORMAL,
            onNotStored  = { stored = false }
        )
        if (displayOnly) appLogger.usage(LOG, "Leitura só para exibição: fica fora da dose",
            mapOf("mgdl" to mgdl, "horaMs" to atMs, "atual" to current))
        if (current) {
            if (mark == null) statusHolder.onRawMmol(mmol)
            statusHolder.onReading(ageMin, sessionStart.takeIf { it > 0L } ?: atMs, atMs)
        }
        if (!stored) return false // o histórico do transmissor a traz de novo
        if (atMs > lastStoredMs) lastStoredMs = atMs
        preferences.saveDexcomG6LastReadingMs(lastStoredMs)
        return true
    }
}
