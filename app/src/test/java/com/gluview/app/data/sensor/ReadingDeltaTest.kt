package com.gluview.app.data.sensor

import com.gluview.app.data.dexcom.DexcomG7Data
import com.gluview.app.data.sibionics.SibionicsStatusHolder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ReadingDeltaTest {
    private val t = 1_800_000_000_000L
    private val min = 60_000L
    private val d = ReadingDelta()

    @Test fun `variacao e taxa entre leituras seguidas`() {
        assertNull(d.next("A", t, 120))
        val c = d.next("A", t + 5 * min, 100)!!
        assertEquals(-20, c.mgDl); assertEquals(-4.0, c.ratePerMin, 1e-9)
        assertEquals("↓↓", DexcomG7Data.arrow(c.ratePerMin))
    }

    @Test fun `depois de um buraco nao ha seta nem variacao`() {
        d.next("A", t, 90)
        assertNull(d.next("A", t + 3 * 60 * min, 220))
        // E a seguinte já volta a ter.
        assertEquals(-2, d.next("A", t + 3 * 60 * min + min, 218)!!.mgDl)
        assertEquals(5, d.next("A", t + 3 * 60 * min + 16 * min, 223)!!.mgDl) // 15 min ainda valem
    }

    @Test fun `sensor novo, leitura repetida ou mais velha e LO nao dao variacao`() {
        d.next("A", t, 90)
        assertNull(d.next("B", t + min, 200))
        assertNull("mesma hora", d.next("B", t + min, 205))
        assertNull("relógio voltou", d.next("B", t, 205))
        assertNull(d.next("B", t + 2 * min, null)); assertNull(d.next("B", t + 3 * min, 60))
        d.reset(); assertNull(d.next("B", t + 4 * min, 61))
    }

    @Test fun `sensor trocado nao herda nada do anterior`() {
        val h = SibionicsStatusHolder()
        h.adoptSensor("AAA", t); h.onConnectionChanged(true); h.onRssi(-60)
        h.onReading(14 * 1440, t, t + 14 * 1440 * min); h.onSensorLifetime(sessionEnded = true)
        val newStart = t + 15L * 1440 * min
        h.adoptSensor("BBB", newStart)
        h.status.value.let {
            assertEquals("BBB", it.serial); assertEquals(newStart, it.sensorStartMs); assertFalse(it.sessionEnded)
            assertEquals(-1, it.lastIndex); assertTrue(it.connected); assertEquals(-60, it.rssi)
        }
        // Sem serial (G7), o início novo basta; e o serial do anterior também sai.
        h.adoptSensor("", newStart + 20L * 1440 * min)
        assertTrue(h.status.value.serial.isNullOrBlank()); assertEquals(newStart + 20L * 1440 * min, h.status.value.sensorStartMs)
    }

    @Test fun `o mesmo sensor com o inicio balancando mantem o estado`() {
        val h = SibionicsStatusHolder()
        h.adoptSensor("AAA", t); h.onReading(100, t, t + 100 * min)
        h.adoptSensor("AAA", t + 3 * min); h.adoptSensor("", t - 2 * min)
        assertEquals(t, h.status.value.sensorStartMs); assertEquals(100, h.status.value.lastIndex); assertEquals("AAA", h.status.value.serial)
    }
}
