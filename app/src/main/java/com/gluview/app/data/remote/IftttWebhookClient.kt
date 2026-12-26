package com.gluview.app.data.remote

import android.content.Context
import androidx.annotation.StringRes
import com.gluview.app.R
import com.gluview.app.data.datastore.AppPreferences
import com.gluview.app.domain.model.GlucoseReading
import com.gluview.app.domain.model.GlucoseZone
import com.gluview.app.util.GlucoseUnit
import com.gluview.app.util.withAppLanguage
import com.gluview.app.util.personLabel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class IftttWebhookClient @Inject constructor(
    @ApplicationContext private val context: Context,
    private val prefs: AppPreferences
) {
    internal var http = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(10, TimeUnit.SECONDS)
        .build()

    /** Último aviso ao IFTTT (não o de teste): a hora e se ele aceitou. Fica só neste celular. */
    data class LastSend(val atMs: Long, val ok: Boolean)
    private val local by lazy { context.getSharedPreferences("ifttt_status", Context.MODE_PRIVATE) }
    private val _lastSend by lazy {
        MutableStateFlow(local.getLong(KEY_AT, 0L).takeIf { it > 0L }?.let { LastSend(it, local.getBoolean(KEY_OK, false)) })
    }
    val lastSend: StateFlow<LastSend?> get() = _lastSend

    private fun record(ok: Boolean): Boolean {
        val last = LastSend(System.currentTimeMillis(), ok)
        local.edit().putLong(KEY_AT, last.atMs).putBoolean(KEY_OK, ok).apply()
        _lastSend.value = last
        return ok
    }

    private val jsonMedia = "application/json".toMediaType()

    fun zoneSlug(zone: GlucoseZone): String = when (zone) {
        GlucoseZone.URGENT_LOW  -> "urgent_low"
        GlucoseZone.LOW         -> "low"
        GlucoseZone.HIGH        -> "high"
        GlucoseZone.URGENT_HIGH -> "urgent_high"
        GlucoseZone.STALE       -> "stale"
        GlucoseZone.QUICK_DROP  -> "quick_drop"
        GlucoseZone.NORMAL      -> "normal"
    }

    /** Mesmo título da notificação do alerta. */
    @StringRes
    private fun zoneLabelRes(zone: GlucoseZone): Int? = when (zone) {
        GlucoseZone.URGENT_LOW  -> R.string.alert_title_urgent_low
        GlucoseZone.LOW         -> R.string.alert_title_low
        GlucoseZone.HIGH        -> R.string.alert_title_high
        GlucoseZone.URGENT_HIGH -> R.string.alert_title_urgent_high
        GlucoseZone.STALE       -> R.string.alert_title_stale
        GlucoseZone.QUICK_DROP  -> R.string.alert_title_quick_drop
        GlucoseZone.NORMAL      -> null
    }

    /** Os valores vão no idioma do app: o applet do IFTTT os mostra como chegam. */
    private suspend fun localized(): Context = context.withAppLanguage(prefs.appLanguage.first())

    /** Dispara webhook para uma zona de alerta. null = não era para enviar; false = não chegou ao IFTTT. */
    suspend fun triggerZone(zone: GlucoseZone, reading: GlucoseReading): Boolean? {
        if (com.gluview.app.demo.DemoMode.active) return null // Plano 24, P5: nada sai do aparelho na demonstração.
        if (!prefs.iftttEnabled.first()) return null
        if (!prefs.iftttZoneEnabled(zone).first()) return null
        val key = prefs.iftttApiKey.first().trim()
        if (key.isBlank()) return null
        val prefix = prefs.iftttEventPrefix.first().trim().ifBlank { "gluview_" }
        val unit = GlucoseUnit.fromString(prefs.glucoseUnit.first())
        val v1 = with(unit) { listOfNotNull(reading.personLabel(), "${reading.valueText()} $label").joinToString(" · ") }
        val v2 = "${reading.arrow} ${with(unit) { reading.sgvMgDl.deltaToDisplay(reading.delta) }}"
        return record(post("$prefix${zoneSlug(zone)}", key, v1, v2, zoneLabelRes(zone)?.let { localized().getString(it) }.orEmpty()))
    }

    /** Dispara webhook para o alerta preditivo. Devolve como [triggerZone]. */
    suspend fun triggerPredictive(reading: GlucoseReading, minutesToHypo: Int): Boolean? {
        if (com.gluview.app.demo.DemoMode.active) return null // Plano 24, P5: nada sai do aparelho na demonstração.
        if (!prefs.iftttEnabled.first()) return null
        if (!prefs.iftttPredictiveEnabled.first()) return null
        val key = prefs.iftttApiKey.first().trim()
        if (key.isBlank()) return null
        val prefix = prefs.iftttEventPrefix.first().trim().ifBlank { "gluview_" }
        val unit = GlucoseUnit.fromString(prefs.glucoseUnit.first())
        val v1 = with(unit) { listOfNotNull(reading.personLabel(), "${reading.valueText()} $label").joinToString(" · ") }
        val res = localized()
        val v2 = res.getString(R.string.ifttt_predictive_value, reading.arrow, minutesToHypo)
        return record(post("${prefix}predictive", key, v1, v2, res.getString(R.string.alerthistory_zone_predictive)))
    }

    /** Envia evento de teste com valores fictícios. true só se o IFTTT aceitou: chave errada volta 401. */
    suspend fun triggerTest(apiKey: String, prefix: String): Boolean = withContext(Dispatchers.IO) {
        runCatching {
            if (apiKey.isBlank()) return@runCatching false
            val event = "${prefix.trim().ifBlank { "gluview_" }}test"
            val res = localized()
            post(event, apiKey.trim(), "GluView", res.getString(R.string.ifttt_test_value2), res.getString(R.string.ifttt_test_value3))
        }.getOrDefault(false)
    }

    private fun post(event: String, apiKey: String, v1: String, v2: String, v3: String): Boolean =
        runCatching {
            val body = JSONObject()
                .put("value1", v1).put("value2", v2).put("value3", v3)
                .toString().toRequestBody(jsonMedia)
            val req = Request.Builder()
                // Por partes: espaço ou barra digitados no prefixo não mudam o endereço.
                .url(BASE.newBuilder().addPathSegment("trigger").addPathSegment(event)
                    .addPathSegment("with").addPathSegment("key").addPathSegment(apiKey).build())
                .post(body)
                .build()
            http.newCall(req).execute().use { it.isSuccessful }
        }.getOrDefault(false)

    private companion object {
        const val KEY_AT = "last_at"
        const val KEY_OK = "last_ok"
        val BASE = "https://maker.ifttt.com/".toHttpUrl()
    }
}
