package com.gluview.app.ui.screen.agp

import com.gluview.app.domain.agp.AgpCalculator
import com.gluview.app.ui.screen.agp.AgpViewModel.Companion.rangeBounds
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId

/** 1.8.4 — AGP com um intervalo de datas escolhido no calendário. */
class AgpRangeBoundsTest {

    private val zone = ZoneId.of("America/Sao_Paulo")
    private fun d(y: Int, m: Int, day: Int) = LocalDate.of(y, m, day)
    private fun ms(date: LocalDate) = date.atStartOfDay(zone).toInstant().toEpochMilli()

    @Test fun `dias inteiros do primeiro 00h ao dia seguinte ao ultimo`() {
        val now = ms(d(2026, 12, 7)) + 10 * 3_600_000L
        val (from, to) = rangeBounds(AgpDateRange(d(2026, 11, 1), d(2026, 11, 14)), now, zone)
        assertEquals(ms(d(2026, 11, 1)), from)
        assertEquals(ms(d(2026, 11, 15)), to)
        val report = AgpCalculator.compute(emptyList(), from, to, zone)
        assertEquals(14.0, report.periodDays, 0.001)
        assertTrue(!report.periodTooShort)
    }

    @Test fun `ultimo dia hoje termina em agora`() {
        val now = ms(d(2026, 12, 7)) + 10 * 3_600_000L
        val (from, to) = rangeBounds(AgpDateRange(d(2026, 12, 1), d(2026, 12, 7)), now, zone)
        assertEquals(ms(d(2026, 12, 1)), from)
        assertEquals(now + 1, to)
    }

    @Test fun `um dia so`() {
        val now = ms(d(2026, 12, 7))
        val (from, to) = rangeBounds(AgpDateRange(d(2026, 10, 3), d(2026, 10, 3)), now, zone)
        assertEquals(ms(d(2026, 10, 3)), from)
        assertEquals(ms(d(2026, 10, 4)), to)
        assertEquals(1L, AgpDateRange(d(2026, 10, 3), d(2026, 10, 3)).days)
    }

    @Test fun `hoje logo depois da meia-noite nunca fica vazio`() {
        val now = ms(d(2026, 12, 7))
        val (from, to) = rangeBounds(AgpDateRange(d(2026, 12, 7), d(2026, 12, 7)), now - 1, zone)
        assertTrue(to > from)
    }

    @Test fun `dias contam as duas pontas`() {
        assertEquals(30L, AgpDateRange(d(2026, 11, 1), d(2026, 11, 30)).days)
        assertEquals(91L, AgpDateRange(d(2026, 9, 1), d(2026, 11, 30)).days)
    }

    @Test(expected = IllegalArgumentException::class) fun `fim antes do inicio recusa`() {
        AgpDateRange(d(2026, 11, 2), d(2026, 11, 1))
    }
}
