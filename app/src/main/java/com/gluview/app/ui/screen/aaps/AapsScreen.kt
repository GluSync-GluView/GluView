package com.gluview.app.ui.screen.aaps

import android.content.Context
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.viewModelScope
import com.gluview.app.R
import com.gluview.app.data.aaps.AapsIntegration
import com.gluview.app.data.aaps.clientcontrol.AapsClientControl
import com.gluview.app.data.aaps.clientcontrol.AapsClientService
import com.gluview.app.data.broadcast.XdripBroadcaster
import com.gluview.app.data.diary.CareEvent
import com.gluview.app.nightscout.AapsStatus
import com.gluview.app.nightscout.CareAges
import com.gluview.app.nightscout.NightscoutRepository
import com.gluview.app.ui.components.glucose.GlucoseHeldCallout
import com.gluview.app.ui.components.kit.GluCallout
import com.gluview.app.ui.components.kit.GluCard
import com.gluview.app.ui.components.kit.GluSection
import com.gluview.app.ui.components.kit.Page
import com.gluview.app.ui.components.kit.SkeletonBlock
import com.gluview.app.ui.components.kit.StatGrid
import com.gluview.app.ui.components.kit.StatTile
import com.gluview.app.ui.components.kit.Tone
import com.gluview.app.ui.screen.integrations.AapsFeed
import com.gluview.app.ui.screen.integrations.aapsFeed
import com.gluview.app.ui.screen.integrations.roleLabel
import com.gluview.app.ui.screen.nightscout.AgeCard
import com.gluview.app.ui.screen.nightscout.BATTERY_URGENT
import com.gluview.app.ui.screen.nightscout.BATTERY_WARN
import com.gluview.app.ui.screen.nightscout.CANNULA_URGENT
import com.gluview.app.ui.screen.nightscout.CANNULA_WARN
import com.gluview.app.ui.screen.nightscout.INSULIN_URGENT
import com.gluview.app.ui.screen.nightscout.INSULIN_WARN
import com.gluview.app.ui.theme.Spacing
import com.gluview.app.util.TimeFormat
import com.gluview.app.util.formatTime
import com.gluview.therapy.GlucoseBlock
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.util.Locale
import javax.inject.Inject

/** O que a aba AAPS desenha. [aapsPackage] null = o AndroidAPS não está neste celular. */
data class AapsUiState(
    val loading: Boolean = true,
    val status: AapsStatus? = null,
    val feed: AapsFeed = AapsFeed.UNKNOWN,
    val ages: CareAges? = null,
    val aapsPackage: String? = null,
    /** O GluView grava refeição e insulina no AAPS neste build (cliente pareado, plano 25 L1.10)? */
    val pairingAvailable: Boolean = false,
    /** Papel do pareamento ("MealAssistant"…); null = não pareado. */
    val pairedRole: String? = null,
    val paired: Boolean = false,
    /** Por que a última glicemia não foi para o AndroidAPS (vazio = foi). */
    val held: Set<GlucoseBlock> = emptySet()
)

/**
 * Aba "AAPS": tudo o que antes era planejado para a "bomba" do GluView, agora pelo AndroidAPS
 * oficial — estado da bomba e da alça, trocas da bomba, atalho para o AAPS e o passo a passo.
 * Sem pedido de aprovação: aparece para quem liga a integração em Ajustes. O GluView continua
 * sem comandar bomba; doses e basal são sempre do AAPS.
 */
@HiltViewModel
class AapsViewModel @Inject constructor(
    private val repo: NightscoutRepository,
    private val integration: AapsIntegration,
    private val broadcaster: XdripBroadcaster,
    private val client: AapsClientService
) : ViewModel() {
    private val _ui = MutableStateFlow(AapsUiState())
    val ui: StateFlow<AapsUiState> = _ui.asStateFlow()

    init {
        // Cada estado novo que o AAPS manda ao celular redesenha a aba.
        viewModelScope.launch { integration.status.collect { refresh() } }
        viewModelScope.launch { broadcaster.blocked.collect { held -> _ui.update { it.copy(held = held) } } }
    }

    fun refresh() {
        viewModelScope.launch {
            val status = repo.aapsStatus()
            val pairing = client.pairing()
            _ui.update {
                it.copy(
                    loading = false,
                    status = status,
                    feed = aapsFeed(status, broadcaster.lastSentAtMs),
                    ages = repo.ages(),
                    aapsPackage = integration.installedAaps().firstOrNull()?.first,
                    pairingAvailable = AapsClientControl.available,
                    pairedRole = pairing?.role,
                    paired = pairing != null
                )
            }
        }
    }

    fun record(e: CareEvent, note: String) {
        viewModelScope.launch {
            repo.recordChange(e, note)
            _ui.update { it.copy(ages = repo.ages()) }
        }
    }
}

@Composable
fun AapsScreen(
    onSettings: () -> Unit,
    onDiary: (String?) -> Unit,
    vm: AapsViewModel = hiltViewModel()
) {
    val ui by vm.ui.collectAsState()
    val context = LocalContext.current
    val note = stringResource(R.string.ns_change_note)
    LifecycleResumeEffect(Unit) { vm.refresh(); onPauseOrDispose {} }
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    // A idade do estado anda sozinha; o estado em si chega pelo broadcast do AAPS ou pela nuvem.
    LaunchedEffect(Unit) {
        while (true) { delay(30_000); now = System.currentTimeMillis(); vm.refresh() }
    }
    AapsContent(
        ui = ui,
        now = now,
        onOpenAaps = ui.aapsPackage?.let { pkg -> { openApp(context, pkg) } },
        onDiary = { onDiary(null) },
        onSettings = onSettings,
        onRecord = { e -> vm.record(e, note) }
    )
}

private fun openApp(context: Context, pkg: String) {
    val intent = context.packageManager.getLaunchIntentForPackage(pkg) ?: return
    runCatching { context.startActivity(intent) }
}

/** Sem ViewModel: o que a aba desenha (também usado pelo harness visual). */
@Composable
internal fun AapsContent(
    ui: AapsUiState,
    now: Long,
    onOpenAaps: (() -> Unit)?,
    onDiary: () -> Unit,
    onSettings: () -> Unit,
    onRecord: (CareEvent) -> Unit
) {
    // Aba principal: sem seta de voltar.
    Page(title = stringResource(R.string.aaps_tab_title)) {
        GluSection(stringResource(R.string.aaps_tab_now), description = stringResource(R.string.aaps_tab_now_desc)) {
            val s = ui.status
            GlucoseHeldCallout(ui.held)
            when {
                ui.loading -> SkeletonBlock(Modifier.fillMaxWidth(), height = 120.dp)
                s == null -> GluCallout(stringResource(R.string.aaps_tab_none), tone = Tone.Info)
                else -> AapsStatusCard(s, ui.feed, now)
            }
        }

        GluSection(stringResource(R.string.aaps_tab_doses), description = stringResource(R.string.aaps_tab_doses_desc)) {
            if (onOpenAaps != null) {
                Button(onClick = onOpenAaps, modifier = Modifier.fillMaxWidth()) {
                    Icon(Icons.AutoMirrored.Filled.OpenInNew, contentDescription = null)
                    Text(stringResource(R.string.aaps_tab_open), modifier = Modifier.padding(start = Spacing.xs))
                }
            } else {
                GluCallout(stringResource(R.string.aaps_not_installed), tone = Tone.Info)
            }
            OutlinedButton(onClick = onDiary, modifier = Modifier.fillMaxWidth()) {
                Text(stringResource(R.string.aaps_tab_log))
            }
            Text(
                when {
                    !ui.pairingAvailable -> stringResource(R.string.aaps_step_diary_later)
                    ui.paired -> stringResource(R.string.aaps_tab_log_paired, stringResource(roleLabel(ui.pairedRole)))
                    else -> stringResource(R.string.aaps_tab_log_unpaired)
                },
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }

        GluSection(stringResource(R.string.aaps_tab_care), description = stringResource(R.string.ns_ages_desc)) {
            ui.ages?.let { a ->
                AgeCard(stringResource(R.string.ns_age_cannula), a.cannulaSince, now, CANNULA_WARN, CANNULA_URGENT) { onRecord(CareEvent.SITE_CHANGE) }
                AgeCard(stringResource(R.string.ns_age_insulin), a.insulinSince, now, INSULIN_WARN, INSULIN_URGENT) { onRecord(CareEvent.INSULIN_CHANGE) }
                AgeCard(stringResource(R.string.ns_age_battery), a.batterySince, now, BATTERY_WARN, BATTERY_URGENT) { onRecord(CareEvent.PUMP_BATTERY) }
            } ?: SkeletonBlock(Modifier.fillMaxWidth(), height = 72.dp)
        }

        // Sem estado ainda, o passo a passo já vem aberto: é o que falta fazer.
        GuideCard(stringResource(R.string.aaps_guide_setup), openByDefault = !ui.loading && ui.status == null) {
            GuideStep(stringResource(R.string.aaps_guide_phone), heading = true)
            GuideStep(stringResource(R.string.aaps_guide_install))
            GuideStep(stringResource(R.string.aaps_guide_switch))
            GuideStep(stringResource(R.string.aaps_steps_title), heading = true)
            GuideStep(stringResource(R.string.aaps_step_source))
            GuideStep(stringResource(R.string.aaps_step_status))
            GuideStep(stringResource(R.string.aaps_step_treatments))
            GuideStep(stringResource(R.string.aaps_guide_pair_title), heading = true)
            if (ui.pairingAvailable) {
                GuideStep(stringResource(R.string.aaps_guide_pair_1))
                GuideStep(stringResource(R.string.aaps_guide_pair_2))
                GuideStep(stringResource(R.string.aaps_guide_pair_3))
                GuideStep(stringResource(R.string.aaps_guide_pair_4))
            } else {
                GuideStep(stringResource(R.string.aaps_step_diary_later))
            }
            GuideStep(stringResource(R.string.aaps_guide_check), heading = true)
            GuideStep(stringResource(R.string.aaps_guide_check_body))
            OutlinedButton(onClick = onSettings, modifier = Modifier.fillMaxWidth()) {
                Text(stringResource(R.string.aaps_tab_settings))
            }
        }

        GuideCard(stringResource(R.string.aaps_guide_use), openByDefault = false) {
            GuideStep(stringResource(R.string.aaps_use_home))
            GuideStep(stringResource(R.string.aaps_use_tab))
            GuideStep(stringResource(R.string.aaps_use_dose))
            GuideStep(stringResource(R.string.aaps_use_calc))
            GuideStep(stringResource(R.string.aaps_use_diary))
            GuideStep(stringResource(R.string.aaps_use_from_aaps))
            GuideStep(stringResource(R.string.aaps_use_old))
            GuideStep(stringResource(R.string.aaps_warn_once))
        }

        GluCallout(stringResource(R.string.aaps_tab_safety), tone = Tone.Warning, title = stringResource(R.string.aaps_tab_safety_title))
    }
}

/**
 * Estado da bomba e da alça (plano 21 F5.2, que morava no Painel Nightscout): idade do estado, o
 * que a alça fez, os números em blocos e o motivo da última decisão do AAPS. Só para ver.
 */
@Composable
internal fun AapsStatusCard(s: AapsStatus, feed: AapsFeed, now: Long) {
    GluCard {
        val ageMin = ((now - s.atMs) / 60_000L).toInt().coerceAtLeast(0)
        Text(stringResource(R.string.ns_status_age, ageMin, s.device ?: "AndroidAPS"), style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (ageMin > 15) Text(stringResource(R.string.ns_status_old), color = MaterialTheme.colorScheme.error,
            style = MaterialTheme.typography.bodyMedium)
        s.loopAtMs?.let {
            Text(stringResource(if (s.enacted) R.string.ns_loop_enacted else R.string.ns_loop_suggested,
                ((now - it) / 60_000L).toInt().coerceAtLeast(0)), style = MaterialTheme.typography.titleMedium)
        }
        if (s.suspended) Text(stringResource(R.string.ns_suspended), color = MaterialTheme.colorScheme.error,
            style = MaterialTheme.typography.titleMedium)
        when (feed) {
            AapsFeed.OK -> Text(stringResource(R.string.aaps_feed_ok), style = MaterialTheme.typography.bodyMedium)
            AapsFeed.BEHIND -> Text(stringResource(R.string.aaps_feed_behind, formatTime(s.glucoseAtMs ?: 0L, TimeFormat.H24)),
                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error)
            AapsFeed.UNKNOWN -> Unit
        }
    }
    val basal = s.tempBasalRate ?: s.baseBasal
    val basalSub = when {
        s.tempBasalRate != null && s.tempBasalMin != null -> stringResource(R.string.aaps_tile_basal_temp, s.tempBasalMin)
        s.tempBasalRate != null -> stringResource(R.string.aaps_tile_basal_temp_open)
        basal != null -> stringResource(R.string.aaps_tile_basal_profile)
        else -> null
    }
    val tiles = buildList<@Composable (Modifier) -> Unit> {
        add { m -> StatTile(stringResource(R.string.aaps_tile_iob), s.iob?.let { fmt(it, 2) }, m, unit = "U") }
        add { m -> StatTile(stringResource(R.string.aaps_tile_cob), s.cob?.let { fmt(it, 0) }, m, unit = "g") }
        add { m -> StatTile(stringResource(R.string.aaps_tile_basal), basal?.let { fmt(it, 2) }, m, unit = "U/h", sublabel = basalSub) }
        add { m -> StatTile(stringResource(R.string.aaps_tile_reservoir), s.reservoirU?.let { fmt(it, 0) }, m, unit = "U") }
        add { m -> StatTile(stringResource(R.string.aaps_tile_pump_battery), s.pumpBatteryPct?.toString(), m, unit = "%") }
        add { m -> StatTile(stringResource(R.string.aaps_tile_phone_battery), s.uploaderBatteryPct?.toString(), m, unit = "%") }
    }
    StatGrid(tiles)
    val extra = listOfNotNull(
        s.eventualBg?.let { stringResource(R.string.ns_eventual, fmt(it, 0)) },
        s.profileName?.let { stringResource(R.string.aaps_tab_profile, it) },
        s.pumpStatus?.let { stringResource(R.string.aaps_tab_pump_status, it) }
    )
    if (extra.isNotEmpty() || s.reason != null) {
        GluCard {
            extra.forEach { Text(it, style = MaterialTheme.typography.bodyMedium) }
            s.reason?.let { Text(it, style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace) }
        }
    }
}

/** Bloco do passo a passo que abre e fecha com um toque no título. */
@Composable
private fun GuideCard(title: String, openByDefault: Boolean, content: @Composable () -> Unit) {
    // null = a pessoa ainda não mexeu: segue o padrão (que muda quando o estado do AAPS chega).
    var choice by rememberSaveable { mutableStateOf<Boolean?>(null) }
    val open = choice ?: openByDefault
    val stateText = stringResource(if (open) R.string.aaps_guide_open else R.string.aaps_guide_closed)
    // Só o título é o botão: com o card inteiro clicável, o TalkBack leria o passo a passo como um botão só.
    GluCard {
        Row(
            Modifier.fillMaxWidth().heightIn(min = 48.dp)
                .clickable(role = Role.Button) { choice = !open }
                .semantics { stateDescription = stateText },
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(title, style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f).semantics { heading() })
            Icon(if (open) Icons.Filled.ExpandLess else Icons.Filled.ExpandMore, contentDescription = null)
        }
        if (open) {
            Column(verticalArrangement = Arrangement.spacedBy(Spacing.xs)) { content() }
        }
    }
}

@Composable
private fun GuideStep(text: String, heading: Boolean = false) {
    if (heading) {
        Text(text, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary,
            modifier = Modifier.padding(top = Spacing.xs).semantics { heading() })
    } else {
        Text(text, style = MaterialTheme.typography.bodyMedium)
    }
}

private fun fmt(v: Double, d: Int) = String.format(Locale.getDefault(), "%.${d}f", v)
