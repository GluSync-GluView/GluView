package com.gluview.app.ui.screen.summary

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.outlined.Insights
import androidx.compose.material.icons.outlined.Person
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.gluview.app.R
import com.gluview.app.data.datastore.AppPreferences
import com.gluview.app.data.repository.GlycemicInsightsRepository
import com.gluview.app.domain.insights.Insight
import com.gluview.app.domain.insights.MetricDelta
import com.gluview.app.domain.insights.PeriodSummary
import com.gluview.app.domain.insights.RiskBand
import com.gluview.app.domain.insights.SummaryPeriod
import com.gluview.app.domain.insights.Verdict
import com.gluview.app.ui.components.kit.AppModalBottomSheet
import com.gluview.app.ui.components.kit.ChoiceChips
import com.gluview.app.ui.components.kit.GluCallout
import com.gluview.app.ui.components.kit.GluCard
import com.gluview.app.ui.components.kit.Tone
import com.gluview.app.ui.components.kit.accent
import com.gluview.app.ui.screen.calendar.momentLabel
import com.gluview.app.ui.theme.Spacing
import com.gluview.app.util.GlucoseUnit
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.launch
import java.util.Locale
import javax.inject.Inject
import kotlin.math.abs
import kotlin.math.roundToInt

data class SummaryUiState(
    val period: SummaryPeriod = SummaryPeriod.D7,
    val summary: PeriodSummary? = null,
    val loading: Boolean = true,
    val unit: GlucoseUnit = GlucoseUnit.MG_DL,
    val visible: Boolean = false
)

/** Plano 24, P4 — resumo comparado. Também alimenta a linha "Seus últimos 7 dias" da Home. */
@HiltViewModel
class PeriodSummaryViewModel @Inject constructor(
    private val repository: GlycemicInsightsRepository,
    private val preferences: AppPreferences
) : ViewModel() {
    private val _ui = MutableStateFlow(SummaryUiState())
    val ui: StateFlow<SummaryUiState> = _ui.asStateFlow()
    private var job: Job? = null

    /** Cartão "Complete seu perfil" na Home: até a pessoa abrir o perfil uma vez. */
    val showProfilePrompt: StateFlow<Boolean> = kotlinx.coroutines.flow.combine(
        preferences.profileOpened, preferences.isFollowerOnly
    ) { opened, follower -> !opened && !follower }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), false)

    init {
        viewModelScope.launch {
            val follower = preferences.isFollowerOnly.first()
            _ui.value = _ui.value.copy(unit = GlucoseUnit.fromString(preferences.glucoseUnit.first()), visible = !follower)
            if (!follower) load()
        }
        viewModelScope.launch { preferences.patientProfile.drop(1).collect { if (_ui.value.visible) load() } }
    }

    fun select(period: SummaryPeriod) {
        if (period == _ui.value.period) return
        _ui.value = _ui.value.copy(period = period)
        load()
    }

    fun refresh() { if (_ui.value.visible) load() }

    fun dismissProfilePrompt() { viewModelScope.launch { preferences.markProfileOpened() } }

    private fun load() {
        val period = _ui.value.period
        job?.cancel()
        job = viewModelScope.launch {
            _ui.value = _ui.value.copy(loading = true)
            val s = runCatching { repository.summary(period) }.getOrNull()
            if (_ui.value.period == period) _ui.value = _ui.value.copy(summary = s, loading = false)
        }
    }
}

@Composable
fun PeriodSummaryCard(vm: PeriodSummaryViewModel = hiltViewModel()) {
    val ui by vm.ui.collectAsState()
    if (!ui.visible) return
    PeriodSummaryContent(ui, vm::select)
}

@Composable
internal fun PeriodSummaryContent(state: SummaryUiState, onSelect: (SummaryPeriod) -> Unit) {
    val unit = state.unit
    GluCard {
        Column(verticalArrangement = Arrangement.spacedBy(Spacing.xs)) {
            Text(stringResource(R.string.summary_title), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
            ChoiceChips(SummaryPeriod.entries, state.period, onSelect,
                label = { stringResource(R.string.pattern_days_count, it.days) })
            val s = state.summary
            when {
                state.loading && s?.period != state.period ->
                    Box(Modifier.fillMaxWidth().height(120.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
                s?.current == null -> Text(stringResource(R.string.summary_no_data), style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                else -> {
                    Text(stringResource(R.string.summary_vs_previous, state.period.days),
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    val glu: (Double) -> String = { with(unit) { it.toDisplay() } }
                    MetricRow(stringResource(R.string.summary_mean), s.mean, glu(s.mean!!.current) + " " + unit.label,
                        s.mean.delta?.let { signed(it, unit) })
                    MetricRow(stringResource(R.string.summary_gmi), s.gmi, pct1(s.gmi!!.current), s.gmi.delta?.let { signedPts(it, 1) })
                    MetricRow(stringResource(R.string.summary_tir), s.tir, pct0(s.tir!!.current), s.tir.delta?.let { signedPts(it, 0) })
                    MetricRow(stringResource(R.string.summary_tbr), s.tbr, pct1(s.tbr!!.current), s.tbr.delta?.let { signedPts(it, 1) },
                        sub = stringResource(R.string.summary_tbr54, glu(54.0), pct1(s.tbr54!!.current)))
                    MetricRow(stringResource(R.string.summary_tar), s.tar, pct0(s.tar!!.current), s.tar.delta?.let { signedPts(it, 0) },
                        sub = stringResource(R.string.summary_tar250, glu(250.0), pct0(s.tar250!!.current)))
                    MetricRow(stringResource(R.string.summary_cv), s.cv, pct0(s.cv!!.current), s.cv.delta?.let { signedPts(it, 0) })
                    MetricRow(stringResource(R.string.summary_hypos), s.hypoEvents, s.hypoEvents!!.current.roundToInt().toString(),
                        s.hypoEvents.delta?.let { signedInt(it) })
                    MetricRow(stringResource(R.string.summary_hypers), s.hyperEvents, s.hyperEvents!!.current.roundToInt().toString(),
                        s.hyperEvents.delta?.let { signedInt(it) })
                    VariabilityExtrasRows(s, unit)
                    Text(stringResource(R.string.summary_coverage, s.current.coveragePct.roundToInt()),
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    if (s.previous == null) Text(stringResource(R.string.summary_no_previous), style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                    s.insights.forEach { InsightCallout(it, state.period, unit) }
                }
            }
        }
    }
}

/**
 * Plano 27, Bloco C — risco de hipo/hiper (LBGI/HBGI) e oscilação (MAGE), com a comparação e a cor
 * do resumo. Sem cobertura de 70% mostra "dados insuficientes" em vez de número.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
private fun VariabilityExtrasRows(s: PeriodSummary, unit: GlucoseUnit) {
    var showInfo by rememberSaveable { mutableStateOf(false) }
    val glu: (Double) -> String = { with(unit) { it.toDisplay() } }
    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
    // FlowRow: com fonte grande o botão desce para a linha de baixo em vez de espremer o título.
    FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Text(stringResource(R.string.summary_extras_title), style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.SemiBold, modifier = Modifier.align(Alignment.CenterVertically))
        TextButton(onClick = { showInfo = true }) { Text(stringResource(R.string.summary_extras_info)) }
    }
    val x = s.extras
    if (x == null) {
        Text(stringResource(R.string.summary_extras_insufficient, RangeStatsMinCoverage),
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    } else {
        MetricRow(stringResource(R.string.summary_lbgi), s.lbgi, dec1(x.lbgi), s.lbgi?.delta?.let { signedDec(it, 1) },
            sub = stringResource(bandLabel(x.lbgiBand)))
        MetricRow(stringResource(R.string.summary_hbgi), s.hbgi, dec1(x.hbgi), s.hbgi?.delta?.let { signedDec(it, 1) },
            sub = stringResource(bandLabel(x.hbgiBand)))
        val m = x.mage
        MetricRow(
            stringResource(R.string.summary_mage), s.mage,
            m.avg?.let { glu(it) + " " + unit.label } ?: "—",
            s.mage?.delta?.let { signed(it, unit) },
            sub = if (m.avg == null) stringResource(R.string.summary_mage_none)
            else stringResource(R.string.summary_mage_detail, m.plus?.let(glu) ?: "—", m.minus?.let(glu) ?: "—")
        )
    }
    if (showInfo) AppModalBottomSheet(onDismissRequest = { showInfo = false }) { VariabilityInfoSheet() }
}

private val RangeStatsMinCoverage = com.gluview.app.domain.insights.RangeStats.MIN_COVERAGE_PCT.roundToInt()

private fun bandLabel(b: RiskBand): Int = when (b) {
    RiskBand.MINIMAL -> R.string.risk_band_minimal
    RiskBand.LOW -> R.string.risk_band_low
    RiskBand.MODERATE -> R.string.risk_band_moderate
    RiskBand.HIGH -> R.string.risk_band_high
}

/** Folha "O que é isso?": linguagem simples, sem conselho de tratamento. */
@Composable
internal fun VariabilityInfoSheet() {
    Column(
        Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = Spacing.md, vertical = Spacing.sm),
        verticalArrangement = Arrangement.spacedBy(Spacing.sm)
    ) {
        Text(stringResource(R.string.summary_extras_sheet_title), style = MaterialTheme.typography.titleLarge)
        InfoBlock(R.string.summary_lbgi, R.string.summary_extras_sheet_lbgi)
        InfoBlock(R.string.summary_hbgi, R.string.summary_extras_sheet_hbgi)
        InfoBlock(R.string.summary_mage, R.string.summary_extras_sheet_mage)
        GluCallout(stringResource(R.string.summary_extras_sheet_compare), tone = Tone.Info)
        Text(stringResource(R.string.summary_extras_sheet_rules, RangeStatsMinCoverage), style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(stringResource(R.string.summary_extras_sheet_credit), style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun InfoBlock(title: Int, body: Int) {
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(stringResource(title), style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
        Text(stringResource(body), style = MaterialTheme.typography.bodyMedium)
    }
}

@Composable
private fun MetricRow(label: String, metric: MetricDelta?, value: String, delta: String?, sub: String? = null) {
    val verdict = metric?.verdict ?: Verdict.NEUTRAL
    val deltaColor: Color = when (verdict) {
        Verdict.BETTER -> Tone.Success.accent()
        Verdict.WORSE -> Tone.Danger.accent()
        Verdict.NEUTRAL -> MaterialTheme.colorScheme.onSurfaceVariant
    }
    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
    Row(Modifier.fillMaxWidth().semantics(mergeDescendants = true) {}, verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(label, style = MaterialTheme.typography.bodyMedium)
            if (sub != null) Text(sub, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Column(horizontalAlignment = Alignment.End) {
            Text(value, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
            if (delta != null) Text(
                delta + when (verdict) {
                    Verdict.BETTER -> " · " + stringResource(R.string.summary_better)
                    Verdict.WORSE -> " · " + stringResource(R.string.summary_worse)
                    Verdict.NEUTRAL -> ""
                },
                style = MaterialTheme.typography.labelMedium, color = deltaColor
            )
        }
    }
}

@Composable
private fun InsightCallout(insight: Insight, period: SummaryPeriod, unit: GlucoseUnit) {
    when (insight) {
        Insight.LowCoverage -> GluCallout(stringResource(R.string.summary_insight_low_coverage), tone = Tone.Warning)
        is Insight.NightHypos -> GluCallout(
            pluralStringResource(R.plurals.summary_insight_night_hypos, insight.total, insight.night, insight.total), tone = Tone.Info)
        is Insight.TirChange -> GluCallout(
            stringResource(if (insight.points > 0) R.string.summary_insight_tir_up else R.string.summary_insight_tir_down,
                abs(insight.points).roundToInt(), period.days),
            tone = if (insight.points > 0) Tone.Success else Tone.Warning)
        is Insight.HighestMoment -> GluCallout(
            stringResource(R.string.summary_insight_highest_moment, stringResource(momentLabel(insight.kind)),
                with(unit) { insight.avgMgDl.toDisplay() }, unit.label), tone = Tone.Info)
    }
}

/**
 * Linhas da Home (Plano 24): "Complete seu perfil" (até abrir uma vez) e "Seus últimos 7 dias"
 * (média, tempo na meta com a variação e hipos). Toque leva ao perfil / ao resumo.
 */
@Composable
fun HomeInsightsRows(onOpenProfile: () -> Unit, onOpenSummary: () -> Unit, vm: PeriodSummaryViewModel = hiltViewModel()) {
    val ui by vm.ui.collectAsState()
    val prompt by vm.showProfilePrompt.collectAsState()
    HomeInsightsContent(ui, prompt, onOpenProfile, onOpenSummary, vm::dismissProfilePrompt)
}

/** Sem ViewModel: o harness visual (auditoria 28, A8) passa o estado fixo. */
@Composable
internal fun HomeInsightsContent(
    ui: SummaryUiState, prompt: Boolean, onOpenProfile: () -> Unit, onOpenSummary: () -> Unit, onDismissPrompt: () -> Unit
) {
    if (prompt) {
        GluCard(onClick = onOpenProfile) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Spacing.xs)) {
                Icon(Icons.Outlined.Person, null, tint = MaterialTheme.colorScheme.primary)
                Column(Modifier.weight(1f)) {
                    Text(stringResource(R.string.home_profile_prompt_title), style = MaterialTheme.typography.titleSmall)
                    Text(stringResource(R.string.home_profile_prompt_body), style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                IconButton(onClick = onDismissPrompt) {
                    Icon(Icons.Default.Close, contentDescription = stringResource(R.string.home_profile_prompt_dismiss))
                }
            }
        }
    }
    val s = ui.summary?.takeIf { ui.visible && it.period == SummaryPeriod.D7 }?.takeIf { it.current != null } ?: return
    val unit = ui.unit
    val tir = s.tir!!
    Row(
        Modifier.fillMaxWidth().heightIn(min = 40.dp).clickable(role = Role.Button, onClick = onOpenSummary)
            .semantics(mergeDescendants = true) {}.padding(vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Spacing.xs)
    ) {
        Icon(Icons.Outlined.Insights, null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(18.dp))
        Text(stringResource(R.string.home_last7_label), style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
        val hypos = s.hypoEvents!!.current.roundToInt()
        Text(
            pluralStringResource(R.plurals.home_last7_values, hypos, with(unit) { s.mean!!.current.toDisplay() }, pct0(tir.current), hypos),
            // Quebra linha: com uma linha só e a fonte grande, o fim ("· 2 bajas", as hipos da semana) sumia
            // sem reticências (emulador, espanhol, fonte 2,0; auditoria 28, A8).
            style = MaterialTheme.typography.labelLarge, modifier = Modifier.weight(1f)
        )
        tir.delta?.takeIf { abs(it) >= 0.5 }?.let {
            Text(signedPts(it, 0), style = MaterialTheme.typography.labelLarge, color = when (tir.verdict) {
                Verdict.BETTER -> Tone.Success.accent(); Verdict.WORSE -> Tone.Danger.accent()
                Verdict.NEUTRAL -> MaterialTheme.colorScheme.onSurfaceVariant
            })
        }
    }
}

private fun pct0(v: Double) = "${v.roundToInt()}%"
private fun pct1(v: Double) = String.format(Locale.getDefault(), "%.1f%%", v)
/** Sinal só quando o número mostrado não é zero (nada de "−0.0"). */
private fun withSign(v: Double, shown: String): String {
    val zero = shown.replace(',', '.').toDoubleOrNull() == 0.0
    return (if (zero) "" else if (v > 0) "+" else "−") + shown
}
private fun signedPts(v: Double, decimals: Int): String =
    withSign(v, String.format(Locale.getDefault(), "%.${decimals}f", abs(v))) + " pp"
private fun dec1(v: Double) = String.format(Locale.getDefault(), "%.1f", v)
private fun signedDec(v: Double, decimals: Int): String =
    withSign(v, String.format(Locale.getDefault(), "%.${decimals}f", abs(v)))
private fun signedInt(v: Double): String = withSign(v, abs(v).roundToInt().toString())
private fun signed(v: Double, unit: GlucoseUnit): String = withSign(v, with(unit) { abs(v).toDisplay() })
