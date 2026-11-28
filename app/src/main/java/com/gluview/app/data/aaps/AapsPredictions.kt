package com.gluview.app.data.aaps

import com.gluview.app.nightscout.AapsStatus

/**
 * Plano 25, L1.4 — as curvas previstas do AAPS prontas para o gráfico: cada valor de `predBGs` vira
 * um ponto (hora, mg/dL), de 5 em 5 min a partir do ciclo (o índice 0 é o próprio "agora" do ciclo
 * e fica de fora, como no AAPS: `DetermineBasalResult.predictionsAsGv`).
 *
 * Previsão velha engana: se o último ciclo tem mais de [MAX_AGE_MS], nada é desenhado.
 * Só para mostrar — nada daqui entra em cálculo do GluView. Puro e testável.
 */
object AapsPredictions {
    const val STEP_MS = 5 * 60_000L
    const val MAX_AGE_MS = 15 * 60_000L

    /** Ordem de desenho: a de baixo primeiro. */
    val KINDS = listOf("ZT", "IOB", "aCOB", "COB", "UAM")

    data class Series(val kind: String, val points: List<Pair<Long, Int>>)

    fun series(status: AapsStatus?, nowMs: Long): List<Series> {
        val at = status?.predictionsAtMs ?: return emptyList()
        if (nowMs - at > MAX_AGE_MS || status.predictions.isEmpty()) return emptyList()
        return KINDS.mapNotNull { k ->
            val values = status.predictions[k] ?: return@mapNotNull null
            val pts = values.drop(1).mapIndexed { i, v -> at + (i + 1) * STEP_MS to v }
            if (pts.isEmpty()) null else Series(k, pts)
        }
    }

    /**
     * Quanto do futuro mostrar no gráfico da Home: um quarto da janela (mín. 30 min, máx. 2 h), e
     * nunca além da previsão mais longa. 0 = sem previsão.
     */
    fun futureMs(series: List<Series>, windowHours: Int, nowMs: Long): Long {
        val last = series.maxOfOrNull { s -> s.points.last().first } ?: return 0L
        val wanted = (windowHours * 3_600_000L / 4).coerceIn(30 * 60_000L, 2 * 3_600_000L)
        return minOf(wanted, last - nowMs).coerceAtLeast(0L)
    }
}
