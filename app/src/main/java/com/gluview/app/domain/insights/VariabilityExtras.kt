package com.gluview.app.domain.insights

import com.gluview.therapy.Mage
import com.gluview.therapy.RPoint
import com.gluview.therapy.Variability
import java.time.ZoneId

/** Faixa em palavras dos índices de risco de Kovatchev. */
enum class RiskBand { MINIMAL, LOW, MODERATE, HIGH }

/**
 * Plano 27, Bloco C — extras de variabilidade de um período: risco de hipo (LBGI), risco de hiper
 * (HBGI), ADRR e oscilação (MAGE pelas médias móveis do iglu). Não fazem parte das métricas do
 * consenso internacional (lá a variabilidade é o CV); entram como extras, explicados na tela.
 */
data class VariabilityExtras(
    val lbgi: Double,
    val hbgi: Double,
    val adrr: Double?,
    val mage: Mage,
) {
    val lbgiBand: RiskBand get() = lbgiBand(lbgi)
    val hbgiBand: RiskBand get() = hbgiBand(hbgi)

    companion object {
        /** Mínimo de dias do período (o consenso pede 14; abaixo de 7 o número oscila demais). */
        const val MIN_DAYS = 7
        private const val DAY_MS = 24 * 60 * 60_000L

        /**
         * Só calcula com cobertura ≥ 70% (mesma regra do [RangeStats]) e janela de pelo menos
         * [MIN_DAYS] dias; senão null = "dados insuficientes". [fromMs] inclusivo, [toMs] exclusivo.
         */
        fun compute(points: List<GlucosePoint>, fromMs: Long, toMs: Long, coveragePct: Double, zone: ZoneId): VariabilityExtras? {
            if (coveragePct < RangeStats.MIN_COVERAGE_PCT) return null
            if (toMs - fromMs < MIN_DAYS * DAY_MS) return null
            val pts = points.filter { it.timeMs in fromMs until toMs && it.mgDl > 0 }.map { RPoint(it.timeMs, it.mgDl) }
            val lbgi = Variability.lbgi(pts) ?: return null
            val hbgi = Variability.hbgi(pts) ?: return null
            return VariabilityExtras(lbgi, hbgi, Variability.adrr(pts, zone), Variability.mage(pts, zone))
        }

        /** LBGI: < 1,1 mínimo; 1,1–2,5 baixo; 2,5–5 moderado; > 5 alto (Kovatchev). */
        fun lbgiBand(v: Double): RiskBand = when {
            v < 1.1 -> RiskBand.MINIMAL
            v <= 2.5 -> RiskBand.LOW
            v <= 5.0 -> RiskBand.MODERATE
            else -> RiskBand.HIGH
        }

        /** HBGI: < 4,5 baixo; 4,5–9 moderado; > 9 alto (Kovatchev). */
        fun hbgiBand(v: Double): RiskBand = when {
            v < 4.5 -> RiskBand.LOW
            v <= 9.0 -> RiskBand.MODERATE
            else -> RiskBand.HIGH
        }
    }
}
