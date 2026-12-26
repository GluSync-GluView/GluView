package com.gluview.app.util

import com.gluview.app.data.sensor.SteadyOffset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class WallClockTest {
    private var wall = 1_790_000_000_000L
    private var up = 5_000L
    private fun pass(ms: Long) { wall += ms; up += ms }

    @Test fun `so o acerto da hora conta, nao o tempo que passa nem o acerto fino da rede`() {
        val clock = WallClock({ wall }, { up })
        pass(3 * 3_600_000L); assertEquals(0L, clock.jump())
        wall += 20_000L; assertEquals(0L, clock.jump())
        wall += 45_000L; assertEquals("acertos finos somados", 65_000L, clock.jump())
        assertEquals("uma vez só", 0L, clock.jump())
        pass(60_000L); wall -= 7_200_000L
        assertEquals(-7_200_000L, clock.jump())
    }

    @Test fun `inicio errado e a mesma diferenca tres vezes seguidas`() {
        val s = SteadyOffset()
        assertNull(s.observe(100, 3_600_000L)); assertNull(s.observe(101, 3_603_000L))
        assertEquals(3_598_000L, s.observe(102, 3_598_000L))
        assertNull("recomeça a contar", s.observe(103, 3_600_000L))
    }

    @Test fun `atraso de entrega nao move o inicio`() {
        val s = SteadyOffset()
        // Dez minutos guardados chegam juntos: a diferença cai um minuto a cada leitura.
        for (i in 0..9) assertNull(s.observe(200 + i, (10 - i) * 60_000L))
        // Diferença pequena é normal.
        for (i in 10..20) assertNull(s.observe(200 + i, 40_000L))
    }

    @Test fun `relogio atrasado tambem - e minuto pulado recomeca`() {
        val s = SteadyOffset()
        assertNull(s.observe(10, -7_200_000L)); assertNull(s.observe(11, -7_200_000L))
        assertNull("buraco de 30 min", s.observe(41, -7_200_000L))
        assertNull(s.observe(42, -7_200_000L))
        assertEquals(-7_200_000L, s.observe(43, -7_200_000L))
    }
}
