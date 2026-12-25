package com.gluview.app.data.sibionics

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Vetores calculados fora do app (Python), com endereço e hora inventados. Respostas: exemplos do Juggluco. */
class SibionicsV120FramesTest {

    private val mac = "AA:BB:CC:DD:EE:FF"
    private val time = 1_700_000_000L

    private fun hex(s: String) = s.split(" ").map { it.toInt(16).toByte() }.toByteArray()
    private fun ByteArray.hex() = joinToString(" ") { "%02X".format(it) }

    private fun assertFrame(command: V120Command, plain: String, wire: String) {
        assertEquals(plain, command.plain.hex())
        assertEquals(wire, command.wire.hex())
    }

    @Test fun `autenticacao com a chave de cada mercado`() {
        assertFrame(SibionicsV120Frames.auth(mac, V120AppKey.INTERNATIONAL),
            "19 01 00 FF EE DD CC BB AA 54 48 45 35 34 34 55 30 54 59 49 54 45 34 36 31 BE",
            "3E F6 6F 26 E6 AE 94 67 17 D5 CE 46 3A 83 32 D9 B2 E7 BD 05 76 C1 55 80 4F B4")
        assertFrame(SibionicsV120Frames.auth(mac, V120AppKey.CHINA),
            "19 01 00 FF EE DD CC BB AA 47 4B 53 48 47 44 55 30 54 59 41 34 35 36 47 34 A6",
            "3E F6 6F 26 E6 AE 94 67 17 C6 CD 50 47 F0 42 D9 B2 E7 BD 0D 16 B1 57 F1 4A AC")
    }

    @Test fun `comandos da leitura passiva`() {
        assertFrame(SibionicsV120Frames.continueSession(), "03 F0 07 06", "24 07 68 DF")
        assertFrame(SibionicsV120Frames.requestData(1), "06 08 01 00 00 00 F1", "21 FF 6E D9 08 73 A9")
        assertEquals("06 08 2C 01 00 00 C5", SibionicsV120Frames.requestData(300).plain.hex())
        assertTrue(listOf(SibionicsV120Frames.auth(mac, V120AppKey.INTERNATIONAL), SibionicsV120Frames.continueSession(),
            SibionicsV120Frames.requestData(1)).none { it.changesSensor })
    }

    @Test fun `comandos que mexem no sensor saem marcados`() {
        assertFrame(SibionicsV120Frames.newSession(), "03 F0 02 0B", "24 07 6D D2")
        assertFrame(SibionicsV120Frames.activate(time), "0A 07 00 F1 53 65 D2 04 00 00 70", "2D F0 6F 28 5B 16 8A D8 BD 81 F6")
        assertFrame(SibionicsV120Frames.setTime(time), "06 03 00 F1 53 65 4E", "21 F4 6F 28 5B 16 16")
        assertFrame(SibionicsV120Frames.endSession(), "03 10 00 ED", "24 E7 6F 34")
        assertTrue(listOf(SibionicsV120Frames.newSession(), SibionicsV120Frames.activate(time),
            SibionicsV120Frames.setTime(time), SibionicsV120Frames.endSession()).all { it.changesSensor })
    }

    @Test fun `respostas do transmissor`() {
        assertEquals(V120Reply.Hello, SibionicsV120Frames.decode(hex("23 F7 6F D9 F4")))
        assertEquals("sem cifra", V120Reply.Hello, SibionicsV120Frames.decode(hex("04 00 00 00 FC")))
        assertEquals(V120Reply.Ack(1, 0, 3), SibionicsV120Frames.decode(hex("23 F6 6F DA F0")))
        assertEquals(V120Reply.Ack(7, 0, 3), SibionicsV120Frames.decode(hex("23 F0 6F DA FA")))
        assertEquals(V120Reply.Ack(3, 0, 3), SibionicsV120Frames.decode(hex("23 F4 6F DA FE")))
        assertEquals(V120Reply.Ack(8, 0, 3), SibionicsV120Frames.decode(hex("23 FF 6F DA F9")))
        assertEquals(V120Reply.WantsReset, SibionicsV120Frames.decode(SibionicsV120Frames.crypt(hex("03 F0 04 09"))))
    }

    @Test fun `pacote com um registro ao vivo`() {
        val reply = SibionicsV120Frames.decode(hex("34 FF 6E BD 08 73 A9 8F D8 C4 87 03 0F 89 06 8C 82 B3 E4 1F"))
        assertEquals(V120Reply.Data(listOf(EcoRecord(index = 100, timeSecs = time, temperatureRaw = 325, dump = 0,
            currentRaw = 62, extra = 0, remaining = 0))), reply)
    }

    @Test fun `pacote de historico numera, data e conta o que falta`() {
        // 2 registros a partir do 300; depois do último ainda faltam 5.
        val plain = hex("1B 08 02 2C 01 00 F1 53 65 45 01 07 00 3E 00 09 00 46 01 08 00 3F 00 0A 00 05 00 00")
        SibionicsGS3Protocol.computeChecksum(plain)
        val records = (SibionicsV120Frames.decode(SibionicsV120Frames.crypt(plain)) as V120Reply.Data).records
        assertEquals(listOf(EcoRecord(300, time, 325, 7, 62, 9, 6), EcoRecord(301, time + 60, 326, 8, 63, 10, 5)), records)
    }

    @Test fun `pacote estragado e descartado`() {
        val good = hex("34 FF 6E BD 08 73 A9 8F D8 C4 87 03 0F 89 06 8C 82 B3 E4 1F")
        assertNull("cortado", SibionicsV120Frames.decode(good.copyOf(good.size - 1)))
        for (i in good.indices) assertNull("byte $i trocado",
            SibionicsV120Frames.decode(good.copyOf().also { it[i] = (it[i] + 1).toByte() }))
        assertNull(SibionicsV120Frames.decode(ByteArray(0)))
        // Diz ter 2 registros e traz 1, com a soma certa.
        val lying = SibionicsV120Frames.crypt(good).also { it[2] = 2; SibionicsGS3Protocol.computeChecksum(it) }
        assertNull(SibionicsV120Frames.decode(SibionicsV120Frames.crypt(lying)))
    }
}
