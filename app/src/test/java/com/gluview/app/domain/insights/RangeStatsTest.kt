package com.gluview.app.domain.insights

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RangeStatsTest {
    private val min = 60_000L
    private val t0 = 1_700_000_000_000L

    /** Uma leitura a cada [stepMin] minutos com os valores dados. */
    private fun series(vararg values: Double, stepMin: Int = 5, start: Long = t0) =
        values.mapIndexed { i, v -> GlucosePoint(start + i * stepMin * min, v) }

    @Test fun `hipo de 15 min seguidos conta um evento`() {
        // 3 leituras de 5 min abaixo = 15 min
        val pts = series(100.0, 65.0, 62.0, 60.0, 100.0, 100.0, 100.0, 100.0)
        val ev = RangeEvents.below(pts, 70.0)
        assertEquals(1, ev.size)
        assertEquals(60.0, ev[0].extremeMgDl, 0.0)
        assertEquals(15L, ev[0].durationMin)
    }

    @Test fun `hipo de 10 min nao conta`() {
        val pts = series(100.0, 65.0, 62.0, 100.0, 100.0, 100.0, 100.0)
        assertTrue(RangeEvents.below(pts, 70.0).isEmpty())
    }

    @Test fun `volta curta a faixa nao abre evento novo`() {
        // 15 min abaixo, 10 min acima (menos que 15), 15 min abaixo de novo = um evento só
        val pts = series(65.0, 64.0, 63.0, 80.0, 80.0, 64.0, 63.0, 62.0, 100.0, 100.0, 100.0, 100.0)
        assertEquals(1, RangeEvents.below(pts, 70.0).size)
    }

    @Test fun `volta de 15 min separa dois eventos`() {
        val pts = series(65.0, 64.0, 63.0, 80.0, 80.0, 80.0, 80.0, 64.0, 63.0, 62.0, 100.0, 100.0, 100.0, 100.0)
        assertEquals(2, RangeEvents.below(pts, 70.0).size)
    }

    @Test fun `buraco no sensor fecha o evento e nada e inventado`() {
        val a = series(65.0, 64.0)                       // 5 min abaixo... mais 5 = 10 min
        val b = series(63.0, 62.0, start = t0 + 60 * min) // depois de 1 h de buraco
        assertTrue(RangeEvents.below(a + b, 70.0).isEmpty())
    }

    @Test fun `estatisticas usam a faixa do perfil`() {
        val pts = series(60.0, 100.0, 150.0, 200.0, 260.0)
        val s = RangeStats.compute(pts, t0, t0 + 25 * min, 80.0, 160.0)!!
        assertEquals(5, s.count)
        assertEquals(154.0, s.meanMgDl, 0.001)
        assertEquals(40.0, s.tirPct, 0.001)   // 100 e 150
        assertEquals(20.0, s.tbrPct, 0.001)   // 60
        assertEquals(40.0, s.tarPct, 0.001)   // 200 e 260
        assertEquals(20.0, s.tar250Pct, 0.001)
        assertEquals(0.0, s.tbr54Pct, 0.001)
        assertEquals(3.31 + 0.02392 * 154.0, s.gmiPct, 0.0001)
    }

    @Test fun `sem leitura no intervalo devolve nulo`() {
        assertNull(RangeStats.compute(series(100.0), t0 + 10 * min, t0 + 20 * min, 70.0, 180.0))
    }

    @Test fun `cobertura conta blocos de 5 min e so ate agora`() {
        val day = 24 * 60 * min
        // Leituras de 5 em 5 min nas primeiras 6 h
        val pts = (0 until 72).map { GlucosePoint(t0 + it * 5 * min, 120.0) }
        val full = RangeStats.compute(pts, t0, t0 + day, 70.0, 180.0)!!
        assertEquals(25.0, full.coveragePct, 0.01)
        assertTrue(full.lowCoverage)
        // "Agora" = 6 h depois do início: o dia de hoje não fica com poucos dados
        val today = RangeStats.compute(pts, t0, t0 + day, 70.0, 180.0, nowMs = t0 + 6 * 60 * min)!!
        assertEquals(100.0, today.coveragePct, 0.01)
        assertFalse(today.lowCoverage)
    }
}
