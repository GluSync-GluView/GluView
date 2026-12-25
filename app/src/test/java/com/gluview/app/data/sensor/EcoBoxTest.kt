package com.gluview.app.data.sensor

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class EcoBoxTest {
    private val sensor = "2FNN4KKV1DG74N"
    private val transmitter = "P42607MZR1"

    private fun readAll(vararg raw: String) = raw.fold(EcoBox() to null as ScanNotice?) { (box, _), next -> box.read(next) }

    @Test fun `os dois codigos valem em qualquer ordem`() {
        for ((box, notice) in listOf(readAll(sensor, transmitter), readAll(transmitter, sensor))) {
            assertNull(notice)
            assertEquals(SensorCode(connectionCode = transmitter, serial = sensor), box.code)
        }
    }

    @Test fun `diz qual codigo falta`() {
        assertEquals(ScanNotice.ECO_NEEDS_TRANSMITTER, readAll(sensor).second)
        assertEquals(ScanNotice.ECO_NEEDS_SENSOR, readAll(transmitter).second)
        assertNull(readAll(sensor).first.code)
    }

    @Test fun `codigo do sensor no lugar do transmissor gera aviso proprio`() {
        assertEquals(ScanNotice.ECO_SENSOR_AGAIN, readAll(sensor, sensor).second)
        assertEquals(ScanNotice.ECO_TRANSMITTER_AGAIN, readAll(transmitter, transmitter).second)
    }

    @Test fun `caixa de outro modelo nao apaga o que ja foi lido`() {
        val (box, notice) = readAll(sensor, "(01)06972831640165(21)231108GEPD802JPP76")
        assertEquals(ScanNotice.ECO_IS_GS1, notice)
        assertEquals(sensor, box.sensorCode)
        assertEquals(ScanNotice.ECO_IS_SIBIONICS_2, readAll("(01)06972831641476(21)EU2VCZUQPSHD5Q").second)
        assertEquals(ScanNotice.ECO_UNREADABLE, readAll("abc").second)
    }
}
