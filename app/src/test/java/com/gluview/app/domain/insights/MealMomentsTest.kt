package com.gluview.app.domain.insights

import com.gluview.app.domain.profile.PatientProfile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId

class MealMomentsTest {
    private val zone = ZoneId.of("America/Sao_Paulo")
    private val day = LocalDate.of(2026, 11, 20)
    private val min = 60_000L
    private val profile = PatientProfile() // 06:30, 07:00, 12:30, 19:30, 23:00, pós 2 h, faixa 70–180

    private fun at(h: Int, m: Int = 0, plusDays: Long = 0) =
        day.plusDays(plusDays).atTime(h, m).atZone(zone).toInstant().toEpochMilli()

    /** Curva contínua de 5 em 5 min no dia todo (e meio dia seguinte): [f] dá o valor por minuto do dia. */
    private fun curve(f: (Int) -> Double): List<GlucosePoint> =
        (0 until 36 * 12).map { i -> GlucosePoint(at(0) + i * 5 * min, f(i * 5)) }

    private fun List<Moment>.of(k: MomentKind) = first { it.kind == k }

    @Test fun `sem diario usa horario habitual e le a curva`() {
        // Plano em 100; depois do almoço (12:45–15:00) fica em 210
        val pts = curve { m -> if (m in 12 * 60 + 45..15 * 60) 210.0 else 100.0 }
        val ms = MealMoments.forDay(day, zone, pts, emptyList(), profile)
        val lunchPost = ms.of(MomentKind.POST_LUNCH)
        assertEquals(MomentSource.HABITUAL, lunchPost.source)
        assertEquals(at(14, 30), lunchPost.targetMs)
        assertEquals(210.0, lunchPost.valueMgDl!!, 0.0)
        assertEquals(RangeZone.HIGH, lunchPost.zone)
        assertEquals(210.0, lunchPost.peakMgDl!!, 0.0)
        assertEquals(110.0, lunchPost.riseMgDl!!, 0.0) // 210 − 100 (antes)
        assertEquals(RangeZone.IN_RANGE, ms.of(MomentKind.FASTING).zone)
    }

    @Test fun `refeicao do diario vira o horario do momento`() {
        val pts = curve { 120.0 }
        val lunchAt = at(13, 40)
        val ms = MealMoments.forDay(day, zone, pts, listOf(lunchAt), profile)
        val pre = ms.of(MomentKind.PRE_LUNCH)
        assertEquals(MomentSource.DIARY, pre.source)
        assertEquals(lunchAt, pre.targetMs)
        assertEquals(lunchAt + 120 * min, ms.of(MomentKind.POST_LUNCH).targetMs)
        // O café continua no horário habitual
        assertEquals(MomentSource.HABITUAL, ms.of(MomentKind.PRE_BREAKFAST).source)
    }

    @Test fun `refeicao fora da janela de 2 h nao e usada`() {
        val ms = MealMoments.forDay(day, zone, curve { 120.0 }, listOf(at(16, 0)), profile)
        assertEquals(MomentSource.HABITUAL, ms.of(MomentKind.PRE_LUNCH).source)
        assertEquals(MomentSource.HABITUAL, ms.of(MomentKind.PRE_DINNER).source)
    }

    @Test fun `uma refeicao nao serve para dois horarios`() {
        val p = profile.copy(breakfastTimeMin = 9 * 60, lunchTimeMin = 11 * 60)
        val ms = MealMoments.forDay(day, zone, curve { 120.0 }, listOf(at(10, 50)), p)
        assertEquals(MomentSource.DIARY, ms.of(MomentKind.PRE_LUNCH).source)
        assertEquals(MomentSource.HABITUAL, ms.of(MomentKind.PRE_BREAKFAST).source)
    }

    @Test fun `buraco no sensor deixa o momento sem leitura`() {
        // Sem leituras entre 12:00 e 15:00
        val pts = curve { 120.0 }.filterNot { it.timeMs in at(12, 0)..at(15, 0) }
        val ms = MealMoments.forDay(day, zone, pts, emptyList(), profile)
        assertNull(ms.of(MomentKind.PRE_LUNCH).valueMgDl)
        assertNull(ms.of(MomentKind.POST_LUNCH).valueMgDl)
        assertNull(ms.of(MomentKind.POST_LUNCH).zone)
        assertNotNull(ms.of(MomentKind.PRE_DINNER).valueMgDl)
    }

    @Test fun `jejum e media de 15 min ao redor de acordar`() {
        val pts = curve { m -> if (m == 6 * 60 + 30) 150.0 else 90.0 } // um pico isolado bem na hora
        val fasting = MealMoments.forDay(day, zone, pts, emptyList(), profile).of(MomentKind.FASTING)
        assertTrue(fasting.valueMgDl!! < 120.0) // a média dilui a leitura isolada
    }

    @Test fun `momento no futuro fica de fora`() {
        val ms = MealMoments.forDay(day, zone, curve { 120.0 }, emptyList(), profile, nowMs = at(13, 0))
        assertTrue(ms.any { it.kind == MomentKind.PRE_LUNCH })
        assertFalse(ms.any { it.kind == MomentKind.POST_LUNCH })
        assertFalse(ms.any { it.kind == MomentKind.BEDTIME })
    }

    @Test fun `dormir depois da meia-noite cai no dia seguinte`() {
        val p = profile.copy(bedTimeMin = 30) // 00:30
        val bed = MealMoments.forDay(day, zone, curve { 120.0 }, emptyList(), p).of(MomentKind.BEDTIME)
        assertEquals(at(0, 30, plusDays = 1), bed.targetMs)
    }

    @Test fun `pos-refeicao de 1 h quando o perfil pede`() {
        val p = profile.copy(postMealHours = 1)
        val ms = MealMoments.forDay(day, zone, curve { 120.0 }, emptyList(), p)
        assertEquals(at(13, 30), ms.of(MomentKind.POST_LUNCH).targetMs)
    }

    @Test fun `medias do periodo exigem 3 valores`() {
        val m = { v: Double -> Moment(MomentKind.POST_LUNCH, 0, MomentSource.HABITUAL, v, RangeZone.IN_RANGE) }
        val f = Moment(MomentKind.FASTING, 0, MomentSource.HABITUAL, 100.0, RangeZone.IN_RANGE)
        val avg = MealMoments.averages(listOf(listOf(m(150.0), f), listOf(m(200.0), f), listOf(m(250.0))))
        assertEquals(200.0, avg[MomentKind.POST_LUNCH]!!, 0.0)
        assertNull(avg[MomentKind.FASTING]) // só 2 dias
    }
}
