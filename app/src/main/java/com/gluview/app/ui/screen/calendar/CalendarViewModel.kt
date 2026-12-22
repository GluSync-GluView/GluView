package com.gluview.app.ui.screen.calendar

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.gluview.app.data.datastore.AppPreferences
import com.gluview.app.data.repository.DayDetail
import com.gluview.app.data.repository.GlycemicInsightsRepository
import com.gluview.app.domain.insights.CalendarMonth
import com.gluview.app.util.GlucoseUnit
import com.gluview.app.util.TimeFormat
import com.gluview.app.util.runCatchingCancellable
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import java.time.LocalDate
import java.time.YearMonth
import javax.inject.Inject

data class CalendarUiState(
    val month: YearMonth = YearMonth.now(),
    val data: CalendarMonth? = null,
    val loading: Boolean = true,
    val error: Boolean = false,
    val colorByMean: Boolean = false,
    val unit: GlucoseUnit = GlucoseUnit.MG_DL,
    val timeFormat: TimeFormat = TimeFormat.H24,
    val isFollowerOnly: Boolean = false,
    val selectedDay: LocalDate? = null,
    val dayDetail: DayDetail? = null
)

@HiltViewModel
class CalendarViewModel @Inject constructor(
    private val repository: GlycemicInsightsRepository,
    private val preferences: AppPreferences
) : ViewModel() {
    private val _ui = MutableStateFlow(CalendarUiState())
    val ui: StateFlow<CalendarUiState> = _ui.asStateFlow()

    /** Meses já calculados nesta sessão de tela (voltar e avançar não recalcula). */
    private val cache = HashMap<YearMonth, CalendarMonth>()
    private var loadJob: Job? = null

    init {
        viewModelScope.launch {
            _ui.value = _ui.value.copy(
                unit = GlucoseUnit.fromString(preferences.glucoseUnit.first()),
                timeFormat = TimeFormat.fromString(preferences.timeFormat.first()),
                isFollowerOnly = preferences.isFollowerOnly.first(),
                colorByMean = preferences.calendarColorByMean.first()
            )
            load()
        }
        // Perfil ou cor mudaram (Ajustes › Perfil): recalcula.
        viewModelScope.launch {
            combine(preferences.patientProfile, preferences.calendarColorByMean) { _, byMean -> byMean }
                .drop(1)
                .collect { byMean -> cache.clear(); _ui.value = _ui.value.copy(colorByMean = byMean); load() }
        }
    }

    fun shiftMonth(delta: Long) {
        val next = _ui.value.month.plusMonths(delta)
        if (next.isAfter(YearMonth.now())) return
        _ui.value = _ui.value.copy(month = next)
        load()
    }

    fun setColorByMean(byMean: Boolean) {
        viewModelScope.launch { preferences.saveCalendarColorByMean(byMean) }
    }

    fun openDay(date: LocalDate) {
        _ui.value = _ui.value.copy(selectedDay = date, dayDetail = null)
        viewModelScope.launch {
            val detail = runCatching { repository.day(date) }.getOrNull()
            if (_ui.value.selectedDay == date) _ui.value = _ui.value.copy(dayDetail = detail)
        }
    }

    fun closeDay() { _ui.value = _ui.value.copy(selectedDay = null, dayDetail = null) }

    fun retry() { cache.remove(_ui.value.month); load() }

    private fun load() {
        if (_ui.value.isFollowerOnly) { _ui.value = _ui.value.copy(loading = false); return }
        val month = _ui.value.month
        // O mês corrente muda ao longo do dia: só os passados ficam no cache.
        cache[month]?.takeIf { month != YearMonth.now() }?.let {
            _ui.value = _ui.value.copy(data = it, loading = false, error = false); return
        }
        loadJob?.cancel()
        loadJob = viewModelScope.launch {
            _ui.value = _ui.value.copy(loading = true, error = false)
            runCatchingCancellable { repository.month(month) }
                .onSuccess { cache[month] = it; if (_ui.value.month == month) _ui.value = _ui.value.copy(data = it, loading = false) }
                .onFailure { if (_ui.value.month == month) _ui.value = _ui.value.copy(loading = false, error = true) }
        }
    }
}
