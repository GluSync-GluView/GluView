package com.gluview.app.domain.insights

import com.gluview.app.domain.profile.PatientProfile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId

class CalendarAndComparisonTest {
    private val zone = ZoneId.of("America/Sao_Paulo")
    private val min = 60_000L
    private val day = 24 * 60 * min

    private fun dayPoints(date: LocalDate, f: (Int) -> Double): List<GlucosePoint> {
        val start = date.atStartOfDay(zone).toInstant().toEpochMilli()
        return (0 until 288).map { GlucosePoint(start + it * 5 * min, f(it * 5)) }
    }

    @Test fun `cor pelo tir e marcador de hipo mesmo em dia verde`() {
        val month = YearMonth.of(2026, 10)
        val good = dayPoints(month.atDay(1)) { m -> if (m in 180..200) 60.0 else 120.0 } // 25 min de hipo, resto na meta
        val attention = dayPoints(month.atDay(2)) { m -> if (m < 60 * 10) 220.0 else 120.0 } // ~42% fora → 58% na meta
        val bad = dayPoints(month.atDay(3)) { 250.0 }
        val cal = GlycemicCalendar.build(month, zone, good + attention + bad, 70.0, 180.0, colorByMean = false,
            nowMs = Long.MAX_VALUE)
        assertEquals(31, cal.days.size)
        assertEquals(3, cal.daysWithData)
        assertEquals(DayTone.GOOD, cal.days[0].tone)
        assertTrue(cal.days[0].hypo)
        assertEquals(DayTone.ATTENTION, cal.days[1].tone)
        assertFalse(cal.days[1].hypo)
        assertEquals(DayTone.BAD, cal.days[2].tone)
        assertEquals(DayTone.NONE, cal.days[3].tone)
        assertNull(cal.days[3].stats)
    }

    @Test fun `cor pela media`() {
        val month = YearMonth.of(2026, 10)
        val low = dayPoints(month.atDay(1)) { 65.0 }
        val cal = GlycemicCalendar.build(month, zone, low, 70.0, 180.0, colorByMean = true, nowMs = Long.MAX_VALUE)
        assertEquals(DayTone.BAD, cal.days[0].tone)
    }

    @Test fun `dia com pouca cobertura fica marcado`() {
        val month = YearMonth.of(2026, 10)
        val partial = dayPoints(month.atDay(1)) { 120.0 }.take(100) // ~35% do dia
        val cal = GlycemicCalendar.build(month, zone, partial, 70.0, 180.0, false, Long.MAX_VALUE)
        assertTrue(cal.days[0].lowCoverage)
    }

    @Test fun `resumo compara com o periodo anterior e julga pelo significado`() {
        val now = LocalDate.of(2026, 11, 28).atStartOfDay(zone).toInstant().toEpochMilli()
        // Período anterior: média 180, pouco na meta. Atual: média 130, mais na meta, sem hipo.
        val prev = (0 until 7 * 288).map { GlucosePoint(now - 14 * day + it * 5 * min, if (it % 2 == 0) 220.0 else 140.0) }
        val cur = (0 until 7 * 288).map { GlucosePoint(now - 7 * day + it * 5 * min, 130.0) }
        val s = PeriodComparison.compare(SummaryPeriod.D7, prev + cur, 70.0, 180.0, now, zone)
        assertNotNull(s.current)
        assertEquals(100.0, s.tir!!.current, 0.01)
        assertEquals(50.0, s.tir.previous!!, 0.01)
        assertEquals(Verdict.BETTER, s.tir.verdict)
        assertEquals(Verdict.BETTER, s.mean!!.verdict)
        assertEquals(Verdict.BETTER, s.tar!!.verdict)
        assertTrue(s.insights.any { it is Insight.TirChange && it.points > 49 })
        assertFalse(s.lowCoverage)
    }

    @Test fun `media caindo com mais hipo nao e melhor`() {
        val now = LocalDate.of(2026, 11, 28).atStartOfDay(zone).toInstant().toEpochMilli()
        val prev = (0 until 7 * 288).map { GlucosePoint(now - 14 * day + it * 5 * min, 140.0) }
        // Atual: média menor, mas com hipos longas todo dia
        val cur = (0 until 7 * 288).map { i -> GlucosePoint(now - 7 * day + i * 5 * min, if (i % 288 < 24) 55.0 else 120.0) }
        val s = PeriodComparison.compare(SummaryPeriod.D7, prev + cur, 70.0, 180.0, now, zone)
        assertEquals(Verdict.NEUTRAL, s.mean!!.verdict)
        assertEquals(Verdict.WORSE, s.tbr!!.verdict)
        assertEquals(Verdict.WORSE, s.hypoEvents!!.verdict)
        assertEquals(7.0, s.hypoEvents.current, 0.0)
    }

    @Test fun `hipos de madrugada viram frase`() {
        val now = LocalDate.of(2026, 11, 28).atStartOfDay(zone).toInstant().toEpochMilli()
        val cur = (0 until 7 * 288).map { i ->
            // 02:00–02:30 abaixo de 70 nos 7 dias
            GlucosePoint(now - 7 * day + i * 5 * min, if (i % 288 in 24..30) 60.0 else 120.0)
        }
        val s = PeriodComparison.compare(SummaryPeriod.D7, cur, 70.0, 180.0, now, zone)
        val night = s.insights.filterIsInstance<Insight.NightHypos>().single()
        assertEquals(7, night.total)
        assertEquals(7, night.night)
        // Sem período anterior: nada a comparar, sem veredito
        assertNull(s.previous)
        assertEquals(Verdict.NEUTRAL, s.tir!!.verdict)
    }

    @Test fun `pouca cobertura avisa e momento mais alto aparece`() {
        val now = LocalDate.of(2026, 11, 28).atStartOfDay(zone).toInstant().toEpochMilli()
        val cur = (0 until 288).map { GlucosePoint(now - 2 * day + it * 5 * min, 120.0) } // 1 dia de 7
        val s = PeriodComparison.compare(SummaryPeriod.D7, cur, 70.0, 180.0, now, zone,
            mapOf(MomentKind.POST_LUNCH to 205.0, MomentKind.FASTING to 110.0))
        assertTrue(s.lowCoverage)
        assertEquals(Insight.LowCoverage, s.insights.first())
        assertTrue(s.insights.any { it == Insight.HighestMoment(MomentKind.POST_LUNCH, 205.0) })
    }

    @Test fun `perfil valida faixa, ano e converte unidade`() {
        assertTrue(PatientProfile.isValidTargetRange(70f, 180f))
        assertFalse(PatientProfile.isValidTargetRange(180f, 70f))
        assertFalse(PatientProfile.isValidTargetRange(30f, 180f))
        assertFalse(PatientProfile.isValidDiagnosisYear(2030, 2026))
        assertEquals(3.9, PatientProfile.mgDlToMmol(70f), 0.0)
        assertEquals(180f, PatientProfile.mmolToMgDl(10.0), 0f)
        assertEquals(5, PatientProfile.diagnosisYearsAgo(2021, 2026))
        assertEquals("06:30", PatientProfile.formatMinutes(390))
    }
}
