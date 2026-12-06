package com.gluview.app.ui.screen.hourly

import androidx.annotation.StringRes
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.gluview.app.R
import com.gluview.app.data.datastore.AppPreferences
import com.gluview.app.data.repository.GlucoseRepository
import com.gluview.app.domain.monthly.HourlyGrid
import com.gluview.app.util.ExportHelper
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.YearMonth
import java.time.ZoneId
import javax.inject.Inject

data class HourlyGridUiState(
    val from: YearMonth = YearMonth.now(),
    val to: YearMonth = YearMonth.now(),
    val patientName: String = "",
    /** Seguidor: a tabela usa as leituras do aparelho, que são da própria pessoa. */
    val followerOnly: Boolean = false,
    /** O outro mês foi ajustado para o período caber em [HourlyGrid.MAX_MONTHS]. */
    val adjusted: Boolean = false,
    val exporting: Boolean = false,
    @StringRes val exportMsg: Int? = null
) {
    val months: List<YearMonth> get() = HourlyGrid.monthsBetween(from, to)
}

/**
 * 1.8.3 — Glicemias por horário: escolhe de 1 a 12 meses e exporta o PDF (uma folha A4 por mês)
 * com as leituras do Room. Mês sem leitura sai com a tabela em branco, nunca é pulado.
 */
@HiltViewModel
class HourlyGridViewModel @Inject constructor(
    private val glucose: GlucoseRepository,
    private val preferences: AppPreferences,
    private val exportHelper: ExportHelper
) : ViewModel() {

    private val _ui = MutableStateFlow(HourlyGridUiState())
    val ui: StateFlow<HourlyGridUiState> = _ui.asStateFlow()

    init {
        viewModelScope.launch {
            val saved = preferences.reportPatientName.first()
            val name = saved.ifBlank { preferences.patientProfile.first().displayName }
            _ui.value = _ui.value.copy(patientName = name, followerOnly = preferences.isFollowerOnly.first())
        }
    }

    fun onFrom(month: YearMonth) {
        val (from, to, adjusted) = adjustRange(month, _ui.value.to, changedFrom = true)
        _ui.value = _ui.value.copy(from = from, to = to, adjusted = adjusted)
    }

    fun onTo(month: YearMonth) {
        val (from, to, adjusted) = adjustRange(_ui.value.from, month, changedFrom = false)
        _ui.value = _ui.value.copy(from = from, to = to, adjusted = adjusted)
    }

    fun onPatientName(name: String) { _ui.value = _ui.value.copy(patientName = name) }

    fun exportPdf() {
        val state = _ui.value
        if (state.exporting) return
        if (exportHelper.blockedInDemo()) return
        viewModelScope.launch {
            _ui.value = _ui.value.copy(exporting = true)
            val ok = runCatching {
                preferences.saveReportPatientName(state.patientName)
                val grids = withContext(Dispatchers.Default) {
                    val zone = ZoneId.systemDefault()
                    state.months.map { month ->
                        val (from, to) = HourlyGrid.bounds(month, zone)
                        val samples = glucose.getReadingsBetween(from, to + 1)
                            .filter { !it.isStale && it.sgvMgDl > 0 }
                            .map { HourlyGrid.Sample(it.dateMs, it.sgvMgDl) }
                        HourlyGrid.compute(samples, month, zone)
                    }
                }
                exportHelper.exportHourlyGridPdf(grids, state.patientName)
            }.isSuccess
            _ui.value = _ui.value.copy(exporting = false,
                exportMsg = if (ok) R.string.report_export_pdf_ok else R.string.report_export_pdf_fail)
        }
    }

    fun clearExportMsg() { _ui.value = _ui.value.copy(exportMsg = null) }

    companion object {
        /**
         * Mantém o período válido mexendo no OUTRO mês: "de" depois de "até" junta os dois, e mais
         * de [HourlyGrid.MAX_MONTHS] meses puxa o outro para o limite. Devolve (de, até, ajustou).
         */
        fun adjustRange(from: YearMonth, to: YearMonth, changedFrom: Boolean): Triple<YearMonth, YearMonth, Boolean> {
            val max = HourlyGrid.MAX_MONTHS.toLong() - 1
            return when {
                from.isAfter(to) -> if (changedFrom) Triple(from, from, false) else Triple(to, to, false)
                from.plusMonths(max).isBefore(to) ->
                    if (changedFrom) Triple(from, from.plusMonths(max), true) else Triple(to.minusMonths(max), to, true)
                else -> Triple(from, to, false)
            }
        }

        /** Meses do seletor: do atual para trás até janeiro de 2 anos atrás — nenhum mês futuro. */
        fun selectableMonths(now: YearMonth = YearMonth.now()): List<YearMonth> =
            generateSequence(now) { it.minusMonths(1) }.takeWhile { it.year >= now.year - 2 }.toList()
    }
}
