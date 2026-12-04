package com.gluview.app.data.broadcast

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
        assertNull(XdripBroadcastIncoming.parse(20.0, now, null, null, now))
        assertNull(XdripBroadcastIncoming.parse(650.0, now, null, null, now))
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
