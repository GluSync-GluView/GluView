package com.gluview.app.domain.insights

import kotlin.math.sqrt

/** Uma leitura do sensor, já sem as velhas/inválidas. */
data class GlucosePoint(val timeMs: Long, val mgDl: Double)

/** Um episódio fora da faixa (hipo ou hiper), pela regra do consenso internacional de TIR. */
data class RangeEvent(val startMs: Long, val endMs: Long, val extremeMgDl: Double) {
    val durationMin: Long get() = (endMs - startMs) / 60_000L
}

/**
 * Plano 24 — eventos de hipo/hiper pela regra do consenso (Battelino 2023): o evento começa com
 * 15 min seguidos fora da faixa e só termina depois de 15 min seguidos de volta. Uma volta mais
 * curta não abre um evento novo. Buraco no sensor maior que [MAX_GAP_MS] fecha o evento (não
 * dá para saber o que houve no buraco, então nada é inventado).
 */
object RangeEvents {
    const val MIN_DURATION_MS = 15 * 60_000L
    const val RECOVERY_MS = 15 * 60_000L
    const val MAX_GAP_MS = 20 * 60_000L

    /** Limite de hipo para contar eventos: fixo em 70, igual ao consenso e ao marcador do calendário. */
    const val HYPO_MG_DL = 70.0
    const val VERY_LOW_MG_DL = 54.0
    const val VERY_HIGH_MG_DL = 250.0

    fun below(points: List<GlucosePoint>, threshold: Double): List<RangeEvent> =
        detect(points, { it < threshold }, ::minOf)

    fun above(points: List<GlucosePoint>, threshold: Double): List<RangeEvent> =
        detect(points, { it > threshold }, ::maxOf)

    /** Intervalo típico entre leituras (mediana), entre 1 e 15 min; usado como "peso" de cada leitura. */
    fun sampleIntervalMs(sorted: List<GlucosePoint>): Long {
        if (sorted.size < 2) return 5 * 60_000L
        val gaps = sorted.zipWithNext { a, b -> b.timeMs - a.timeMs }.filter { it > 0 }.sorted()
        if (gaps.isEmpty()) return 5 * 60_000L
        return gaps[gaps.size / 2].coerceIn(60_000L, 15 * 60_000L)
    }

    private fun detect(
        points: List<GlucosePoint>,
        isOut: (Double) -> Boolean,
        pick: (Double, Double) -> Double
    ): List<RangeEvent> {
        val sorted = points.sortedBy { it.timeMs }
        if (sorted.isEmpty()) return emptyList()
        val interval = sampleIntervalMs(sorted)
        val events = mutableListOf<RangeEvent>()
        var start: Long? = null
        var lastOut = 0L
        var extreme = 0.0
        var backInSince: Long? = null
        var prev: Long? = null

        fun close() {
            val s = start ?: return
            val end = lastOut + interval
            if (end - s >= MIN_DURATION_MS) events += RangeEvent(s, end, extreme)
            start = null
            backInSince = null
        }

        for (p in sorted) {
            if (prev != null && p.timeMs - prev!! > MAX_GAP_MS) close()
            prev = p.timeMs
            if (isOut(p.mgDl)) {
                if (start == null) { start = p.timeMs; extreme = p.mgDl } else extreme = pick(extreme, p.mgDl)
                lastOut = p.timeMs
                backInSince = null
            } else if (start != null) {
                val since = backInSince ?: p.timeMs.also { backInSince = it }
                if (p.timeMs - since >= RECOVERY_MS) close()
            }
        }
        close()
        return events
    }
}

/** Números de um intervalo (um dia do calendário ou um período do resumo). */
data class RangeStats(
    val count: Int,
    val meanMgDl: Double,
    val sdMgDl: Double,
    val minMgDl: Double,
    val maxMgDl: Double,
    /** % das leituras dentro da faixa do perfil (inclusive nas pontas). */
    val tirPct: Double,
    /** % abaixo da faixa do perfil (inclui as < 54). */
    val tbrPct: Double,
    val tbr54Pct: Double,
    /** % acima da faixa do perfil (inclui as > 250). */
    val tarPct: Double,
    val tar250Pct: Double,
    /** % do intervalo com leitura (blocos de 5 min com pelo menos uma leitura). */
    val coveragePct: Double,
    val hypoEvents: List<RangeEvent>,
    val hyperEvents: List<RangeEvent>
) {
    val cvPct: Double get() = if (meanMgDl > 0) 100.0 * sdMgDl / meanMgDl else 0.0
    /** GMI (A1c estimada): 3,31 + 0,02392 × média em mg/dL (Bergenstal 2018). */
    val gmiPct: Double get() = 3.31 + 0.02392 * meanMgDl
    val hasHypo: Boolean get() = hypoEvents.isNotEmpty()
    /** Abaixo disto a comparação/cor não é confiável. */
    val lowCoverage: Boolean get() = coveragePct < MIN_COVERAGE_PCT

    companion object {
        const val MIN_COVERAGE_PCT = 70.0
        private const val BUCKET_MS = 5 * 60_000L

        /**
         * [fromMs] inclusivo, [toMs] exclusivo. A cobertura conta só até [nowMs] (o dia de hoje não
         * fica "com poucos dados" só porque ainda não acabou). Null = nenhuma leitura no intervalo.
         */
        fun compute(
            points: List<GlucosePoint>,
            fromMs: Long,
            toMs: Long,
            lowMgDl: Double,
            highMgDl: Double,
            nowMs: Long = Long.MAX_VALUE
        ): RangeStats? {
            val inWindow = points.filter { it.timeMs in fromMs until toMs && it.mgDl > 0 }.sortedBy { it.timeMs }
            if (inWindow.isEmpty()) return null
            val values = inWindow.map { it.mgDl }
            val n = values.size
            val mean = values.average()
            val sd = if (n < 2) 0.0 else sqrt(values.sumOf { (it - mean) * (it - mean) } / (n - 1))
            fun pct(pred: (Double) -> Boolean) = 100.0 * values.count(pred) / n
            val end = minOf(toMs, nowMs).coerceAtLeast(fromMs + BUCKET_MS)
            val expected = ((end - fromMs + BUCKET_MS - 1) / BUCKET_MS).coerceAtLeast(1)
            val buckets = inWindow.map { (it.timeMs - fromMs) / BUCKET_MS }.distinct().size
            return RangeStats(
                count = n,
                meanMgDl = mean,
                sdMgDl = sd,
                minMgDl = values.min(),
                maxMgDl = values.max(),
                tirPct = pct { it >= lowMgDl && it <= highMgDl },
                tbrPct = pct { it < lowMgDl },
                tbr54Pct = pct { it < RangeEvents.VERY_LOW_MG_DL },
                tarPct = pct { it > highMgDl },
                tar250Pct = pct { it > RangeEvents.VERY_HIGH_MG_DL },
                coveragePct = (100.0 * buckets / expected).coerceAtMost(100.0),
                hypoEvents = RangeEvents.below(inWindow, RangeEvents.HYPO_MG_DL),
                hyperEvents = RangeEvents.above(inWindow, highMgDl)
            )
        }
    }
}
