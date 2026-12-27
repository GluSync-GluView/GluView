package com.gluview.app.ui.screen.therapy

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.viewModelScope
import com.gluview.app.R
import com.gluview.app.data.datastore.AppPreferences
import com.gluview.app.therapy.TherapyRepository
import com.gluview.app.therapy.TherapySnapshot
import com.gluview.app.ui.components.glucose.doseBlocksText
import com.gluview.app.ui.components.kit.CheckboxRow
import com.gluview.app.ui.components.kit.GluCallout
import com.gluview.app.ui.components.kit.GluCard
import com.gluview.app.ui.components.kit.GluSection
import com.gluview.app.ui.components.kit.Page
import com.gluview.app.ui.components.kit.RowGroup
import com.gluview.app.ui.components.kit.SwitchRow
import com.gluview.app.ui.components.kit.Tone
import com.gluview.app.ui.screen.diary.DecimalField
import com.gluview.app.ui.screen.diary.MAX_CARBS_G
import com.gluview.app.ui.screen.diary.MAX_INSULIN_U
import com.gluview.app.ui.screen.diary.parseDoseInput
import com.gluview.app.ui.screen.diary.rangeError
import com.gluview.app.ui.theme.Spacing
import com.gluview.app.util.GlucoseUnit
import com.gluview.therapy.BolusCalculator
import com.gluview.therapy.BolusInput
import com.gluview.therapy.BolusResult
import com.gluview.therapy.BolusWarning
import com.gluview.therapy.Prediction
import com.gluview.therapy.PredictionResult
import com.gluview.therapy.TherapyProfile
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.util.Locale
import javax.inject.Inject

@HiltViewModel
class BolusViewModel @Inject constructor(
    private val preferences: AppPreferences,
    private val therapy: TherapyRepository
) : ViewModel() {
    val profile: StateFlow<TherapyProfile?> = preferences.therapyProfile.stateIn(viewModelScope, SharingStarted.Eagerly, null)
    val enabled: StateFlow<Boolean> = preferences.doseFeatures.stateIn(viewModelScope, SharingStarted.Eagerly, false)
    val accepted: StateFlow<Boolean> = preferences.doseIntroAcceptedAt.map { it > 0L }.stateIn(viewModelScope, SharingStarted.Eagerly, false)
    /** Plano 25, L1.6 — com o AndroidAPS ligado, a dose é com a calculadora dele. */
    val aapsOn: StateFlow<Boolean> = preferences.aapsIntegration.stateIn(viewModelScope, SharingStarted.Eagerly, false)
    val unit: StateFlow<GlucoseUnit> = preferences.glucoseUnit.map { GlucoseUnit.fromString(it) }
        .stateIn(viewModelScope, SharingStarted.Eagerly, GlucoseUnit.MG_DL)
    private val _snap = MutableStateFlow<TherapySnapshot?>(null)
    val snapshot: StateFlow<TherapySnapshot?> = _snap
    private val _saved = MutableStateFlow(false)
    val saved: StateFlow<Boolean> = _saved

    fun refresh() { viewModelScope.launch { _snap.value = therapy.snapshot() } }

    fun accept() { viewModelScope.launch { preferences.saveDoseIntroAccepted(System.currentTimeMillis()); preferences.saveDoseFeatures(true) } }
    fun disable() { viewModelScope.launch { preferences.saveDoseFeatures(false) } }

    private var recording = false
    fun record(carbs: Double, units: Double) {
        val p = profile.value ?: return
        if (recording) return
        recording = true
        viewModelScope.launch {
            try { therapy.record(p, carbs, units); _saved.value = true; _snap.value = therapy.snapshot() } finally { recording = false }
        }
    }
    fun clearSaved() { _saved.value = false }
}

/**
 * Plano 21, F4 — calculadora de bolus para quem usa caneta (e base da bomba no futuro).
 * Sempre SUGESTÃO: ao confirmar, só registra no diário; quem aplica é a pessoa.
 */
@Composable
fun BolusScreen(onBack: () -> Unit, onProfile: () -> Unit, vm: BolusViewModel = hiltViewModel()) {
    val profile by vm.profile.collectAsState()
    val enabled by vm.enabled.collectAsState()
    val accepted by vm.accepted.collectAsState()
    val snap by vm.snapshot.collectAsState()
    val unit by vm.unit.collectAsState()
    val saved by vm.saved.collectAsState()
    val aapsOn by vm.aapsOn.collectAsState()
    // Só com a tela à vista, e de novo assim que ela volta: com o app em segundo plano o relógio daqui para,
    // e a glicemia e a insulina ativa de antes ficavam na conta até o minuto seguinte.
    val owner = LocalLifecycleOwner.current
    LaunchedEffect(owner) {
        owner.repeatOnLifecycle(Lifecycle.State.STARTED) { while (true) { vm.refresh(); delay(REFRESH_MS) } }
    }
    BolusContent(aapsOn, enabled, accepted, profile, snap, unit, saved, onBack, onProfile,
        onAccept = vm::accept, onRecord = vm::record, onClearSaved = vm::clearSaved, onDisable = vm::disable)
}

private const val REFRESH_MS = 30_000L

/** Sem ViewModel: o harness visual (auditoria 28, A7) passa o estado fixo. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun BolusContent(
    aapsOn: Boolean,
    enabled: Boolean,
    accepted: Boolean,
    profile: TherapyProfile?,
    snap: TherapySnapshot?,
    unit: GlucoseUnit,
    saved: Boolean,
    onBack: () -> Unit,
    onProfile: () -> Unit,
    onAccept: () -> Unit,
    onRecord: (Double, Double) -> Unit,
    onClearSaved: () -> Unit,
    onDisable: () -> Unit
) {
    Page(title = stringResource(R.string.bolus_title), onBack = onBack) {
        // Plano 25, L1.6: o GluView não sabe o que a bomba já aplicou — nenhuma sugestão de dose.
        if (aapsOn) {
            GluCallout(stringResource(R.string.bolus_aaps_body), tone = Tone.Warning, title = stringResource(R.string.bolus_aaps_title))
            return@Page
        }
        if (!enabled || !accepted) {
            IntroCard(onAccept = onAccept)
            return@Page
        }
        val p = profile
        if (p == null || p.problems().isNotEmpty()) {
            GluCallout(stringResource(R.string.bolus_need_profile), tone = Tone.Warning,
                title = stringResource(R.string.bolus_need_profile_title),
                actionLabel = stringResource(R.string.therapy_profile_title), onAction = onProfile)
            return@Page
        }
        val s = snap ?: return@Page
        if (s.aapsInsulin) {
            GluCallout(stringResource(R.string.bolus_aaps_recent_body), tone = Tone.Warning, title = stringResource(R.string.bolus_aaps_title))
            return@Page
        }
        Calculator(p, s, unit, onRecord = onRecord)
        if (saved) GluCallout(stringResource(R.string.bolus_saved), tone = Tone.Success, actionLabel = stringResource(android.R.string.ok), onAction = onClearSaved)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(Spacing.sm)) {
            OutlinedButton(onClick = onProfile) { Text(stringResource(R.string.therapy_profile_title)) }
            OutlinedButton(onClick = onDisable) { Text(stringResource(R.string.bolus_turn_off)) }
        }
    }
}

@Composable
private fun IntroCard(onAccept: () -> Unit) {
    GluCallout(stringResource(R.string.bolus_intro_body), tone = Tone.Warning, title = stringResource(R.string.bolus_intro_title))
    Text(stringResource(R.string.bolus_intro_how), style = MaterialTheme.typography.bodyMedium)
    Button(onClick = onAccept, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.bolus_intro_accept)) }
}

private fun fmt(v: Double, d: Int = 1) = String.format(Locale.getDefault(), "%.${d}f", v)
private fun glu(v: Double, unit: GlucoseUnit) = with(unit) { v.toDisplay() }

@Composable
private fun Calculator(p: TherapyProfile, s: TherapySnapshot, unit: GlucoseUnit, onRecord: (Double, Double) -> Unit) {
    var carbsText by remember { mutableStateOf("") }
    var useBg by remember { mutableStateOf(true) }
    var useIob by remember { mutableStateOf(true) }
    var useCob by remember { mutableStateOf(false) }
    var useTrend by remember { mutableStateOf(false) }
    var confirm by remember { mutableStateOf<BolusResult?>(null) }
    // null = não é um número possível: contar como zero daria uma dose como se não houvesse comida.
    val typed = if (carbsText.isBlank()) 0.0 else parseDoseInput(carbsText)?.takeIf { it <= MAX_CARBS_G }
    val carbs = typed ?: 0.0
    val r = BolusCalculator.calculate(BolusInput(carbs, s.glucose, useBg, useIob, useCob, useTrend, s.blocks, s.fingerstick,
        s.trustedSensor),
        p, s.doses, s.carbs, s.nowMs, s.minuteOfDay)
    // A confirmação aberta vale para a conta que a pessoa leu: mudou a dose, ou saiu do app, ela fecha.
    LaunchedEffect(r.suggestedUnits) { if (confirm?.suggestedUnits != r.suggestedUnits) confirm = null }
    LifecycleStartEffect(Unit) { onStopOrDispose { confirm = null } }

    GluCard {
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            val g = s.glucose
            Text(if (g != null) stringResource(R.string.bolus_glucose_now, glu(g.mgDl, unit), unit.label, g.ageMin)
                 else stringResource(R.string.bolus_no_glucose), style = MaterialTheme.typography.titleMedium)
            Text(stringResource(R.string.bolus_iob_cob, fmt(r.iob, 2), fmt(r.cob, 0)), style = MaterialTheme.typography.bodyMedium)
        }
    }
    DecimalField(carbsText, { carbsText = it.take(6) }, stringResource(R.string.bolus_carbs),
        error = rangeError(carbsText, typed, 0.0, MAX_CARBS_G, "g"))
    GluCard {
        RowGroup(listOf(
            { SwitchRow(stringResource(R.string.bolus_use_bg), useBg, { useBg = it }) },
            { SwitchRow(stringResource(R.string.bolus_use_iob), useIob, { useIob = it }, description = stringResource(R.string.bolus_use_iob_desc)) },
            { SwitchRow(stringResource(R.string.bolus_use_cob), useCob, { useCob = it }) },
            { SwitchRow(stringResource(R.string.bolus_use_trend), useTrend, { useTrend = it }) }
        ))
    }
    if (typed == null) {
        GluCallout(stringResource(R.string.bolus_carbs_wrong), tone = Tone.Danger)
        return
    }
    GluSection(stringResource(R.string.bolus_parts)) {
        GluCard {
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Part(stringResource(R.string.bolus_part_carbs, fmt(carbs, 0), fmt(r.ic)), r.fromCarbs)
                Part(stringResource(R.string.bolus_part_correction, glu(r.target, unit), glu(r.isf, unit)), r.fromCorrection)
                Part(stringResource(R.string.bolus_part_iob), r.fromIob)
                if (useCob) Part(stringResource(R.string.bolus_part_cob), r.fromCob)
                if (useTrend) Part(stringResource(R.string.bolus_part_trend), r.fromTrend)
                Text(stringResource(R.string.bolus_suggested, fmt(r.suggestedUnits, if (p.penStep < 0.5) 2 else 1)),
                    style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
                if (r.carbsNeededG >= 1.0) Text(stringResource(R.string.bolus_carbs_needed, fmt(r.carbsNeededG, 0)),
                    style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.error)
            }
        }
    }
    if (r.blocks.isNotEmpty()) GluCallout(stringResource(R.string.bolus_w_blocked, doseBlocksText(r.blocks)), tone = Tone.Warning)
    r.warnings.forEach { w -> GluCallout(stringResource(warningText(w)), tone = if (w == BolusWarning.LOW_GLUCOSE_NO_INSULIN) Tone.Danger else Tone.Warning) }
    Text(stringResource(R.string.bolus_always_check), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    Button(onClick = { confirm = r }, enabled = carbs > 0.0 || r.suggestedUnits > 0.0, modifier = Modifier.fillMaxWidth()) {
        Text(stringResource(R.string.bolus_record))
    }
    PredictionCard(p, s, unit)

    confirm?.let { c ->
        RecordDialog(c.suggestedUnits, carbs, p.effectiveMaxBolus, onDismiss = { confirm = null }) { applied ->
            // O segundo toque do toque duplo ainda acha a janela na tela.
            if (confirm != null) { confirm = null; carbsText = ""; onRecord(carbs, applied) }
        }
    }
}

/** Vai para o diário o que a pessoa APLICOU, que pode não ser a sugestão: é esse número que conta como insulina ativa. */
@Composable
private fun RecordDialog(suggested: Double, carbs: Double, max: Double, onDismiss: () -> Unit, onRecord: (Double) -> Unit) {
    val locale = LocalConfiguration.current.locales[0]
    var text by remember { mutableStateOf(ScheduleDraft.valueText(suggested, locale)) }
    var checked by remember { mutableStateOf(false) }
    val units = parseDoseInput(text)?.takeIf { it <= MAX_INSULIN_U }
    val above = units != null && units > max
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.bolus_record)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(Spacing.sm)) {
                Text(stringResource(R.string.bolus_record_confirm, ScheduleDraft.valueText(suggested, locale), ScheduleDraft.valueText(carbs, locale)))
                DecimalField(text, { text = it.take(6); checked = false }, stringResource(R.string.bolus_applied),
                    error = rangeError(text, units, 0.0, MAX_INSULIN_U, "U"))
                if (above) {
                    Text(stringResource(R.string.dose_above_limit_body, ScheduleDraft.valueText(units!!, locale), ScheduleDraft.valueText(max, locale)),
                        color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium)
                    CheckboxRow(stringResource(R.string.dose_above_limit_ok), checked, { checked = it })
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { units?.let(onRecord) }, enabled = units != null && (units > 0.0 || carbs > 0.0) && (!above || checked)) {
                Text(stringResource(R.string.bolus_record_ok))
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.common_cancel)) } }
    )
}

@Composable
private fun Part(label: String, units: Double) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Text(label, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
        val shown = if (kotlin.math.abs(units) < 0.005) 0.0 else units
        Text("${if (shown > 0) "+" else ""}${fmt(shown, 2)} U", style = MaterialTheme.typography.bodyMedium)
    }
}

private fun warningText(w: BolusWarning) = when (w) {
    BolusWarning.PROFILE_INVALID -> R.string.bolus_w_profile
    BolusWarning.NO_GLUCOSE -> R.string.bolus_w_no_glucose
    BolusWarning.LOW_GLUCOSE_NO_INSULIN -> R.string.bolus_w_low
    BolusWarning.LOW_BEFORE_CALIBRATION -> R.string.bolus_w_low_sensor
    BolusWarning.FALLING_FAST -> R.string.bolus_w_falling
    BolusWarning.CAPPED_AT_MAX -> R.string.bolus_w_capped
    BolusWarning.MORE_CARBS_SUGGESTED -> R.string.bolus_w_carbs
    BolusWarning.HIGH_IOB -> R.string.bolus_w_high_iob
    BolusWarning.ROUNDED_DOWN -> R.string.bolus_w_rounded
}

/** Previsão das próximas 3 h (curvas IOB, COB e UAM; faixa entre a menor e a maior). */
@Composable
private fun PredictionCard(p: TherapyProfile, s: TherapySnapshot, unit: GlucoseUnit) {
    val g = s.glucose
    GluSection(stringResource(R.string.prediction_title), description = stringResource(R.string.prediction_desc)) {
        if (g == null || g.ageMin > BolusCalculator.MAX_GLUCOSE_AGE_MIN || s.delta5 == null || s.blocks.isNotEmpty()) {
            Text(stringResource(R.string.prediction_unavailable), style = MaterialTheme.typography.bodyMedium); return@GluSection
        }
        val pred = remember(s, p) { Prediction.predict(s.nowMs, g.mgDl, s.delta5, p, s.minuteOfDay, s.doses, s.carbs) }
        val in30 = pred.cob.getOrNull(5)?.mgDl
        val lowest = pred.low.minByOrNull { it.mgDl } // só curvas com carbo (ver Prediction)
        GluCard {
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(Spacing.xs)) {
                in30?.let { Text(stringResource(R.string.prediction_in30, glu(it, unit), unit.label), style = MaterialTheme.typography.titleMedium) }
                lowest?.let { Text(stringResource(R.string.prediction_lowest, glu(it.mgDl, unit), unit.label,
                    ((it.atMs - s.nowMs) / 60_000L).toInt()), style = MaterialTheme.typography.bodyMedium) }
                val desc = stringResource(R.string.prediction_chart_desc)
                PredictionChart(pred, g.mgDl, p.targetLow.at(s.minuteOfDay), p.targetHigh.at(s.minuteOfDay),
                    Modifier.fillMaxWidth().height(180.dp).semantics { contentDescription = desc })
                Text(stringResource(R.string.prediction_legend), style = MaterialTheme.typography.bodySmall)
            }
        }
    }
}

@Composable
private fun PredictionChart(pred: PredictionResult, nowBg: Double, tLow: Double, tHigh: Double, modifier: Modifier) {
    val iobColor = MaterialTheme.colorScheme.primary
    val cobColor = MaterialTheme.colorScheme.tertiary
    val uamColor = MaterialTheme.colorScheme.secondary
    val band = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.08f)
    val grid = MaterialTheme.colorScheme.outlineVariant
    Canvas(modifier) {
        val all = pred.low.map { it.mgDl } + pred.high.map { it.mgDl } + listOf(nowBg, tLow, tHigh)
        val minV = (all.minOrNull() ?: 40.0).coerceAtMost(70.0) - 10
        val maxV = (all.maxOrNull() ?: 200.0).coerceAtLeast(180.0) + 10
        val n = pred.iob.size
        fun x(i: Int) = size.width * i / n
        fun y(v: Double) = (size.height * (1 - (v - minV) / (maxV - minV))).toFloat()
        for (lvl in listOf(tLow, tHigh)) drawLine(grid, Offset(0f, y(lvl)), Offset(size.width, y(lvl)), 2f,
            pathEffect = PathEffect.dashPathEffect(floatArrayOf(12f, 8f)))
        val bandPath = Path().apply {
            moveTo(x(0), y(nowBg))
            pred.high.forEachIndexed { i, pt -> lineTo(x(i + 1), y(pt.mgDl)) }
            for (i in pred.low.indices.reversed()) lineTo(x(i + 1), y(pred.low[i].mgDl))
            close()
        }
        drawPath(bandPath, band)
        fun curve(pts: List<com.gluview.therapy.PredPoint>, c: Color) {
            val path = Path().apply { moveTo(x(0), y(nowBg)); pts.forEachIndexed { i, pt -> lineTo(x(i + 1), y(pt.mgDl)) } }
            drawPath(path, c, style = Stroke(width = 4f))
        }
        curve(pred.iob, iobColor); curve(pred.cob, cobColor); curve(pred.uam, uamColor)
        drawCircle(iobColor, 8f, Offset(x(0), y(nowBg)))
    }
}
