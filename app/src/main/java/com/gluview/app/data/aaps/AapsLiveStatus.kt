package com.gluview.app.data.aaps

import com.gluview.app.nightscout.AapsStatus
import org.json.JSONObject

/**
 * Plano 25, L1.3 — o estado que o AndroidAPS manda aos apps do celular no broadcast
 * `info.nightscout.androidaps.status` (plugin "Aplicativos complementares externos" / "External
 * Companion Apps", `plugins/sync/.../tizen/TizenPlugin.kt` do AAPS 4.0.0).
 *
 * Leitura tolerante: qualquer campo pode faltar (sem perfil, sem bomba, AAPS acabando de abrir).
 * O resultado é SÓ PARA MOSTRAR: qualquer app pode mandar este broadcast fingindo ser o AAPS, então
 * nada daqui entra em cálculo do GluView. Puro e testável (mapa em vez de Bundle).
 */
object AapsLiveStatus {
    const val ACTION = "info.nightscout.androidaps.status"

    fun parse(x: Map<String, Any?>, receivedAtMs: Long): AapsStatus? {
        // O broadcast de progresso do bolus só traz o andamento; não é um estado.
        val hasState = listOf("iob", "baseBasal", "pumpTimeStamp", "glucoseMgdl", "suggested").any { x[it] != null }
        if (!hasState) return null
        val suggested = (x["suggested"] as? String)?.let(::json)
        val enacted = (x["enacted"] as? String)?.let(::json)
        val enactedAt = long(x["enactedTimeStamp"])?.takeIf { it > 0 }
        val suggestedAt = long(x["suggestedTimeStamp"])?.takeIf { it > 0 }
        val baseBasal = dbl(x["baseBasal"])
        val pct = int(x["tempBasalPercent"])
        val absolute = dbl(x["tempBasalAbsolute"]) ?: if (pct != null && baseBasal != null) baseBasal * pct / 100.0 else null
        val tbStart = long(x["tempBasalStart"])
        val tbDur = long(x["tempBasalDurationInMinutes"])
        val tbLeft = if (tbStart != null && tbDur != null) ((tbStart + tbDur * 60_000L - receivedAtMs) / 60_000L).toInt().coerceAtLeast(0) else null
        return AapsStatus(
            atMs = long(x["basalTimeStamp"])?.takeIf { it > 0 } ?: receivedAtMs,
            device = "AndroidAPS",
            reservoirU = dbl(x["pumpReservoir"]),
            pumpBatteryPct = int(x["pumpBattery"])?.takeIf { it >= 0 },
            pumpStatus = (x["pumpStatus"] as? String)?.takeIf { it.isNotBlank() },
            suspended = false,
            iob = dbl(x["iob"]),
            basalIob = dbl(x["basalIob"]),
            cob = dbl(x["cob"])?.takeIf { it >= 0 },
            tempBasalRate = absolute,
            tempBasalMin = tbLeft,
            eventualBg = suggested?.optDouble("eventualBG")?.takeIf { !it.isNaN() },
            loopAtMs = enactedAt ?: suggestedAt,
            enacted = enactedAt != null && enacted != null,
            reason = (enacted ?: suggested)?.optString("reason")?.takeIf { it.isNotBlank() },
            uploaderBatteryPct = int(x["phoneBattery"])?.takeIf { it in 0..100 },
            baseBasal = baseBasal,
            tempBasalPercent = pct,
            profileName = (x["profile"] as? String)?.takeIf { it.isNotBlank() },
            glucoseMgdl = dbl(x["glucoseMgdl"])?.takeIf { it > 0 },
            glucoseAtMs = long(x["glucoseTimeStamp"])?.takeIf { it > 0 },
            fromPhone = true,
            predictions = com.gluview.app.nightscout.parsePredBgs(suggested?.optJSONObject("predBGs")),
            predictionsAtMs = suggestedAt
        )
    }

    /** `info.nightscout.client.NEW_DEVICESTATUS` (plugin "xDrip+" do AAPS), campo `devicestatus`. */
    const val ACTION_DEVICE_STATUS = "info.nightscout.client.NEW_DEVICESTATUS"
    const val EXTRA_DEVICE_STATUS = "devicestatus"

    /**
     * Junta as previsões mais novas: o estado dos "Apps companheiros externos" só traz a sugestão
     * do loop depois que alguma basal temporária foi aplicada (`TizenPlugin`, `lastTBREnact != 0`),
     * mas o devicestatus do plugin "xDrip+" traz `predBGs` sempre. Fica com tudo de [primary] e
     * pega as previsões de [secondary] quando forem mais novas (ou as únicas).
     */
    fun withNewestPredictions(primary: AapsStatus, secondary: AapsStatus?): AapsStatus {
        if (secondary == null || secondary.predictions.isEmpty()) return primary
        val pAt = primary.predictionsAtMs ?: 0L
        val sAt = secondary.predictionsAtMs ?: 0L
        if (primary.predictions.isNotEmpty() && sAt <= pAt) return primary
        return primary.copy(
            predictions = secondary.predictions,
            predictionsAtMs = secondary.predictionsAtMs,
            eventualBg = primary.eventualBg ?: secondary.eventualBg,
            reason = primary.reason ?: secondary.reason,
            loopAtMs = listOfNotNull(primary.loopAtMs, secondary.loopAtMs).maxOrNull()
        )
    }

    /** Para guardar o último estado (sobrevive ao app fechar). */
    fun toJson(s: AapsStatus): String = JSONObject().apply {
        put("atMs", s.atMs); putOpt("reservoirU", s.reservoirU); putOpt("pumpBatteryPct", s.pumpBatteryPct)
        putOpt("pumpStatus", s.pumpStatus); putOpt("iob", s.iob); putOpt("basalIob", s.basalIob); putOpt("cob", s.cob)
        putOpt("tempBasalRate", s.tempBasalRate); putOpt("tempBasalMin", s.tempBasalMin); putOpt("eventualBg", s.eventualBg)
        putOpt("loopAtMs", s.loopAtMs); put("enacted", s.enacted); putOpt("reason", s.reason)
        putOpt("uploaderBatteryPct", s.uploaderBatteryPct); putOpt("baseBasal", s.baseBasal)
        putOpt("tempBasalPercent", s.tempBasalPercent); putOpt("profileName", s.profileName)
        putOpt("glucoseMgdl", s.glucoseMgdl); putOpt("glucoseAtMs", s.glucoseAtMs)
        if (s.predictions.isNotEmpty()) put("predBGs", JSONObject().apply {
            s.predictions.forEach { (k, v) -> put(k, org.json.JSONArray(v)) }
        })
        putOpt("predictionsAtMs", s.predictionsAtMs)
    }.toString()

    fun fromJson(raw: String): AapsStatus? = runCatching {
        val o = JSONObject(raw)
        AapsStatus(
            atMs = o.getLong("atMs"), device = "AndroidAPS",
            reservoirU = o.d("reservoirU"), pumpBatteryPct = o.i("pumpBatteryPct"), pumpStatus = o.s("pumpStatus"),
            suspended = false, iob = o.d("iob"), basalIob = o.d("basalIob"), cob = o.d("cob"),
            tempBasalRate = o.d("tempBasalRate"), tempBasalMin = o.i("tempBasalMin"), eventualBg = o.d("eventualBg"),
            loopAtMs = o.l("loopAtMs"), enacted = o.optBoolean("enacted"), reason = o.s("reason"),
            uploaderBatteryPct = o.i("uploaderBatteryPct"), baseBasal = o.d("baseBasal"),
            tempBasalPercent = o.i("tempBasalPercent"), profileName = o.s("profileName"),
            glucoseMgdl = o.d("glucoseMgdl"), glucoseAtMs = o.l("glucoseAtMs"), fromPhone = true,
            predictions = com.gluview.app.nightscout.parsePredBgs(o.optJSONObject("predBGs")),
            predictionsAtMs = o.l("predictionsAtMs")
        )
    }.getOrNull()

    private fun json(s: String): JSONObject? = runCatching { JSONObject(s) }.getOrNull()
    private fun dbl(v: Any?): Double? = (v as? Number)?.toDouble()?.takeIf { it.isFinite() }
    private fun long(v: Any?): Long? = (v as? Number)?.toLong()
    private fun int(v: Any?): Int? = (v as? Number)?.toInt()
    private fun JSONObject.d(k: String) = if (has(k)) optDouble(k).takeIf { !it.isNaN() } else null
    private fun JSONObject.i(k: String) = if (has(k)) optInt(k) else null
    private fun JSONObject.l(k: String) = if (has(k)) optLong(k) else null
    private fun JSONObject.s(k: String) = if (has(k)) optString(k).takeIf { it.isNotBlank() } else null
}
