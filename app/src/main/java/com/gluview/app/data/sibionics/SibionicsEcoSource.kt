package com.gluview.app.data.sibionics

import android.content.Context
import android.content.Intent
import android.os.SystemClock
import com.gluview.app.data.datastore.AppPreferences
import com.gluview.app.data.repository.GlucoseRepository
import com.gluview.app.data.repository.SensorHistoryRepository
import com.gluview.app.data.source.DataSourceType
import com.gluview.app.data.source.GlucoseSource
import com.gluview.app.service.GluSyncService
import com.gluview.app.util.AppLogger
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.cancellation.CancellationException

/**
 * GS1 Eco como fonte do serviço: lê os registros ([EcoReader]), calcula a glicemia ([EcoGlucoseTracker]) e a entrega
 * ao app como a de qualquer sensor. Só não vai para o AndroidAPS nem para outro lugar de onde ele lê, e não entra na
 * correção da dose ([EcoGlucoseEngine.isEcoSensor]).
 */
@Singleton
class SibionicsEcoSource @Inject internal constructor(
    @ApplicationContext private val context: Context,
    private val ble: EcoBleManager,
    private val store: EcoRecordStore,
    private val preferences: AppPreferences,
    private val statusHolder: SibionicsStatusHolder,
    private val repository: GlucoseRepository,
    private val sensorHistory: SensorHistoryRepository,
    private val appLogger: AppLogger
) : GlucoseSource {

    private val _status = MutableStateFlow(EcoStatus())
    val status: StateFlow<EcoStatus> = _status.asStateFlow()

    /**
     * O assistente está cuidando do início de um sensor: é ele quem mostra o resultado e desfaz, se for o caso. Chamado
     * se o pedido vencer antes disso, com "o antigo já foi encerrado?". Null = ninguém no assistente.
     */
    @Volatile var wizard: ((endedOld: Boolean) -> Unit)? = null
    @Volatile private var reader: EcoReader? = null

    @Volatile private var scope: CoroutineScope? = null
    private val reading = Mutex()

    override fun start(type: DataSourceType) {
        if (scope != null) return
        val s = CoroutineScope(SupervisorJob() + Dispatchers.IO + appLogger.crashGuard(LOG))
        scope = s
        // Uma leitura por vez: ao reiniciar, a nova espera a anterior soltar o Bluetooth.
        s.launch { reading.withLock { try { read() } finally { ble.detach() } } }
    }

    override fun stop() {
        val s = scope ?: return
        scope = null
        s.cancel()
        statusHolder.onConnectionChanged(false)
        _status.value = EcoStatus()
        appLogger.usage(LOG, "Leitura do Eco parada")
    }

    /**
     * Para e espera a leitura terminar de verdade: depois disto, nada mais vai ao transmissor nem às preferências.
     * True = um sensor novo pode ter começado sem confirmação.
     */
    suspend fun stopAndWait(): Boolean {
        var unsure = false
        do {
            val stopping = reader
            stop()
            // Se o serviço ligar a leitura de novo bem neste instante, para essa também.
            val stopped = withTimeoutOrNull(STOP_WAIT_MS) { reading.withLock { true } }
            if (stopping?.startUnsure == true) unsure = true
        } while (stopped == null)
        return unsure
    }

    private suspend fun CoroutineScope.read() {
        val transmitter = preferences.ecoTransmitter.first()
        val mac = preferences.ecoMac.first()
        val sensorCode = preferences.ecoSensorCode.first()
        val request = preferences.ecoStart.first()
        if (transmitter.isBlank() || mac.isBlank()) {
            appLogger.error(LOG, "Eco sem transmissor configurado")
            return
        }
        statusHolder.resetForNewSensor(sensorCode)
        // Tudo passa por uma fila só: pacotes, quedas e prazos são tratados na ordem, um de cada vez.
        val events = Channel<EcoEvent>(Channel.UNLIMITED)
        ble.attach(onEvent = { events.trySend(it) }, onRssi = statusHolder::onRssi)
        // Só o pedido mais novo interessa: cada um calcula tudo o que falta. À parte, para o cálculo do histórico
        // inteiro (segundos) não atrasar a conversa com o transmissor.
        val progress = Channel<EcoStoredSession>(Channel.CONFLATED)
        launch { calculate(progress, transmitter) }
        launch { while (true) { delay(RESEND_CHECK_MS); resendCorrected(sensorCode) } }
        val logger = EcoLogger { message, extras -> appLogger.usage(LOG, message, extras) }
        val reader = EcoReader(mac, transmitter, sensorCode, ble, store, SystemEcoClock, request = request,
            onEndUsed = { preferences.useEcoEndAllowed() }, onStarted = { preferences.clearEcoStart() },
            onStored = { progress.trySend(it) }, onStatus = ::publish, logger = logger)
        this@SibionicsEcoSource.reader = reader
        guarded(reader) { reader.start() }
        while (isActive) {
            val event = withTimeoutOrNull(reader.waitMs()) { events.receive() } ?: EcoEvent.Timeout
            guarded(reader) { reader.on(event) }
            if (request != null) giveUpStart(reader.status)
        }
    }

    /**
     * O sensor novo não começou, e o pedido venceu ou não há ninguém no assistente para decidir: volta ao sensor que
     * estava em uso, em vez de ficar parado sem ler nenhum.
     */
    private fun giveUpStart(status: EcoStatus) {
        val asking = wizard
        val stopped = status.phase == EcoStatus.Phase.BUSY || status.phase == EcoStatus.Phase.START_REFUSED || status.phase == EcoStatus.Phase.REFUSED
        if (status.phase != EcoStatus.Phase.START_EXPIRED && (asking != null || !stopped)) return
        wizard = null
        asking?.invoke(status.endedOld)
        // Escopo próprio: trocar de fonte cancela o desta no meio.
        CoroutineScope(SupervisorJob() + Dispatchers.Main).launch {
            if (!preferences.undoEcoStart()) return@launch
            appLogger.usage(LOG, "Início do Eco não terminou; voltando ao sensor anterior", mapOf("situacao" to status.phase.name))
            // Sem parar o serviço: com o app fechado, o Android pode não deixar ligá-lo de novo.
            runCatching {
                context.startService(Intent(context, GluSyncService::class.java).setAction(GluSyncService.ACTION_RECONNECT_ACTIVE_SENSOR))
            }.onFailure { appLogger.error(LOG, "Falha ao voltar ao sensor anterior", mapOf("erro" to (it.message ?: it::class.simpleName.orEmpty()))) }
        }
    }

    /**
     * O código do sensor foi corrigido (EcoModule): a glicemia que já tinha ido ao GluSync saiu do código errado. Manda
     * de novo a recalculada, que tem as mesmas horas e toma o lugar dela.
     */
    private suspend fun resendCorrected(sensorCode: String) {
        val fromMs = preferences.ecoResendFrom.first()
        val status = _status.value
        if (fromMs == 0L || status.pending > 0 || status.glucose != EcoGlucoseState.READING) return
        val readings = repository.getRecentReadings(fromMs).filter { it.sensorMac == sensorCode }
        if (readings.isEmpty() || readings.chunked(RESEND_BATCH).any { !repository.sendReadingsToCloud(it) }) return
        preferences.clearEcoResend()
        appLogger.usage(LOG, "Glicemias recalculadas enviadas de novo ao GluSync", mapOf("quantidade" to readings.size))
    }

    private suspend fun guarded(reader: EcoReader, block: suspend () -> Unit) {
        try { block() } catch (e: CancellationException) { throw e } catch (e: Exception) {
            reader.recover(e::class.simpleName.orEmpty())
        }
    }

    private fun publish(status: EcoStatus) {
        // A fonte já parou: um último aviso não pode marcar o sensor como conectado.
        if (scope == null) return
        _status.update { status.copy(glucose = it.glucose) }
        if (status.startSecs > 0) {
            val startMs = status.startSecs * 1000
            val before = statusHolder.status.value
            // Sensor trocado com a leitura ligada: o início e o índice do anterior não valem mais.
            if (before.sensorStartMs != 0L && before.sensorStartMs != startMs) statusHolder.resetForNewSensor(before.serial.orEmpty())
            statusHolder.onSensorClock(status.lastIndex, startMs)
        }
        statusHolder.onConnectionChanged(status.phase == EcoStatus.Phase.RECEIVING)
    }

    // ── Glicemia ───────────────────────────────────────────────────────────────

    private suspend fun calculate(progress: Channel<EcoStoredSession>, transmitter: String) {
        val writer = Writer(transmitter)
        fun tracker() = EcoGlucoseTracker(store, writer::write) { message, extras -> appLogger.usage(LOG, message, extras) }
        var tracker = tracker()
        var errors = 0
        var retryAtMs = 0L
        for (session in progress) {
            if (SystemClock.elapsedRealtime() < retryAtMs) continue
            try {
                tracker.advance(session)
                writer.publishLatest(session)
                errors = 0
                _status.update { it.copy(glucose = tracker.state) }
            } catch (e: CancellationException) { throw e } catch (e: Exception) {
                appLogger.error(LOG, "Falha ao calcular a glicemia", mapOf("erro" to "${e::class.simpleName}: ${e.message}"))
                tracker = tracker() // recomeça do primeiro registro
                if (++errors >= MAX_ERRORS) {
                    retryAtMs = SystemClock.elapsedRealtime() + ERROR_WAIT_MS
                    _status.update { it.copy(glucose = EcoGlucoseState.FAILED) }
                }
            }
        }
    }

    /** Grava as glicemias e avisa o app da mais nova. O sensor é identificado pelo código dele: o transmissor é reusado. */
    private inner class Writer(private val transmitter: String) {
        private var last: EcoGlucose? = null
        private var lastDelta = 0
        private var lastSensor = ""
        /** Hora da última que virou a leitura atual. */
        private var currentMs = 0L

        suspend fun write(session: EcoStoredSession, values: List<EcoGlucose>) {
            val sensor = session.sensorCode
            if (sensor != lastSensor) { lastSensor = sensor; last = null; registerSensorPeriod(sensor) }
            val stored = repository.storedSensorMinutes(sensor, values.first().timeSecs * 1000 - MINUTE_MS, values.last().timeSecs * 1000 + MINUTE_MS)
            var saved = 0
            for (value in values) {
                val mgdl = mgdl(value)
                lastDelta = last?.takeIf { value.index - it.index in 1..DELTA_MAX_GAP_MIN }?.let { mgdl - mgdl(it) } ?: 0
                last = value
                if (value.index !in stored && mgdl in PLAUSIBLE_MGDL) { store(sensor, value, current = false); saved++ }
            }
            if (saved > 0) appLogger.usage(LOG, "Glicemias gravadas",
                mapOf("quantidade" to saved, "ultimoMinuto" to values.last().index, "mgdl" to mgdl(values.last()), "seta" to values.last().arrow))
        }

        /**
         * Com o histórico em dia, a mais nova passa a ser a leitura atual do app: é ela que aparece e que os alertas
         * avaliam. Separado de [write]: ela pode ter sido calculada antes de o último pacote chegar, ou já estar gravada.
         */
        suspend fun publishLatest(session: EcoStoredSession) {
            val value = last ?: return
            val atMs = value.timeSecs * 1000
            if (session.sensorCode != lastSensor || atMs <= currentMs || _status.value.pending > 0) return
            if (System.currentTimeMillis() - atMs > LIVE_MAX_AGE_MS || mgdl(value) !in PLAUSIBLE_MGDL) return
            currentMs = atMs
            store(lastSensor, value, current = true) // o banco ignora a repetida
            statusHolder.onRawMmol(value.mmol)
            statusHolder.onReading(value.index, session.startSecs * 1000, atMs)
        }

        private suspend fun store(sensor: String, value: EcoGlucose, current: Boolean) = repository.storeExternalReading(
            dateMs = value.timeSecs * 1000, sgvMgDl = mgdl(value).toDouble(), arrow = value.arrow, delta = lastDelta,
            makeCurrent = current, rawMmol = value.mmol, sensorMac = sensor, sensorAgeMin = value.index)

        private fun mgdl(value: EcoGlucose) = Math.round(value.mmol * MMOL_TO_MGDL).toInt()

        /** Período no histórico de sensores (Room + GluSync) quando o ativo não é este sensor. */
        private suspend fun registerSensorPeriod(sensor: String) {
            val source = DataSourceType.SIBIONICS_GS1_ECO.id
            val active = sensorHistory.observeActive().first()
            if (active != null && active.source == source && active.serial == sensor) return
            runCatching { sensorHistory.startNew(sensor, sensor, transmitter, source) }
                .onFailure { appLogger.error(LOG, "Falha ao registrar sensor no histórico") }
        }
    }

    private object SystemEcoClock : EcoClock {
        override fun nowSecs() = System.currentTimeMillis() / 1000
        override fun elapsedMs() = SystemClock.elapsedRealtime()
    }

    private companion object {
        const val LOG = "SIBIONICS_ECO"
        const val MINUTE_MS = 60_000L
        const val MMOL_TO_MGDL = 18.0182
        /** Fora disto não é glicemia de gente. */
        val PLAUSIBLE_MGDL = 20..600
        /**
         * Sai uma glicemia a cada 5 minutos, na hora do relógio do transmissor. A folga cobre um relógio atrasado: sem
         * ela, a glicemia nunca seria a atual e nenhum alerta tocaria. Mais velha que isto, quem avisa é o "Sem sinal"
         * (a calculadora de dose também não aceita mais que 15 minutos).
         */
        const val LIVE_MAX_AGE_MS = 15 * MINUTE_MS
        const val STOP_WAIT_MS = 2_000L
        const val RESEND_CHECK_MS = 10 * MINUTE_MS
        /** O GluSync aceita até 5000 por vez. */
        const val RESEND_BATCH = 4000
        const val DELTA_MAX_GAP_MIN = 10
        const val MAX_ERRORS = 3
        const val ERROR_WAIT_MS = 10 * MINUTE_MS
    }
}
