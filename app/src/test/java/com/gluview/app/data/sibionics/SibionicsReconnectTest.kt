package com.gluview.app.data.sibionics

import com.gluview.app.data.source.DataSourceType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Proteção dos GS1 chinês e brasileiro: quando o GluView tenta reconectar. */
class SibionicsReconnectTest {

    @Test fun `cinco tentativas de 1 minuto, tres de 5 e quatro de 10`() {
        assertEquals(listOf(1L, 1, 1, 1, 1, 5, 5, 5, 10, 10, 10, 10), SibionicsReconnectPolicy.SCHEDULE_MS.map { it / 60_000 })
        assertEquals(20_000L, SibionicsReconnectPolicy.HANDSHAKE_MS)
    }

    @Test fun `so o chines procura de novo pela caixa, depois da quinta tentativa`() {
        assertEquals(5, SibionicsReconnectPolicy.RESCAN_AFTER_ATTEMPTS)
        assertTrue(SibionicsReconnectPolicy.rescansByBox(DataSourceType.SIBIONICS_CHINES))
        for (type in listOf(DataSourceType.SIBIONICS_NACIONAL, DataSourceType.SIBIONICS_GS3, null))
            assertFalse(type.toString(), SibionicsReconnectPolicy.rescansByBox(type))
    }
}
