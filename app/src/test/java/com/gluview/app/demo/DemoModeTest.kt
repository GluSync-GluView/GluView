package com.gluview.app.demo

import com.gluview.app.domain.insights.GlucosePoint
import com.gluview.app.domain.insights.RangeStats
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId

class DemoModeTest {
    @After fun reset() = DemoMode.setForTest(false)

    @Test fun `fora da demonstracao usa os arquivos de sempre`() {
        DemoMode.setForTest(false)
        assertFalse(DemoMode.isRuntime)
        assertEquals("gluview.db", DemoMode.dbName)
        assertEquals("gluview_prefs", DemoMode.prefsName)
        assertEquals("gluview_secure_prefs", DemoMode.securePrefsName)
    }

    @Test fun `na demonstracao banco preferencias e tokens sao outros`() {
        DemoMode.setForTest(true)
        assertTrue(DemoMode.active)
        assertTrue(DemoMode.isRuntime)
        assertEquals(DemoMode.DB_NAME_DEMO, DemoMode.dbName)
        assertEquals(DemoMode.PREFS_NAME_DEMO, DemoMode.prefsName)
        assertEquals(DemoMode.SECURE_PREFS_NAME_DEMO, DemoMode.securePrefsName)
        // Nenhum nome da demonstração pode coincidir com o dos dados reais.
        assertTrue(setOf(DemoMode.DB_NAME, DemoMode.PREFS_NAME, DemoMode.SECURE_PREFS_NAME)
            .intersect(setOf(DemoMode.dbName, DemoMode.prefsName, DemoMode.securePrefsName)).isEmpty())
    }

    @Test fun `a nuvem da demonstracao nunca e um endereco real`() {
        assertTrue(DemoMode.BASE_URL.endsWith(".invalid"))
        assertTrue(DemoMode.EMAIL.endsWith(".invalid"))
    }

    @Test fun `45 dias da curva ficticia tem dias bons, de atencao e com hipo`() {
        val zone = ZoneId.of("America/Sao_Paulo")
        val first = LocalDate.of(2026, 10, 1)
        val days = (0 until 45).map { first.plusDays(it.toLong()) }
        val stats = days.map { d ->
            val from = d.atStartOfDay(zone).toInstant().toEpochMilli()
            val to = d.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()
            val pts = DemoGlucose.serie(from, to - 1, zone).map { (t, v) -> GlucosePoint(t, v) }
            RangeStats.compute(pts, from, to, 70.0, 180.0)!!
        }
        assertTrue("sem dia com 70% ou mais na meta", stats.count { it.tirPct >= 70 } >= 25)
        assertTrue("sem dia de atenção", stats.any { it.tirPct < 70 })
        assertTrue("sem dia com hipo", stats.count { it.hasHypo } >= 5)
        assertTrue(stats.all { it.minMgDl >= DemoGlucose.MIN_MGDL && it.maxMgDl <= DemoGlucose.MAX_MGDL })
    }
}
