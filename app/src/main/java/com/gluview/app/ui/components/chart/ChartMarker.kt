package com.gluview.app.ui.components.chart

/**
 * Marcador de um registro do diário no gráfico (plano 17, F1.6): bolinha na cor do tipo, na
 * altura da glicemia do momento (ou no rodapé, quando não havia leitura).
 */
data class ChartMarker(
    val timestampMs: Long,
    /** 0 = sem leitura no momento. */
    val sgvMgDl: Double,
    val argb: Int
)

/**
 * Plano 25, L1.4 — uma curva prevista (AAPS) para depois de "agora": pontinhos de 5 em 5 min na cor
 * que o próprio AAPS usa para cada curva.
 */
data class ChartPrediction(
    val kind: String,
    val points: List<Pair<Long, Int>>,
    val argb: Int
) {
    companion object {
        /** Cores das curvas como no AAPS (IOB azul, COB laranja, UAM amarelo, ZT ciano). */
        fun colorOf(kind: String): Int = when (kind) {
            "IOB" -> 0xFF1E88E5.toInt()
            "COB", "aCOB" -> 0xFFFB8C00.toInt()
            "UAM" -> 0xFFC9BD60.toInt()
            "ZT" -> 0xFF00D2D2.toInt()
            else -> 0xFF9E9E9E.toInt()
        }

        fun from(series: List<com.gluview.app.data.aaps.AapsPredictions.Series>): List<ChartPrediction> =
            series.map { ChartPrediction(it.kind, it.points, colorOf(it.kind)) }
    }
}
