package com.gluview.app.data.aaps

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import com.gluview.app.data.aaps.clientcontrol.AapsSendCoordinator
import com.gluview.app.data.broadcast.XdripBroadcaster
import com.gluview.app.data.datastore.AppPreferences
import com.gluview.app.data.local.dao.EventLogDao
import com.gluview.app.data.local.entity.EventLogEntity
import com.gluview.app.nightscout.AapsStatus
import com.gluview.app.therapy.TherapyRepository
import com.gluview.app.util.AppLogger
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Plano 25, L1 — integração do GluView com o AndroidAPS original deste celular, sem internet:
 * - GluView → AAPS: cada leitura no broadcast do xDrip (já existia; L1.1 corrigiu o nome do sensor);
 * - AAPS → GluView: estado da alça (L1.3) e bolus/carbo (L1.5), por broadcasts que o AAPS manda a
 *   qualquer app que os declare.
 *
 * Tudo desligado por padrão. Desligado, o GluView ignora o que chegar do AAPS.
 * O GluView nunca manda comando ao AAPS: só a glicemia e, pela nuvem, os registros do diário (L1.7).
 */
@Singleton
class AapsIntegration @Inject constructor(
    private val preferences: AppPreferences,
    private val dao: EventLogDao,
    private val broadcaster: XdripBroadcaster,
    private val glucose: com.gluview.app.data.repository.GlucoseRepository,
    private val logger: AppLogger,
    private val outbox: javax.inject.Provider<AapsSendCoordinator>
) {
    val enabled: Flow<Boolean> = preferences.aapsIntegration

    /** Último estado que chegou do AAPS no celular (null = desligado ou nunca chegou). */
    val status: Flow<AapsStatus?> = combine(preferences.aapsIntegration, preferences.aapsLastStatusJson) { on, raw ->
        if (on && raw.isNotBlank()) AapsLiveStatus.fromJson(raw) else null
    }

    /**
     * Último bolus (insulina rápida) das últimas 24 h no diário — vindo do AAPS ou registrado no
     * GluView —, para o componente "Último bolus" do visor. Desligado: sempre null. Só para mostrar.
     */
    @OptIn(ExperimentalCoroutinesApi::class)
    fun lastBolusU(sinceMs: Long = System.currentTimeMillis() - 24 * 3_600_000L): Flow<Double?> =
        combine(preferences.aapsIntegration, preferences.userEmail) { on, owner -> on to owner }
            .flatMapLatest { (on, owner) ->
                if (!on) flowOf(null)
                else dao.observeFrom(owner, sinceMs).map { rows ->
                    rows.filter { it.type == com.gluview.app.data.diary.DiaryType.INSULIN.key &&
                        it.subtype == com.gluview.app.data.diary.InsulinKind.RAPID.key }
                        .maxByOrNull { it.occurredAt }?.value
                }
            }

    /** Apps do AndroidAPS instalados que recebem a glicemia (pacotes `info.nightscout.*`). */
    fun installedAaps(): List<Pair<String, String>> =
        broadcaster.installedReceivers().filter { it.first.startsWith(AAPS_PACKAGE_PREFIX) }

    /** Liga: também liga o envio local da glicemia para o AAPS. Desliga: para de ouvir o AAPS. */
    suspend fun setEnabled(on: Boolean, now: Long = System.currentTimeMillis()) {
        preferences.saveAapsIntegration(on)
        if (on) {
            val aaps = installedAaps().map { it.first }
            if (aaps.isNotEmpty()) {
                preferences.saveLocalBroadcastEnabled(true)
                preferences.saveLocalBroadcastPackages(preferences.localBroadcastPackages.first() + aaps)
            }
        } else {
            preferences.saveAapsLastStatusJson("")
            // Religada dias depois, perguntaria por doses que a pessoa já pode ter registrado no AAPS à mão.
            preferences.updateAapsOutbox { it.copy(pending = emptyList()) }
            // Daqui em diante o GluView não ouve mais a bomba: a espera da calculadora conta deste momento.
            if (now - preferences.aapsLastHeardMs.first() < TherapyRepository.WINDOW_MS) preferences.saveAapsLastHeardMs(now)
        }
        logger.usage(LOG, if (on) "Integração com o AndroidAPS ligada" else "Integração com o AndroidAPS desligada")
    }

    /** Desligada a integração, a glicemia continua indo para o AAPS por "Enviar para outros apps do celular"? */
    val stillFeeding: Flow<Boolean> = combine(preferences.aapsIntegration, preferences.localBroadcastEnabled, preferences.localBroadcastPackages) { on, send, to ->
        !on && send && to.any { it.startsWith(AAPS_PACKAGE_PREFIX) }
    }

    /** Para de mandar a glicemia ao AAPS; os outros apps escolhidos continuam recebendo. */
    suspend fun stopFeeding() {
        val others = preferences.localBroadcastPackages.first().filterNot { it.startsWith(AAPS_PACKAGE_PREFIX) }.toSet()
        preferences.saveLocalBroadcastPackages(others)
        if (others.isEmpty()) preferences.saveLocalBroadcastEnabled(false)
        logger.usage(LOG, "Envio da glicemia ao AndroidAPS desligado", mapOf("outros apps" to "${others.size}"))
    }

    suspend fun onStatus(extras: Map<String, Any?>, now: Long = System.currentTimeMillis()) {
        if (!preferences.aapsIntegration.first()) return
        val s = AapsLiveStatus.parse(extras, now) ?: return
        preferences.saveAapsLastHeardMs(now)
        // Sem sugestão neste estado (loop aberto, nada aplicado): mantém as previsões do devicestatus.
        preferences.saveAapsLastStatusJson(AapsLiveStatus.toJson(AapsLiveStatus.withNewestPredictions(s, stored())))
    }

    /** Devicestatus do plugin "xDrip+": dele vêm as previsões mesmo em loop aberto. */
    suspend fun onDeviceStatus(raw: String?, now: Long = System.currentTimeMillis()) {
        if (!preferences.aapsIntegration.first() || raw.isNullOrBlank()) return
        val ds = runCatching { com.gluview.app.nightscout.AapsDeviceStatus.parse(org.json.JSONObject(raw)) }.getOrNull() ?: return
        preferences.saveAapsLastHeardMs(now)
        val current = stored()
        val merged = if (current == null) ds.copy(device = "AndroidAPS", fromPhone = true)
                     else AapsLiveStatus.withNewestPredictions(current, ds)
        preferences.saveAapsLastStatusJson(AapsLiveStatus.toJson(merged))
    }

    private suspend fun stored(): AapsStatus? =
        preferences.aapsLastStatusJson.first().takeIf { it.isNotBlank() }?.let(AapsLiveStatus::fromJson)

    /** Bolus e carbo do AAPS entram no diário só para leitura, sem duplicar nem ecoar o que é do GluView. */
    suspend fun onTreatments(raw: String?, now: Long = System.currentTimeMillis()) {
        if (!preferences.aapsIntegration.first()) return
        // Conta também o que não entra no diário (SMB): é insulina que a bomba aplicou.
        if (AapsTreatments.hasAny(raw)) preferences.saveAapsLastHeardMs(now)
        val all = AapsTreatments.parse(raw)
        val items = AapsTreatments.plausible(all, now)
        if (items.size < all.size) logger.usage(LOG, "Tratamentos com hora ou quantidade impossível ignorados",
            mapOf("ignorados" to "${all.size - items.size}"))
        if (items.isEmpty()) return
        val owner = preferences.userEmail.first()
        var added = 0; var changed = 0; var removed = 0
        for (item in items) {
            val byNsId = item.nsId?.let { dao.getByUuid(it) }
            val nearby = dao.getBetween(owner, item.atMs - 2_000L, item.atMs + 2_000L)
            val mine = AapsTreatments.echoOf(item, byNsId, nearby)
            if (mine != null) {
                if (item.valid && mine.id in preferences.aapsOutbox.first()) outbox.get().onEcho(mine)
                continue
            }
            val local = dao.getByUuid(item.uuid)
            when {
                !item.valid -> if (local != null && local.source == EventLogEntity.SOURCE_AAPS) { dao.hardDelete(local.id); removed++ }
                local == null -> { dao.insert(AapsTreatments.toEntry(item, owner, now).copy(sgvAtEvent = sensorAt(item.atMs))); added++ }
                local.source == EventLogEntity.SOURCE_AAPS && kotlin.math.abs(local.value - item.amount) >= 0.01 -> {
                    dao.update(local.copy(value = item.amount, updatedAt = now, dirty = false)); changed++
                }
            }
        }
        if (added + changed + removed > 0) {
            logger.usage(LOG, "Tratamentos do AndroidAPS no diário", mapOf("novos" to "$added", "alterados" to "$changed", "removidos" to "$removed"))
        }
    }

    /** Glicemia do sensor no horário (até 10 min), como o diário faz; 0 = sem leitura. */
    private suspend fun sensorAt(at: Long): Double =
        glucose.getReadingsBetween(at - 600_000L, at + 600_000L).minByOrNull { kotlin.math.abs(it.dateMs - at) }?.sgvMgDl ?: 0.0

    companion object {
        const val AAPS_PACKAGE_PREFIX = "info.nightscout."
        private const val LOG = "AAPS"
    }
}

/**
 * Recebe do AndroidAPS: estado da alça e tratamentos. Exportado porque o AAPS é outro app; por isso
 * o que chega é só mostrado e registrado como "vindo do AAPS". Com insulina do AAPS nas últimas horas a
 * calculadora de bolus não sugere dose ([com.gluview.app.therapy.TherapySnapshot.aapsInsulin]).
 */
@AndroidEntryPoint
class AapsReceiver : BroadcastReceiver() {
    @Inject lateinit var integration: AapsIntegration

    override fun onReceive(context: Context, intent: Intent) {
        // Plano 24, P5: na demonstração nada de fora entra no banco (fictício).
        if (com.gluview.app.demo.DemoMode.active) return
        val extras = intent.extras ?: return
        val action = intent.action ?: return
        // Quando o Android sabe quem mandou (Android 14+, e só se o outro app deixar), tem de ser um AAPS.
        val sender = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) sentFromPackage else null
        if (sender != null && !sender.startsWith(AapsIntegration.AAPS_PACKAGE_PREFIX)) return
        val pending = goAsync()
        scope.launch {
            try {
                when (action) {
                    AapsLiveStatus.ACTION -> integration.onStatus(extras.toMap())
                    AapsLiveStatus.ACTION_DEVICE_STATUS -> integration.onDeviceStatus(extras.getString(AapsLiveStatus.EXTRA_DEVICE_STATUS))
                    AapsTreatments.ACTION_NEW_FOOD, AapsTreatments.ACTION_NEW_TREATMENT ->
                        integration.onTreatments(extras.getString(AapsTreatments.EXTRA_TREATMENTS))
                }
            } catch (_: Exception) {
                // Dado estranho de outro app não pode derrubar o GluView.
            } finally {
                pending.finish()
            }
        }
    }

    @Suppress("DEPRECATION")
    private fun Bundle.toMap(): Map<String, Any?> = keySet().associateWith { runCatching { get(it) }.getOrNull() }

    private companion object {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    }
}
