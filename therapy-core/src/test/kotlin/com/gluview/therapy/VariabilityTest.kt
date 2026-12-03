package com.gluview.therapy

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.ZoneOffset
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

/**
 * Plano 27, Bloco C. Oráculo: dados de exemplo e saídas do pacote R iglu (GPL-2+), em
 * src/test/resources/iglu/ — `example_data_5_subject` (5 pessoas, CGM a cada 5 min, fuso EST) e
 * `mage_ground_truth.csv` (iglu::mage com short_ma=5, long_ma=32, inter_gap=45, max_gap=180 nos 18
 * trechos "JHU" de manual_calculations.csv, linhas start..end do conjunto completo).
 */
class VariabilityTest {
    private val est = ZoneOffset.ofHours(-5)

    private data class Row(val subject: Int, val point: RPoint)

    private val ex5: List<Row> by lazy {
        javaClass.getResourceAsStream("/iglu/example_data_5_subject.csv")!!.bufferedReader().readLines().drop(1).map {
            val c = it.split(',')
            Row(c[0].toInt(), RPoint(c[1].toLong() * 1000, c[2].toDouble()))
        }
    }

    private fun subject(s: Int) = ex5.filter { it.subject == s }.map { it.point }

    @Test fun mageBateComIgluNos18Trechos() {
        val lines = javaClass.getResourceAsStream("/iglu/mage_ground_truth.csv")!!.bufferedReader().readLines().drop(1)
        assertEquals(18, lines.size)
        var worst = 0.0
        val report = StringBuilder()
        for (line in lines) {
            val c = line.split(',')
            val (start, end) = c[1].toInt() to c[2].toInt()
            val expPlus = c[3].toDouble()
            val expMinus = c[4].toDouble()
            val expAvg = c[5].toDouble()
            val slice = ex5.subList(start - 1, end).map { it.point } // R: linhas start:end (1-based, inclusivas)
            val m = Variability.mage(slice, est)
            val got = listOf(m.plus, m.minus, m.avg)
            val exp = listOf(expPlus, expMinus, expAvg)
            report.append("trecho ${c[0]}: esperado $exp, obtido $got\n")
            for (k in 0..2) {
                val g = got[k] ?: Double.NaN
                worst = maxOf(worst, abs(g - exp[k]).takeIf { !it.isNaN() } ?: Double.POSITIVE_INFINITY)
            }
        }
        println(report)
        println("maior diferença: $worst mg/dL")
        assertTrue("diferença $worst > 0,5 mg/dL\n$report", worst <= 0.5)
    }

    @Test fun lbgiHbgiAdrrBatemComFormulaOriginal() {
        // Esperados calculados à parte com a forma original de Kovatchev, 10·(1,509·f)², e dia no fuso EST.
        val exp = mapOf(
            1 to Triple(0.432052, 1.807362, 15.101109),
            2 to Triple(0.004642, 16.194478, 33.944115),
            3 to Triple(0.142289, 5.108316, 28.314711),
            4 to Triple(0.356219, 1.865801, 13.777239),
            5 to Triple(0.194597, 8.895929, 35.764042),
        )
        for ((s, e) in exp) {
            val p = subject(s)
            assertEquals("LBGI $s", e.first, Variability.lbgi(p)!!, e.first * 1e-3 + 1e-6)
            assertEquals("HBGI $s", e.second, Variability.hbgi(p)!!, e.second * 1e-3)
            assertEquals("ADRR $s", e.third, Variability.adrr(p, est)!!, e.third * 1e-3)
        }
    }

    @Test fun bgiCasosSimples() {
        assertNull(Variability.lbgi(emptyList()))
        assertNull(Variability.hbgi(emptyList()))
        assertNull(Variability.adrr(emptyList(), est))
        // 112,5 mg/dL é o centro da escala simétrica: risco ~0 nos dois lados.
        val center = listOf(RPoint(0, 112.5))
        assertEquals(0.0, Variability.lbgi(center)!!, 1e-3)
        assertEquals(0.0, Variability.hbgi(center)!!, 1e-3)
        // Só baixas: HBGI zero; só altas: LBGI zero.
        val lows = List(10) { RPoint(it * 300_000L, 60.0) }
        val highs = List(10) { RPoint(it * 300_000L, 250.0) }
        assertEquals(0.0, Variability.hbgi(lows)!!, 0.0)
        assertTrue(Variability.lbgi(lows)!! > 5)
        assertEquals(0.0, Variability.lbgi(highs)!!, 0.0)
        assertTrue(Variability.hbgi(highs)!! > 5)
    }

    /** Onda que começa no vale (150 − amp), sobe até 150 + amp e volta, uma leitura a cada 5 min. */
    private fun sine(hours: Int, amp: Double, periodH: Double, startMs: Long = 1_700_000_000_000L) =
        List(hours * 12) { k -> RPoint(startMs + k * 300_000L, 150.0 - amp * cos(2 * PI * k / (periodH * 12))) }

    @Test fun mageDeSenoideEPicoAVale() {
        // Amplitude 60 (vale 90, pico 210) e período de 6 h: MAGE ≈ 120 nos dois sentidos.
        val m = Variability.mage(sine(48, 60.0, 6.0), ZoneOffset.UTC)
        assertNotNull(m.avg)
        assertEquals(120.0, m.avg!!, 1.0)
        assertEquals(120.0, m.plus!!, 1.0)
        assertEquals(120.0, m.minus!!, 1.0)
        // Começando no meio da subida, o iglu também conta as meias excursões das pontas (150 → 210 no
        // início, 90 → ~145 no fim) e a média cai bem abaixo de 120. Comportamento da referência, mantido.
        val half = List(48 * 12) { k -> RPoint(1_700_000_000_000L + k * 300_000L, 150.0 + 60.0 * sin(2 * PI * k / 72.0)) }
        assertTrue(Variability.mage(half, ZoneOffset.UTC).plus!! < 110.0)
    }

    @Test fun mageSemValorQuandoNaoDa() {
        val none = Mage(null, null, null)
        assertEquals(none, Variability.mage(emptyList(), ZoneOffset.UTC))
        // Menos de 32 pontos na grade (2 h).
        assertEquals(none, Variability.mage(sine(2, 60.0, 1.0), ZoneOffset.UTC))
        // Glicemia parada: sem variação (DP < 1).
        val flat = List(200) { RPoint(1_700_000_000_000L + it * 300_000L, 110.0) }
        assertEquals(none, Variability.mage(flat, ZoneOffset.UTC))
    }

    @Test fun buracoGrandeSeparaTrechosEPesaPelaDuracao() {
        // Dois blocos de 24 h com amplitudes diferentes separados por 6 h sem leitura: cada trecho tem
        // sua MAGE e o total é a média ponderada pela duração (iguais aqui) ≈ (120 + 60) / 2.
        val a = sine(24, 60.0, 6.0)
        val gapStart = a.last().atMs + 6 * 3_600_000L
        val b = sine(24, 30.0, 6.0, startMs = gapStart)
        val m = Variability.mage(a + b, ZoneOffset.UTC)
        assertEquals(90.0, m.avg!!, 1.5)
        // Sem o buraco grande (só 30 min), não há interpolação além de 45 min mas o traçado é um só.
        val b2 = sine(24, 30.0, 6.0, startMs = a.last().atMs + 30 * 60_000L)
        assertNotNull(Variability.mage(a + b2, ZoneOffset.UTC).avg)
    }

    @Test fun extrasPorDiaESemanaSoComCobertura() {
        // 8 dias completos a partir de uma segunda 00:00 UTC; o 9º dia só com 6 h de leituras.
        val monday = java.time.LocalDate.of(2026, 11, 16).atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()
        val full = sine(8 * 24, 60.0, 6.0, startMs = monday)
        val partial = sine(6, 60.0, 6.0, startMs = monday + 8 * 86_400_000L)
        val daily = Reports.daily(full + partial, RLimits(), ZoneOffset.UTC)
        assertEquals(9, daily.size)
        assertEquals(120.0, daily[0].extras!!.mage!!, 1.0)
        assertTrue(daily[0].extras!!.lbgi > 0)
        assertNull(daily[8].extras) // 25% do dia: sem extras
        val weekly = Reports.weekly(full + partial, RLimits(), ZoneOffset.UTC)
        assertNotNull(weekly[0].extras)
        assertNull(weekly[1].extras) // segunda semana com só 1,25 dia
        // CSV: extra sem valor sai como célula vazia.
        assertEquals("a;b\n1.0;", Reports.csv(listOf("a", "b"), listOf(listOf(1.0, null))))
    }

    @Test fun leiturasForaDeOrdemERepetidas() {
        val s = sine(24, 60.0, 6.0)
        val shuffled = s.shuffled(java.util.Random(7)) + s.take(10) // repetidas no mesmo instante
        assertEquals(Variability.mage(s, ZoneOffset.UTC), Variability.mage(shuffled, ZoneOffset.UTC))
    }
}
