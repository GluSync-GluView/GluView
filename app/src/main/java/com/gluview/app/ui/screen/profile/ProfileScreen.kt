package com.gluview.app.ui.screen.profile

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Medication
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.gluview.app.R
import com.gluview.app.data.datastore.AppPreferences
import com.gluview.app.data.repository.PatientProfileRepository
import com.gluview.app.domain.profile.DiabetesType
import com.gluview.app.domain.profile.PatientProfile
import com.gluview.app.ui.components.kit.ChoiceChips
import com.gluview.app.ui.components.kit.GluCallout
import com.gluview.app.ui.components.kit.GluCard
import com.gluview.app.ui.components.kit.GluSection
import com.gluview.app.ui.components.kit.NavRow
import com.gluview.app.ui.components.kit.Page
import com.gluview.app.ui.components.kit.Tone
import com.gluview.app.ui.theme.Spacing
import com.gluview.app.util.GlucoseUnit
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import java.time.Year
import java.util.Locale
import javax.inject.Inject
import kotlin.math.roundToInt

data class ProfileUiState(
    val loaded: Boolean = false,
    val profile: PatientProfile = PatientProfile(),
    val unit: GlucoseUnit = GlucoseUnit.MG_DL,
    val saved: Boolean = false,
    /** Salvou no aparelho mas a nuvem não respondeu (tenta de novo no próximo salvar). */
    val cloudFailed: Boolean = false
)

@HiltViewModel
class ProfileViewModel @Inject constructor(
    private val repository: PatientProfileRepository,
    private val preferences: AppPreferences
) : ViewModel() {
    private val _ui = MutableStateFlow(ProfileUiState())
    val ui: StateFlow<ProfileUiState> = _ui.asStateFlow()

    init {
        viewModelScope.launch {
            val unit = GlucoseUnit.fromString(preferences.glucoseUnit.first())
            _ui.value = ProfileUiState(loaded = true, profile = repository.current(), unit = unit)
            // Outro aparelho pode ter preenchido o perfil: traz da nuvem (quando ligada) sem travar a tela.
            val merged = runCatching { repository.pullFromCloud() }.getOrNull()
            if (merged != null && !_ui.value.saved) _ui.value = _ui.value.copy(profile = merged)
        }
    }

    fun markOpened() { viewModelScope.launch { repository.markOpened() } }

    fun save(profile: PatientProfile, wizard: Boolean, onDone: () -> Unit = {}) {
        viewModelScope.launch {
            val cloudOk = repository.save(profile)
            if (wizard) repository.skipWizard()
            _ui.value = _ui.value.copy(profile = profile, saved = true, cloudFailed = !cloudOk)
            onDone()
        }
    }

    fun skip(onDone: () -> Unit) {
        viewModelScope.launch { repository.skipWizard(); onDone() }
    }
}

/**
 * Plano 24, P1 — perfil do paciente. [wizard] = passo do primeiro uso (botões Continuar e Pular);
 * senão é Ajustes › Perfil (botão Salvar). A faixa-alvo muda as cores do calendário, dos momentos e
 * do resumo; os limites de alerta continuam em Ajustes › Alertas.
 */
@Composable
fun ProfileScreen(
    onBack: (() -> Unit)?,
    wizard: Boolean = false,
    onDone: () -> Unit = {},
    onTherapy: () -> Unit = {},
    vm: ProfileViewModel = hiltViewModel()
) {
    val ui by vm.ui.collectAsState()
    LaunchedEffect(Unit) { if (!wizard) vm.markOpened() }
    if (!ui.loaded) return
    ProfileContent(
        state = ui,
        wizard = wizard,
        onBack = onBack,
        onSave = { p -> vm.save(p, wizard, if (wizard) onDone else ({})) },
        onSkip = { vm.skip(onDone) },
        onTherapy = onTherapy
    )
}

@Composable
internal fun ProfileContent(
    state: ProfileUiState,
    wizard: Boolean,
    onBack: (() -> Unit)?,
    onSave: (PatientProfile) -> Unit,
    onSkip: () -> Unit,
    onTherapy: () -> Unit,
    currentYear: Int = Year.now().value
) {
    var draft by remember(state.profile) { mutableStateOf(state.profile) }
    val unit = state.unit
    val mmol = unit == GlucoseUnit.MMOL_L
    var lowText by remember(state.profile, unit) { mutableStateOf(glucoseText(state.profile.targetLowMgDl, mmol)) }
    var highText by remember(state.profile, unit) { mutableStateOf(glucoseText(state.profile.targetHighMgDl, mmol)) }
    var yearText by remember(state.profile) { mutableStateOf(state.profile.diagnosisYear?.toString() ?: "") }

    val low = parseGlucose(lowText, mmol)
    val high = parseGlucose(highText, mmol)
    val rangeOk = low != null && high != null && PatientProfile.isValidTargetRange(low, high)
    val year = yearText.trim().toIntOrNull()
    val yearOk = yearText.isBlank() || (year != null && PatientProfile.isValidDiagnosisYear(year, currentYear))
    val canSave = rangeOk && yearOk
    fun build() = draft.copy(
        targetLowMgDl = low ?: draft.targetLowMgDl,
        targetHighMgDl = high ?: draft.targetHighMgDl,
        diagnosisYear = if (yearText.isBlank()) null else year
    )

    Page(title = stringResource(if (wizard) R.string.profile_wizard_title else R.string.profile_title), onBack = onBack) {
        Text(stringResource(if (wizard) R.string.profile_wizard_intro else R.string.profile_intro),
            style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)

        GluSection(stringResource(R.string.profile_section_about)) {
            OutlinedTextField(draft.displayName, { draft = draft.copy(displayName = it) }, singleLine = true,
                label = { Text(stringResource(R.string.profile_name)) }, modifier = Modifier.fillMaxWidth())
            Text(stringResource(R.string.profile_diabetes_type), style = MaterialTheme.typography.titleSmall)
            ChoiceChips(
                options = listOf<DiabetesType?>(null) + DiabetesType.entries,
                selected = draft.diabetesType,
                onSelect = { draft = draft.copy(diabetesType = it) },
                label = { stringResource(diabetesTypeLabel(it)) }
            )
            OutlinedTextField(yearText, { yearText = it.filter(Char::isDigit).take(4) }, singleLine = true,
                isError = !yearOk,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                label = { Text(stringResource(R.string.profile_diagnosis_year)) },
                supportingText = {
                    val ago = PatientProfile.diagnosisYearsAgo(year, currentYear)
                    Text(when {
                        !yearOk -> stringResource(R.string.profile_diagnosis_year_invalid, currentYear)
                        ago != null -> androidx.compose.ui.res.pluralStringResource(R.plurals.profile_diagnosis_ago, ago, ago)
                        else -> stringResource(R.string.profile_optional)
                    })
                },
                modifier = Modifier.fillMaxWidth())
        }

        GluSection(stringResource(R.string.profile_section_target), description = stringResource(R.string.profile_target_desc)) {
            Row(horizontalArrangement = Arrangement.spacedBy(Spacing.sm), modifier = Modifier.fillMaxWidth()) {
                OutlinedTextField(lowText, { lowText = it }, singleLine = true, isError = !rangeOk,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    label = { Text(stringResource(R.string.profile_target_low, unit.label)) },
                    supportingText = { low?.let { Text(otherUnit(it, mmol)) } },
                    modifier = Modifier.weight(1f))
                OutlinedTextField(highText, { highText = it }, singleLine = true, isError = !rangeOk,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    label = { Text(stringResource(R.string.profile_target_high, unit.label)) },
                    supportingText = { high?.let { Text(otherUnit(it, mmol)) } },
                    modifier = Modifier.weight(1f))
            }
            if (!rangeOk) GluCallout(stringResource(R.string.profile_target_invalid,
                glucoseText(PatientProfile.MIN_TARGET_LOW, mmol), glucoseText(PatientProfile.MAX_TARGET_HIGH, mmol), unit.label),
                tone = Tone.Danger)
            GluCallout(stringResource(R.string.profile_target_alerts_note), tone = Tone.Info)
        }

        GluSection(stringResource(R.string.profile_section_times), description = stringResource(R.string.profile_times_desc)) {
            GluCard {
                Column(verticalArrangement = Arrangement.spacedBy(Spacing.xs)) {
                    TimeField(stringResource(R.string.profile_time_wake), draft.wakeTimeMin) { draft = draft.copy(wakeTimeMin = it) }
                    TimeField(stringResource(R.string.profile_time_breakfast), draft.breakfastTimeMin) { draft = draft.copy(breakfastTimeMin = it) }
                    TimeField(stringResource(R.string.profile_time_lunch), draft.lunchTimeMin) { draft = draft.copy(lunchTimeMin = it) }
                    TimeField(stringResource(R.string.profile_time_dinner), draft.dinnerTimeMin) { draft = draft.copy(dinnerTimeMin = it) }
                    TimeField(stringResource(R.string.profile_time_bed), draft.bedTimeMin) { draft = draft.copy(bedTimeMin = it) }
                }
            }
            Text(stringResource(R.string.profile_post_meal), style = MaterialTheme.typography.titleSmall)
            ChoiceChips(listOf(1, 2), draft.postMealHours, { draft = draft.copy(postMealHours = it) },
                label = { stringResource(R.string.profile_post_meal_hours, it) })
        }

        if (!wizard) {
            GluCard {
                NavRow(stringResource(R.string.therapy_profile_title), onTherapy, icon = Icons.Default.Medication,
                    subtitle = stringResource(R.string.profile_therapy_link_subtitle))
            }
        }

        Button(onClick = { onSave(build()) }, enabled = canSave, modifier = Modifier.fillMaxWidth()) {
            Text(stringResource(if (wizard) R.string.profile_continue else R.string.profile_save))
        }
        if (wizard) {
            TextButton(onClick = onSkip, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.profile_skip)) }
        }
        if (state.saved && !wizard) {
            GluCallout(stringResource(if (state.cloudFailed) R.string.profile_saved_local_only else R.string.profile_saved),
                tone = if (state.cloudFailed) Tone.Warning else Tone.Success)
        }
    }
}

@Composable
private fun TimeField(label: String, minutes: Int, onChange: (Int) -> Unit) {
    var text by remember(minutes) { mutableStateOf(PatientProfile.formatMinutes(minutes)) }
    val valid = parseTime(text) != null
    Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Spacing.sm)) {
        Text(label, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
        OutlinedTextField(text, { t -> text = t; parseTime(t)?.let(onChange) }, singleLine = true, isError = !valid,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
            placeholder = { Text("hh:mm") }, modifier = Modifier.width(110.dp))
    }
}

internal fun parseTime(t: String): Int? {
    val m = Regex("^(\\d{1,2}):?(\\d{2})$").find(t.trim()) ?: return null
    val h = m.groupValues[1].toInt(); val mi = m.groupValues[2].toInt()
    return if (h in 0..23 && mi in 0..59) h * 60 + mi else null
}

internal fun glucoseText(mgDl: Float, mmol: Boolean): String =
    if (mmol) String.format(Locale.US, "%.1f", PatientProfile.mgDlToMmol(mgDl)) else mgDl.roundToInt().toString()

internal fun parseGlucose(t: String, mmol: Boolean): Float? {
    val v = t.trim().replace(',', '.').toDoubleOrNull() ?: return null
    return if (mmol) PatientProfile.mmolToMgDl(v) else v.roundToInt().toFloat()
}

/** O valor na outra unidade, como dica embaixo do campo. */
private fun otherUnit(mgDl: Float, mmol: Boolean): String =
    if (mmol) "${mgDl.roundToInt()} mg/dL" else String.format(Locale.getDefault(), "%.1f mmol/L", PatientProfile.mgDlToMmol(mgDl))

internal fun diabetesTypeLabel(t: DiabetesType?): Int = when (t) {
    null -> R.string.profile_type_none
    DiabetesType.DM1 -> R.string.profile_type_dm1
    DiabetesType.DM2 -> R.string.profile_type_dm2
    DiabetesType.LADA -> R.string.profile_type_lada
    DiabetesType.GESTATIONAL -> R.string.profile_type_gestational
    DiabetesType.MODY -> R.string.profile_type_mody
    DiabetesType.OTHER -> R.string.profile_type_other
    DiabetesType.PREFER_NOT_TO_SAY -> R.string.profile_type_prefer_not
}
