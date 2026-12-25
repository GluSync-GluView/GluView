package com.gluview.app.data.sibionics

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.nio.ByteBuffer

class SibionicsPacketTest {
    /** AA 55 09 n + n registros de 14 bytes: índice, temperatura, bateria, corrente, estado, faltam, segundos. */
    private fun packet(vararg r: Pair<Int, Int>) = ByteBuffer.allocate(4 + 14 * r.size + 1)
        .put(0xAA.toByte()).put(0x55).put(0x09).put(r.size.toByte()).apply {
            for ((index, missing) in r) putShort(index.toShort()).putShort(345).putShort(3010).putShort(1234).putShort(1).putShort(missing.toShort()).putShort(7)
        }.array()

    @Test fun `china - o pacote diz quantos minutos ainda faltam`() {
        val recs = SibionicsV112Protocol.parseRecords(packet(17 to 7183, 18 to 7182))
        assertEquals(listOf(17 to 7183, 18 to 7182), recs.map { it.index to it.remaining })
        assertEquals(34.5, recs[0].temperature, 0.0); assertEquals(3010, recs[0].batteryMv)
        assertEquals(123.4, recs[0].current, 0.001); assertEquals(1234, recs[0].rawCurrent)
    }

    @Test fun `china - registro cortado no fim do pacote e ignorado`() {
        val full = packet(17 to 2, 18 to 1, 19 to 0)
        assertEquals(listOf(17, 18), SibionicsV112Protocol.parseRecords(full.copyOf(full.size - 6)).map { it.index })
    }

    @Test fun `brasil - o codigo sai das posicoes 7 a 14 do serial, nao do comeco`() {
        assertEquals("1A2B3C4D", SibionicsQrParser.connectionCodeFrom("2509461A2B3C4DEF12"))
    }

    @Test fun `brasil - serial inteiro ou codigo curto e recusado antes da biblioteca`() {
        for (code in listOf("2509461A2B3C4DEF12", "1A2B3C4", "", "1A2B3C4DE")) assertNull(code, SibionicsV110Protocol.create(code))
    }

    // Aqui não há biblioteca nativa: passar da conferência daria erro ao carregá-la, e não null na hora.
    @Test fun `china - codigo de outro tamanho nao chega na biblioteca, que fecharia o app`() {
        for (code in listOf("2509461A2B3C4DEF12", "1A2B3C4", "", "1A2B3C4DE", "1A2B3C4 ", "1A2B3Ç4D"))
            assertNull(code, SibionicsV112Protocol.create("AA:BB:CC:DD:EE:FF", code, ""))
    }

    @Test fun `so 8 letras ou numeros servem como codigo`() {
        for (ok in listOf("1A2B3C4D", "12345678", "abcdefgh")) assertEquals(ok, true, SibionicsQrParser.isConnectionCode(ok))
        for (bad in listOf("", "1A2B3C4", "1A2B3C4DE", "1A2B-C4D", "1A2B3C4 ", "１A2B3C4D", "1A2B3Ç4D")) assertEquals(bad, false, SibionicsQrParser.isConnectionCode(bad))
    }

    @Test fun `serial inteiro digitado ou lido sem marcador vira o codigo certo`() {
        for (raw in listOf("2509461A2B3C4DEF12", " 2509461A2B3C4DEF12 ", "(01)06971234567890(21)2509461A2B3C4DEF12"))
            assertEquals(raw, SibionicsQrParser.Result("1A2B3C4D", "2509461A2B3C4DEF12"), SibionicsQrParser.parse(raw))
        assertEquals(SibionicsQrParser.Result("1A2B3C4D", ""), SibionicsQrParser.parse("1A2B3C4D"))
    }
}
