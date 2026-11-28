package com.gluview.app.domain.insights

import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId

/** Cor de um dia no calendário (Plano 24, P3). */
enum class DayTone { GOOD, ATTENTION, BAD, NONE }

data class CalendarDay(
    val date: LocalDate,
    val stats: RangeStats?,
    val tone: DayTone,
    /** Teve evento de hipo (< 70 por 15 min ou mais), mesmo com cor boa. */
    val hypo: Boolean,
    /** Cobertura do sensor abaixo de 70%: a cor aparece apagada. */
    val lowCoverage: Boolean
)

data class CalendarMonth(val month: YearMonth, val days: List<CalendarDay>) {
    val daysWithData: Int get() = days.count { it.stats != null }
}

/**
 * Plano 24, P3 — agrega um mês por dia. A cor padrão segue o tempo na meta (a média pode esconder
 * uma hipo): verde ≥ 70%, amarelo 50–69%, vermelho < 50%. Pela média: na faixa = verde,
 * acima = amarelo, abaixo = vermelho.
 */
object GlycemicCalendar {
    const val TIR_GOOD = 70.0
    const val TIR_ATTENTION = 50.0

    fun toneByTir(stats: RangeStats?): DayTone = when {
        stats == null -> DayTone.NONE
        stats.tirPct >= TIR_GOOD -> DayTone.GOOD
        stats.tirPct >= TIR_ATTENTION -> DayTone.ATTENTION
        else -> DayTone.BAD
    }

    fun toneByMean(stats: RangeStats?, lowMgDl: Double, highMgDl: Double): DayTone = when {
        stats == null -> DayTone.NONE
        stats.meanMgDl < lowMgDl -> DayTone.BAD
        stats.meanMgDl > highMgDl -> DayTone.ATTENTION
        else -> DayTone.GOOD
    }

    fun dayBounds(date: LocalDate, zone: ZoneId): Pair<Long, Long> =
        date.atStartOfDay(zone).toInstant().toEpochMilli() to
            date.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()

    fun monthBounds(month: YearMonth, zone: ZoneId): Pair<Long, Long> =
        month.atDay(1).atStartOfDay(zone).toInstant().toEpochMilli() to
            month.plusMonths(1).atDay(1).atStartOfDay(zone).toInstant().toEpochMilli()

    fun build(
        month: YearMonth,
        zone: ZoneId,
        points: List<GlucosePoint>,
        lowMgDl: Double,
        highMgDl: Double,
        colorByMean: Boolean,
        nowMs: Long
    ): CalendarMonth {
        val byDay = points.groupBy { java.time.Instant.ofEpochMilli(it.timeMs).atZone(zone).toLocalDate() }
        val days = (1..month.lengthOfMonth()).map { d ->
            val date = month.atDay(d)
            val (from, to) = dayBounds(date, zone)
            val stats = byDay[date]?.let { RangeStats.compute(it, from, to, lowMgDl, highMgDl, nowMs) }
            CalendarDay(
                date = date,
                stats = stats,
                tone = if (colorByMean) toneByMean(stats, lowMgDl, highMgDl) else toneByTir(stats),
                hypo = stats?.hasHypo == true,
                lowCoverage = stats?.lowCoverage == true
            )
        }
        return CalendarMonth(month, days)
    }
}
