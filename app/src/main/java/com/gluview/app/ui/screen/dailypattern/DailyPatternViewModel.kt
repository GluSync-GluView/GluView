package com.gluview.app.ui.screen.dailypattern

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.gluview.app.data.datastore.AppPreferences
import com.gluview.app.data.repository.DailyPatternPoint
import com.gluview.app.data.repository.StatsRepository
import com.gluview.app.domain.insights.WeekOverlay
import com.gluview.app.util.GlucoseUnit
import com.gluview.app.util.runCatchingCancellable
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import javax.inject.Inject
import kotlinx.coroutines.Job
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.ZoneId

enum class PatternPeriod(val days: Int, val label: String) {
    D7(7, "7 dias"), D14(14, "14 dias"), D30(30, "30 dias")
}

/** Aba Padrão: média a cada 3 h (como antes) ou a sobreposição da semana (plano 27, C5). */
enum class PatternMode { AVERAGE, WEEK }

/** Estado da sobreposição semanal. */
data class WeekUiState(
    val weekStart: LocalDate = WeekOverlay.weekStartOf(LocalDate.now()),
    val overlay: WeekOverlay? = null,
    val loading: Boolean = false,
    val error: String? = null,
    /** Dias da semana visíveis (filtro). */
    val visibleDays: Set<DayOfWeek> = DayOfWeek.entries.toSet(),
    /** Só os dias com hipo ou hiper. */
    val onlyEvents: Boolean = false,
    /** Dia destacado pelo toque (na curva ou na legenda). */
    val selected: LocalDate? = null,
    val lowMgDl: Double = 70.0,
    val highMgDl: Double = 180.0,
    val unit: GlucoseUnit = GlucoseUnit.MG_DL,
    /** Semana atual: não há "próxima". */
    val isCurrentWeek: Boolean = true,
)

@HiltViewModel
class DailyPatternViewModel @Inject constructor(
    private val repository: StatsRepository,
    private val preferences: AppPreferences
) : ViewModel() {

    // Modo seguidor: padrão diário do paciente ativo (via GluSync), não dados locais.
    private suspend fun activePatientId(): String? =
        if (preferences.isFollowerOnly.first()) preferences.activeFollowedPatientId.first().ifBlank { null }
        else null

    private val _points    = MutableStateFlow<List<DailyPatternPoint>>(emptyList())
    val points: StateFlow<List<DailyPatternPoint>> = _points.asStateFlow()

    private val _period    = MutableStateFlow(PatternPeriod.D7)
    val period: StateFlow<PatternPeriod> = _period.asStateFlow()

    private val _isLoading = MutableStateFlow(false)
    val isLoading: StateFlow<Boolean> = _isLoading.asStateFlow()

    private val _error     = MutableStateFlow<String?>(null)
    val error: StateFlow<String?> = _error.asStateFlow()

    private val _mode = MutableStateFlow(PatternMode.AVERAGE)
    val mode: StateFlow<PatternMode> = _mode.asStateFlow()

    private val _week = MutableStateFlow(WeekUiState())
    val week: StateFlow<WeekUiState> = _week.asStateFlow()

    init { load(PatternPeriod.D7) }

    fun onPeriodSelected(p: PatternPeriod) {
        if (_period.value == p) return
        _period.value = p
        load(p)
    }

    /** "Tentar novamente" do estado de erro. */
    fun retry() = if (_mode.value == PatternMode.WEEK) loadWeek(_week.value.weekStart) else load(_period.value)

    fun onModeSelected(m: PatternMode) {
        if (_mode.value == m) return
        _mode.value = m
        if (m == PatternMode.WEEK && _week.value.overlay == null && !_week.value.loading) loadWeek(_week.value.weekStart)
    }

    /** Semana anterior (−1) ou seguinte (+1); não passa da semana atual. */
    fun shiftWeek(delta: Long) {
        val target = _week.value.weekStart.plusWeeks(delta)
        if (target.isAfter(WeekOverlay.weekStartOf(LocalDate.now()))) return
        loadWeek(target)
    }

    fun toggleDay(d: DayOfWeek) {
        val cur = _week.value.visibleDays
        val next = if (d in cur) cur - d else cur + d
        _week.value = _week.value.copy(visibleDays = next, selected = _week.value.selected?.takeIf { it.dayOfWeek in next })
    }

    fun setOnlyEvents(on: Boolean) { _week.value = _week.value.copy(onlyEvents = on) }

    /** Toque no mesmo dia tira o destaque. */
    fun selectDay(d: LocalDate?) {
        _week.value = _week.value.copy(selected = if (d == _week.value.selected) null else d)
    }

    private var loadJob: Job? = null
    private var weekJob: Job? = null

    private fun load(p: PatternPeriod) {
        // L18: trocar de período cancela a carga anterior (a resposta velha sobrescrevia a nova).
        loadJob?.cancel()
        loadJob = viewModelScope.launch {
            _isLoading.value = true
            _error.value = null
            val result = runCatchingCancellable { repository.getDailyPattern(p.days, activePatientId()) }
            result.onFailure { _error.value = it.message ?: it.javaClass.simpleName } // detalhe técnico
            result.getOrNull()?.let { _points.value = it }
            _isLoading.value = false
        }
    }

    private fun loadWeek(weekStart: LocalDate) {
        weekJob?.cancel()
        weekJob = viewModelScope.launch {
            val zone = ZoneId.systemDefault()
            _week.value = _week.value.copy(weekStart = weekStart, loading = true, error = null, selected = null,
                isCurrentWeek = weekStart == WeekOverlay.weekStartOf(LocalDate.now()))
            val profile = preferences.patientProfile.first()
            val unit = GlucoseUnit.fromString(preferences.glucoseUnit.first())
            val (from, to) = WeekOverlay.bounds(weekStart, zone)
            val result = runCatchingCancellable {
                val pts = repository.getWeekPoints(from, to, activePatientId())
                withContext(Dispatchers.Default) { WeekOverlay.build(pts, weekStart, zone, profile.targetHighMgDl.toDouble()) }
            }
            _week.value = _week.value.copy(
                overlay = result.getOrNull(),
                loading = false,
                error = result.exceptionOrNull()?.let { it.message ?: it.javaClass.simpleName },
                lowMgDl = profile.targetLowMgDl.toDouble(),
                highMgDl = profile.targetHighMgDl.toDouble(),
                unit = unit
            )
        }
    }
}
