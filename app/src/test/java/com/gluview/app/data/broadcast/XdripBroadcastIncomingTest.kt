package com.gluview.app.data.broadcast

import com.gluview.app.domain.model.SensorRangeMark
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Plano 27, A7 — receber o `BgEstimate` (Juggluco/xDrip+). */
class XdripBroadcastIncomingTest {

    private val now = 1_800_000_000_000L

    @Test fun normal_reading() {
        val r = XdripBroadcastIncoming.parse(123.4, now - 30_000, "FortyFiveUp", "Juggluco", now)!!
        assertEquals(123.0, r.mgDl, 0.0)
        assertEquals(now - 30_000, r.atMs)
        assertEquals("↗", r.trend)
    }

    @Test fun slope_names_from_xdrip() {
        assertEquals("↑↑", XdripBroadcastIncoming.arrowOf("DoubleUp"))
        assertEquals("→", XdripBroadcastIncoming.arrowOf("Flat"))
        assertEquals("↓↓", XdripBroadcastIncoming.arrowOf("DoubleDown"))
        assertNull(XdripBroadcastIncoming.arrowOf("NONE"))
        assertNull(XdripBroadcastIncoming.arrowOf(null))
    }

    @Test fun invalid_values_are_dropped() {
        assertNull(XdripBroadcastIncoming.parse(null, now, null, null, now))
        assertNull(XdripBroadcastIncoming.parse(Double.NaN, now, null, null, now))
        assertNull(XdripBroadcastIncoming.parse(12.0, now, null, null, now))   // código de erro do sensor
        assertNull(XdripBroadcastIncoming.parse(650.0, now, null, null, now))
    }

    @Test fun `abaixo e acima do que o sensor mede viram LO e HI`() {
        fun p(v: Double) = XdripBroadcastIncoming.parse(v, now, "SingleDown", null, now)!!
        for (v in listOf(13.0, 20.0, 38.0)) assertEquals("$v", SensorRangeMark.LO to 39.0, p(v).mark to p(v).mgDl)
        for (v in listOf(501.0, 600.0)) assertEquals("$v", SensorRangeMark.HI to 401.0, p(v).mark to p(v).mgDl)
        for (v in listOf(39.0, 40.0, 500.0)) assertEquals("medido: sem marca", null to v, p(v).mark to p(v).mgDl)
        assertEquals("↓", p(38.0).trend)
    }

    @Test fun time_rules() {
        // Sem hora: agora. Pouco no futuro: agora. Muito no futuro ou mais de 1 dia atrás: fora.
        assertEquals(now, XdripBroadcastIncoming.parse(100.0, 0, null, null, now)!!.atMs)
        assertEquals(now, XdripBroadcastIncoming.parse(100.0, now + 60_000, null, null, now)!!.atMs)
        assertNull(XdripBroadcastIncoming.parse(100.0, now + 10 * 60_000, null, null, now))
        assertNull(XdripBroadcastIncoming.parse(100.0, now - 25 * 3_600_000L, null, null, now))
    }

    @Test fun own_echo_is_ignored() {
        assertNull(XdripBroadcastIncoming.parse(100.0, now, "Flat", "GluView", now))
    }
}
