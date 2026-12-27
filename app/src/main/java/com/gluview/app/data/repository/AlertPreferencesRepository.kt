package com.gluview.app.data.repository

import com.gluview.app.alert.AlertType
import com.gluview.app.data.datastore.AppPreferences
import com.gluview.app.data.remote.GluSyncApi
import com.gluview.app.data.remote.dto.AlertPreferencesDto
import com.gluview.app.domain.model.GlucoseZone
import kotlinx.coroutines.flow.first
import org.json.JSONArray
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class AlertPreferencesRepository @Inject constructor(
    private val api: GluSyncApi,
    private val prefs: AppPreferences
) {
    @Volatile private var retriedAtMs = 0L

    // Zonas que aparecem na coluna Pushover da matriz
    private val alertZones = listOf(
        GlucoseZone.URGENT_LOW, GlucoseZone.LOW, GlucoseZone.HIGH,
        GlucoseZone.URGENT_HIGH, GlucoseZone.STALE, GlucoseZone.QUICK_DROP
    )

    // ── Serializar preferências locais → DTO ──────────────────────────────────

    suspend fun buildDto(): AlertPreferencesDto {
        val toggles = buildMap<String, Boolean> {
            for (zone in alertZones) {
                for (type in AlertType.entries) {
                    val key = "${zone.name.lowercase()}_${type.name.lowercase()}"
                    put(key, prefs.isAlertEnabled(zone, type))
                }
            }
        }
        val followerIds = try {
            val arr = JSONArray(prefs.notifyFollowersIdsJson.first())
            (0 until arr.length()).map { arr.getString(it) }
        } catch (_: Exception) { emptyList() }

        return AlertPreferencesDto(
            urgentLow  = prefs.urgentLowThreshold.first(),
            low        = prefs.lowThreshold.first(),
            high       = prefs.highThreshold.first(),
            urgentHigh = prefs.urgentHighThreshold.first(),
            zoneToggles = toggles,
            pushoverEnabled  = prefs.pushoverEnabled.first(),
            pushoverUserKey  = prefs.pushoverUserKey.first(),
            notifyFollowersEnabled  = prefs.notifyFollowersEnabled.first(),
            notifyFollowersSpecific = followerIds,
            reAlarmIntervalMin = prefs.reAlarmInterval.first()
        )
    }

    // ── API pública ───────────────────────────────────────────────────────────

    /** Envia os alertas deste celular. O que não chegar lá fica marcado e volta a ser tentado por [retryUnsent]. */
    suspend fun syncToServer(): Result<Unit> = runCatching {
        val changedAt = System.currentTimeMillis()
        prefs.saveAlertsUnsentAt(changedAt)
        // Sem saber o que a conta já tem, enviar apagaria a configuração feita em outro celular.
        adoptFromAccount().getOrThrow()
        val dto = buildDto()
        val resp = api.putAlertPreferences(dto)
        if (!resp.isSuccessful) error("PUT /alerts/preferences falhou: ${resp.code()}")
        prefs.clearAlertsUnsent(changedAt)
    }

    /** Uma mudança que não chegou à nuvem (sem rede, app fechado): os avisos dela seguiriam os limites antigos. */
    suspend fun retryUnsent(now: Long = System.currentTimeMillis()) {
        if (now - retriedAtMs in 0 until RETRY_MS) return
        if (prefs.alertsUnsentAtMs.first() == 0L || !prefs.hasAccount.first()) return
        retriedAtMs = now
        syncToServer()
    }

    /** Depois de entrar com uma conta nova neste celular: lê uma vez os avisos dela. Se falhar, tenta de novo antes do próximo envio. */
    suspend fun adoptFromAccount(): Result<Unit> = runCatching {
        if (!prefs.accountAlertsPending.first()) return@runCatching
        val dto = try {
            api.getAlertPreferences()
        } catch (e: retrofit2.HttpException) {
            if (e.code() == 404) AlertPreferencesDto() else throw e // conta que nunca configurou avisos
        }
        prefs.adoptAccountAlerts(dto, alertZones)
    }

    suspend fun testPushover(userKey: String): Result<String> = runCatching {
        api.testPushover(
            com.gluview.app.data.remote.dto.TestPushoverRequestDto(userKey)
        ).message
    }

    private companion object {
        const val RETRY_MS = 15 * 60_000L
    }
}
