package com.gluview.app.domain.monthly

import com.gluview.app.domain.monthly.HourlyGrid.Sample
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDateTime
import java.time.YearMonth
import java.time.ZoneId

/** Glicemias por horário (1.8.3): média de 1 h antes a 1 h depois de cada horário. */
class HourlyGridTest {

    private val zone: ZoneId = ZoneId.of("America/Sao_Paulo")
    private val dec = YearMonth.of(2026, 12)

    private fun at(y: Int, m: Int, d: Int, h: Int, min: Int = 0) =
        LocalDateTime.of(y, m, d, h, min).atZone(zone).toInstant().toEpochMilli()

    @Test fun `mes sem leitura tem todos os dias e todas as celulas vazias`() {
        val g = HourlyGrid.compute(emptyList(), dec, zone)
        assertEquals(31, g.cells.size)
        assertTrue(g.cells.all { it.size == 8 && it.all { v -> v == null } })
        assertFalse(g.hasData)
        assertEquals(28, HourlyGrid.compute(emptyList(), YearMonth.of(2027, 2), zone).cells.size)
        assertEquals(29, HourlyGrid.compute(emptyList(), YearMonth.of(2028, 2), zone).cells.size)
    }

    @Test fun `12h e a media de 11h a 13h com as pontas e sem o que fica fora`() {
        val s = listOf(
            Sample(at(2026, 12, 5, 10, 59), 999.0), // fora
            Sample(at(2026, 12, 5, 11, 0), 100.0),
            Sample(at(2026, 12, 5, 12, 0), 150.0),
            Sample(at(2026, 12, 5, 13, 0), 200.0),
            Sample(at(2026, 12, 5, 13, 1), 999.0)   // fora
        )
        val g = HourlyGrid.compute(s, dec, zone)
        val col12 = HourlyGrid.SLOT_HOURS.indexOf(12)
        assertEquals(150.0, g.cells[4][col12]!!, 1e-9)
        // 15:00 (14–16) não tem leitura: vazio, não zero.
        assertNull(g.cells[4][HourlyGrid.SLOT_HOURS.indexOf(15)])
        assertTrue(g.hasData)
    }

    @Test fun `00h do dia 1 usa as 23h do ultimo dia do mes anterior`() {
        val s = listOf(Sample(at(2026, 11, 30, 23, 30), 80.0), Sample(at(2026, 12, 1, 0, 30), 120.0))
        val g = HourlyGrid.compute(s, dec, zone)
        assertEquals(100.0, g.cells[0][0]!!, 1e-9)
        val (from, to) = HourlyGrid.bounds(dec, zone)
        assertEquals(at(2026, 11, 30, 23), from)
        assertEquals(at(2027, 1, 1, 1), to)
    }

    @Test fun `21h do ultimo dia vai ate 22h e leitura invalida nao entra`() {
        val s = listOf(Sample(at(2026, 12, 31, 21, 0), 140.0), Sample(at(2026, 12, 31, 21, 5), 0.0))
        val g = HourlyGrid.compute(s, dec, zone)
        assertEquals(140.0, g.cells[30][7]!!, 1e-9)
    }

    @Test fun `meses entre dois meses inclusive`() {
        val m = HourlyGrid.monthsBetween(YearMonth.of(2026, 1), YearMonth.of(2026, 12))
        assertEquals(12, m.size)
        assertEquals(YearMonth.of(2026, 1), m.first())
        assertEquals(1, HourlyGrid.monthsBetween(dec, dec).size)
    }
}
