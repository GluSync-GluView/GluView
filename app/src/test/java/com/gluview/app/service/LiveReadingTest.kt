package com.gluview.app.service

import com.gluview.app.data.remote.dto.NovaMedicaoDto
import com.gluview.app.domain.model.GlucoseThresholds
import com.gluview.app.domain.model.GlucoseZone
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** O que o GluSync manda ao vivo: hora da medição, ordem, variação e data errada. */
class LiveReadingTest {
    private val min = 60_000L
    private val now = 1_800_000_000_000L
    private fun dto(sgv: Double, atMs: Long) = NovaMedicaoDto(sgv = sgv, direction = "Flat", date = atMs)
    private fun read(sgv: Double, atMs: Long, previous: com.gluview.app.domain.model.GlucoseReading? = null, nowMs: Long = now) =
        liveReading(dto(sgv, atMs), previous, GlucoseThresholds.DEFAULT, nowMs)

    @Test fun `vale a hora da medicao, e nao a da chegada`() {
        val r = read(50.0, now - 7 * min)!!
        assertEquals(now - 7 * min, r.epochMs); assertEquals(7, r.minutesAgo); assertEquals(0, r.delta)
        assertEquals("→", r.arrow); assertEquals(GlucoseThresholds.DEFAULT.classify(50.0, "→"), r.zone)
        assertEquals("servidor antigo não manda a hora", now, read(100.0, 0)!!.epochMs)
    }

    @Test fun `repetida ou mais velha nao substitui, e a variacao e so entre vizinhas`() {
        val a = read(100.0, now - 5 * min)!!
        assertNull(read(100.0, now - 5 * min, a)); assertNull(read(90.0, now - 6 * min, a))
        assertEquals(20, read(120.0, now, a)!!.delta)
        assertEquals("duas horas depois", 0, read(180.0, now, read(100.0, now - 120 * min))!!.delta)
    }

    @Test fun `a do GS1 Eco de outro celular chega marcada como em teste`() {
        fun from(device: String?) = liveReading(dto(100.0, now).copy(device = device), null, GlucoseThresholds.DEFAULT, now)!!.unproven
        assertTrue(from("GluView-Eco"))
        for (other in listOf(null, "", "GluView-Sibionics", "GluView-Libre2")) assertFalse("$other", from(other))
    }

    @Test fun `data no futuro nao congela a tela`() {
        val good = read(100.0, now - 5 * min)!!
        assertNull(read(300.0, now + 300 * min, good))
        // Chegou sozinha: aparece, mas a primeira boa toma o lugar dela.
        val future = read(300.0, now + 300 * min)!!
        val next = read(60.0, now, future)
        assertNotNull(next); assertEquals(0, next!!.delta); assertEquals(GlucoseZone.LOW, next.zone)
    }
}
