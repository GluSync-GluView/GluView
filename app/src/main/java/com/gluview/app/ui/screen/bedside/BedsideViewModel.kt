package com.gluview.app.ui.screen.bedside

import com.gluview.app.util.followedLimits
import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.gluview.app.alert.AlertManager
import com.gluview.app.alert.AlertType
import com.gluview.app.bedside.BedsideAlarm
import com.gluview.app.bedside.BedsideAlarmPlayer
import com.gluview.app.bedside.BedsideConfig
import com.gluview.app.bedside.BedsideInput
import com.gluview.app.bedside.BedsideRules
import com.gluview.app.bedside.BedsideSource
import com.gluview.app.bedside.LinkHealth
import com.gluview.app.data.datastore.AppPreferences
import com.gluview.app.data.followsource.FollowEntries
import com.gluview.app.data.followsource.FollowFeed
import com.gluview.app.data.followsource.FollowSettings
import com.gluview.app.data.followsource.FollowState
import com.gluview.app.data.repository.CaregiverRepository
import com.gluview.app.data.repository.GlucoseRepository
import com.gluview.app.data.sibionics.GlucoseDisplayMode
import com.gluview.app.data.source.DataSourceType
import com.gluview.app.domain.model.GlucoseReading
import com.gluview.app.domain.model.GlucoseThresholds
import com.gluview.app.domain.model.GlucoseZone
import com.gluview.app.domain.profile.PatientProfile
import com.gluview.app.mirror.FollowedView
import com.gluview.app.mirror.MirrorManager
import com.gluview.app.notification.NotificationHelper
import com.gluview.app.util.AppLogger
import com.gluview.app.util.GlucoseUnit
import com.gluview.app.util.GraphReading
import com.gluview.app.util.ServiceMonitor
import com.gluview.app.util.TimeFormat
import com.gluview.app.util.applyDisplayMode
import com.gluview.app.util.directionToArrow
import com.gluview.app.util.toGraphReading
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.Instant
import java.time.ZoneId
import javax.inject.Inject

/** O que a tela da cabeceira mostra agora (puro, para o harness de capturas). */
data class BedsideUiState(
    val loaded: Boolean = false,
    val nowMs: Long = 0L,
    val valueMgDl: Double? = null,
    /** "LO"/"HI" no lugar do número (só na fonte própria; as outras mandam só o valor). */
    val mark: com.gluview.app.domain.model.SensorRangeMark? = null,
    val arrow: String = "",
    val delta: Int? = null,
    val readingAtMs: Long = 0L,
    val zone: GlucoseZone? = null,
    val history: List<GraphReading> = emptyList(),
    val thresholds: GlucoseThresholds = GlucoseThresholds(),
    val unit: GlucoseUnit = GlucoseUnit.MG_DL,
    val timeFormat: TimeFormat = TimeFormat.H24,
    val source: BedsideSource = BedsideSource.SENSOR,
    /** Nome de quem é acompanhado (seguidor/espelho/fonte direta); vazio = o próprio. */
    val patientName: String = "",
    /** Fonte direta: o app ou servidor lido (ex.: "Nightscout"). */
    val sourceDetail: String = "",
    val link: LinkHealth = LinkHealth.NA,
    /** Último contato com a nuvem/espelho (0 = nunca). */
    val lastContactMs: Long = 0L,
    val charging: Boolean? = null,
    val batteryPct: Int? = null,
    val night: Boolean = false,
    val red: Boolean = false,
    val alarm: BedsideAlarm? = null,
    val ringing: Boolean = false,
    val silencedUntilMs: Long = 0L,
    /** O serviço do GluView não está rodando: nada novo vai chegar. */
    val serviceStopped: Boolean = false,
    val noDataMin: Int = BedsideConfig().noDataMin
) {
    val ageMinutes: Long? get() = if (readingAtMs > 0) ((nowMs - readingAtMs).coerceAtLeast(0L)) / 60_000L else null
    val stale: Boolean get() = (ageMinutes ?: Long.MAX_VALUE) >= noDataMin
}

/**
 * Plano 27, Bloco D — modo cabeceira. Junta a leitura (do próprio aparelho: sensor, GluSync ou
 * seguidor pelo serviço; ou do espelho na rede de casa), a conexão, a bateria e a noite, e decide se
 * o alarme do modo toca ([BedsideRules]). O alarme vive aqui (sobrevive a girar a tela) e para quando
 * a tela da cabeceira é fechada.
 */
@HiltViewModel
class BedsideViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
    private val preferences: AppPreferences,
    private val repository: GlucoseRepository,
    private val caregiverRepository: CaregiverRepository,
    private val mirrorManager: MirrorManager,
    private val serviceMonitor: ServiceMonitor,
    private val alertManager: AlertManager,
    private val followStore: com.gluview.app.data.followsource.FollowSourceStore,
    private val followClient: com.gluview.app.data.followsource.FollowSourceClient,
    private val notificationHelper: NotificationHelper,
    private val appLogger: AppLogger
) : ViewModel() {

    private val _ui = MutableStateFlow(BedsideUiState())
    val ui: StateFlow<BedsideUiState> = _ui.asStateFlow()

    private val player = BedsideAlarmPlayer(context)
    private val openedAtMs = System.currentTimeMillis()

    private var cfg = BedsideConfig()
    private var reading: GlucoseReading? = null
    private var mirrorViews: List<FollowedView> = emptyList()
    private var deviceThresholds = GlucoseThresholds()
    private var followerThresholds: GlucoseThresholds? = null
    private var unit = GlucoseUnit.MG_DL
    private var timeFormat = TimeFormat.H24
    private var profile = PatientProfile()
    private var followerOnly = false
    private var followerName = ""
    private var dataSource = DataSourceType.GLUSYNC
    private var displayMode = GlucoseDisplayMode.fromId("")
    private var zonesAllowed: Set<GlucoseZone> = emptySet()
    private var silencedUntilMs = 0L
    private var lastSyncMs = 0L
    private var serviceRunning = true
    private var batteryPct: Int? = null
    private var charging: Boolean? = null
    @Volatile private var online = true
    @Volatile private var offlineSinceMs = 0L
    private var ack: BedsideRules.Ack? = null
    private var history: List<GraphReading> = emptyList()
    private var historyKey = ""
    private val feed = FollowFeed({ s, n -> followClient.fetch(s, n) }, HISTORY_HOURS * 3_600_000L)
    private var direct: FollowSettings? = null
    private var directState = FollowState()

    private val connectivity = context.getSystemService(ConnectivityManager::class.java)
    private val networkCallback = object : ConnectivityManager.NetworkCallback() {
        override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) {
            setOnline(caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED))
        }
        override fun onLost(network: Network) = setOnline(false)
    }

    init {
        appLogger.usage("BEDSIDE", "Modo cabeceira aberto")
        runCatching { connectivity?.registerDefaultNetworkCallback(networkCallback) }
        online = runCatching {
            connectivity?.getNetworkCapabilities(connectivity.activeNetwork)
                ?.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) == true
        }.getOrDefault(true)
        if (!online) offlineSinceMs = openedAtMs

        collect(preferences.bedsideConfig) { cfg = it }
        collect(repository.currentReading) { reading = it; refreshHistory(force = true) }
        collect(mirrorManager.followedViews) { mirrorViews = it; refreshHistory(force = true) }
        collect(preferences.glucoseThresholds) { deviceThresholds = it }
        collect(preferences.glucoseUnit) { unit = GlucoseUnit.fromString(it) }
        collect(preferences.timeFormat) { timeFormat = TimeFormat.fromString(it) }
        collect(preferences.patientProfile) { profile = it }
        collect(preferences.isFollowerOnly) { followerOnly = it }
        collect(preferences.dataSource) { dataSource = DataSourceType.fromId(it) }
        collect(preferences.glucoseDisplayMode) { displayMode = GlucoseDisplayMode.fromId(it) }
        collect(preferences.alertSilencedUntilMs) { silencedUntilMs = it }
        collect(serviceMonitor.lastSyncAt) { lastSyncMs = it }
        collect(serviceMonitor.serviceRunning) { serviceRunning = it }
        collect(preferences.alertToggles) { toggles ->
            // A faixa toca na cabeceira se tem ALGUM alerta ligado (notificação, alarme ou furar o
            // Não Perturbe): quem desligou tudo de "alta" não quer ser acordado por alta.
            zonesAllowed = toggles.filter { (k, on) -> on && k.second != AlertType.PUSHOVER }.keys.map { it.first }.toSet()
        }
        collect(preferences.activeFollowedPatientName) { followerName = it }
        collect(feed.state) { directState = it; refreshHistory(force = true) }
        viewModelScope.launch {
            combine(preferences.bedsideConfig, followStore.settings) { c, s -> s.takeIf { c.source == BedsideConfig.SOURCE_DIRECT } }
                .distinctUntilChanged().collectLatest { s ->
                    direct = s
                    recompute()
                    // Demonstração: nada sai do aparelho.
                    if (s != null && !com.gluview.app.demo.DemoMode.active) feed.run(s)
                }
        }
        viewModelScope.launch {
            preferences.activeFollowedPatient.collectLatest { patient ->
                // Os últimos conhecidos já valem; sem resposta, tenta de novo: a noite toda pelos limites padrão, não.
                followerThresholds = preferences.followedLimits(patient?.id)
                recompute()
                while (patient != null) {
                    val t = runCatching { caregiverRepository.patientThresholds(patient.id) }.getOrNull()
                    if (t != null) { followerThresholds = t; recompute(); break }
                    delay(LIMITS_RETRY_MS)
                }
            }
        }
        // Relógio da tela, "há N min", noite e alarmes que dependem só do tempo (sem leitura, carregador).
        viewModelScope.launch {
            while (true) {
                delay(TICK_MS)
                refreshHistory(force = false)
                recompute()
            }
        }
    }

    private fun <T> collect(flow: kotlinx.coroutines.flow.Flow<T>, apply: suspend (T) -> Unit) {
        viewModelScope.launch { flow.collect { apply(it); recompute() } }
    }

    private fun setOnline(value: Boolean) {
        if (online == value) return
        online = value
        offlineSinceMs = if (value) 0L else System.currentTimeMillis()
        viewModelScope.launch { recompute() }
    }

    /** Bateria deste celular (a Activity escuta o ACTION_BATTERY_CHANGED). */
    fun onBattery(pct: Int?, isCharging: Boolean?) {
        if (pct == batteryPct && isCharging == charging) return
        batteryPct = pct; charging = isCharging
        recompute()
    }

    /** Toque na tela durante o alarme: cala ESTE alarme por alguns minutos (se continuar, volta). */
    fun acknowledge() {
        val s = _ui.value
        val a = s.alarm ?: return
        if (!s.ringing) return
        ack = BedsideRules.Ack(a, System.currentTimeMillis() + BedsideRules.ACK_MIN * 60_000L)
        appLogger.usage("BEDSIDE", "Alarme reconhecido por toque", mapOf("tipo" to a.name))
        recompute()
    }

    /** Silenciar 15/30 min: o mesmo silêncio dos alertas do app (Home, notificação, pulseira). */
    fun silence(minutes: Int) {
        alertManager.silenceForMinutes(minutes)
        notificationHelper.cancelAllAlerts()
        silencedUntilMs = System.currentTimeMillis() + minutes * 60_000L
        appLogger.usage("BEDSIDE", "Silenciado na cabeceira", mapOf("min" to minutes))
        recompute()
    }

    fun clearSilence() {
        alertManager.clearSilence()
        silencedUntilMs = 0L
        recompute()
    }

    // ── Fonte da leitura ─────────────────────────────────────────────────────

    private fun mirrorTarget(): FollowedView? {
        if (direct != null) return null
        if (cfg.source != BedsideConfig.SOURCE_AUTO && cfg.source != BedsideConfig.SOURCE_DIRECT) return mirrorViews.firstOrNull { it.pairIdHex == cfg.source }
        // Automático: o próprio aparelho; o espelho só quando este celular não tem leitura sua.
        return if (reading == null) mirrorViews.firstOrNull { !it.revoked } else null
    }

    private fun sourceKind(mirror: FollowedView?): BedsideSource = when {
        direct != null -> BedsideSource.DIRECT
        mirror != null -> BedsideSource.MIRROR
        followerOnly -> BedsideSource.FOLLOWER
        dataSource.isLocalSensor -> BedsideSource.SENSOR
        else -> BedsideSource.GLUSYNC
    }

    private suspend fun refreshHistory(force: Boolean) {
        val now = System.currentTimeMillis()
        val minute = now / 60_000L
        val mirror = mirrorTarget()
        val key = "${if (direct != null) "direct" else mirror?.pairIdHex}:$minute"
        if (!force && key == historyKey) return
        historyKey = key
        val from = now - HISTORY_HOURS * 3_600_000L
        if (direct != null) {
            history = directState.entries.asReversed().filter { it.epochMs >= from }.map { GraphReading(it.epochMs, it.sgvMgDl.toFloat()) }
            return
        }
        history = withContext(Dispatchers.IO) {
            runCatching {
                if (mirror != null) mirrorManager.history(mirror.pairIdHex, from).map { GraphReading(it.epochMs, it.sgvMgDl.toFloat()) }
                else repository.getRecentReadingsForNotification(from).map { it.toGraphReading(1.0) }.applyDisplayMode(displayMode)
            }.getOrDefault(emptyList())
        }
    }

    // ── Estado e alarme ──────────────────────────────────────────────────────

    private fun recompute() {
        val now = System.currentTimeMillis()
        val mirror = mirrorTarget()
        val source = sourceKind(mirror)
        val thresholds = when (source) {
            BedsideSource.MIRROR -> mirror!!.thresholds.let {
                GlucoseThresholds(it.urgentLow.toFloat(), it.low.toFloat(), it.high.toFloat(), it.urgentHigh.toFloat())
            }
            BedsideSource.FOLLOWER -> followerThresholds ?: GlucoseThresholds()
            else -> deviceThresholds
        }
        val value: Double?; val arrow: String; val delta: Int?; val atMs: Long; val zone: GlucoseZone?
        var mark: com.gluview.app.domain.model.SensorRangeMark? = null
        if (direct != null) {
            val e = directState.entries.firstOrNull()
            value = e?.sgvMgDl; arrow = e?.let { directionToArrow(it.direction) }.orEmpty()
            delta = FollowEntries.delta(directState.entries); atMs = e?.epochMs ?: 0L
            zone = e?.let { thresholds.classify(it.sgvMgDl, arrow) }
        } else if (mirror != null) {
            val m = mirror.latest
            value = m?.sgvMgDl; arrow = m?.let { directionToArrow(it.direction) }.orEmpty()
            delta = m?.deltaMgDl; atMs = m?.epochMs ?: 0L
            mark = com.gluview.app.domain.model.SensorRangeMark.entries.firstOrNull { it.label == m?.mark }
            zone = m?.let { thresholds.classify(it.sgvMgDl, arrow) }
        } else {
            val r = reading
            value = r?.sgvMgDl; mark = r?.rangeMark; arrow = r?.arrow.orEmpty(); delta = r?.delta; atMs = r?.epochMs ?: 0L
            // A faixa da leitura (com os limites de quem é acompanhado); "sem sinal" é a idade que diz.
            zone = r?.let { thresholds.classify(it.sgvMgDl, it.arrow, uncalibratedMgDl = it.uncalibratedMgDl) }
        }
        val link = when (source) {
            BedsideSource.SENSOR -> LinkHealth.NA
            BedsideSource.MIRROR -> if (mirror!!.isDown(now, openedAtMs, LINK_GRACE_MS)) LinkHealth.DOWN else LinkHealth.OK
            BedsideSource.DIRECT -> if (directState.isDown(now, openedAtMs, LINK_GRACE_MS)) LinkHealth.DOWN else LinkHealth.OK
            // Pela internet: caiu = sem rede validada há mais de 2 min (sem piscar a cada troca de rede).
            else -> if (!online && offlineSinceMs > 0 && now - offlineSinceMs >= LINK_GRACE_MS) LinkHealth.DOWN else LinkHealth.OK
        }
        val night = BedsideRules.nightWindow(cfg, profile.bedTimeMin, profile.wakeTimeMin).let { (start, end) ->
            val local = Instant.ofEpochMilli(now).atZone(ZoneId.systemDefault())
            BedsideRules.isNight(local.hour * 60 + local.minute, start, end)
        }
        // Espelho e fonte direta: a glicemia é de outra pessoa; os alertas deste celular não valem para ela.
        val allowed = if (source == BedsideSource.MIRROR || source == BedsideSource.DIRECT) GLUCOSE_ZONES else zonesAllowed
        val input = BedsideInput(now, atMs, zone, allowed, link, openedAtMs, charging, batteryPct, night,
            fastDrop = arrow == GlucoseThresholds.FAST_DROP_ARROW)
        val alarm = BedsideRules.evaluate(input, cfg)
        if (ack != null && (alarm != ack!!.alarm || now >= ack!!.untilMs)) ack = null
        val ringing = BedsideRules.shouldRing(alarm, now, silencedUntilMs, ack)

        if (ringing && !player.isPlaying) {
            player.start(cfg.alarmVolume)
            appLogger.usage("BEDSIDE", "Alarme da cabeceira", mapOf("tipo" to alarm!!.name))
        } else if (!ringing && player.isPlaying) {
            player.stop()
        }

        _ui.value = BedsideUiState(
            loaded = true, nowMs = now, valueMgDl = value, mark = mark, arrow = arrow, delta = delta, readingAtMs = atMs,
            zone = zone, history = history, thresholds = thresholds, unit = unit, timeFormat = timeFormat,
            source = source,
            patientName = when (source) {
                BedsideSource.MIRROR -> mirror!!.name
                BedsideSource.FOLLOWER -> followerName
                BedsideSource.DIRECT -> direct!!.name
                else -> ""
            },
            sourceDetail = if (source == BedsideSource.DIRECT) direct!!.kind.label else "",
            link = link,
            lastContactMs = when (source) {
                BedsideSource.MIRROR -> mirror!!.lastAliveMs
                BedsideSource.SENSOR -> atMs
                BedsideSource.DIRECT -> directState.lastOkMs
                else -> lastSyncMs
            },
            charging = charging, batteryPct = batteryPct, night = night, red = night && cfg.redAtNight,
            alarm = alarm, ringing = ringing, silencedUntilMs = silencedUntilMs.takeIf { it > now } ?: 0L,
            serviceStopped = source != BedsideSource.MIRROR && source != BedsideSource.DIRECT && !serviceRunning,
            noDataMin = cfg.noDataMin
        )
    }

    override fun onCleared() {
        player.stop()
        runCatching { connectivity?.unregisterNetworkCallback(networkCallback) }
        super.onCleared()
    }

    companion object {
        const val TICK_MS = 15_000L
        const val HISTORY_HOURS = 3
        const val LIMITS_RETRY_MS = 2 * 60_000L
        /** Queda de rede/espelho só vira "sem conexão" depois disto (troca de Wi-Fi, reconexão). */
        const val LINK_GRACE_MS = 2 * 60_000L
        private val GLUCOSE_ZONES = setOf(GlucoseZone.URGENT_LOW, GlucoseZone.LOW, GlucoseZone.QUICK_DROP,
            GlucoseZone.HIGH, GlucoseZone.URGENT_HIGH)
    }
}
