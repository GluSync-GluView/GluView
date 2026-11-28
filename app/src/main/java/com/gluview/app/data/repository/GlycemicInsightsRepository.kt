package com.gluview.app.data.repository

import com.gluview.app.data.datastore.AppPreferences
import com.gluview.app.data.diary.DiaryRepository
import com.gluview.app.data.diary.DiaryType
import com.gluview.app.data.local.entity.EventLogEntity
import com.gluview.app.domain.insights.CalendarMonth
import com.gluview.app.domain.insights.GlucosePoint
import com.gluview.app.domain.insights.GlycemicCalendar
import com.gluview.app.domain.insights.MealMoments
import com.gluview.app.domain.insights.Moment
import com.gluview.app.domain.insights.PeriodComparison
import com.gluview.app.domain.insights.PeriodSummary
import com.gluview.app.domain.insights.RangeStats
import com.gluview.app.domain.insights.SummaryPeriod
import com.gluview.app.domain.profile.PatientProfile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId
import javax.inject.Inject
import javax.inject.Singleton

/** Tudo que a folha de um dia do calendário mostra. */
data class DayDetail(
    val date: LocalDate,
    val stats: RangeStats?,
    val moments: List<Moment>,
    /** Leituras do dia (00:00–24:00) para o mini-gráfico. */
    val points: List<GlucosePoint>,
    val diary: List<EventLogEntity>,
    val profile: PatientProfile
)

/**
 * Plano 24 (P2–P4) — calendário, momentos do sensor e resumo comparado, todos a partir das
 * leituras guardadas no aparelho. A faixa usada é a do perfil (não os limites de alerta).
 */
@Singleton
class GlycemicInsightsRepository @Inject constructor(
    private val glucose: GlucoseRepository,
    private val diary: DiaryRepository,
    private val preferences: AppPreferences
) {
    private val dayMs = 24 * 60 * 60_000L

    suspend fun profile(): PatientProfile = preferences.patientProfile.first()

    suspend fun points(fromMs: Long, toMs: Long): List<GlucosePoint> =
        glucose.getReadingsBetween(fromMs, toMs)
            .filter { !it.isStale && it.sgvMgDl > 0 }
            .map { GlucosePoint(it.dateMs, it.sgvMgDl) }

    private suspend fun mealTimes(fromMs: Long, toMs: Long): List<Long> =
        diary.getBetween(fromMs, toMs).filter { it.type == DiaryType.MEAL.key }.map { it.occurredAt }

    suspend fun month(month: YearMonth, zone: ZoneId = ZoneId.systemDefault(), nowMs: Long = System.currentTimeMillis()): CalendarMonth {
        val p = profile()
        val byMean = preferences.calendarColorByMean.first()
        val (from, to) = GlycemicCalendar.monthBounds(month, zone)
        val pts = points(from, to)
        return withContext(Dispatchers.Default) {
            GlycemicCalendar.build(month, zone, pts, p.targetLowMgDl.toDouble(), p.targetHighMgDl.toDouble(), byMean, nowMs)
        }
    }

    suspend fun day(date: LocalDate, zone: ZoneId = ZoneId.systemDefault(), nowMs: Long = System.currentTimeMillis()): DayDetail {
        val p = profile()
        val (from, to) = GlycemicCalendar.dayBounds(date, zone)
        // Até o meio-dia seguinte: pós-jantar tardio e hora de dormir depois da meia-noite.
        val pts = points(from, to + dayMs / 2)
        val entries = diary.getBetween(from, to)
        val meals = mealTimes(from, to + dayMs / 2)
        return withContext(Dispatchers.Default) {
            DayDetail(
                date = date,
                stats = RangeStats.compute(pts, from, to, p.targetLowMgDl.toDouble(), p.targetHighMgDl.toDouble(), nowMs),
                moments = MealMoments.forDay(date, zone, pts, meals, p, nowMs),
                points = pts.filter { it.timeMs in from until to },
                diary = entries,
                profile = p
            )
        }
    }

    suspend fun summary(period: SummaryPeriod, zone: ZoneId = ZoneId.systemDefault(), nowMs: Long = System.currentTimeMillis()): PeriodSummary {
        val p = profile()
        val (cur, prev) = PeriodComparison.windows(period, nowMs)
        val pts = points(prev.first, nowMs + 1)
        val meals = mealTimes(cur.first - dayMs, nowMs + 1)
        return withContext(Dispatchers.Default) {
            val firstDay = java.time.Instant.ofEpochMilli(cur.first).atZone(zone).toLocalDate()
            val today = java.time.Instant.ofEpochMilli(nowMs).atZone(zone).toLocalDate()
            val curPts = pts.filter { it.timeMs >= cur.first - dayMs }
            val days = generateSequence(firstDay) { it.plusDays(1) }.takeWhile { !it.isAfter(today) }
                .map { d -> MealMoments.forDay(d, zone, curPts, meals, p, nowMs).filter { it.targetMs >= cur.first } }
                .toList()
            PeriodComparison.compare(
                period, pts, p.targetLowMgDl.toDouble(), p.targetHighMgDl.toDouble(), nowMs, zone,
                MealMoments.averages(days)
            )
        }
    }
}
