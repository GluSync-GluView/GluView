package com.gluview.app.domain.insights

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId
import kotlin.math.PI
import kotlin.math.cos

/** Plano 27, Bloco C — regra de quando mostrar (C3), faixas e comparação no resumo. */
class VariabilityExtrasTest {
    private val zone = ZoneId.of("America/Sao_Paulo")
    private val min = 60_000L
    private val day = 24 * 60 * min
    private val now = LocalDate.of(2026, 11, 28).atStartOfDay(zone).toInstant().toEpochMilli()

    /** Onda de período 6 h começando no vale: [base] − [amp] até [base] + [amp]. */
    private fun wave(fromMs: Long, days: Int, amp: Double, base: Double = 150.0) =
        (0 until days * 288).map { GlucosePoint(fromMs + it * 5 * min, base - amp * cos(2 * PI * it / 72.0)) }

    @Test fun `extras so com cobertura de 70 por cento e 7 dias`() {
        val pts = wave(now - 7 * day, 7, 60.0)
        val ok = VariabilityExtras.compute(pts, now - 7 * day, now, 100.0, zone)
        assertNotNull(ok)
        assertEquals(120.0, ok!!.mage.avg!!, 1.0)
        assertNull(VariabilityExtras.compute(pts, now - 7 * day, now, 69.9, zone))
        assertNull(VariabilityExtras.compute(pts, now - 6 * day, now, 100.0, zone))
    }

    @Test fun `faixas de risco de Kovatchev`() {
        assertEquals(RiskBand.MINIMAL, VariabilityExtras.lbgiBand(1.0))
        assertEquals(RiskBand.LOW, VariabilityExtras.lbgiBand(2.5))
        assertEquals(RiskBand.MODERATE, VariabilityExtras.lbgiBand(4.9))
        assertEquals(RiskBand.HIGH, VariabilityExtras.lbgiBand(5.1))
        assertEquals(RiskBand.LOW, VariabilityExtras.hbgiBand(4.4))
        assertEquals(RiskBand.MODERATE, VariabilityExtras.hbgiBand(9.0))
        assertEquals(RiskBand.HIGH, VariabilityExtras.hbgiBand(9.1))
    }

    @Test fun `resumo traz extras e julga menos oscilacao como melhor`() {
        // Anterior: oscila ±60 (MAGE ~120). Atual: ±30 (MAGE ~60), mesma média.
        val pts = wave(now - 14 * day, 7, 60.0) + wave(now - 7 * day, 7, 30.0)
        val s = PeriodComparison.compare(SummaryPeriod.D7, pts, 70.0, 180.0, now, zone)
        assertNotNull(s.extras)
        assertEquals(60.0, s.mage!!.current, 1.0)
        assertEquals(120.0, s.mage!!.previous!!, 1.0)
        assertEquals(Verdict.BETTER, s.mage!!.verdict)
        assertEquals(Verdict.BETTER, s.hbgi!!.verdict)
        assertTrue(s.lbgi!!.current < s.lbgi!!.previous!!)
    }

    @Test fun `sem cobertura nao mostra extras nem compara`() {
        // Atual com dados só em metade do tempo (uma leitura a cada 10 min) e anterior vazio.
        val half = wave(now - 7 * day, 7, 40.0).filterIndexed { i, _ -> i % 2 == 0 }
        val s = PeriodComparison.compare(SummaryPeriod.D7, half, 70.0, 180.0, now, zone)
        assertNotNull(s.current)
        assertNull(s.extras)
        assertNull(s.mage)
        assertNull(s.lbgi)
    }
}
