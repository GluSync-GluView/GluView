package com.gluview.therapy

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TherapyCoreTest {
    @Test fun formatoInicial() = assertEquals(1, TherapyCore.FORMAT_VERSION)
}

class InsulinCurveTest {
    private val c = InsulinCurve(75.0, 5.0)

    @Test fun iobComecaEm1ETerminaEm0() {
        assertEquals(1.0, c.iobFraction(0.0), 1e-9)
        assertEquals(0.0, c.iobFraction(300.0), 1e-9)
        assertEquals(0.0, c.iobFraction(400.0), 1e-9)
    }

    @Test fun iobSoDesce() {
        var prev = 1.0
        for (t in 5..300 step 5) { val v = c.iobFraction(t.toDouble()); assertTrue("t=$t", v <= prev + 1e-12); prev = v }
    }

    @Test fun atividadeTemPicoNoPico() {
        val peak = (1..299).maxByOrNull { c.activity(it.toDouble()) }!!
        assertTrue("pico em $peak", peak in 70..80)
    }

    @Test fun integralDaAtividadeDaUmaUnidade() {
        val sum = (0 until 300).sumOf { c.activity(it + 0.5) }
        assertEquals(1.0, sum, 0.01)
    }

    @Test fun iobBateComAIntegralDaAtividade() {
        val absorbed = (0 until 120).sumOf { c.activity(it + 0.5) }
        assertEquals(1.0 - absorbed, c.iobFraction(120.0), 0.01)
    }

    @Test fun insulinaMaisRapidaAgeAntes() =
        assertTrue(InsulinCurve(45.0, 5.0).iobFraction(60.0) < c.iobFraction(60.0))
}

class ProfileTest {
    @Test fun blocosPorHorario() {
        val s = Schedule(listOf(Block(0, 40.0), Block(360, 50.0), Block(1320, 45.0)))
        assertEquals(40.0, s.at(0), 0.0); assertEquals(40.0, s.at(359), 0.0)
        assertEquals(50.0, s.at(360), 0.0); assertEquals(45.0, s.at(1439), 0.0)
    }

    @Test fun perfilPadraoValidoEProblemas() {
        assertTrue(TherapyProfile().problems().isEmpty())
        assertTrue(ProfileProblem.DIA_RANGE in TherapyProfile(diaHours = 4.0).problems())
        assertTrue(ProfileProblem.DIA_RANGE in TherapyProfile(diaHours = 10.0).problems())
        assertTrue(TherapyProfile(diaHours = 10.0, person = PersonType.PREGNANT).problems().isEmpty())
        assertTrue(ProfileProblem.TARGET_ORDER in TherapyProfile(targetLow = Schedule.single(130.0)).problems())
        assertTrue(ProfileProblem.IC_RANGE in TherapyProfile(ic = Schedule.single(1.0)).problems())
    }

    @Test fun bolusMaximoNuncaPassaDoLimiteFixo() {
        assertEquals(5.0, TherapyProfile(person = PersonType.CHILD, maxBolus = 30.0).effectiveMaxBolus, 0.0)
        assertEquals(8.0, TherapyProfile(person = PersonType.ADULT, maxBolus = 8.0).effectiveMaxBolus, 0.0)
    }

    @Test fun codecIdaEVoltaELixo() {
        val p = TherapyProfile(name = "Dia", person = PersonType.TEEN, isf = Schedule(listOf(Block(0, 40.0), Block(600, 55.5))),
            insulin = InsulinPreset.CUSTOM, customPeakMin = 60.0, penStep = 1.0, concentration = 2)
        assertEquals(p, ProfileCodec.decode(ProfileCodec.encode(p)))
        assertNull(ProfileCodec.decode("v=1\nname=x"))
        assertNull(ProfileCodec.decode(null))
    }
}

class OnBoardTest {
    private val now = 1_800_000_000_000L
    private val curve = InsulinCurve(75.0, 5.0)

    @Test fun iobSomaDoses() {
        val r = OnBoard.iob(listOf(Dose(now, 2.0), Dose(now - 300 * 60_000L, 5.0)), now, curve)
        assertEquals(2.0, r.iob, 1e-9)
    }

    @Test fun cobLinear() {
        val c = listOf(Carbs(now - 90 * 60_000L, 60.0))
        assertEquals(30.0, OnBoard.cob(c, now, 180), 1e-9)
        assertEquals(0.0, OnBoard.cob(c, now + 91 * 60_000L, 180), 1e-9)
        assertEquals(60.0, OnBoard.cob(listOf(Carbs(now + 60_000L, 60.0)), now, 180), 1e-9)
    }
}

class BolusCalculatorTest {
    private val now = 1_800_000_000_000L
    private val p = TherapyProfile(isf = Schedule.single(50.0), ic = Schedule.single(10.0),
        targetLow = Schedule.single(100.0), targetHigh = Schedule.single(120.0), penStep = 0.5, maxBolus = 10.0)
    private val warming = setOf(GlucoseBlock.SENSOR_WARMUP)
    private val unproven = setOf(GlucoseBlock.SENSOR_UNPROVEN)
    private fun calc(carbs: Double, bg: Double?, age: Int = 2, doses: List<Dose> = emptyList(), warm: Boolean = false, prof: TherapyProfile = p) =
        BolusCalculator.calculate(BolusInput(carbs, bg?.let { CurrentGlucose(it, age) }, blocks = if (warm) warming else emptySet()), prof, doses, emptyList(), now, 600)

    @Test fun soCarbo() { val r = calc(45.0, 110.0); assertEquals(4.5, r.suggestedUnits, 0.0); assertEquals(0.0, r.fromCorrection, 0.0) }

    @Test fun correcaoAcimaDoAlvo() {
        val r = calc(0.0, 220.0) // (220−120)/50 = 2
        assertEquals(2.0, r.fromCorrection, 1e-9); assertEquals(2.0, r.suggestedUnits, 0.0); assertEquals(120.0, r.target, 0.0)
    }

    @Test fun iobDescontado() {
        val r = calc(30.0, 110.0, doses = listOf(Dose(now, 1.0)))
        assertEquals(2.0, r.suggestedUnits, 0.0)
    }

    @Test fun glicemiaBaixaNuncaSugereInsulina() {
        val r = calc(60.0, 65.0)
        assertEquals(0.0, r.suggestedUnits, 0.0)
        assertTrue(BolusWarning.LOW_GLUCOSE_NO_INSULIN in r.warnings)
    }

    @Test fun abaixoDoAlvoComIobPedeCarbo() {
        val r = calc(0.0, 90.0, doses = listOf(Dose(now, 1.0)))
        assertEquals(0.0, r.suggestedUnits, 0.0)
        assertTrue(r.carbsNeededG > 10.0)
        assertTrue(BolusWarning.MORE_CARBS_SUGGESTED in r.warnings)
    }

    @Test fun semGlicemiaNaContaNaoDizQuantoCarboFalta() {
        val active = listOf(Dose(now, 3.0))
        fun needed(g: CurrentGlucose?, blocks: Set<GlucoseBlock> = emptySet(), useBg: Boolean = true) = BolusCalculator.calculate(
            BolusInput(0.0, g, useBgCorrection = useBg, blocks = blocks), p, active, emptyList(), now, 600)
        assertTrue(needed(CurrentGlucose(110.0, 1)).carbsNeededG > 10.0)
        val blind = listOf(needed(null), needed(CurrentGlucose(110.0, 20)), needed(CurrentGlucose(110.0, 1), warming),
            needed(CurrentGlucose(110.0, 1), useBg = false))
        for (r in blind) { assertEquals(0.0, r.carbsNeededG, 0.0); assertFalse(BolusWarning.MORE_CARBS_SUGGESTED in r.warnings) }
    }

    @Test fun quedaRapidaPertoDaBaixaAvisa() {
        fun warns(mgDl: Double, delta15: Double?, blocks: Set<GlucoseBlock> = emptySet()) = BolusWarning.FALLING_FAST in BolusCalculator.calculate(
            BolusInput(30.0, CurrentGlucose(mgDl, 1, delta15), blocks = blocks), p, emptyList(), emptyList(), now, 600).warnings
        assertTrue(warns(71.0, -45.0)); assertTrue(warns(100.0, -30.0))
        assertFalse("devagar", warns(100.0, -15.0)); assertFalse("estável", warns(75.0, 0.0)); assertFalse(warns(75.0, null)); assertFalse(warns(75.0, 20.0))
        assertFalse("já baixa: o aviso é o outro", warns(70.0, -45.0)); assertFalse("fora da conta", warns(80.0, -45.0, warming))
    }

    @Test fun glicemiaVelhaOuAusenteOuAquecendoSemCorrecao() {
        assertEquals(setOf(GlucoseBlock.OLD), calc(0.0, 250.0, age = 20).blocks)
        assertEquals(0.0, calc(0.0, 250.0, age = 20).suggestedUnits, 0.0)
        assertTrue(BolusWarning.NO_GLUCOSE in calc(30.0, null).warnings)
        assertEquals(3.0, calc(30.0, null).suggestedUnits, 0.0)
        assertEquals(warming, calc(0.0, 250.0, warm = true).blocks)
    }

    @Test fun aquecendoTiraSoACorrecao() {
        val normal = calc(30.0, 220.0)
        assertEquals(5.0, normal.suggestedUnits, 0.0); assertTrue(normal.blocks.isEmpty())
        val warm = calc(30.0, 220.0, warm = true)
        assertEquals(0.0, warm.fromCorrection, 0.0); assertEquals(3.0, warm.suggestedUnits, 0.0)
        assertEquals(warming, warm.blocks); assertTrue(warm.warnings.isEmpty())
        // Carbo e insulina ativa continuam na conta; a tendência sai junto com a correção.
        assertEquals(2.0, calc(30.0, 220.0, doses = listOf(Dose(now, 1.0)), warm = true).suggestedUnits, 0.0)
        val trend = BolusCalculator.calculate(BolusInput(0.0, CurrentGlucose(110.0, 2, 50.0), useTrend = true, blocks = warming),
            p, emptyList(), emptyList(), now, 600)
        assertEquals(0.0, trend.fromTrend, 0.0)
    }

    @Test fun sensorEmTesteTiraACorrecaoETendencia() {
        val r = BolusCalculator.calculate(BolusInput(30.0, CurrentGlucose(220.0, 2, 50.0), useTrend = true, blocks = unproven),
            p, emptyList(), emptyList(), now, 600)
        assertEquals(0.0, r.fromCorrection, 0.0); assertEquals(0.0, r.fromTrend, 0.0)
        assertEquals(3.0, r.suggestedUnits, 0.0)
        assertEquals(unproven, r.blocks); assertTrue(r.warnings.isEmpty())
    }

    @Test fun aquecendoComGlicemiaBaixaTambemNaoSugereInsulina() {
        val r = calc(60.0, 65.0, warm = true)
        assertEquals(0.0, r.suggestedUnits, 0.0)
        assertEquals(warming, r.blocks); assertEquals(setOf(BolusWarning.LOW_GLUCOSE_NO_INSULIN), r.warnings)
        // Sem medição nova, a baixa continua valendo mesmo com a leitura velha.
        assertEquals(0.0, calc(60.0, 65.0, age = 20, warm = true).suggestedUnits, 0.0)
    }

    private fun meal(sensor: CurrentGlucose?, finger: CurrentGlucose?) = BolusCalculator.calculate(
        BolusInput(60.0, sensor, fingerstick = finger), p, emptyList(), emptyList(), now, 600)

    @Test fun baixaDeMeiaHoraAtrasAindaImpedeAInsulina() {
        for (age in listOf(16, 30, 60)) {
            val r = meal(CurrentGlucose(62.0, age), null)
            assertEquals("$age min", 0.0, r.suggestedUnits, 0.0)
            assertEquals("$age min", setOf(GlucoseBlock.OLD), r.blocks); assertEquals("$age min", setOf(BolusWarning.LOW_GLUCOSE_NO_INSULIN), r.warnings)
        }
        // Passada uma hora ninguém sabe mais nada: só o carboidrato, com o aviso de glicemia velha.
        val after = meal(CurrentGlucose(62.0, 61), null)
        assertEquals(6.0, after.suggestedUnits, 0.0)
        assertEquals(setOf(GlucoseBlock.OLD), after.blocks); assertTrue(after.warnings.isEmpty())
    }

    @Test fun limiteDaBaixaEhSetenta() {
        assertEquals(0.0, meal(CurrentGlucose(70.0, 30), null).suggestedUnits, 0.0)
        assertEquals(6.0, meal(CurrentGlucose(71.0, 30), null).suggestedUnits, 0.0)
    }

    @Test fun pontaDeDedoMaisNovaMandaNaBaixa() {
        // Sensor mudo desde a baixa e a pessoa mediu no dedo: já passou.
        assertEquals(6.0, meal(CurrentGlucose(62.0, 40), CurrentGlucose(110.0, 5)).suggestedUnits, 0.0)
        // O contrário: o dedo mostrou a baixa que o sensor não viu.
        assertEquals(0.0, meal(CurrentGlucose(110.0, 40), CurrentGlucose(60.0, 20)).suggestedUnits, 0.0)
        assertEquals(0.0, meal(null, CurrentGlucose(60.0, 20)).suggestedUnits, 0.0)
        // Ponta de dedo boa, mas de antes da baixa do sensor, não libera nada.
        assertEquals(0.0, meal(CurrentGlucose(62.0, 5), CurrentGlucose(110.0, 40)).suggestedUnits, 0.0)
        // Dedo baixo há 10 min e sensor bom agora: o sensor atrasa, então o dedo vale. Depois de 15 min, vale o sensor.
        assertEquals(0.0, meal(CurrentGlucose(110.0, 1), CurrentGlucose(60.0, 10)).suggestedUnits, 0.0)
        assertEquals(6.0, meal(CurrentGlucose(110.0, 1), CurrentGlucose(60.0, 20)).suggestedUnits, 0.0)
    }

    @Test fun sensorEmTesteAcusaABaixaMasNaoDesmenteADoDedo() {
        fun units(sensor: Double, sensorAge: Int, finger: CurrentGlucose?) = BolusCalculator.calculate(
            BolusInput(60.0, CurrentGlucose(sensor, sensorAge), blocks = unproven, fingerstick = finger), p, emptyList(), emptyList(), now, 600).suggestedUnits
        assertEquals("dedo baixo há 40 min, sensor em teste diz que passou", 0.0, units(130.0, 1, CurrentGlucose(60.0, 40)), 0.0)
        assertEquals("a baixa do sensor em teste conta", 0.0, units(62.0, 5, null), 0.0)
        assertEquals("e o dedo mais novo a desmente", 6.0, units(62.0, 30, CurrentGlucose(110.0, 3)), 0.0)
        assertEquals("passada uma hora não conta mais", 6.0, units(130.0, 1, CurrentGlucose(60.0, 61)), 0.0)
        assertEquals(6.0, units(130.0, 1, null), 0.0)
    }

    @Test fun comSensorEmTesteODedoEOSensorDeAntesValemCadaUmPelaSuaRegra() {
        fun units(finger: CurrentGlucose?, before: CurrentGlucose?) = BolusCalculator.calculate(BolusInput(45.0, CurrentGlucose(95.0, 2),
            blocks = unproven, fingerstick = finger, trustedSensor = before), p, emptyList(), emptyList(), now, 600).suggestedUnits
        // O sensor de antes atrasa: dizer 110 dois minutos depois do dedo em 55 não desmente o dedo.
        assertEquals(0.0, units(CurrentGlucose(55.0, 10), CurrentGlucose(110.0, 8)), 0.0)
        assertEquals("o de antes viu a baixa", 0.0, units(null, CurrentGlucose(60.0, 20)), 0.0)
        assertEquals("e viu que passou", 4.5, units(CurrentGlucose(60.0, 40), CurrentGlucose(110.0, 20)), 0.0)
        assertEquals("o dedo de agora desmente", 4.5, units(CurrentGlucose(115.0, 3), CurrentGlucose(60.0, 20)), 0.0)
    }

    @Test fun qualquerMotivoTiraACorrecaoENaoDesmenteABaixa() {
        for (b in GlucoseBlock.entries) {
            fun units(sensor: Double, before: CurrentGlucose?, carbs: Double = 30.0) = BolusCalculator.calculate(BolusInput(carbs,
                CurrentGlucose(sensor, 2, 40.0), useTrend = true, blocks = setOf(b), trustedSensor = before), p, emptyList(), emptyList(), now, 600)
            val r = units(220.0, null)
            assertEquals("$b", 3.0, r.suggestedUnits, 0.0); assertEquals("$b", setOf(b), r.blocks)
            assertEquals("$b: a baixa que ele mostra conta", 0.0, units(60.0, null).suggestedUnits, 0.0)
            // Leitura só velha é do mesmo sensor de sempre: quem cuida dela é a regra dos 60 min.
            if (b != GlucoseBlock.OLD) assertEquals("$b: a baixa de antes continua", 0.0, units(130.0, CurrentGlucose(60.0, 20)).suggestedUnits, 0.0)
        }
        // Sem motivo nenhum, a leitura boa de agora diz que a baixa passou.
        assertEquals(3.0, BolusCalculator.calculate(BolusInput(30.0, CurrentGlucose(110.0, 2), trustedSensor = CurrentGlucose(60.0, 20)),
            p, emptyList(), emptyList(), now, 600).suggestedUnits, 0.0)
    }

    @Test fun calibracaoNaoEscondeABaixaDoSensor() {
        fun of(calibrated: Double, sensor: Double?) = meal(CurrentGlucose(calibrated, 2, sensorMgDl = sensor), null)
        val hidden = of(84.0, 66.0)
        assertEquals(0.0, hidden.suggestedUnits, 0.0)
        assertEquals(setOf(BolusWarning.LOW_GLUCOSE_NO_INSULIN, BolusWarning.LOW_BEFORE_CALIBRATION), hidden.warnings)
        assertEquals("a calibração acusa a baixa sozinha", setOf(BolusWarning.LOW_GLUCOSE_NO_INSULIN), of(66.0, 84.0).warnings)
        assertTrue("os dois acima de 70", of(110.0, 90.0).suggestedUnits > 0.0)
    }

    @Test fun arredondaParaBaixoELimita() {
        val r = calc(47.0, 110.0) // 4,7 → 4,5
        assertEquals(4.5, r.suggestedUnits, 0.0); assertTrue(BolusWarning.ROUNDED_DOWN in r.warnings)
        val big = calc(200.0, 110.0)
        assertEquals(10.0, big.suggestedUnits, 0.0); assertTrue(BolusWarning.CAPPED_AT_MAX in big.warnings)
        val child = calc(200.0, 110.0, prof = p.copy(person = PersonType.CHILD, maxBolus = 20.0))
        assertEquals(5.0, child.suggestedUnits, 0.0)
    }

    @Test fun perfilInvalidoNaoCalcula() {
        val r = calc(50.0, 200.0, prof = p.copy(diaHours = 3.0))
        assertEquals(setOf(BolusWarning.PROFILE_INVALID), r.warnings); assertEquals(0.0, r.suggestedUnits, 0.0)
    }
}

class PredictionTest {
    private val now = 1_800_000_000_000L
    private val p = TherapyProfile()

    @Test fun semInsulinaNemCarboEEstavelFicaIgual() {
        val r = Prediction.predict(now, 120.0, 0.0, p, 600, emptyList(), emptyList())
        assertEquals(36, r.iob.size)
        assertEquals(120.0, r.iob.last().mgDl, 1e-6)
    }

    @Test fun insulinaDerrubaECarboSobe() {
        val ins = Prediction.predict(now, 150.0, 0.0, p, 600, listOf(Dose(now, 2.0)), emptyList())
        assertTrue(ins.iob.last().mgDl < 150.0 - 80.0) // 2 U × 50 = 100 mg/dL ao longo do DIA (parte em 3 h)
        val both = Prediction.predict(now, 150.0, 0.0, p, 600, listOf(Dose(now, 2.0)), listOf(Carbs(now, 20.0)))
        assertTrue(both.cob.last().mgDl > ins.iob.last().mgDl)
        assertFalse(both.low.zip(both.high).any { (l, h) -> l.mgDl > h.mgDl })
    }

    @Test fun refeicaoComBolusNaoAssusta() {
        // 4,5 U para 45 g (IC 10): a curva só-insulina despenca, mas a faixa (com carbo) não.
        val r = Prediction.predict(now, 120.0, 0.0, p, 600, listOf(Dose(now, 4.5)), listOf(Carbs(now, 45.0)))
        assertTrue(r.iob.minOf { it.mgDl } < 60.0)
        assertTrue(r.low.minOf { it.mgDl } > 80.0)
    }

    @Test fun calculadoraLogoDepoisDeComerNaoPedeCarbo() {
        val r = BolusCalculator.calculate(BolusInput(0.0, CurrentGlucose(120.0, 1)), p,
            listOf(Dose(now, 4.5)), listOf(Carbs(now, 45.0)), now + 60_000L, 600)
        assertTrue(r.carbsNeededG < 1.0)
        assertEquals(0.0, r.fromCob, 0.0) // COB fora da dose por padrão (como no AAPS)
    }

    @Test fun mesmaRefeicaoDigitadaDeNovoNaoDobraPorPadrao() {
        // A refeição de 45 g já está no diário e a pessoa digita 45 g de novo na calculadora.
        val r = BolusCalculator.calculate(BolusInput(45.0, CurrentGlucose(110.0, 1)), p, emptyList(), listOf(Carbs(now, 45.0)), now, 600)
        assertEquals(4.5, r.suggestedUnits, 0.0)
    }

    @Test fun previsaoNaoPassaDoLimiteDoSensor() {
        val r = Prediction.predict(now, 80.0, -6.0, p, 600, listOf(Dose(now, 5.0)), emptyList())
        assertTrue(r.low.all { it.mgDl >= 39.0 })
    }
}
