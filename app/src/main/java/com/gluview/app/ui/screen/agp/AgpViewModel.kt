package com.gluview.app.ui.screen.agp

import androidx.annotation.StringRes
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.gluview.app.R
import com.gluview.app.data.datastore.AppPreferences
import com.gluview.app.data.repository.GlucoseRepository
import com.gluview.app.domain.agp.AgpCalculator
import com.gluview.app.domain.agp.AgpRanges
import com.gluview.app.domain.agp.AgpReport
import com.gluview.app.util.ExportHelper
import com.gluview.app.util.runCatchingCancellable
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.ChronoUnit
import javax.inject.Inject

/**
 * Períodos do AGP. 14 dias é o mínimo recomendado pelo consenso; 7 sai com aviso. [CUSTOM] é um
 * intervalo de datas escolhido pela pessoa ([AgpUiState.customRange]).
 */
enum class AgpPeriod(val days: Int) { D7(7), D14(14), D30(30), CUSTOM(0) }

/** Intervalo de datas do calendário (dias inteiros, inclusive nas duas pontas). */
data class AgpDateRange(val start: LocalDate, val end: LocalDate) {
    init { require(!end.isBefore(start)) { "fim antes do início" } }
    val days: Long get() = ChronoUnit.DAYS.between(start, end) + 1
}

data class AgpUiState(
    val period: AgpPeriod = AgpPeriod.D14,
    /** Só com [AgpPeriod.CUSTOM]. */
    val customRange: AgpDateRange? = null,
    val report: AgpReport? = null,
    val isLoading: Boolean = true,
    val error: String? = null,
    /** Seguidor: o AGP usa as leituras do aparelho, que são da própria pessoa. */
    val followerOnly: Boolean = false,
    val exporting: Boolean = false,
    @StringRes val exportMsg: Int? = null
)

/**
 * PT-4 — AGP com as leituras do Room (o sensor grava tudo no aparelho, com ou sem nuvem). O
 * período são as últimas [AgpPeriod.days] × 24 h até agora (assim o "sensor ativo" não conta as
 * horas de hoje que ainda não aconteceram) ou, em [AgpPeriod.CUSTOM], os dias escolhidos de
 * 00:00 do primeiro a 24:00 do último (cortado em "agora" se o último for hoje).
 */
@HiltViewModel
class AgpViewModel @Inject constructor(
    private val glucose: GlucoseRepository,
    private val preferences: AppPreferences,
    private val exportHelper: ExportHelper
) : ViewModel() {

    private val _ui = MutableStateFlow(AgpUiState())
    val ui: StateFlow<AgpUiState> = _ui.asStateFlow()

    private var loadJob: Job? = null

    init { load() }

    fun onPeriod(period: AgpPeriod) {
        if (period == AgpPeriod.CUSTOM) return // escolhido pelo calendário: onCustomRange
        if (period == _ui.value.period && _ui.value.report != null) return
        _ui.value = _ui.value.copy(period = period, customRange = null)
        load()
    }

    fun onCustomRange(range: AgpDateRange) {
        if (_ui.value.period == AgpPeriod.CUSTOM && _ui.value.customRange == range && _ui.value.report != null) return
        _ui.value = _ui.value.copy(period = AgpPeriod.CUSTOM, customRange = range)
        load()
    }

    fun retry() = load()

    private fun load() {
        loadJob?.cancel()
        val period = _ui.value.period
        val custom = _ui.value.customRange
        loadJob = viewModelScope.launch {
            _ui.value = _ui.value.copy(isLoading = true, error = null)
            runCatchingCancellable {
                val follower = preferences.isFollowerOnly.first()
                // A faixa-alvo do perfil, a mesma do calendário e do resumo. Nunca o limite do alarme: subir o alarme de
                // alta melhorava o resultado que o médico lê.
                val profile = preferences.patientProfile.first()
                val ranges = AgpRanges.withTarget(profile.targetLowMgDl.toDouble(), profile.targetHighMgDl.toDouble())
                val report = withContext(Dispatchers.Default) {
                    val zone = ZoneId.systemDefault()
                    val now = System.currentTimeMillis()
                    val (from, to) = if (period == AgpPeriod.CUSTOM && custom != null) rangeBounds(custom, now, zone)
                        else periodBounds(period.days, now)
                    val samples = glucose.getReadingsBetween(from, to - 1)
                        .filter { !it.isStale && it.sgvMgDl > 0 }
                        .map { AgpCalculator.Sample(it.dateMs, it.sgvMgDl) }
                    AgpCalculator.compute(samples, from, to, zone, ranges)
                }
                follower to report
            }.onSuccess { (follower, report) ->
                _ui.value = _ui.value.copy(report = report, followerOnly = follower, isLoading = false)
            }.onFailure {
                _ui.value = _ui.value.copy(error = it.message ?: it.javaClass.simpleName, isLoading = false)
            }
        }
    }

    fun exportPdf() {
        val report = _ui.value.report ?: return
        if (_ui.value.exporting) return
        if (exportHelper.blockedInDemo()) return
        viewModelScope.launch {
            _ui.value = _ui.value.copy(exporting = true)
            val ok = runCatching { exportHelper.exportAgpPdf(report) }.isSuccess
            _ui.value = _ui.value.copy(exporting = false,
                exportMsg = if (ok) R.string.report_export_pdf_ok else R.string.report_export_pdf_fail)
        }
    }

    fun clearExportMsg() { _ui.value = _ui.value.copy(exportMsg = null) }

    companion object {
        /** Últimos [days] × 24 h terminando em [nowMs]: [início, fim). */
        fun periodBounds(days: Int, nowMs: Long): Pair<Long, Long> = (nowMs - days * 86_400_000L) to (nowMs + 1)

        /**
         * Dias [AgpDateRange.start]..[AgpDateRange.end] no fuso [zone]: [00:00 do início, 00:00 do dia
         * seguinte ao fim). Se o fim passa de [nowMs] (hoje), termina em agora, para o "sensor ativo"
         * não contar horas que ainda não aconteceram. Nunca vazio.
         */
        fun rangeBounds(range: AgpDateRange, nowMs: Long, zone: ZoneId): Pair<Long, Long> {
            val from = range.start.atStartOfDay(zone).toInstant().toEpochMilli()
            val endOfLast = range.end.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()
            val to = minOf(endOfLast, nowMs + 1).coerceAtLeast(from + 1)
            return from to to
        }
    }
}
