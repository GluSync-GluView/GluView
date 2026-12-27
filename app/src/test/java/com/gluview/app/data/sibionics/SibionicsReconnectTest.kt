package com.gluview.app.data.sibionics

import com.gluview.app.data.source.DataSourceType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Proteção dos GS1 chinês e brasileiro: quando o GluView tenta reconectar. */
class SibionicsReconnectTest {

    @Test fun `uma tentativa por minuto sem desistir, e o aviso depois de cerca de 1 hora`() {
        assertEquals(60_000L, SibionicsReconnectPolicy.EVERY_MS)
        assertEquals(setOf(SibionicsReconnectPolicy.EVERY_MS), SibionicsReconnectPolicy.SCHEDULE_MS.toSet())
        assertEquals(20_000L, SibionicsReconnectPolicy.HANDSHAKE_MS)
        assertEquals(60L, SibionicsReconnectPolicy.SCHEDULE_MS.sumOf { it + SibionicsReconnectPolicy.HANDSHAKE_MS } / 60_000)
    }

    @Test fun `tenta na hora na primeira e a cada cinco, e nas outras deixa o Android esperando`() {
        assertEquals(listOf(1, 5, 10, 15, 20), (1..20).filter { SibionicsReconnectPolicy.connectsNowAt(it) })
        assertTrue("procurar pela caixa vem depois de tentar o endereço de sempre",
            (1..100).filter { SibionicsReconnectPolicy.rescansAt(it) }.all { SibionicsReconnectPolicy.connectsNowAt(it) })
    }

    @Test fun `so o chines procura de novo pela caixa, na quinta tentativa e depois de vez em quando`() {
        assertEquals(listOf(5, 20, 40, 60), (1..60).filter { SibionicsReconnectPolicy.rescansAt(it) })
        assertTrue(SibionicsReconnectPolicy.rescansByBox(DataSourceType.SIBIONICS_CHINES))
        for (type in listOf(DataSourceType.SIBIONICS_NACIONAL, DataSourceType.SIBIONICS_GS3, null))
            assertFalse(type.toString(), SibionicsReconnectPolicy.rescansByBox(type))
    }
}
