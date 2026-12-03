package com.gluview.app.domain.insights

import java.time.Instant
import java.time.ZoneId

enum class SummaryPeriod(val days: Int) { D7(7), D15(15), D30(30) }

/** Se a variação é boa ou ruim — pela leitura clínica, não pelo sinal. */
enum class Verdict { BETTER, WORSE, NEUTRAL }

data class MetricDelta(val current: Double, val previous: Double?, val verdict: Verdict) {
    val delta: Double? get() = previous?.let { current - it }
}

/** Frases do resumo, montadas por regra fixa (sem IA, sem conselho de dose). */
sealed interface Insight {
    /** [night] das [total] hipos começaram entre 0 h e 6 h. */
    data class NightHypos(val night: Int, val total: Int) : Insight
    /** O momento com a maior média no período (só se ficou acima da faixa). */
    data class HighestMoment(val kind: MomentKind, val avgMgDl: Double) : Insight
    /** Tempo na meta mudou [points] pontos percentuais em relação ao período anterior. */
    data class TirChange(val points: Double) : Insight
    /** Algum dos dois períodos com sensor sem dados em boa parte: a comparação vale pouco. */
    data object LowCoverage : Insight
}

data class PeriodSummary(
    val period: SummaryPeriod,
    val current: RangeStats?,
    val previous: RangeStats?,
    val mean: MetricDelta?,
    val gmi: MetricDelta?,
    val tir: MetricDelta?,
    val tbr: MetricDelta?,
    val tbr54: MetricDelta?,
    val tar: MetricDelta?,
    val tar250: MetricDelta?,
    val cv: MetricDelta?,
    val hypoEvents: MetricDelta?,
    val hyperEvents: MetricDelta?,
    val insights: List<Insight>,
    /** Plano 27, Bloco C: extras do período atual; null = dados insuficientes (cobertura < 70%). */
    val extras: VariabilityExtras? = null,
    val lbgi: MetricDelta? = null,
    val hbgi: MetricDelta? = null,
    /** Oscilação: MAGE, média dos dois sentidos. */
    val mage: MetricDelta? = null
) {
    val lowCoverage: Boolean get() = Insight.LowCoverage in insights
}

/**
 * Plano 24, P4 — resumo de 7, 15 ou 30 dias contra o período anterior do mesmo tamanho
 * (os 7 dias atuais contra os 7 de antes).
 */
object PeriodComparison {
    private const val DAY_MS = 24 * 60 * 60_000L
    /** Variações menores que isto são "sem mudança" (ruído). */
    private const val PCT_EPS = 0.5
    private const val MEAN_EPS = 2.0
    /** Ruído dos extras do Bloco C: diferenças menores são "sem mudança". */
    private const val LBGI_EPS = 0.2
    private const val HBGI_EPS = 0.5
    private const val MAGE_EPS = 5.0
    private const val TIR_INSIGHT_MIN = 5.0
    const val MAX_INSIGHTS = 3

    fun windows(period: SummaryPeriod, nowMs: Long): Pair<LongRange, LongRange> {
        val span = period.days * DAY_MS
        val curFrom = nowMs - span
        return (curFrom until nowMs) to (curFrom - span until curFrom)
    }

    fun compare(
        period: SummaryPeriod,
        points: List<GlucosePoint>,
        lowMgDl: Double,
        highMgDl: Double,
        nowMs: Long,
        zone: ZoneId,
        momentAverages: Map<MomentKind, Double> = emptyMap()
    ): PeriodSummary {
        val (cur, prev) = windows(period, nowMs)
        val c = RangeStats.compute(points, cur.first, cur.last + 1, lowMgDl, highMgDl, nowMs)
        val p = RangeStats.compute(points, prev.first, prev.last + 1, lowMgDl, highMgDl, nowMs)
        if (c == null) return PeriodSummary(period, null, p, null, null, null, null, null, null, null, null, null, null, emptyList())

        val tbrRose = p != null && c.tbrPct - p.tbrPct > PCT_EPS
        val tarRose = p != null && c.tarPct - p.tarPct > PCT_EPS
        fun lowerIsBetter(cv: Double, pv: Double?, eps: Double = PCT_EPS) = MetricDelta(cv, pv, when {
            pv == null -> Verdict.NEUTRAL
            cv - pv > eps -> Verdict.WORSE
            pv - cv > eps -> Verdict.BETTER
            else -> Verdict.NEUTRAL
        })
        fun meanLike(cv: Double, pv: Double?, eps: Double) = MetricDelta(cv, pv, when {
            pv == null -> Verdict.NEUTRAL
            // Média caindo só é boa se não veio junto com mais tempo abaixo.
            pv - cv > eps -> if (tbrRose) Verdict.NEUTRAL else Verdict.BETTER
            cv - pv > eps -> if (tarRose) Verdict.WORSE else Verdict.NEUTRAL
            else -> Verdict.NEUTRAL
        })

        val tir = MetricDelta(c.tirPct, p?.tirPct, when {
            p == null -> Verdict.NEUTRAL
            c.tirPct - p.tirPct > PCT_EPS -> Verdict.BETTER
            p.tirPct - c.tirPct > PCT_EPS -> Verdict.WORSE
            else -> Verdict.NEUTRAL
        })

        val insights = buildList {
            if (c.lowCoverage || p?.lowCoverage == true) add(Insight.LowCoverage)
            val hypos = c.hypoEvents
            if (hypos.size >= 2) {
                val night = hypos.count { Instant.ofEpochMilli(it.startMs).atZone(zone).hour < 6 }
                if (night * 2 >= hypos.size) add(Insight.NightHypos(night, hypos.size))
            }
            tir.delta?.takeIf { kotlin.math.abs(it) >= TIR_INSIGHT_MIN }?.let { add(Insight.TirChange(it)) }
            momentAverages.maxByOrNull { it.value }
                ?.takeIf { it.value > highMgDl }
                ?.let { add(Insight.HighestMoment(it.key, it.value)) }
        }.take(MAX_INSIGHTS)

        val cx = VariabilityExtras.compute(points, cur.first, cur.last + 1, c.coveragePct, zone)
        val px = p?.let { VariabilityExtras.compute(points, prev.first, prev.last + 1, it.coveragePct, zone) }

        return PeriodSummary(
            period = period,
            current = c,
            previous = p,
            mean = meanLike(c.meanMgDl, p?.meanMgDl, MEAN_EPS),
            gmi = meanLike(c.gmiPct, p?.gmiPct, 0.05),
            tir = tir,
            tbr = lowerIsBetter(c.tbrPct, p?.tbrPct),
            tbr54 = lowerIsBetter(c.tbr54Pct, p?.tbr54Pct),
            tar = lowerIsBetter(c.tarPct, p?.tarPct),
            tar250 = lowerIsBetter(c.tar250Pct, p?.tar250Pct),
            cv = lowerIsBetter(c.cvPct, p?.cvPct, 1.0),
            hypoEvents = lowerIsBetter(c.hypoEvents.size.toDouble(), p?.hypoEvents?.size?.toDouble(), 0.0),
            hyperEvents = lowerIsBetter(c.hyperEvents.size.toDouble(), p?.hyperEvents?.size?.toDouble(), 0.0),
            insights = insights,
            extras = cx,
            lbgi = cx?.let { lowerIsBetter(it.lbgi, px?.lbgi, LBGI_EPS) },
            hbgi = cx?.let { lowerIsBetter(it.hbgi, px?.hbgi, HBGI_EPS) },
            mage = cx?.mage?.avg?.let { lowerIsBetter(it, px?.mage?.avg, MAGE_EPS) }
        )
    }
}
