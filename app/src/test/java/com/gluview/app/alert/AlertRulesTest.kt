package com.gluview.app.alert

import com.gluview.app.util.GlucoseUnit
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.util.Locale

/** Regras puras do motor de alertas (auditoria 28, A5). */
class AlertRulesTest {

    private val min = 60_000L
    private lateinit var savedLocale: Locale

    @Before fun saveLocale() { savedLocale = Locale.getDefault() }
    @After fun restoreLocale() { Locale.setDefault(savedLocale) }

    // ── Velocidade de queda ───────────────────────────────────────────────────────────────────

    @Test fun `queda constante da a inclinacao exata`() {
        val pts = (0..15).map { it * min to 150.0 - 2.0 * it }
        assertEquals(-2.0, AlertRules.slopePerMin(pts)!!, 1e-9)
    }

    @Test fun `ruido de sensor de 1 em 1 minuto nao vira queda rapida`() {
        // Glicemia parada em 100 com ruído de ±2 mg/dL alternado: as 2 últimas leituras davam
        // -4 mg/dL/min (98 depois de 102), e o alerta preditivo antigo tocava.
        val pts = (0..15).map { it * min to if (it % 2 == 0) 102.0 else 98.0 }
        val slope = AlertRules.slopePerMin(pts)!!
        assertTrue("inclinação $slope deveria ser perto de zero", kotlin.math.abs(slope) < 0.3)
        assertNull(AlertRules.minutesToReach(100.0, 70f, slope.takeIf { it < -0.5 }))
    }

    @Test fun `menos de 3 leituras nao preve nada`() {
        assertNull(AlertRules.slopePerMin(emptyList()))
        assertNull(AlertRules.slopePerMin(listOf(0L to 120.0, 10 * min to 100.0)))
    }

    @Test fun `janela curta demais nao preve nada`() {
        val pts = listOf(0L to 120.0, 1 * min to 118.0, 2 * min to 116.0)
        assertNull(AlertRules.slopePerMin(pts, minSpanMin = 8))
        assertNotNull(AlertRules.slopePerMin(pts, minSpanMin = 2))
    }

    @Test fun `ordem das leituras nao importa`() {
        val pts = (0..10).map { it * min to 140.0 - 1.5 * it }
        assertEquals(AlertRules.slopePerMin(pts)!!, AlertRules.slopePerMin(pts.reversed())!!, 1e-9)
    }

    @Test fun `leituras todas no mesmo instante nao dividem por zero`() {
        val pts = listOf(5 * min to 100.0, 5 * min to 101.0, 5 * min to 99.0)
        assertNull(AlertRules.slopePerMin(pts, minSpanMin = 0))
    }

    // ── Minutos até o alvo ────────────────────────────────────────────────────────────────────

    @Test fun `minutos ate a hipo`() {
        assertEquals(15, AlertRules.minutesToReach(100.0, 70f, -2.0))
        assertEquals(0, AlertRules.minutesToReach(70.5, 70f, -2.0))
    }

    @Test fun `subindo, parado ou ja abaixo nao avisa`() {
        assertNull(AlertRules.minutesToReach(100.0, 70f, 1.0))
        assertNull(AlertRules.minutesToReach(100.0, 70f, 0.0))
        assertNull(AlertRules.minutesToReach(100.0, 70f, null))
        assertNull(AlertRules.minutesToReach(70.0, 70f, -3.0))
        assertNull(AlertRules.minutesToReach(60.0, 70f, -3.0))
    }

    // ── Sem sinal ─────────────────────────────────────────────────────────────────────────────

    @Test fun `sem sinal a partir do limite`() {
        val now = 1_000 * min
        assertFalse(AlertRules.isWithoutSignal(now - 19 * min, now, 20))
        assertTrue(AlertRules.isWithoutSignal(now - 20 * min, now, 20))
        assertTrue(AlertRules.isWithoutSignal(now - 90 * min, now, 20))
    }

    @Test fun `sem leitura nenhuma nao conta como sem sinal`() {
        assertFalse(AlertRules.isWithoutSignal(0L, 1_000 * min, 20))
    }

    // ── Texto do valor ────────────────────────────────────────────────────────────────────────

    @Test fun `valor em mg_dL`() {
        assertEquals("72 mg/dL ↘ -5", AlertRules.valueText(GlucoseUnit.MG_DL, 72.0, "↘", -5))
        assertEquals("180 mg/dL ↗ +3", AlertRules.valueText(GlucoseUnit.MG_DL, 180.0, "↗", 3))
        assertEquals("95 mg/dL →", AlertRules.valueText(GlucoseUnit.MG_DL, 95.0, "→", 0))
        assertEquals("95 mg/dL", AlertRules.valueText(GlucoseUnit.MG_DL, 95.0, "", 0))
    }

    @Test fun `valor em mmol_L segue o idioma`() {
        Locale.setDefault(Locale.forLanguageTag("pt-BR"))
        assertEquals("4,0 mmol/L ↘ -0,3", AlertRules.valueText(GlucoseUnit.MMOL_L, 72.0, "↘", -5))
        Locale.setDefault(Locale.US)
        assertEquals("4.0 mmol/L ↘ -0.3", AlertRules.valueText(GlucoseUnit.MMOL_L, 72.0, "↘", -5))
    }
}
