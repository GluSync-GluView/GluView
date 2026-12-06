package com.gluview.app.ui.screen.hourly

import com.gluview.app.ui.screen.hourly.HourlyGridViewModel.Companion.adjustRange
import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.YearMonth

/** 1.8.3 — o período de "Glicemias por horário" fica sempre entre 1 e 12 meses. */
class HourlyGridRangeTest {

    private fun ym(y: Int, m: Int) = YearMonth.of(y, m)

    @Test fun `periodo valido nao muda`() {
        assertEquals(Triple(ym(2026, 1), ym(2026, 12), false), adjustRange(ym(2026, 1), ym(2026, 12), changedFrom = true))
    }

    @Test fun `mais de 12 meses puxa o outro mes`() {
        assertEquals(Triple(ym(2025, 1), ym(2025, 12), true), adjustRange(ym(2025, 1), ym(2026, 12), changedFrom = true))
        assertEquals(Triple(ym(2026, 1), ym(2026, 12), true), adjustRange(ym(2025, 1), ym(2026, 12), changedFrom = false))
    }

    @Test fun `de depois de ate junta os dois no mes escolhido`() {
        assertEquals(Triple(ym(2026, 11), ym(2026, 11), false), adjustRange(ym(2026, 11), ym(2026, 5), changedFrom = true))
        assertEquals(Triple(ym(2026, 5), ym(2026, 5), false), adjustRange(ym(2026, 11), ym(2026, 5), changedFrom = false))
    }
}
