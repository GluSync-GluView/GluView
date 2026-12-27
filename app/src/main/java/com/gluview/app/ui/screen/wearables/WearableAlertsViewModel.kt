package com.gluview.app.ui.screen.wearables

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.gluview.app.data.datastore.AppPreferences
import com.gluview.app.util.TimeFormat
import com.gluview.app.util.epochMsToTimeOfDay
import com.gluview.app.util.formatDate
import com.gluview.app.util.formatDateTime
import com.gluview.app.wearables.hub.AlertDeliveryLog
import com.gluview.app.wearables.hub.AlertTestResult
import com.gluview.app.wearables.hub.DeliveryStatus
import com.gluview.app.wearables.hub.WearableFamily
import com.gluview.app.wearables.hub.WearablePairing
import com.gluview.app.wearables.hub.WearablesHub
import com.gluview.wearables.core.AlertPhase
import com.gluview.wearables.core.AlertRule
import com.gluview.wearables.core.WearableAlertKind
import com.gluview.wearables.core.WearableAlertSettings
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

/** O que a pessoa pediu na tela deu nisto. */
sealed interface WearableResult {
    data class Test(val result: AlertTestResult) : WearableResult
    data class Find(val ok: Boolean) : WearableResult
}

/**
 * Estado de um tipo de aparelho na tela. [configured] = dá para mandar alerta; [pairing] = o que se sabe dele agora;
 * [noGlucose] = relógio que não recebe a glicemia porque este celular está no modo seguidor.
 */
data class WearableFamilyUi(
    val family: WearableFamily,
    val settings: WearableAlertSettings,
    val configured: Boolean,
    val busy: Boolean = false,
    val result: WearableResult? = null,
    val delivery: DeliveryNote? = null,
    val pairing: WearablePairing = if (configured) WearablePairing.PAIRED else WearablePairing.NOT_PAIRED,
    val noGlucose: Boolean = false
)

/** O que a tela diz de um alerta que não chegou: qual, de que horas e se ainda há tentativa ([AlertPhase]). */
data class DeliveryNote(val kind: WearableAlertKind, val time: String, val phase: AlertPhase, val pending: Boolean) {
    companion object {
        fun of(s: DeliveryStatus, nowMs: Long, format: TimeFormat): DeliveryNote? {
            val pending = s.pending(nowMs)
            val d = pending ?: s.lastFailure(nowMs) ?: return null
            val today = formatDate(d.alertAtMs) == formatDate(nowMs)
            return DeliveryNote(d.kind, if (today) epochMsToTimeOfDay(d.alertAtMs, format) else formatDateTime(d.alertAtMs, format),
                d.phase, pending != null)
        }
    }
}

/** Avisos que o relógio Wear OS dá sozinho. [cloud] = há conta na nuvem (baixa e alta dependem dela). */
data class WatchOwnAlarmsUi(val noSignal: Boolean = false, val lowHigh: Boolean = false, val cloud: Boolean = true)

data class WearableAlertsUi(val families: List<WearableFamilyUi>, val snoozeMinutes: Int, val own: WatchOwnAlarmsUi = WatchOwnAlarmsUi())

/** Plano 21, F7.1 — tela "Alertas no pulso e no relógio". */
@HiltViewModel
class WearableAlertsViewModel @Inject constructor(
    private val hub: WearablesHub,
    deliveries: AlertDeliveryLog,
    private val prefs: AppPreferences
) : ViewModel() {
    private val pairing = MutableStateFlow<Map<WearableFamily, Pair<Boolean, WearablePairing>>>(emptyMap())
    private val busy = MutableStateFlow<Set<WearableFamily>>(emptySet())
    private val results = MutableStateFlow<Map<WearableFamily, WearableResult>>(emptyMap())

    private val settings = combine(WearableFamily.entries.map { f -> hub.settings(f) }) { arr ->
        WearableFamily.entries.zip(arr.toList()).toMap()
    }

    private val own = combine(prefs.wearOwnNoSignal, prefs.wearOwnLowHigh, prefs.localOnlyMode, prefs.accessToken) { n, l, local, token ->
        WatchOwnAlarmsUi(n, l, cloud = !local && token.isNotBlank())
    }

    private val base = combine(settings, pairing, busy, results, prefs.wearableSnoozeMinutes) { s, p, b, r, snooze ->
        WearableAlertsUi(WearableFamily.entries.map { f ->
            WearableFamilyUi(f, s[f] ?: WearableAlertSettings.defaults(f.supportsCall), p[f]?.first ?: false, f in b, r[f],
                pairing = p[f]?.second ?: WearablePairing.CHECKING)
        }, snooze)
    }

    /** De tempos em tempos: um alerta que esperava o relógio passa a ser falha sem nenhum evento novo. */
    private val tick = flow { while (true) { emit(Unit); delay(30_000) } }

    private val notes = combine(deliveries.status, prefs.timeFormat, tick) { s, format, _ ->
        s.mapValues { (_, d) -> DeliveryNote.of(d, System.currentTimeMillis(), TimeFormat.fromString(format)) }
    }

    val ui: StateFlow<WearableAlertsUi> = combine(base, own, notes, prefs.isFollowerOnly) { b, o, n, follower ->
        b.copy(families = b.families.map { it.copy(delivery = n[it.family], noGlucose = follower && it.family.fetches) }, own = o)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000),
        WearableAlertsUi(WearableFamily.entries.map {
            WearableFamilyUi(it, WearableAlertSettings.defaults(it.supportsCall), false, pairing = WearablePairing.CHECKING)
        }, 30))

    // Um relógio consultou agora: a tela aberta passa a "Pareado" sem a pessoa sair e voltar.
    init { viewModelScope.launch { hub.watchQueries.drop(1).collect { refresh(WearableFamily.entries.filter { it.fetches }) } } }

    fun refreshConfigured() { viewModelScope.launch { refresh(WearableFamily.entries) } }

    private suspend fun refresh(families: List<WearableFamily>) = families.forEach { f ->
        val now = runCatching { hub.configured(f) to hub.pairing(f) }.getOrDefault(false to WearablePairing.NOT_PAIRED)
        pairing.update { it + (f to now) }
    }

    fun setOwnNoSignal(on: Boolean) { viewModelScope.launch { prefs.saveWearOwnNoSignal(on); hub.syncWatchOwnAlarms() } }

    fun setOwnLowHigh(on: Boolean) { viewModelScope.launch { prefs.saveWearOwnLowHigh(on); hub.syncWatchOwnAlarms() } }

    fun setEnabled(f: WearableFamily, on: Boolean) = update(f) { it.copy(enabled = on) }

    fun setRule(f: WearableFamily, kind: WearableAlertKind, rule: AlertRule) = update(f) { it.with(kind, rule) }

    fun setSnooze(minutes: Int) { viewModelScope.launch { prefs.saveWearableSnoozeMinutes(minutes) } }

    fun test(f: WearableFamily, title: String, body: String) = run(f) {
        val style = hub.currentSettings(f).ruleFor(WearableAlertKind.LOW).style
        WearableResult.Test(runCatching { hub.test(f, style, title, body) }.getOrDefault(AlertTestResult.FAILED))
    }

    fun find(f: WearableFamily) = run(f) { WearableResult.Find(runCatching { hub.find(f) }.getOrDefault(false)) }

    private fun update(f: WearableFamily, change: (WearableAlertSettings) -> WearableAlertSettings) {
        viewModelScope.launch { hub.save(f, change(hub.currentSettings(f))) }
    }

    private fun run(f: WearableFamily, block: suspend () -> WearableResult) {
        if (f in busy.value) return
        viewModelScope.launch {
            busy.value = busy.value + f
            results.value = results.value - f
            results.value = results.value + (f to block())
            busy.value = busy.value - f
        }
    }
}
