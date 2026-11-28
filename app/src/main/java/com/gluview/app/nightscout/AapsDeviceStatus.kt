package com.gluview.app.nightscout

import org.json.JSONObject
import java.time.Instant

/**
 * Plano 21, F5.2 — o que o AndroidAPS manda no `devicestatus` (formato Nightscout/openaps),
 * lido com tolerância: qualquer campo pode faltar. Puro (org.json), testado em AapsDeviceStatusTest.
 */
data class AapsStatus(
    val atMs: Long,
    val device: String?,
    val reservoirU: Double?,
    val pumpBatteryPct: Int?,
    val pumpStatus: String?,
    val suspended: Boolean,
    val iob: Double?,
    val basalIob: Double?,
    val cob: Double?,
    val tempBasalRate: Double?,
    val tempBasalMin: Int?,
    val eventualBg: Double?,
    /** Último ciclo da alça (enacted, ou a última sugestão). */
    val loopAtMs: Long?,
    val enacted: Boolean,
    val reason: String?,
    val uploaderBatteryPct: Int?,
    // Plano 25, L1.3 — só o estado que chega direto do AAPS no celular traz estes.
    val baseBasal: Double? = null,
    val tempBasalPercent: Int? = null,
    val profileName: String? = null,
    /** Glicemia que o AAPS usou no último ciclo (mg/dL) e a hora dela. */
    val glucoseMgdl: Double? = null,
    val glucoseAtMs: Long? = null,
    /** true = veio do AAPS neste celular (sem internet); false = veio da nuvem (GluSync). */
    val fromPhone: Boolean = false,
    /**
     * Plano 25, L1.4 — curvas previstas do último ciclo (`predBGs`: IOB, ZT, COB, UAM, aCOB), em
     * mg/dL de 5 em 5 min a partir de [predictionsAtMs] (o índice 0 é o próprio "agora" do ciclo).
     */
    val predictions: Map<String, List<Int>> = emptyMap(),
    val predictionsAtMs: Long? = null
)

/** `predBGs` do openaps/AAPS → nome da curva → valores (mg/dL). Tolerante: ignora o que não for número. */
internal fun parsePredBgs(o: JSONObject?): Map<String, List<Int>> {
    o ?: return emptyMap()
    return listOf("IOB", "ZT", "COB", "UAM", "aCOB").mapNotNull { k ->
        val arr = o.optJSONArray(k) ?: return@mapNotNull null
        val values = (0 until arr.length()).mapNotNull { i -> arr.optDouble(i).takeIf { !it.isNaN() && it > 0 }?.toInt() }
        if (values.size > 1) k to values else null
    }.toMap()
}

object AapsDeviceStatus {
    /** O registro mais novo do array, ou null se não houver nada útil. */
    fun parseLatest(body: String): AapsStatus? = runCatching {
        val arr = org.json.JSONArray(body)
        (0 until arr.length()).mapNotNull { parse(arr.optJSONObject(it)) }.maxByOrNull { it.atMs }
    }.getOrNull()

    fun parse(o: JSONObject?): AapsStatus? {
        o ?: return null
        val at = o.optLong("mills").takeIf { it > 0 } ?: time(o.optString("created_at")) ?: return null
        val pump = o.optJSONObject("pump")
        val openaps = o.optJSONObject("openaps")
        val iobObj = openaps?.optJSONObject("iob") ?: openaps?.optJSONArray("iob")?.optJSONObject(0)
        val suggested = openaps?.optJSONObject("suggested")
        val enactedObj = openaps?.optJSONObject("enacted")
        val enactedOk = enactedObj != null && (enactedObj.optBoolean("received", true) || enactedObj.optBoolean("recieved", false))
        val loopObj = if (enactedOk) enactedObj else suggested
        if (pump == null && openaps == null) return null
        return AapsStatus(
            atMs = at,
            device = o.optString("device").takeIf { it.isNotBlank() },
            reservoirU = pump?.optDouble("reservoir")?.takeIf { !it.isNaN() },
            pumpBatteryPct = pump?.optJSONObject("battery")?.optInt("percent", -1)?.takeIf { it >= 0 },
            pumpStatus = pump?.optJSONObject("status")?.optString("status")?.takeIf { it.isNotBlank() },
            suspended = pump?.optJSONObject("status")?.optBoolean("suspended", false) ?: false,
            iob = iobObj?.optDouble("iob")?.takeIf { !it.isNaN() } ?: suggested?.optDouble("IOB")?.takeIf { !it.isNaN() },
            basalIob = iobObj?.optDouble("basaliob")?.takeIf { !it.isNaN() },
            cob = suggested?.optDouble("COB")?.takeIf { !it.isNaN() },
            tempBasalRate = enactedObj?.optDouble("rate")?.takeIf { !it.isNaN() },
            tempBasalMin = enactedObj?.optInt("duration", -1)?.takeIf { it >= 0 },
            eventualBg = suggested?.optDouble("eventualBG")?.takeIf { !it.isNaN() },
            loopAtMs = loopObj?.let { time(it.optString("timestamp")) ?: it.optLong("deliverAt").takeIf { v -> v > 0 } },
            enacted = enactedOk,
            reason = (loopObj?.optString("reason"))?.takeIf { it.isNotBlank() },
            uploaderBatteryPct = o.optJSONObject("uploader")?.optInt("battery", -1)?.takeIf { it >= 0 }
                ?: o.optInt("uploaderBattery", -1).takeIf { it >= 0 },
            predictions = parsePredBgs(suggested?.optJSONObject("predBGs")),
            predictionsAtMs = suggested?.let { time(it.optString("timestamp")) ?: it.optLong("deliverAt").takeIf { v -> v > 0 } }
        )
    }

    private fun time(s: String?): Long? = s?.takeIf { it.isNotBlank() }?.let { runCatching { Instant.parse(it).toEpochMilli() }.getOrNull() }
}
