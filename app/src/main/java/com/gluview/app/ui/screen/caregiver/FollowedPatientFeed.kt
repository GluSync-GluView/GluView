package com.gluview.app.ui.screen.caregiver

import com.gluview.app.data.datastore.AppPreferences
import com.gluview.app.data.remote.dto.GlucoseEntryDto
import com.gluview.app.data.remote.dto.NovaMedicaoDto
import com.gluview.app.data.repository.CaregiverRepository
import com.gluview.app.domain.model.GlucoseThresholds
import com.gluview.app.service.PatientLiveFeed
import com.gluview.app.util.GraphReading
import com.gluview.app.util.UiText
import com.gluview.app.util.directionToArrow
import com.gluview.app.util.followedLimits
import com.gluview.app.util.liveArrow
import com.gluview.app.util.runCatchingCancellable
import com.gluview.app.util.toUiText
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.math.roundToInt

/** O que se sabe do paciente acompanhado agora. */
data class FollowedFeedState(
    val loading: Boolean = true,
    val error: UiText? = null,
    val sgv: Int? = null,
    val arrow: String = "",
    val delta: Int = 0,
    /** Hora da MEDIÇÃO (L7; antes a hora em que o app consultou, e 40 min atrás virava "agora"). */
    val measuredAtMs: Long = 0L,
    val readings: List<GraphReading> = emptyList(),
    /** Limites de alerta do PACIENTE (L1, decisão do mantenedor); padrão até o GluSync responder. */
    val thresholds: GlucoseThresholds = GlucoseThresholds.DEFAULT,
    /** Minutos sem leitura nova até o valor deixar de ser mostrado como atual (Ajustes › Sensor). */
    val noSignalMin: Int = 20
)

/**
 * Leitura de um paciente acompanhado, comum à Home do seguidor e ao detalhe do acompanhado (antes
 * cada tela tinha a sua; o detalhe só consultava a cada 30 s, sem delta nem tempo real — L10).
 * Carga inicial (atual + 24 h + limites do paciente), SignalR (NovaMedicao, datado pela medição
 * que o GluSync manda — L8) e consulta a cada 30 s como rede de segurança se o SignalR cair.
 *
 * Só trabalha enquanto alguém observa [state]: com a tela fechada, quem vigia e alarma é o serviço
 * ([com.gluview.app.service.FollowedPatientMonitor]).
 */
class FollowedPatientFeed(
    private val scope: CoroutineScope,
    private val preferences: AppPreferences,
    private val repo: CaregiverRepository,
    private val live: PatientLiveFeed,
    private val clock: () -> Long = System::currentTimeMillis
) {
    private val _state = MutableStateFlow(FollowedFeedState(loading = false))
    val state: StateFlow<FollowedFeedState> = _state.asStateFlow()

    private var job: Job? = null
    private var patientId: String = ""
    private val liveUp = MutableStateFlow(false)

    /** O que o GluSync já mandou das últimas 24 h, em ordem; e quando elas foram buscadas inteiras. */
    private var entries: List<GlucoseEntryDto> = emptyList()
    private var wholeAtMs = 0L

    private companion object {
        const val LIMITS_RETRY_MS = 2 * 60_000L
        const val DAY_MS = 24 * 60 * 60_000L
        const val POLL_MS = 30_000L
        /** Com o tempo real de pé, a consulta só confere. */
        const val POLL_LIVE_MS = 2 * 60_000L
        const val LIVE_RETRY_MS = 60_000L
        /** O celular do paciente manda atrasado o que mediu sem internet: volta um pouco, e de tempos em tempos busca tudo. */
        const val OVERLAP_MS = 30 * 60_000L
        const val WHOLE_EVERY_MS = 30 * 60_000L
    }

    /** Passa a acompanhar [id] (vazio = ninguém). */
    @OptIn(ExperimentalCoroutinesApi::class)
    fun watch(id: String) {
        if (id == patientId && job != null) return
        stop()
        patientId = id
        entries = emptyList()
        if (id.isBlank()) {
            _state.value = FollowedFeedState(loading = false)
            return
        }
        _state.value = FollowedFeedState(loading = true)
        job = scope.launch {
            _state.subscriptionCount.map { it > 0 }.distinctUntilChanged().collectLatest { seen -> if (seen) follow(id) }
        }
    }

    private suspend fun follow(id: String): Unit = coroutineScope {
        launch { preferences.sensorNoSignalMin.collect { min -> _state.update { it.copy(noSignalMin = min) } } }
        launch {
            // Os últimos conhecidos já valem; a busca que falha é repetida, senão a cor ficaria pelos limites padrão.
            preferences.followedLimits(id)?.let { t -> _state.update { it.copy(thresholds = t) } }
            while (true) {
                val t = runCatchingCancellable { repo.patientThresholds(id) }.getOrNull()
                if (t != null) { _state.update { it.copy(thresholds = t) }; break }
                delay(LIMITS_RETRY_MS)
            }
        }
        launch {
            while (true) {
                try {
                    runCatchingCancellable { live.listen(id, onConnected = { liveUp.value = true }, onReading = ::onLive) }
                } finally { liveUp.value = false }
                delay(LIVE_RETRY_MS)
            }
        }
        while (true) {
            load(id)
            // Caiu o tempo real: consulta já, sem esperar o resto do prazo.
            if (liveUp.value) withTimeoutOrNull(POLL_LIVE_MS) { liveUp.first { !it } } else delay(POLL_MS)
        }
    }

    fun refresh() {
        val id = patientId.takeIf { it.isNotBlank() } ?: return
        scope.launch { load(id, whole = true) }
    }

    fun stop() {
        job?.cancel(); job = null
    }

    private suspend fun load(id: String, whole: Boolean = false) {
        val now = clock()
        val known = entries
        val all = whole || known.isEmpty() || now - wholeAtMs !in 0 until WHOLE_EVERY_MS
        val from = if (all) now - DAY_MS else minOf(known.last().date, now) - OVERLAP_MS
        runCatchingCancellable {
            repo.patientCurrent(id) to repo.patientRange(id, from, now)
        }.onSuccess { (current, range) ->
            if (id != patientId) return
            if (all) wholeAtMs = now
            entries = (if (all) range else known.filter { it.date in now - DAY_MS until from } + range).sortedBy { it.date }
            _state.update { it.copy(loading = false, error = null).withCurrent(current, entries) }
        }.onFailure { e ->
            if (id != patientId) return
            _state.update { it.copy(loading = false, error = friendly(e)) }
        }
    }

    private fun FollowedFeedState.withCurrent(current: GlucoseEntryDto, sorted: List<GlucoseEntryDto>): FollowedFeedState {
        val sgv = current.sgv.roundToInt()
        // Delta vs a leitura anterior à atual no período (a atual pode ser a última da lista).
        val previous = sorted.lastOrNull { e -> e.date < current.date }?.sgv?.roundToInt()
        return copy(
            sgv = sgv,
            arrow = directionToArrow(current.direction),
            delta = previous?.let { sgv - it } ?: 0,
            measuredAtMs = current.date,
            readings = sorted.map { e -> GraphReading(e.date, e.sgv.toFloat()) }
        )
    }

    private fun onLive(dto: NovaMedicaoDto) {
        // L8: a hora da medição que o GluSync manda (GlucoseEntry.date); o relógio do
        // celular só quando a fonte não manda.
        val at = dto.date.takeIf { it > 0 } ?: clock()
        _state.update {
            if (at <= it.measuredAtMs) return@update it // a consulta já trouxe esta (ou uma mais nova)
            val sgv = dto.sgv.roundToInt()
            it.copy(
                sgv = sgv,
                // L30: o NovaMedicao pode vir sem "arrow"; a direção convertida cobre.
                arrow = liveArrow(dto.arrow, dto.direction),
                delta = it.sgv?.let { prev -> sgv - prev } ?: 0,
                measuredAtMs = at,
                readings = it.readings + GraphReading(at, dto.sgv.toFloat())
            )
        }
    }

    private fun friendly(e: Throwable): UiText = when {
        e.message?.contains("403") == true -> UiText.Res(com.gluview.app.R.string.followed_error_no_access)
        e.message?.contains("401") == true -> UiText.Res(com.gluview.app.R.string.followed_error_sign_in)
        else -> e.toUiText()
    }
}
