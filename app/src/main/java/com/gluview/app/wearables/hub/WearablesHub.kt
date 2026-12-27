package com.gluview.app.wearables.hub

import com.gluview.app.alert.AlertWearables
import com.gluview.app.data.datastore.AppPreferences
import com.gluview.app.data.repository.GlucoseRepository
import com.gluview.app.domain.model.GlucoseReading
import com.gluview.app.domain.model.GlucoseZone
import com.gluview.app.util.AppLogger
import com.gluview.app.util.TimeFormat
import com.gluview.app.util.epochMsToTimeOfDay
import com.gluview.app.mirror.MirrorStore
import com.gluview.app.wear.WearBridge
import com.gluview.app.wear.WearStatus
import com.gluview.app.wearables.huami.HuamiAlertSender
import com.gluview.app.wearables.xiaomi.XiaomiBandClient
import com.gluview.wearables.core.AlertPhase
import com.gluview.wearables.core.ReconnectBackoff
import com.gluview.wearables.core.VibrationStyle
import com.gluview.wearables.core.WearableAlertKind
import com.gluview.wearables.core.WearableAlertRouter
import com.gluview.wearables.core.WearableAlertSettings
import com.gluview.wearables.core.WearableCommand
import com.gluview.wearables.core.WearableDeviceManager
import com.gluview.wearables.core.WearableEvent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Plano 21, F7.1 — o hub dos vestíveis: cada alerta do GluView vai para todo aparelho configurado e ligado,
 * com a vibração que a pessoa escolheu para aquele tipo de alerta naquele tipo de aparelho. Cada tipo de
 * aparelho tem o seu [WearableDeviceManager] (fila com prioridade, nova tentativa com recuo, soneca).
 *
 * Sempre em paralelo e "melhor esforço": nunca atrasa nem substitui o alerta do celular. A soneca pedida
 * no pulso (recusar a "chamada" na Huami) chega em [snoozeRequests] — o AlertManager silencia o celular.
 */
@Singleton
class WearablesHub @Inject constructor(
    private val prefs: AppPreferences,
    private val huami: HuamiAlertSender,
    private val xiaomi: XiaomiBandClient,
    private val wear: WearBridge,
    private val board: WatchAlertBoard,
    private val deliveries: AlertDeliveryLog,
    private val repository: GlucoseRepository,
    private val mirror: MirrorStore,
    private val appLogger: AppLogger
) : AlertWearables {
    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private val managers = ConcurrentHashMap<WearableFamily, WearableDeviceManager>()
    private val transports = ConcurrentHashMap<WearableFamily, AlertTransport>()
    private val _snoozeRequests = MutableSharedFlow<Int>(extraBufferCapacity = 4)

    /** Minutos de soneca pedidos no pulso. */
    override val snoozeRequests: SharedFlow<Int> = _snoozeRequests.asSharedFlow()

    // ---- ajustes

    fun settings(family: WearableFamily): Flow<WearableAlertSettings> =
        combine(prefs.wearableAlerts(family.id), prefs.xiaomiAlertsEnabled) { text, legacyXiaomi -> decode(family, text, legacyXiaomi) }

    suspend fun currentSettings(family: WearableFamily): WearableAlertSettings = settings(family).first()

    suspend fun save(family: WearableFamily, settings: WearableAlertSettings) {
        prefs.saveWearableAlerts(family.id, settings.encode())
        if (family == WearableFamily.XIAOMI) prefs.saveXiaomiAlerts(settings.enabled)   // tela antiga continua coerente
        // Desligou com um alerta ainda por chegar: ele não pode tocar depois.
        fun off(kind: WearableAlertKind) = WearableAlertRouter.decide(settings, kind, family.supported, 0L, 0L) == null
        managers[family]?.dropAlerts { off(it.kind) }
        board.removeIf(family.id) { e -> kindOf(e)?.let(::off) == true }
    }

    /** Dá para mandar alerta? Relógio que ainda não apareceu também recebe: pode estar a caminho. */
    suspend fun configured(family: WearableFamily): Boolean = transport(family).configured()

    /** O que a tela mostra: o relógio só está "Pareado" se deu sinal de vida. */
    suspend fun pairing(family: WearableFamily): WearablePairing = when (family) {
        WearableFamily.HUAMI, WearableFamily.XIAOMI -> if (configured(family)) WearablePairing.PAIRED else WearablePairing.NOT_PAIRED
        WearableFamily.WEAR_OS -> when (wear.status()) {
            is WearStatus.Ready -> WearablePairing.PAIRED
            is WearStatus.AppMissing -> WearablePairing.APP_MISSING
            WearStatus.NoWatch, WearStatus.Unavailable -> WearablePairing.NO_WATCH
        }
        WearableFamily.GARMIN, WearableFamily.ZEPP -> {
            val seen = board.seen.value
            val last = maxOf(seen[family.id] ?: 0L, if (family == WearableFamily.GARMIN) seen[WatchAlertBoard.GARMIN_FACE] ?: 0L else 0L)
            WearablePairing.ofPolling(serverOn(), last, System.currentTimeMillis())
        }
    }

    /** Muda a cada consulta de um relógio. */
    val watchQueries: Flow<Map<String, Long>> get() = board.seen

    private suspend fun serverOn(): Boolean = withContext(Dispatchers.IO) { mirror.load().httpEnabled }

    // ---- alertas

    /** Leva o alerta a todos os aparelhos ligados (em paralelo, sem esperar). */
    override fun alert(kind: WearableAlertKind, title: String, body: String, alsoAs: WearableAlertKind?) {
        val readingAtMs = repository.currentReading.value?.epochMs ?: 0L
        scope.launch { wear.notePhoneAlert(kind.name) }
        scope.launch {
            for (family in WearableFamily.entries) runCatching { route(family, kind, title, body, alsoAs, readingAtMs) }
                .onFailure { appLogger.error("WEARABLES", "Falha ao levar o alerta", mapOf("aparelho" to family.id, "erro" to (it.message ?: ""))) }
        }
    }

    private suspend fun route(family: WearableFamily, requested: WearableAlertKind, title: String, body: String, alsoAs: WearableAlertKind?,
                              readingAtMs: Long) {
        val s = currentSettings(family)
        if (!s.enabled || !configured(family)) return
        val m = manager(family)
        val (kind, style) = listOfNotNull(requested, alsoAs).firstNotNullOfOrNull { k ->
            WearableAlertRouter.decide(s, k, family.supported, m.state.value.snoozedUntilMs, System.currentTimeMillis())?.let { k to it }
        } ?: return
        m.snoozeMinutes = prefs.wearableSnoozeMinutes.first()
        m.enqueue(WearableCommand.Alert(kind, title, body, style, atMs = System.currentTimeMillis(), readingAtMs = readingAtMs))
        appLogger.usage("WEARABLES", "Alerta na fila do aparelho", mapOf("aparelho" to family.id, "tipo" to kind.name, "vibração" to style.id))
    }

    /** Botão "Testar" da tela: manda agora, sem fila, e diz se chegou. */
    suspend fun test(family: WearableFamily, style: VibrationStyle, title: String, body: String, log: (String) -> Unit = {}): AlertTestResult {
        if (family.fetches)
            return if (serverOn()) testPolling(board, family.id, style, title, body) else AlertTestResult.SERVER_OFF
        val t = transportFor(family, log)
        if (!t.configured()) { log("Aparelho não configurado."); return AlertTestResult.FAILED }
        return AlertTestResult.of(t.deliver(WearableCommand.Alert(WearableAlertKind.LOW, title, body, style)))
    }

    /** Leitura nova: o alerta que já não vale sai da fila, e o que não chegou é tentado de novo. */
    private fun onReading(r: GlucoseReading) {
        board.removeIf { e -> e.readingAtMs < r.epochMs && kindOf(e)?.let { isOver(it, r.zone) } == true }
        managers.values.forEach { m ->
            m.dropAlerts { it.readingAtMs < r.epochMs && isOver(it.kind, r.zone) }
            m.retryNow()
        }
    }

    /** O relógio levou o alerta na consulta: agora sim, entregue. */
    private fun onRead(read: WatchAlertBoard.Read) {
        val family = WearableFamily.entries.firstOrNull { it.id == read.app } ?: return
        val kind = kindOf(read.entry) ?: return
        appLogger.usage("WEARABLES", "Alerta lido pelo relógio", mapOf("aparelho" to family.id, "tipo" to kind.name))
        deliveries.note(family, AlertDelivery(kind, read.entry.atMs, AlertPhase.DELIVERED))
    }

    /** "Encontrar pulseira": vibra forte, agora. */
    suspend fun find(family: WearableFamily, log: (String) -> Unit = {}): Boolean {
        if (!family.canFind) return false
        val t = transportFor(family, log)
        return t.configured() && runCatching { t.send(WearableCommand.Find) }.getOrDefault(false)
    }

    /** Soneca vinda do celular (ou do próprio pulso): nada vibra no pulso até [untilMs]. */
    override fun silenceUntil(untilMs: Long) {
        managers.values.forEach { it.snoozeUntil(untilMs) }
        board.clear()
        scope.launch { wear.syncAlarmConfig(silencedUntilMs = untilMs) }
    }

    override fun clearSilence() {
        managers.values.forEach { it.clearSnooze() }
        scope.launch { wear.syncAlarmConfig(silencedUntilMs = 0L) }
    }

    /** Ajuste mudou na tela: o relógio recebe já, sem esperar a próxima volta do serviço. */
    suspend fun syncWatchOwnAlarms() = wear.syncAlarmConfig()

    // ---- montagem

    /** Começa com o 1º alerta: sem alerta nenhum, não há o que acompanhar. */
    private val watching: Unit by lazy {
        scope.launch { repository.currentReading.filterNotNull().collect(::onReading) }
        scope.launch { board.reads.collect(::onRead) }
        Unit
    }

    private suspend fun timeText(atMs: Long): String = epochMsToTimeOfDay(atMs, TimeFormat.fromString(prefs.timeFormat.first()))

    private fun manager(family: WearableFamily): WearableDeviceManager = managers.getOrPut(family) {
        watching
        WearableDeviceManager(transport(family), scope, ReconnectBackoff(initialMs = 3_000L, maxMs = 60_000L)).also { m ->
            // Já ouvindo quando o gerente começa: o quadro dos relógios responde na hora, e o evento se perdia.
            scope.launch(start = CoroutineStart.UNDISPATCHED) {
                m.events.collect { e ->
                    if (e is WearableEvent.AlertProgress) deliveries.note(family, AlertDelivery(e.kind, e.alertAtMs, e.phase))
                    if (e is WearableEvent.SnoozeRequested) {
                        val min = prefs.wearableSnoozeMinutes.first()
                        appLogger.usage("WEARABLES", "Soneca pedida no pulso", mapOf("aparelho" to family.id, "min" to min))
                        silenceUntil(System.currentTimeMillis() + min * 60_000L)
                        _snoozeRequests.tryEmit(min)
                    }
                }
            }
            m.start()
        }
    }

    private fun transport(family: WearableFamily): AlertTransport = transports.getOrPut(family) {
        transportFor(family) { appLogger.usage("WEARABLES", it, mapOf("aparelho" to family.id)) }
    }

    private fun transportFor(family: WearableFamily, log: (String) -> Unit): AlertTransport = when (family) {
        WearableFamily.HUAMI -> HuamiAlertTransport(prefs, huami, log, ::timeText)
        WearableFamily.XIAOMI -> XiaomiAlertTransport(prefs, xiaomi, log, ::timeText)
        WearableFamily.WEAR_OS -> WearOsAlertTransport(wear, log, ::timeText)
        WearableFamily.GARMIN, WearableFamily.ZEPP -> WatchAppAlertTransport(family, board, log)
    }

    companion object {
        /** O app do relógio busca a cada 60 s. */
        private const val TEST_WAIT_MS = 75_000L
        private const val TEST_KIND = "TEST"

        /** Tipo do alerta no quadro; null = o de teste. */
        internal fun kindOf(e: WatchAlertBoard.Entry): WearableAlertKind? = WearableAlertKind.entries.firstOrNull { it.name == e.kind }

        /** Só conta como entregue se o relógio buscar; sem isso o teste sai do quadro, para não tocar mais tarde. */
        internal suspend fun testPolling(board: WatchAlertBoard, app: String, style: VibrationStyle, title: String, body: String,
                                         waitMs: Long = TEST_WAIT_MS): AlertTestResult {
            val now = System.currentTimeMillis()
            val id = board.post(app, WatchAlertBoard.Entry(now, TEST_KIND, title, body, style.segmentsMs.toList(), now))
            var read = false
            try {
                read = board.awaitRead(id, waitMs)
                return if (read) AlertTestResult.DELIVERED else AlertTestResult.NOT_READ
            } finally {
                if (!read) board.removeIf(app) { it.id == id }
            }
        }

        /** A glicemia de agora desmente o alerta? Na dúvida (queda rápida, sem sinal) ele continua valendo. */
        internal fun isOver(kind: WearableAlertKind, zone: GlucoseZone): Boolean = when (kind) {
            WearableAlertKind.LOW, WearableAlertKind.URGENT_LOW, WearableAlertKind.QUICK_DROP ->
                zone == GlucoseZone.NORMAL || zone == GlucoseZone.HIGH || zone == GlucoseZone.URGENT_HIGH
            WearableAlertKind.HIGH, WearableAlertKind.URGENT_HIGH ->
                zone == GlucoseZone.NORMAL || zone == GlucoseZone.LOW || zone == GlucoseZone.URGENT_LOW
            WearableAlertKind.STALE -> zone != GlucoseZone.STALE
            WearableAlertKind.PREDICTIVE -> zone == GlucoseZone.HIGH || zone == GlucoseZone.URGENT_HIGH
            WearableAlertKind.NORMAL -> true
        }

        /** Lê os ajustes salvos; a Xiaomi sem ajuste novo herda o liga/desliga da tela antiga (F7.4). */
        fun decode(family: WearableFamily, text: String?, legacyXiaomiEnabled: Boolean): WearableAlertSettings =
            if (text == null && family == WearableFamily.XIAOMI)
                WearableAlertSettings.defaults(family.supportsCall, enabled = legacyXiaomiEnabled)
            else WearableAlertSettings.decode(text, family.supportsCall)
    }
}
