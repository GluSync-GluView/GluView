package com.gluview.app.ui.screen.integrations

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.viewModelScope
import com.gluview.app.R
import com.gluview.app.data.aaps.AapsIntegration
import com.gluview.app.data.broadcast.XdripBroadcaster
import com.gluview.app.nightscout.AapsStatus
import com.gluview.app.ui.components.glucose.GlucoseHeldCallout
import com.gluview.app.ui.components.kit.GluCallout
import com.gluview.app.ui.components.kit.GluCard
import com.gluview.app.ui.components.kit.GluSection
import com.gluview.app.ui.components.kit.SwitchRow
import com.gluview.app.ui.components.kit.Tone
import com.gluview.app.util.formatTime
import com.gluview.app.util.TimeFormat
import com.gluview.therapy.GlucoseBlock
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class AapsSettingViewModel @Inject constructor(
    private val integration: AapsIntegration,
    private val broadcaster: XdripBroadcaster
) : ViewModel() {
    val enabled: StateFlow<Boolean> = integration.enabled.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), false)
    val status: StateFlow<AapsStatus?> = integration.status.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)
    private val _installed = MutableStateFlow(false)
    val installed: StateFlow<Boolean> = _installed.asStateFlow()

    fun refresh() { _installed.value = integration.installedAaps().isNotEmpty() }
    fun setEnabled(on: Boolean) { viewModelScope.launch { integration.setEnabled(on) } }
    fun lastSentMs(): Long = broadcaster.lastSentAtMs
    val held: StateFlow<Set<GlucoseBlock>> = broadcaster.blocked
    val stillFeeding: StateFlow<Boolean> = integration.stillFeeding.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), false)
    fun stopFeeding() { viewModelScope.launch { integration.stopFeeding() } }
}

/** O AAPS está usando a leitura que o GluView mandou? (L1.2) */
enum class AapsFeed { UNKNOWN, OK, BEHIND }

internal fun aapsFeed(status: AapsStatus?, lastSentMs: Long): AapsFeed {
    val used = status?.glucoseAtMs ?: return AapsFeed.UNKNOWN
    if (lastSentMs <= 0L) return AapsFeed.UNKNOWN
    // O AAPS guarda a hora da leitura do jeito que recebeu; 1 min de folga para o ciclo dele.
    return if (used >= lastSentMs - 60_000L) AapsFeed.OK else AapsFeed.BEHIND
}

/**
 * Plano 25, L1.2 — um lugar só para ligar o GluView ao AndroidAPS deste celular e conferir que está
 * funcionando. O GluView nunca manda dose: só a glicemia e, pela nuvem, os registros do diário.
 */
@Composable
internal fun AapsSetting(vm: AapsSettingViewModel = hiltViewModel()) {
    val enabled by vm.enabled.collectAsState()
    val status by vm.status.collectAsState()
    val installed by vm.installed.collectAsState()
    val held by vm.held.collectAsState()
    val stillFeeding by vm.stillFeeding.collectAsState()
    LifecycleResumeEffect(Unit) { vm.refresh(); onPauseOrDispose {} }
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) { while (true) { delay(30_000); now = System.currentTimeMillis() } }
    AapsSettingContent(enabled, installed, status, aapsFeed(status, vm.lastSentMs()), now, vm::setEnabled, held = held,
        stillFeeding = stillFeeding, onStopFeeding = vm::stopFeeding)
}

/**
 * Ajustes › AndroidAPS: ligar a integração (a aba AAPS aparece na barra de baixo) e, com nuvem,
 * parear como cliente. Fora de Integrações para existir também no modo só local.
 */
@Composable
fun AapsSettingsScreen(onBack: () -> Unit) {
    com.gluview.app.ui.components.kit.Page(title = stringResource(R.string.aaps_section), onBack = onBack) {
        AapsSetting()
        AapsPairingSection()
    }
}

/** Sem ViewModel: o que a seção desenha (também usado pelo harness visual). */
@Composable
internal fun AapsSettingContent(
    enabled: Boolean,
    installed: Boolean,
    status: AapsStatus?,
    feed: AapsFeed,
    now: Long,
    onEnabled: (Boolean) -> Unit,
    /** Por que a última glicemia não foi para o AndroidAPS (vazio = foi). */
    held: Set<GlucoseBlock> = emptySet(),
    /** Integração desligada, mas a glicemia continua indo para o AndroidAPS. */
    stillFeeding: Boolean = false,
    onStopFeeding: () -> Unit = {},
    pairingAvailable: Boolean = com.gluview.app.data.aaps.clientcontrol.AapsClientControl.available
) {
    GluSection(stringResource(R.string.aaps_setting_connect), description = stringResource(R.string.aaps_desc)) {
        if (!installed) GluCallout(stringResource(R.string.aaps_not_installed), tone = Tone.Info)
        if (enabled) GlucoseHeldCallout(held)
        if (stillFeeding) GluCallout(stringResource(R.string.aaps_still_feeding), tone = Tone.Warning,
            actionLabel = stringResource(R.string.aaps_stop_feeding), onAction = onStopFeeding)
        GluCard {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                SwitchRow(stringResource(R.string.aaps_switch), enabled, onEnabled)
                Text(stringResource(R.string.aaps_setting_tab_hint), style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (enabled) {
                    if (status == null) {
                        Text(stringResource(R.string.aaps_status_none), style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                    } else {
                        val age = ((now - status.atMs) / 60_000L).toInt().coerceAtLeast(0)
                        Text(stringResource(R.string.aaps_status_age, age), style = MaterialTheme.typography.bodyMedium,
                            color = if (age > 15) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface)
                        when (feed) {
                            AapsFeed.OK -> Text(stringResource(R.string.aaps_feed_ok), style = MaterialTheme.typography.bodyMedium)
                            AapsFeed.BEHIND -> Text(stringResource(R.string.aaps_feed_behind,
                                formatTime(status.glucoseAtMs ?: 0L, TimeFormat.H24)),
                                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error)
                            AapsFeed.UNKNOWN -> Unit
                        }
                    }
                }
            }
        }
        if (enabled) {
            GluCard {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(stringResource(R.string.aaps_steps_title), style = MaterialTheme.typography.titleSmall)
                    Text(stringResource(R.string.aaps_step_source), style = MaterialTheme.typography.bodyMedium)
                    Text(stringResource(R.string.aaps_step_status), style = MaterialTheme.typography.bodyMedium)
                    Text(stringResource(R.string.aaps_step_treatments), style = MaterialTheme.typography.bodyMedium)
                    // Sem o cliente pareado neste build, o diário não chega ao AAPS (modo reforçado).
                    Text(stringResource(if (pairingAvailable) R.string.aaps_step_diary else R.string.aaps_step_diary_later),
                        style = MaterialTheme.typography.bodyMedium)
                }
            }
            GluCallout(stringResource(R.string.aaps_warn_once), tone = Tone.Warning)
        }
    }
}
