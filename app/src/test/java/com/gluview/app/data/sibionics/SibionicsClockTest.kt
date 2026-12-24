package com.gluview.app.data.sibionics

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** O índice é a idade do sensor em minutos; o relógio descobre de quando ela conta (item 7 da auditoria). */
class SibionicsClockTest {
    private val now = 1_790_000_000_000L
    private val min = 60_000L

    @Test fun `sensor novo comeca na primeira leitura`() {
        val c = SibionicsClock()
        c.observe(1, 0, now)
        assertEquals(now - min, c.startMs)
    }

    @Test fun `sensor de 5 dias que diz quanto falta acerta no primeiro pacote`() {
        val c = SibionicsClock()
        c.observe(16, 7200 - 16, now)
        assertEquals(now - 7200 * min, c.startMs)
    }

    @Test fun `sem saber quanto falta so confia quando o indice anda no ritmo do relogio`() {
        val c = SibionicsClock()
        var t = now
        for (i in 16..7200 step 16) { c.observe(i, null, t); t += 200; assertEquals("histórico $i", 0L, c.startMs) }
        c.observe(7202, null, t + min)
        assertEquals("ainda não: pulou 2 em 1 minuto", 0L, c.startMs)
        c.observe(7203, null, t + 2 * min)
        assertTrue("erro de até 1 min", kotlin.math.abs(c.startMs - (t + 2 * min - 7203 * min)) <= 1_000)
    }

    @Test fun `sem confirmacao em 10 minutos usa a melhor estimativa`() {
        val c = SibionicsClock()
        c.observe(100, null, now); c.observe(300, null, now + 5 * min); assertEquals(0L, c.startMs)
        c.observe(305, null, now + 10 * min)
        assertEquals("o teto mais apertado", now + 5 * min - 300 * min, c.startMs)
    }

    @Test fun `campo absurdo e ignorado`() {
        val c = SibionicsClock()
        c.observe(100, 0xFFFF, now); assertEquals(0L, c.startMs)
        c.observe(101, 0xFFFF, now + min); assertEquals(now - 100 * min, c.startMs)
    }

    @Test fun `inicio salvo errado em dias e corrigido de uma vez`() {
        val c = SibionicsClock(now - 16 * min)
        c.observe(7200, 0, now)
        assertEquals(now - 7200 * min, c.startMs)
    }

    @Test fun `atraso de entrega e historico nao empurram o inicio para a frente`() {
        val start = now - 5000 * min
        val c = SibionicsClock(start)
        c.observe(4800, 200, now); c.observe(4816, 184, now + 300); c.observe(5000, 0, now + 40_000)
        assertEquals(start, c.startMs)
    }

    @Test fun `relogio do celular atrasado ao fixar o inicio volta ao certo depois de dois minutos ao vivo`() {
        val c = SibionicsClock(now - 5000 * min - 60 * min) // fixado com o celular 1 h atrasado
        c.observe(5000, 0, now); assertEquals("um pacote só não basta", now - 5060 * min, c.startMs)
        c.observe(5001, 0, now + min)
        assertEquals(now - 5000 * min, c.startMs)
    }

    @Test fun `nenhuma leitura fica no futuro`() {
        val rnd = java.util.Random(7)
        repeat(200) {
            val start = now - rnd.nextInt(20_000) * min
            val c = SibionicsClock()
            var t = start + (1 + rnd.nextInt(20_000)) * min; var i = 1
            while (i * min + start <= t) {
                val live = ((t - start) / min).toInt(); val last = minOf(i + 15, live)
                c.observe(last, live - last, t)
                assertTrue(c.startMs + last * min <= t)
                assertTrue("no máximo 1 min de atraso", c.startMs - start in 0..min)
                i = last + 1; t += if (last == live) min + rnd.nextInt(3000) - 1500 else 150L + rnd.nextInt(200)
                if (live > 20_000 || i > live + 1) break
            }
        }
    }
}
