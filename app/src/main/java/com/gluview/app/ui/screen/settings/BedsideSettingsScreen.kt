package com.gluview.app.ui.screen.settings

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.PowerManager
import android.provider.Settings
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Bedtime
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.viewModelScope
import com.gluview.app.R
import com.gluview.app.bedside.BedsideActivity
import com.gluview.app.bedside.BedsideConfig
import com.gluview.app.data.datastore.AppPreferences
import com.gluview.app.data.followsource.FollowSettings
import com.gluview.app.data.followsource.FollowUrl
import com.gluview.app.domain.profile.PatientProfile
import com.gluview.app.mirror.MirrorManager
import com.gluview.app.ui.components.kit.GluCallout
import com.gluview.app.ui.components.kit.GluCard
import com.gluview.app.ui.components.kit.GluSection
import com.gluview.app.ui.components.kit.Page
import com.gluview.app.ui.components.kit.RadioRow
import com.gluview.app.ui.components.kit.RowGroup
import com.gluview.app.ui.components.kit.SliderRow
import com.gluview.app.ui.theme.Spacing
import com.gluview.app.ui.components.kit.SwitchRow
import com.gluview.app.ui.components.kit.Tone
import com.gluview.app.ui.screen.profile.parseTime
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject
import kotlin.math.roundToInt

/** Paciente do espelho que pode ser a fonte da cabeceira. */
internal data class BedsideMirrorOption(val pairIdHex: String, val name: String)

/** Permissões e isenções que o modo depende (relidas ao voltar das telas do Android). */
internal data class BedsideSystemState(val canDrawOverlays: Boolean = true, val batteryExempt: Boolean = true)

@HiltViewModel
class BedsideSettingsViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
    private val preferences: AppPreferences,
    private val followStore: com.gluview.app.data.followsource.FollowSourceStore,
    private val followClient: com.gluview.app.data.followsource.FollowSourceClient,
    mirrorManager: MirrorManager
) : ViewModel() {
    private val test = MutableStateFlow(DirectSourceUi())
    internal val direct: StateFlow<DirectSourceUi> = combine(followStore.settings, test, preferences.glucoseUnit) { s, t, u ->
        t.copy(saved = s, unit = com.gluview.app.util.GlucoseUnit.fromString(u))
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), DirectSourceUi())

    private fun settingsOf(f: DirectSourceForm): FollowSettings? {
        val url = (FollowUrl.check(f.url, f.kind) as? FollowUrl.Check.Ok)?.url ?: return null
        // A senha guardada só vale para o mesmo endereço: nunca vai para um servidor novo sem a pessoa digitar.
        val kept = followStore.settings.value?.takeIf { it.url == url && it.kind == f.kind && it.auth == f.auth }?.credential.orEmpty()
        return FollowSettings(f.kind, url, f.auth, f.credential.trim().ifEmpty { kept }, f.name.trim())
    }

    internal fun testDirect(form: DirectSourceForm) {
        val s = settingsOf(form) ?: return
        if (test.value.testing) return
        test.value = DirectSourceUi(testing = true)
        viewModelScope.launch {
            val r = followClient.fetch(s, 5)
            test.value = DirectSourceUi(result = r, nowMs = System.currentTimeMillis())
        }
    }

    internal fun saveDirect(form: DirectSourceForm) {
        followStore.save(settingsOf(form) ?: return)
        change { it.copy(source = BedsideConfig.SOURCE_DIRECT) }
    }

    fun removeDirect() {
        followStore.clear()
        test.value = DirectSourceUi()
        change { if (it.source == BedsideConfig.SOURCE_DIRECT) it.copy(source = BedsideConfig.SOURCE_AUTO) else it }
    }

    val config: StateFlow<BedsideConfig> = preferences.bedsideConfig
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), BedsideConfig())
    val profile: StateFlow<PatientProfile> = preferences.patientProfile
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), PatientProfile())
    internal val mirrorOptions: StateFlow<List<BedsideMirrorOption>> = mirrorManager.followedViews
        .map { list -> list.filter { !it.revoked }.map { BedsideMirrorOption(it.pairIdHex, it.name) } }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())
    private val _system = MutableStateFlow(readSystem())
    internal val system: StateFlow<BedsideSystemState> = _system

    fun refresh() { _system.value = readSystem() }

    private fun readSystem() = BedsideSystemState(
        canDrawOverlays = Settings.canDrawOverlays(context),
        batteryExempt = context.getSystemService(PowerManager::class.java)?.isIgnoringBatteryOptimizations(context.packageName) != false
    )

    fun change(transform: (BedsideConfig) -> BedsideConfig) {
        viewModelScope.launch { preferences.saveBedsideConfig(transform(preferences.bedsideConfig.first())) }
    }
}

/**
 * Plano 27, D2–D5 — Ajustes › Modo cabeceira: abrir, noite, alarme do modo, abrir sozinho no
 * carregador (vem desligado), de onde vem a leitura e o que fazer num celular velho.
 */
@Composable
fun BedsideSettingsScreen(onBack: () -> Unit, vm: BedsideSettingsViewModel = hiltViewModel()) {
    val config by vm.config.collectAsState()
    val profile by vm.profile.collectAsState()
    val mirror by vm.mirrorOptions.collectAsState()
    val system by vm.system.collectAsState()
    val direct by vm.direct.collectAsState()
    val context = LocalContext.current
    LifecycleResumeEffect(Unit) { vm.refresh(); onPauseOrDispose {} }
    BedsideSettingsContent(
        config = config, profile = profile, mirror = mirror, system = system, onChange = vm::change,
        onOpen = { runCatching { context.startActivity(BedsideActivity.intent(context)) } },
        onGrantOverlay = { openSystem(context, Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:${context.packageName}"))) },
        onBatteryExempt = {
            @Suppress("BatteryLife")
            openSystem(context, Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:${context.packageName}")))
        },
        onBack = onBack,
        direct = direct, directActions = DirectSourceActions(vm::testDirect, vm::saveDirect, vm::removeDirect)
    )
}

private fun openSystem(context: Context, intent: Intent) {
    runCatching { context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
}

@Composable
internal fun BedsideSettingsContent(
    config: BedsideConfig,
    profile: PatientProfile,
    mirror: List<BedsideMirrorOption>,
    system: BedsideSystemState,
    onChange: ((BedsideConfig) -> BedsideConfig) -> Unit,
    onOpen: () -> Unit,
    onGrantOverlay: () -> Unit,
    onBatteryExempt: () -> Unit,
    onBack: () -> Unit,
    direct: DirectSourceUi = DirectSourceUi(),
    directActions: DirectSourceActions = DirectSourceActions(),
    directOpen: Boolean = false
) {
    Page(title = stringResource(R.string.bedside_title), onBack = onBack) {
        Text(stringResource(R.string.bedside_settings_intro), style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
        Button(onClick = onOpen, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
            Icon(Icons.Default.Bedtime, contentDescription = null)
            Text(stringResource(R.string.bedside_open), modifier = Modifier.padding(start = Spacing.xs))
        }

        GluSection(stringResource(R.string.bedside_section_night)) {
            GluCard {
                RowGroup(buildList<@Composable () -> Unit> {
                    add {
                        SwitchRow(stringResource(R.string.bedside_night_profile), config.nightFromProfile,
                            { v -> onChange { it.copy(nightFromProfile = v) } },
                            description = stringResource(R.string.bedside_night_profile_desc,
                                PatientProfile.formatMinutes(profile.bedTimeMin), PatientProfile.formatMinutes(profile.wakeTimeMin)))
                    }
                    if (!config.nightFromProfile) {
                        add {
                            TimeInput(stringResource(R.string.bedside_night_start), config.nightStartMin) { m -> onChange { it.copy(nightStartMin = m) } }
                        }
                        add {
                            TimeInput(stringResource(R.string.bedside_night_end), config.nightEndMin) { m -> onChange { it.copy(nightEndMin = m) } }
                        }
                    }
                    add {
                        SwitchRow(stringResource(R.string.bedside_red), config.redAtNight,
                            { v -> onChange { it.copy(redAtNight = v) } }, description = stringResource(R.string.bedside_red_desc))
                    }
                })
            }
            Text(stringResource(R.string.bedside_night_note), style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }

        GluSection(stringResource(R.string.bedside_section_alarm), description = stringResource(R.string.bedside_alarm_intro)) {
            GluCard {
                RowGroup(listOf(
                    { SliderRow(stringResource(R.string.bedside_volume), config.alarmVolume, BedsideConfig.MIN_VOLUME..1f, 0.1f,
                        { "${(it * 100).roundToInt()}%" }, { v -> onChange { it.copy(alarmVolume = v) } }) },
                    { SwitchRow(stringResource(R.string.bedside_alarm_glucose), config.alarmGlucose,
                        { v -> onChange { it.copy(alarmGlucose = v) } }, description = stringResource(R.string.bedside_alarm_glucose_desc)) },
                    { SwitchRow(stringResource(R.string.bedside_alarm_no_data_switch), config.alarmNoData,
                        { v -> onChange { it.copy(alarmNoData = v) } }) },
                    { SliderRow(stringResource(R.string.bedside_no_data_after), config.noDataMin.toFloat(),
                        BedsideConfig.MIN_NO_DATA.toFloat()..BedsideConfig.MAX_NO_DATA.toFloat(), 5f,
                        { "${it.roundToInt()} min" }, { v -> onChange { it.copy(noDataMin = v.roundToInt()) } },
                        enabled = config.alarmNoData) },
                    { SwitchRow(stringResource(R.string.bedside_alarm_no_link_switch), config.alarmNoLink,
                        { v -> onChange { it.copy(alarmNoLink = v) } }, description = stringResource(R.string.bedside_alarm_no_link_desc)) },
                    { SwitchRow(stringResource(R.string.bedside_alarm_power_switch), config.alarmPower,
                        { v -> onChange { it.copy(alarmPower = v) } }, description = stringResource(R.string.bedside_alarm_power_desc)) }
                ))
            }
        }

        GluSection(stringResource(R.string.bedside_section_auto)) {
            GluCard {
                RowGroup(listOf(
                    { SwitchRow(stringResource(R.string.bedside_auto_open), config.autoOpenOnCharge,
                        { v -> onChange { it.copy(autoOpenOnCharge = v) }; if (v && !system.canDrawOverlays) onGrantOverlay() },
                        description = stringResource(R.string.bedside_auto_open_desc)) },
                    { SwitchRow(stringResource(R.string.bedside_return), config.returnAfterRestart,
                        { v -> onChange { it.copy(returnAfterRestart = v) }; if (v && !system.canDrawOverlays) onGrantOverlay() },
                        description = stringResource(R.string.bedside_return_desc)) }
                ))
            }
            if ((config.autoOpenOnCharge || config.returnAfterRestart) && !system.canDrawOverlays) {
                GluCallout(stringResource(R.string.bedside_overlay_body), tone = Tone.Warning,
                    title = stringResource(R.string.bedside_overlay_title),
                    actionLabel = stringResource(R.string.bedside_overlay_action), onAction = onGrantOverlay)
            }
        }

        GluSection(stringResource(R.string.bedside_section_source),
            description = stringResource(if (mirror.isNotEmpty()) R.string.bedside_source_intro else R.string.follow_section_desc)) {
            if (mirror.isNotEmpty() || direct.saved != null) {
                GluCard {
                    RowGroup(buildList<@Composable () -> Unit> {
                        add {
                            RadioRow(stringResource(R.string.bedside_source_auto), config.source == BedsideConfig.SOURCE_AUTO,
                                { onChange { it.copy(source = BedsideConfig.SOURCE_AUTO) } },
                                description = stringResource(R.string.bedside_source_auto_desc))
                        }
                        mirror.forEach { m ->
                            add {
                                RadioRow(m.name.ifBlank { stringResource(R.string.mirror_title) }, config.source == m.pairIdHex,
                                    { onChange { it.copy(source = m.pairIdHex) } },
                                    description = stringResource(R.string.bedside_source_mirror_desc))
                            }
                        }
                        direct.saved?.let { d ->
                            add {
                                RadioRow(d.name.ifBlank { d.kind.label }, config.source == BedsideConfig.SOURCE_DIRECT,
                                    { onChange { it.copy(source = BedsideConfig.SOURCE_DIRECT) } },
                                    description = stringResource(R.string.follow_radio_desc, d.kind.label))
                            }
                        }
                    })
                }
            }
            DirectSourceCard(direct, directActions, directOpen)
        }

        GluSection(stringResource(R.string.bedside_section_old_phone)) {
            if (!system.batteryExempt) {
                GluCallout(stringResource(R.string.bedside_battery_body), tone = Tone.Warning,
                    title = stringResource(R.string.bedside_battery_title),
                    actionLabel = stringResource(R.string.bedside_battery_action), onAction = onBatteryExempt)
            } else {
                GluCallout(stringResource(R.string.bedside_battery_ok), tone = Tone.Success)
            }
            Text(stringResource(R.string.bedside_old_phone_tips), style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun TimeInput(label: String, minutes: Int, onChange: (Int) -> Unit) {
    var text by remember(minutes) { mutableStateOf(PatientProfile.formatMinutes(minutes)) }
    val valid = parseTime(text) != null
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Spacing.sm)) {
        Text(label, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
        OutlinedTextField(text, { t -> text = t; parseTime(t)?.let(onChange) }, singleLine = true, isError = !valid,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
            placeholder = { Text("hh:mm") }, modifier = Modifier.width(110.dp))
    }
}
