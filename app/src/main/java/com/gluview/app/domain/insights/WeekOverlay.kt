package com.gluview.app.domain.insights

import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.TemporalAdjusters

/** Um ponto da curva de um dia: hora do dia (0–24, fração) e glicemia em mg/dL. */
data class OverlayPoint(val hour: Double, val mgDl: Double)

data class OverlayDay(
    val date: LocalDate,
    /** Médias de 5 em 5 min, em ordem; buraco > [WeekOverlay.GAP_BREAK_H] quebra a linha. */
    val points: List<OverlayPoint>,
    val hasHypo: Boolean,
    val hasHyper: Boolean,
    val meanMgDl: Double?,
) {
    val dayOfWeek: DayOfWeek get() = date.dayOfWeek
}

/**
 * Plano 27, Bloco C5 — sobreposição semanal: as curvas de 24 h dos 7 dias de uma semana (segunda a
 * domingo), uma sobre a outra. Hipo/hiper seguem a mesma regra de evento do resumo ([RangeEvents]).
 */
data class WeekOverlay(val weekStart: LocalDate, val days: List<OverlayDay>) {
    val hasData: Boolean get() = days.any { it.points.isNotEmpty() }

    companion object {
        const val GAP_BREAK_H = 0.5
        private const val BUCKET_MS = 5 * 60_000L

        fun weekStartOf(date: LocalDate): LocalDate = date.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))

        /** [fromMs, toMs) da semana que começa em [weekStart], no fuso [zone]. */
        fun bounds(weekStart: LocalDate, zone: ZoneId): Pair<Long, Long> =
            weekStart.atStartOfDay(zone).toInstant().toEpochMilli() to
                weekStart.plusDays(7).atStartOfDay(zone).toInstant().toEpochMilli()

        fun build(points: List<GlucosePoint>, weekStart: LocalDate, zone: ZoneId, highMgDl: Double): WeekOverlay {
            val days = (0 until 7).map { i ->
                val date = weekStart.plusDays(i.toLong())
                val from = date.atStartOfDay(zone).toInstant().toEpochMilli()
                val to = date.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()
                val inDay = points.filter { it.timeMs in from until to && it.mgDl > 0 }.sortedBy { it.timeMs }
                val curve = inDay.groupBy { (it.timeMs - from) / BUCKET_MS }.toSortedMap().map { (_, b) ->
                    val t = b.map { it.timeMs }.average()
                    // Hora pelo relógio local (em dia de horário de verão, a curva continua 0–24 h).
                    val local = Instant.ofEpochMilli(t.toLong()).atZone(zone).toLocalTime()
                    OverlayPoint(local.toSecondOfDay() / 3600.0, b.map { it.mgDl }.average())
                }
                OverlayDay(
                    date = date,
                    points = curve,
                    hasHypo = RangeEvents.below(inDay, RangeEvents.HYPO_MG_DL).isNotEmpty(),
                    hasHyper = RangeEvents.above(inDay, highMgDl).isNotEmpty(),
                    meanMgDl = inDay.takeIf { it.isNotEmpty() }?.map { it.mgDl }?.average(),
                )
            }
            return WeekOverlay(weekStart, days)
        }
    }
}
