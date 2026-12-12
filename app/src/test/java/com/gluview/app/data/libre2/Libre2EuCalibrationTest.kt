package com.gluview.app.data.libre2

import com.gluview.app.data.libre2.Libre2EuCalibrationEntry.Status
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.E
import kotlin.math.exp

/**
 * A calibração opcional do Juggluco no Libre 2 europeu ([Libre2EuCalibration]). Os valores esperados
 * vêm das fórmulas do Juggluco 11.5.7 (`calibrate/`), calculados à parte.
 */
class Libre2EuCalibrationTest {

    private val cal = Libre2EuCalibration

    private companion object {
        const val T0 = 1_700_000_000L
        const val DAY = 86_400L
    }

    /** Uma leitura por minuto de T0 até T0 + [minutes] min, todas em [mgdl]. */
    private fun steady(mgdl: Double, minutes: Int = 120) =
        (0..minutes).map { Libre2EuSensorPoint(T0 + it * 60L, mgdl) }

    /** Ponta de dedo [min] minutos depois de T0. */
    private fun stick(min: Int, mgdl: Double, excluded: Boolean = false) =
        Libre2EuFingerstick("s$min", T0 + min * 60L, mgdl, excluded)

    @Test fun `peso cai com a idade da ponta de dedo`() {
        assertEquals(1.0, cal.mkweight(0.0), 1e-12)
        assertEquals(2.0 / (1.0 + E), cal.mkweight(5.0 * DAY), 1e-9)          // ≈ 0,538 em 5 dias
        assertEquals(2.0 / (1.0 + E * E), cal.mkweight(10.0 * DAY), 1e-9)     // ≈ 0,238 em 10 dias
    }

    @Test fun `ponta de dedo alta pesa menos`() {
        assertEquals(0.9476, cal.reweight(100.0), 1e-3)
        assertTrue(cal.reweight(60.0) > cal.reweight(100.0))
        assertTrue(cal.reweight(100.0) > cal.reweight(200.0))
        assertTrue(cal.reweight(200.0) > cal.reweight(300.0))
    }

    @Test fun `moderacao puxa a reta para a identidade com pouco peso`() {
        assertEquals(1.0, cal.moderateA(1.5, 0.0), 1e-12)
        assertEquals(0.0, cal.moderateB(20.0, 0.0), 1e-12)
        assertEquals(1.5 - 0.5 * exp(-1.0), cal.moderateA(1.5, 2.4), 1e-12)
        assertEquals(1.5, cal.moderateA(1.5, 100.0), 1e-9)
        assertEquals(20.0, cal.moderateB(20.0, 100.0), 1e-9)
    }

    @Test fun `minimos quadrados ponderados acham a reta exata`() {
        val x = listOf(50.0, 100.0, 150.0)
        val y = x.map { 2 * it + 5 }
        val w = listOf(1.0, 2.0, 3.0)
        assertEquals(2.0, cal.getA(w, x, y), 1e-9)
        assertEquals(5.0, cal.getB(w, x, y), 1e-9)
    }

    @Test fun `desvio padrao divide pelo numero de valores`() {
        assertEquals(1.0, cal.sd(listOf(1.0, 3.0)), 1e-12)
        assertTrue(cal.sd(emptyList()).isNaN())
    }

    @Test fun `uma ponta de dedo vira uma razao moderada`() {
        val e = cal.evaluate(listOf(stick(30, 120.0)), steady(100.0), slope = true).single()
        assertEquals(Status.USED, e.status)
        assertEquals(100.0, e.sensorMgdl!!, 1e-9)
        val c = e.calibration!!
        val n = cal.reweight(120.0)                                // peso: agora (1) × ponta de dedo de 120
        assertEquals(T0 + 30 * 60L, c.timeSec)
        assertEquals(n, c.weight, 1e-9)
        assertEquals(1.2 - 0.2 * exp(-n / 2.4), c.a, 1e-9)         // reta pela origem (120/100), moderada
        assertEquals(0.0, c.b, 1e-9)
        assertTrue(c.a in 1.05..1.08)
    }

    @Test fun `sem mudar a inclinacao so desloca`() {
        val c = cal.evaluate(listOf(stick(30, 120.0)), steady(100.0), slope = false).single().calibration!!
        val n = cal.reweight(120.0)
        assertEquals(1.0, c.a, 0.0)
        assertEquals(20.0 * (1 - exp(-n / 2.4)), c.b, 1e-9)
    }

    @Test fun `leitura do sensor interpolada na hora da ponta de dedo`() {
        // Uma leitura a cada 2 min subindo 2 mg/dL; a ponta de dedo cai entre 120 e 122.
        val points = (0..30).map { Libre2EuSensorPoint(T0 + it * 120L, 100.0 + 2 * it) }
        val stick = Libre2EuFingerstick("a", T0 + 10 * 120L + 60L, 133.1)
        val e = cal.evaluate(listOf(stick), points, slope = true).single()
        assertEquals(Status.USED, e.status)
        assertEquals(121.0, e.sensorMgdl!!, 1e-9)
    }

    @Test fun `glicemia instavel nao calibra`() {
        val points = steady(100.0).map { if (it.timeSec == T0 + 33 * 60L) it.copy(mgdl = 115.0) else it }
        val e = cal.evaluate(listOf(stick(30, 120.0)), points, slope = true).single()
        assertEquals(Status.UNSTEADY, e.status)
        assertNull(e.calibration)
    }

    @Test fun `vizinha a 6 min ou mais nao conta como instavel`() {
        val points = steady(100.0).map { if (it.timeSec == T0 + 36 * 60L) it.copy(mgdl = 130.0) else it }
        assertEquals(Status.USED, cal.evaluate(listOf(stick(30, 120.0)), points, slope = true).single().status)
    }

    @Test fun `sem leitura perto da ponta de dedo`() {
        // Última leitura 5 min antes (o limite é 3 min) e nenhuma depois.
        val e = cal.evaluate(listOf(stick(35, 120.0)), steady(100.0, minutes = 30), slope = true).single()
        assertEquals(Status.NO_SENSOR, e.status)
        assertNull(e.calibration)
        assertEquals(Status.NO_SENSOR, cal.evaluate(listOf(stick(35, 120.0)), emptyList(), slope = true).single().status)
    }

    @Test fun `ponta de dedo antes da primeira leitura do sensor`() {
        val e = cal.evaluate(listOf(stick(-10, 120.0)), steady(100.0), slope = true).single()
        assertEquals(Status.BEFORE_SENSOR, e.status)
        assertNull(e.calibration)
    }

    @Test fun `sensor no limite da faixa nao calibra`() {
        val e = cal.evaluate(listOf(stick(30, 45.0)), steady(40.0), slope = true).single()
        assertEquals(Status.OUT_OF_RANGE, e.status)
        assertNull(e.calibration)
    }

    @Test fun `ponta de dedo ate 30 min antes de outra fica fora da conta`() {
        val near = cal.evaluate(listOf(stick(20, 150.0), stick(40, 110.0)), steady(100.0), slope = true)
        assertEquals(listOf(Status.USED, Status.USED), near.map { it.status })
        assertEquals(cal.reweight(110.0), near[1].calibration!!.weight, 1e-9)   // só a de 40 min

        val far = cal.evaluate(listOf(stick(5, 150.0), stick(45, 110.0)), steady(100.0), slope = true)
        val both = cal.mkweight(40 * 60.0) * cal.reweight(150.0) + cal.reweight(110.0)
        assertEquals(both, far[1].calibration!!.weight, 1e-9)
        assertTrue(far[1].calibration!!.a > near[1].calibration!!.a)          // a de 150 puxa para cima
    }

    @Test fun `ponta de dedo excluida nao entra`() {
        val e = cal.evaluate(listOf(stick(5, 150.0, excluded = true), stick(45, 110.0)), steady(100.0), slope = true)
        assertEquals(Status.EXCLUDED, e[0].status)
        assertNull(e[0].calibration)
        assertEquals(Status.USED, e[1].status)
        assertEquals(cal.reweight(110.0), e[1].calibration!!.weight, 1e-9)
    }

    @Test fun `mais nova rejeitada nao gera calibracao com as antigas`() {
        val points = steady(100.0).map { if (it.timeSec == T0 + 47 * 60L) it.copy(mgdl = 130.0) else it }
        val e = cal.evaluate(listOf(stick(5, 120.0), stick(45, 110.0)), points, slope = true)
        assertEquals(Status.USED, e[0].status)
        assertEquals(Status.UNSTEADY, e[1].status)
        assertNull(e[1].calibration)
        assertEquals(listOf(T0 + 5 * 60L), cal.calibrations(e).map { it.timeSec })
    }

    @Test fun `efeito da calibracao cai com o tempo`() {
        val c = Libre2EuCaliPara(timeSec = 1_000L, weight = 1.0, a = 1.1, b = -5.0)
        assertEquals(105.0, cal.calibrateValue(c, 1_000L, 100.0), 1e-9)
        assertEquals(105.0, cal.calibrateValue(c, 500L, 100.0), 1e-9)
        val w = 2.0 / (1.0 + E)
        assertEquals(w * 105.0 + (1 - w) * 100.0, cal.calibrateValue(c, 1_000L + 5 * DAY, 100.0), 1e-9)
    }

    @Test fun `leitura usa a ultima calibracao antes dela`() {
        val c1 = Libre2EuCaliPara(1_000L, 1.0, 1.1, 0.0)
        val c2 = Libre2EuCaliPara(2_000L, 1.0, 0.9, 0.0)
        val list = listOf(c1, c2)
        assertNull(cal.calibrate(list, 1_000L, 100.0))       // a da mesma hora ainda não vale
        assertEquals(cal.calibrateValue(c1, 2_000L, 100.0), cal.calibrate(list, 2_000L, 100.0)!!, 1e-12)
        assertEquals(cal.calibrateValue(c2, 2_500L, 100.0), cal.calibrate(list, 2_500L, 100.0)!!, 1e-12)
    }

    @Test fun `streaming depois da ponta de dedo sai calibrado`() {
        val calibrations = cal.calibrations(cal.evaluate(listOf(stick(30, 120.0)), steady(100.0), slope = true))
        assertEquals(106.4, cal.calibrate(calibrations, T0 + 31 * 60L, 100.0)!!, 0.1)
        assertNull(cal.calibrate(calibrations, T0 + 29 * 60L, 100.0))
    }
}
