package com.gluview.app.domain.model

import org.json.JSONObject

/** Quem o seguidor acompanha agora. Id e nome sempre juntos: nunca o nome de um com o número do outro. */
data class FollowedPatient(val id: String, val name: String)

/**
 * A última leitura recebida do paciente acompanhado, guardada no aparelho. O histórico de quem se segue
 * não vai para o banco local, então sem isto, com o app reiniciado e sem internet, não havia de onde
 * contar o tempo sem sinal e o alerta nunca tocava.
 */
data class FollowedReading(
    val patientId: String,
    val sgvMgDl: Double,
    val direction: String,
    val arrow: String,
    val delta: Int,
    val measuredAtMs: Long,
    /** Limites do paciente na última consulta: valem até a próxima resposta do GluSync. */
    val limits: GlucoseThresholds
) {
    fun toReading(name: String) = GlucoseReading(
        sgvMgDl = sgvMgDl, direction = direction, arrow = arrow, timestamp = "",
        zone = limits.classify(sgvMgDl, arrow), delta = delta, isStale = false, epochMs = measuredAtMs,
        patientId = patientId, patientName = name.ifBlank { null }
    )

    fun toJson(): String = JSONObject().put("id", patientId).put("sgv", sgvMgDl).put("dir", direction).put("arrow", arrow)
        .put("delta", delta).put("at", measuredAtMs).put("ul", limits.urgentLow.toDouble()).put("lo", limits.low.toDouble())
        .put("hi", limits.high.toDouble()).put("uh", limits.urgentHigh.toDouble()).toString()

    companion object {
        /** null se faltar algo ou se o valor não fizer sentido. */
        fun fromJson(json: String): FollowedReading? = runCatching {
            val o = JSONObject(json)
            FollowedReading(
                patientId = o.getString("id"), sgvMgDl = o.getDouble("sgv"), direction = o.getString("dir"),
                arrow = o.getString("arrow"), delta = o.getInt("delta"), measuredAtMs = o.getLong("at"),
                limits = GlucoseThresholds(o.getDouble("ul").toFloat(), o.getDouble("lo").toFloat(),
                    o.getDouble("hi").toFloat(), o.getDouble("uh").toFloat())
            )
        }.getOrNull()?.takeIf { it.patientId.isNotBlank() && it.sgvMgDl > 0 && it.measuredAtMs > 0 }
    }
}
