package com.gluview.app.domain.insights

import kotlin.math.sqrt

/**
 * Quanto tempo cada leitura representa: até a seguinte, com teto de 15 minutos. Contar leituras só dá a porcentagem do
 * tempo quando todas têm o mesmo intervalo; com um trecho recuperado do histórico (uma a cada 15 min) no meio de leituras
 * por minuto, esse trecho valia 15 vezes menos. Com intervalo fixo o resultado é o mesmo de contar.
 */
class TimeWeights(sorted: List<GlucosePoint>) {
    private val values = DoubleArray(sorted.size) { sorted[it].mgDl }
    private val weights: DoubleArray
    private val total: Double

    init {
        // A última leitura, e a que vem antes de um buraco, valem o intervalo típico.
        val typical = RangeEvents.sampleIntervalMs(sorted).toDouble()
        weights = DoubleArray(sorted.size) { i ->
            val gap = if (i < sorted.lastIndex) sorted[i + 1].timeMs - sorted[i].timeMs else Long.MAX_VALUE
            if (gap > RangeEvents.MAX_GAP_MS) typical else gap.coerceIn(1L, CAP_MS).toDouble()
        }
        total = weights.sum()
    }

    fun percent(match: (Double) -> Boolean): Double {
        if (values.isEmpty()) return 0.0
        var sum = 0.0
        for (i in values.indices) if (match(values[i])) sum += weights[i]
        return 100.0 * sum / total
    }

    fun mean(): Double? = if (values.isEmpty()) null else values.indices.sumOf { values[it] * weights[it] } / total

    /** Desvio-padrão amostral; null com menos de duas leituras. */
    fun sd(): Double? {
        val mean = mean() ?: return null
        val n = values.size
        if (n < 2) return null
        val variance = values.indices.sumOf { weights[it] * (values[it] - mean) * (values[it] - mean) } / total
        return sqrt(variance * n / (n - 1))
    }

    private companion object { const val CAP_MS = 15 * 60_000L }
}
