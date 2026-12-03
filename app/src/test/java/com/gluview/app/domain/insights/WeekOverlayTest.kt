package com.gluview.app.domain.insights

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.ZoneId

/** Plano 27, C5 — sobreposição semanal. */
class WeekOverlayTest {
    private val zone = ZoneId.of("America/Sao_Paulo")
    private val min = 60_000L
    private val monday = LocalDate.of(2026, 11, 16)

    private fun at(date: LocalDate, minuteOfDay: Int) = date.atStartOfDay(zone).toInstant().toEpochMilli() + minuteOfDay * min

    @Test fun `semana comeca na segunda e cada dia vira uma curva de 5 em 5 min`() {
        assertEquals(monday, WeekOverlay.weekStartOf(LocalDate.of(2026, 11, 22))) // domingo
        assertEquals(monday, WeekOverlay.weekStartOf(monday))
        // Leitura a cada minuto na segunda: 288 pontos de 5 min; terça com hipo de 30 min às 3 h; quarta com hiper.
        val mon = (0 until 1440).map { GlucosePoint(at(monday, it), 120.0) }
        val tue = (0 until 1440 step 5).map { GlucosePoint(at(monday.plusDays(1), it), if (it in 180 until 210) 60.0 else 110.0) }
        val wed = (0 until 1440 step 5).map { GlucosePoint(at(monday.plusDays(2), it), if (it in 600 until 720) 240.0 else 150.0) }
        val w = WeekOverlay.build(mon + tue + wed, monday, zone, highMgDl = 180.0)
        assertEquals(7, w.days.size)
        assertEquals(DayOfWeek.MONDAY, w.days[0].dayOfWeek)
        assertEquals(288, w.days[0].points.size)
        assertEquals(0.0333, w.days[0].points[0].hour, 0.001) // média dos minutos 0–4 → 00:02
        assertTrue(w.days[1].hasHypo)
        assertFalse(w.days[1].hasHyper)
        assertTrue(w.days[2].hasHyper)
        assertFalse(w.days[0].hasHypo || w.days[0].hasHyper)
        assertTrue(w.days[3].points.isEmpty())
        assertEquals(120.0, w.days[0].meanMgDl!!, 1e-9)
        assertTrue(w.hasData)
    }

    @Test fun `leitura de outra semana fica de fora`() {
        val before = GlucosePoint(at(monday.minusDays(1), 600), 100.0)
        val after = GlucosePoint(at(monday.plusDays(7), 0), 100.0)
        val w = WeekOverlay.build(listOf(before, after), monday, zone, 180.0)
        assertFalse(w.hasData)
    }
}
