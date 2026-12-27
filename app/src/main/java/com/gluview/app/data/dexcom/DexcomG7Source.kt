package com.gluview.app.data.dexcom

import android.os.SystemClock
import com.gluview.app.R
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
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.abs

/**
 * PT-3 — leitura direta do Dexcom G7, mesmo papel do [DexcomG6Source]. Pede o código de pareamento
 * (4 dígitos) e exige o G7 já pareado pelo app oficial da Dexcom neste celular (ver [DexcomG7Auth]).
 *
 * Regras de saúde: aquecimento, fim, expiração e falha nunca viram glicemia ([G7SensorState.usable]);
 * a leitura é datada pela idade que o próprio G7 informa; buracos são preenchidos pelo histórico do
 * sensor (backfill), sem duplicar o que já está gravado. SEM TESTE COM SENSOR REAL.
 */
@Singleton
class DexcomG7Source @Inject constructor(
    private val ble: DexcomG7BleManager,
    private val repository: GlucoseRepository,
    private val statusHolder: SibionicsStatusHolder,
    private val preferences: AppPreferences,
    private val notificationHelper: NotificationHelper,
    private val appLogger: AppLogger
) : DexcomG7BleManager.Listener, GlucoseSource {

    private companion object {
        /** O início é calculado a cada leitura e balança; a idade gravada é em minutos inteiros. */
        const val SAME_START_MS = 2 * 60_000L
        const val LOG = "DEXCOM_G7_SRC"
        const val MMOL_TO_MGDL = 18.0182
        const val PERIOD_MS = 5 * 60_000L
        /** O G7 guarda até 24 h de histórico. */
        const val MAX_BACKFILL_MS = 24 * 3_600_000L
        /** O Android recusou (sem permissão) ou o G7 novo ainda não foi pareado: espera antes de olhar de novo. */
        const val LOOK_AGAIN_MS = 2 * 60_000L
        const val RETRY_AFTER_FAILURE_MS = 30_000L
        /** Dois ciclos perdidos. */
        const val OFFLINE_AFTER_MS = 11 * 60_000L
        /** Dois anúncios (o G7 fala a cada 5 min) para cada candidato. */
        const val TRIAL_MS = 11 * 60_000L
        /** Uma hora de pedidos sem o histórico chegar: o sensor não o tem. */
        const val MAX_GAP_TRIES = 12
        const val MAX_LIFETIME_ASKS = 3
    }

    @Volatile private var scope: CoroutineScope? = null
    @Volatile private var connectJob: kotlinx.coroutines.Job? = null
    @Volatile private var currentMac: String? = null
    @Volatile private var hasSavedKey = false
    @Volatile private var stopped = false
    private val changes = ReadingDelta()
    @Volatile private var lastStoredMs = 0L
    @Volatile private var sensorStartMs = 0L
    /** De qual G7 é o [sensorStartMs]. */
    @Volatile private var sensorStartMac: String? = null
    @Volatile private var lastState: G7SensorState? = null
    /** Buraco pedido ao sensor: só entra no histórico o que cai dentro dele. */
    @Volatile private var backfillWindow: LongRange? = null
    /** Desde quando falta histórico (0 = nada falta). Fica gravado: a conexão pode cair antes de ele chegar. */
    @Volatile private var gapFromMs = 0L
    @Volatile private var gapTries = 0
    @Volatile private var lifetime: G7Lifetime? = null
    @Volatile private var lifetimeAsks = 0
    @Volatile private var codeRefusals = 0
    private val picker = DexcomG7Picker(TRIAL_MS)
    private val pause = LongWait()
    /** Última conexão que autenticou, no relógio que anda com o celular dormindo; 0 = nenhuma recente. */
    @Volatile private var lastCycleMs = 0L
    /** Os testes encurtam. */
    @Volatile internal var lookAgainMs = LOOK_AGAIN_MS

    override fun start(type: DataSourceType) {
        if (scope != null) return
        stopped = false
        lastCycleMs = 0L
        codeRefusals = 0; lifetimeAsks = 0
        ble.codeRefused.value = false
        picker.reset()
        val s = CoroutineScope(SupervisorJob() + Dispatchers.IO + appLogger.crashGuard(LOG))
        scope = s
        connectJob = s.launch {
            val code = preferences.dexcomG7Code.first()
            if (!DexcomG7Auth.isValidPairingCode(code)) {
                appLogger.error(LOG, "Código de pareamento do G7 ausente — configure pelo assistente de sensor")
                return@launch
            }
            val key = preferences.dexcomG7Key.first().takeIf { it.length == 32 }?.let(::hexToBytes)
            lastStoredMs = repository.getLatestOnce()?.epochMs ?: 0L
            lifetime = G7Lifetime.decode(preferences.dexcomG7Lifetime.first())
            ble.configure(code, key)
            ble.setListener(this@DexcomG7Source)
            hasSavedKey = key != null
            // O que ficou de outro sensor (ou de outra marca) sai da tela já; o início certo vem na 1ª leitura.
            if (sensorStartMs > 0 && sensorStartMac == preferences.dexcomG7Mac.first()) statusHolder.adoptSensor("", sensorStartMs)
            else forgetSensorStart()
            findAndConnect()
        }
    }

    private suspend fun findAndConnect() {
        var trying: String? = null
        var warned = false
        while (!stopped) {
            // Com o Bluetooth desligado a lista de pareados vem vazia: não é falta de pareamento.
            if (!ble.isRadioOn) {
                appLogger.usage(LOG, "Bluetooth desligado — conecta quando ele voltar")
                return
            }
            val bonded = ble.bondedG7s()
            val saved = preferences.dexcomG7Mac.first()
            val mac = picker.pick(bonded.orEmpty().map { it.second }, saved, preferences.dexcomG7RetiredMacs.first(), SystemClock.elapsedRealtime())
            when {
                bonded == null -> appLogger.error(LOG, "Sem permissão de Bluetooth para ver o G7 pareado — tenta de novo depois")
                mac == null -> if (!warned) {
                    warned = true
                    appLogger.error(LOG, "Nenhum G7 pareado neste celular")
                    warnOfficialPairing()
                }
                else -> {
                    if (mac != trying) adopt(mac, saved)
                    if (mac == trying || ble.connect(mac)) {
                        trying = mac
                        if (mac == saved) return // já aceitou o código: é o sensor em uso
                    }
                }
            }
            pause.wait(lookAgainMs)
        }
    }

    private suspend fun adopt(mac: String, saved: String) {
        // A chave é de um sensor só: não vale para o que entrou no lugar.
        if (mac != saved && saved.isNotBlank()) { preferences.saveDexcomG7Key(""); hasSavedKey = false; ble.configure(preferences.dexcomG7Code.first(), null) }
        if (sensorStartMs > 0 && sensorStartMac != mac) forgetSensorStart()
        currentMac = mac
        gapFromMs = preferences.dexcomGapFrom(mac); gapTries = 0
        appLogger.usage(LOG, "Iniciando Dexcom G7", mapOf("mac" to mac, "chaveSalva" to hasSavedKey, "jaAceitouOCodigo" to (mac == saved)))
    }

    /** A idade, o fim e o estado são de um sensor só: não passam para o que entrou no lugar. */
    private fun forgetSensorStart() {
        sensorStartMs = 0L
        sensorStartMac = null
        lastState = null
        statusHolder.resetForNewSensor("")
    }

    override fun onBluetoothTurnedOn() {
        if (stopped) return
        connectJob?.cancel()
        connectJob = scope?.launch { findAndConnect() }
    }

    override fun onLinkFailed() {
        if (stopped) return
        connectJob?.cancel()
        connectJob = scope?.launch { pause.wait(RETRY_AFTER_FAILURE_MS); findAndConnect() }
    }

    override suspend fun checkLink() {
        if (stopped) return
        pause.wakeIfDue()
        ble.checkLink()
        if (lastCycleMs > 0L && SystemClock.elapsedRealtime() - lastCycleMs >= OFFLINE_AFTER_MS) {
            lastCycleMs = 0L
            appLogger.usage(LOG, "Sem ciclo do G7 há 11 min")
            statusHolder.onConnectionChanged(false)
        }
    }

    override fun stop() {
        appLogger.usage(LOG, "Parando Dexcom G7")
        stopped = true
        ble.setListener(null)
        ble.disconnect()
        statusHolder.onConnectionChanged(false)
        notificationHelper.cancelSensorWarning()
        scope?.cancel(); scope = null
        changes.reset()
        currentMac = null
        lastState = null
    }

    /** O G7 desconecta a cada leitura: "conectado" na tela = os ciclos estão chegando ([checkLink] diz quando param). */
    override fun onConnectionChanged(connected: Boolean) {
        if (!connected && ble.isRadioOn) return
        lastCycleMs = if (connected) SystemClock.elapsedRealtime() else 0L
        statusHolder.onConnectionChanged(connected)
    }

    override fun onRssi(rssi: Int) = statusHolder.onRssi(rssi)

    override fun onAuthenticated(sharedKey: ByteArray?) {
        notificationHelper.cancelSensorWarning()
        codeRefusals = 0
        ble.codeRefused.value = false
        if (sharedKey != null) hasSavedKey = true
        val mac = currentMac
        scope?.launch {
            // Aceitou o código de agora: é este o sensor em uso, mesmo que tivesse saído de uso antes.
            if (mac != null && preferences.dexcomG7Mac.first() != mac) preferences.saveDexcomG7Mac(mac)
            if (sharedKey != null) preferences.saveDexcomG7Key(bytesToHex(sharedKey))
        }
    }

    override fun onSavedKeyRefused() {
        hasSavedKey = false
        scope?.launch { preferences.saveDexcomG7Key("") }
    }

    override fun onNeedsOfficialPairing() = warnOfficialPairing()

    override fun onWrongCode() {
        hasSavedKey = false
        scope?.launch { preferences.saveDexcomG7Key("") }
        // Um pacote perdido na última rodada dá este mesmo erro: só vale na segunda vez seguida.
        if (++codeRefusals < 2) return
        codeRefusals = 0
        if (picker.refused()) {
            appLogger.usage(LOG, "O código não é deste G7 — tentando o próximo pareado")
            connectJob?.cancel()
            connectJob = scope?.launch { findAndConnect() }
            return
        }
        ble.codeRefused.value = true
        notificationHelper.showSensorWarning(R.string.dexcom_g7_warn_wrong_code_title, R.string.dexcom_g7_warn_wrong_code_body)
    }

    private fun warnOfficialPairing() {
        notificationHelper.showSensorWarning(
            R.string.dexcom_g7_warn_pair_official_title, R.string.dexcom_g7_warn_pair_official_body)
    }

    override fun onReading(packet: ByteArray) {
        val now = System.currentTimeMillis()
        val r = DexcomG7Data.reading(packet, now) ?: run {
            appLogger.error(LOG, "Registro de glicemia do G7 inválido"); return
        }
        scope?.launch { handle(r, now) }
    }

    override fun onBackfill(stream: ByteArray) {
        val start = sensorStartMs
        if (start <= 0) return
        val window = backfillWindow ?: return
        backfillWindow = null
        scope?.launch {
            val saved = repository.storedReadingTimes(currentMac.orEmpty(), window.first - SAME_READING_MS, window.last + SAME_READING_MS)
            val items = DexcomG7Data.backfill(stream, start)
                .filter { r -> r.atMs in window && saved.none { abs(it - r.atMs) < SAME_READING_MS } }
                .sortedBy { it.atMs }
            val missed = items.count { !store(it, makeCurrent = false) }
            appLogger.usage(LOG, "Histórico do G7 gravado", mapOf("leituras" to items.size, "recusadas" to missed))
            if (missed == 0) setGap(0L)
        }
    }

    private suspend fun setGap(fromMs: Long) {
        if (fromMs == gapFromMs) return
        gapFromMs = fromMs; gapTries = 0
        preferences.saveDexcomGap(currentMac.orEmpty(), fromMs)
    }

    override fun onLifetime(lifetime: G7Lifetime) {
        this.lifetime = lifetime
        statusHolder.onSensorLifetime(expiryMinutes = lifetime.expiryMin, warmupMinutes = lifetime.warmupMin)
        scope?.launch { preferences.saveDexcomG7Lifetime(lifetime.encode()) }
    }

    override suspend fun onWallClockJump(jumpMs: Long) {
        val mac = currentMac ?: return
        if (sensorStartMs <= 0L) return
        sensorStartMs += jumpMs
        statusHolder.moveAnchor(sensorStartMs)
        backfillWindow = null
        if (gapFromMs > 0L) setGap(gapFromMs + jumpMs)
        changes.reset()
        val moved = repository.realignSensorReadings(mac, sensorStartMs, SAME_START_MS, null)
        // Com o histórico na hora nova, o buraco a pedir ao sensor também se mede nela.
        if (moved > 0 || jumpMs < 0) lastStoredMs += jumpMs
        appLogger.usage(LOG, "Hora do celular mudou", mapOf("puloS" to jumpMs / 1000, "leiturasReacertadas" to moved))
    }

    private suspend fun handle(r: G7Reading, now: Long) {
        sensorStartMs = r.sensorStartMs
        sensorStartMac = currentMac
        statusHolder.adoptSensor("", r.sensorStartMs)
        val ageMin = ((now - r.sensorStartMs) / 60_000L).toInt().coerceAtLeast(0)
        statusHolder.onSensorClock(ageMin, r.sensorStartMs)
        val life = lifetime ?: G7Lifetime.DEFAULT
        if (lifetime == null && ++lifetimeAsks <= MAX_LIFETIME_ASKS) ble.requestLifetime()
        statusHolder.onSensorLifetime(
            // Medindo depois do prazo que se supunha: o prazo é que estava errado, não o sensor.
            expiryMinutes = if (r.state.usable) maxOf(life.expiryMin, ageMin + 60) else life.expiryMin,
            sessionEnded = r.state == G7SensorState.EXPIRED || r.state == G7SensorState.ENDED,
            warmupMinutes = life.warmupMin
        )
        if (r.state != lastState) {
            lastState = r.state
            appLogger.usage(LOG, "Estado do G7", mapOf("estado" to r.state.name))
            when (r.state) {
                G7SensorState.WARMING_UP -> notificationHelper.showSensorWarning(
                    R.string.dexcom_g7_warn_warmup_title, R.string.dexcom_g7_warn_warmup_body)
                G7SensorState.EXPIRED, G7SensorState.ENDED -> notificationHelper.showSensorWarning(
                    R.string.dexcom_g7_warn_expired_title, R.string.dexcom_g7_warn_expired_body)
                G7SensorState.FAILED -> notificationHelper.showSensorWarning(
                    R.string.dexcom_g7_warn_failed_title, R.string.dexcom_g7_warn_failed_body)
                G7SensorState.UNSTABLE -> notificationHelper.showSensorWarning(
                    R.string.dexcom_g7_warn_unstable_title, R.string.dexcom_g7_warn_unstable_body)
                G7SensorState.OK -> notificationHelper.cancelSensorWarning()
                else -> {}
            }
        }
        if (!r.valid) {
            appLogger.usage(LOG, "Leitura do G7 não usável", mapOf("estado" to r.state.name, "mgdl" to r.mgdl))
            return
        }
        // Buraco desde a última leitura gravada: pede o histórico do sensor (até 24 h).
        val oldest = maxOf(r.sensorStartMs, now - MAX_BACKFILL_MS)
        if (gapFromMs == 0L && lastStoredMs > 0 && r.atMs - maxOf(lastStoredMs, oldest) > PERIOD_MS * 2) setGap(lastStoredMs)
        if (gapTries >= MAX_GAP_TRIES) setGap(0L)
        if (gapFromMs > 0L) {
            gapTries++
            val from = maxOf(gapFromMs, oldest)
            backfillWindow = (from + PERIOD_MS / 2)..(r.atMs - PERIOD_MS / 2)
            ble.requestBackfill(DexcomG7Data.dexTime(r.sensorStartMs, from), DexcomG7Data.dexTime(r.sensorStartMs, r.atMs - PERIOD_MS / 2))
        }
        // Reconectou no mesmo ciclo: é a leitura que já está gravada, com alguns segundos de diferença na hora.
        val again = repository.storedReadingTimes(currentMac.orEmpty(), r.atMs - SAME_READING_MS, r.atMs + SAME_READING_MS)
        if (again.isEmpty()) store(r, makeCurrent = true)
        else statusHolder.onReading(((r.atMs - r.sensorStartMs) / 60_000L).toInt().coerceAtLeast(0), r.sensorStartMs, again.max())
    }

    /** False = o banco recusou, e ela continua faltando. */
    private suspend fun store(r: G7Reading, makeCurrent: Boolean): Boolean {
        // "LO"/"HI" não é um número: não há variação para ele nem a partir dele.
        val mark = r.mark
        val delta = if (makeCurrent) changes.next(currentMac.orEmpty(), r.atMs, r.mgdl.takeIf { mark == null })?.mgDl ?: 0 else 0
        val ageMin = ((r.atMs - r.sensorStartMs) / 60_000L).toInt().coerceAtLeast(0)
        var stored = true
        repository.storeExternalReading(
            dateMs = r.atMs,
            sgvMgDl = (mark?.storedMgDl ?: r.mgdl).toDouble(),
            arrow = if (makeCurrent) DexcomG7Data.arrow(r.ratePerMin) else "",
            delta = delta,
            makeCurrent = makeCurrent,
            rawMmol = if (mark == null) r.mgdl / MMOL_TO_MGDL else null,
            calibFactor = 1.0,
            sensorMac = currentMac ?: "",
            sensorAgeMin = ageMin,
            confirmed = null,
            rangeMark = mark,
            quality = if (r.displayOnly) ReadingQuality.DISPLAY_ONLY else ReadingQuality.NORMAL,
            onNotStored = { stored = false }
        )
        if (r.displayOnly) appLogger.usage(LOG, "Leitura só para exibição: fica fora da dose",
            mapOf("mgdl" to r.mgdl, "horaMs" to r.atMs, "atual" to makeCurrent))
        if (makeCurrent) statusHolder.onReading(ageMin, r.sensorStartMs, r.atMs)
        if (stored && r.atMs > lastStoredMs) lastStoredMs = r.atMs // recusada pelo banco: o histórico a traz de novo
        return stored
    }

    private fun bytesToHex(b: ByteArray) = b.joinToString("") { "%02x".format(it) }
    private fun hexToBytes(s: String) = ByteArray(s.length / 2) { s.substring(it * 2, it * 2 + 2).toInt(16).toByte() }
}
