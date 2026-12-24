package com.gluview.app.ui.screen.therapy

import com.gluview.therapy.Block
import com.gluview.therapy.ProfileCodec
import com.gluview.therapy.Schedule
import com.gluview.therapy.TherapyProfile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Locale

/** Item 10 da auditoria: estes números mudam a dose. O que está escrito é o que fica guardado, sempre. */
class ScheduleDraftTest {
    private val pt = Locale.forLanguageTag("pt-BR")
    private val en = Locale.US
    private fun draft(v: Double, factor: Double = 1.0, locale: Locale = pt) = ScheduleDraft.of(Schedule.single(v), factor, locale)

    /** Apaga o campo e digita [text] tecla por tecla, como na tela. */
    private fun ScheduleDraft.type(text: String, factor: Double, i: Int = 0): ScheduleDraft {
        var d = this
        while (d.rows[i].valueText.isNotEmpty()) d = d.withValue(i, d.rows[i].valueText.dropLast(1), factor)
        assertNull("vazio não vale", d.schedule)
        for (n in 1..text.length) { d = d.withValue(i, text.take(n), factor); assertEquals("o app não mexe no texto", text.take(n), d.rows[i].valueText) }
        return d
    }

    @Test fun `2,5 mmol e 2,5 - o caso da auditoria`() {
        for (text in listOf("2,5", "2.5")) {
            val d = draft(50.0, 18.0).type(text, 18.0)
            assertEquals(45.0, d.schedule!!.at(0), 0.0); assertEquals(text, d.rows[0].valueText)
        }
    }

    @Test fun `relacao carbo 7,5 aparece como 7,5 e guarda 7,5`() {
        assertEquals("7,5", draft(7.5).rows[0].valueText)
        assertEquals("7.5", draft(7.5, locale = en).rows[0].valueText)
        assertEquals(7.5, draft(10.0).type("7,5", 1.0).schedule!!.at(0), 0.0)
    }

    @Test fun `todo valor de sensibilidade em mmol, de 0,1 em 0,1, com virgula e com ponto`() {
        for (tenths in 2..555) for (sep in listOf(",", ".")) {
            val text = "${tenths / 10}$sep${tenths % 10}"
            val d = draft(50.0, 18.0).type(text, 18.0)
            assertEquals(text, tenths / 10.0 * 18.0, d.schedule!!.at(0), 1e-9)
            // Guardar e abrir de novo mostra o mesmo número.
            assertEquals(tenths / 10.0, ScheduleDraft.parseValue(ScheduleDraft.of(d.schedule!!, 18.0, pt).rows[0].valueText)!!, 0.0)
        }
    }

    @Test fun `todo valor em mg por dL e toda relacao carbo, com ate duas casas`() {
        for (v in 2..1000) assertEquals(v.toDouble(), draft(50.0).type("$v", 1.0).schedule!!.at(0), 0.0)
        for (hundredths in 30..10_000 step 7) {
            val text = "${hundredths / 100},${"%02d".format(hundredths % 100)}"
            val s = draft(10.0).type(text, 1.0).schedule!!
            assertEquals(hundredths / 100.0, s.at(0), 0.0)
            assertEquals(hundredths / 100.0, ScheduleDraft.parseValue(ScheduleDraft.of(s, 1.0, pt).rows[0].valueText)!!, 0.0)
        }
    }

    @Test fun `texto incompleto, ambiguo ou estranho nao vale`() {
        for (t in listOf("", " ", ",", ".", "2,", "2.", ",5", ".5", "2,5,", "2,5,0", "2..5", "1.000", "1.000,5", "2,555", "12345", "-2", "+2",
            "1e3", "5d", "5f", "0x1p3", "NaN", "Infinity", "2 5", "dois", "٢٥", "2,5 mmol")) assertNull("'$t'", ScheduleDraft.parseValue(t))
        for ((t, v) in listOf("2" to 2.0, " 2,5 " to 2.5, "2.50" to 2.5, "05" to 5.0, "0" to 0.0, "1000" to 1000.0, "0,3" to 0.3)) assertEquals(t, v, ScheduleDraft.parseValue(t)!!, 0.0)
    }

    @Test fun `campo apagado nao salva o valor antigo por baixo`() {
        val d = draft(45.0, 18.0)
        val empty = d.withValue(0, "", 18.0)
        assertNull(empty.schedule); assertTrue(empty.isValueWrong(0)); assertNull(empty.rows[0].value)
        assertEquals(d.schedule, empty.withValue(0, "2,5", 18.0).schedule)
    }

    @Test fun `abrir em mmol e editar um horario nao arredonda os outros`() {
        val s = Schedule(listOf(Block(0, 50.0), Block(360, 41.0), Block(1080, 63.0)))
        val d = ScheduleDraft.of(s, 18.0, pt)
        assertEquals(listOf("2,78", "2,28", "3,5"), d.rows.map { it.valueText })
        assertEquals("sem tocar em nada, volta idêntico", s, d.schedule)
        assertEquals(listOf(50.0, 36.0, 63.0), d.withValue(1, "2", 18.0).schedule!!.blocks.map { it.value })
    }

    @Test fun `abrir e salvar sem editar devolve o perfil identico nas duas unidades`() {
        val p = TherapyProfile(isf = Schedule(listOf(Block(0, 47.0), Block(420, 38.5))), ic = Schedule(listOf(Block(0, 7.5), Block(720, 12.25))),
            targetLow = Schedule.single(99.0), targetHigh = Schedule.single(121.0))
        for (f in listOf(1.0, 18.0)) {
            fun again(s: Schedule, factor: Double) = ScheduleDraft.of(s, factor, pt).schedule!!
            val q = p.copy(isf = again(p.isf, f), ic = again(p.ic, 1.0), targetLow = again(p.targetLow, f), targetHigh = again(p.targetHigh, f))
            assertEquals(ProfileCodec.encode(p), ProfileCodec.encode(q)); assertEquals(p, ProfileCodec.decode(ProfileCodec.encode(q)))
        }
    }

    @Test fun `horario digitado tecla por tecla`() {
        var d = draft(50.0).plusTime()
        assertEquals(listOf(0, 180), d.schedule!!.blocks.map { it.startMin })
        for (t in listOf("03:0", "03:", "03", "0", "", "0", "06", "06:", "06:3")) { d = d.withTime(1, t); assertNull(t, d.schedule); assertTrue(d.isTimeWrong(1)) }
        d = d.withTime(1, "06:30"); assertEquals(390, d.schedule!!.blocks[1].startMin)
        for (t in listOf("24:00", "12:60", "6h", "6:5", "-1:00", "0630")) assertNull(t, ScheduleDraft.parseTime(t))
        assertEquals(1439, ScheduleDraft.parseTime("23:59")); assertEquals(360, ScheduleDraft.parseTime("6:00"))
    }

    @Test fun `horario repetido bloqueia e marca os dois`() {
        val d = draft(50.0).plusTime().plusTime().withTime(2, "03:00")
        assertNull(d.schedule); assertEquals(listOf(false, true, true), d.rows.indices.map(d::isTimeWrong))
        assertNull("00:00 já é o primeiro", draft(50.0).plusTime().withTime(1, "00:00").schedule)
    }

    @Test fun `horario fora de ordem na tela e guardado em ordem, cada um com o seu valor`() {
        val d = draft(50.0).plusTime().withValue(1, "40", 1.0).plusTime().withValue(2, "30", 1.0).withTime(1, "20:00")
        assertEquals("na tela a linha não pula de lugar", listOf("00:00", "20:00", "06:00"), d.rows.map { it.timeText })
        assertEquals(listOf(Block(0, 50.0), Block(360, 30.0), Block(1200, 40.0)), d.schedule!!.blocks)
    }

    @Test fun `primeiro horario fixo, novo horario repete o ultimo e para as 23 h`() {
        val d = draft(45.0, 18.0)
        assertSame(d, d.withTime(0, "05:00")); assertSame(d, d.without(0))
        var many = d; repeat(20) { many = many.plusTime() }
        assertEquals(1380, many.schedule!!.blocks.last().startMin); assertTrue(many.schedule!!.blocks.all { it.value == 45.0 })
        assertSame(many, many.plusTime())
        assertEquals(d, d.plusTime().without(1))
    }

    @Test fun `valor zero ou fora do limite passa no campo mas o perfil recusa`() {
        val zero = draft(50.0).withValue(0, "0", 1.0).schedule
        assertNotNull(zero); assertFalse(TherapyProfile(isf = zero!!).problems().isEmpty())
    }
}
