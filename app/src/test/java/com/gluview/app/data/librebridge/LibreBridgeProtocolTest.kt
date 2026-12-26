package com.gluview.app.data.librebridge

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * Testes de vetor/unidade para F6.4 (MiaoMiao/Tomato, Bubble, Atom) - porte fiel xDrip (GPLv3).
 *
 * Referências:
 * - LibreUtils.java: computeCRC16/verify (blocos 0..24, 24..296, 320..24), decodeSerialNumberKey,
 *   isSensorReady, FRAM Libre 1/2 = 344 bytes (Constants.LIBRE_1_2_FRAM_SIZE).
 * - NFCReaderX.java: getGlucoseRaw ((256*hi+lo)&0x1FFF), sensorTime em [316,317], trend index [26],
 *   TREND_START=28, FRAM_RECORD_SIZE=6; o bruto NÃO é convertido em glicemia (auditoria 21/11).
 * - Tomato.java: montagem 0x28 (tamanho em [1,2]), header 18, FRAM 344, patchUid [5,13), bateria [13].
 * - Bubble.java/Atom.java: info 0x80/0xC0/0xC1, dados 0x82 com payload a partir do byte 4.
 */
class LibreBridgeProtocolTest {

    @Test
    fun crc16_computesAndVerifiesKnownBlock() {
        // Bloco de 24 bytes com CRC nos 2 primeiros bytes calculado pela rotina de LibreUtils.
        val block = ByteArray(24)
        for (i in 2 until 24) block[i] = (i * 3).toByte()
        val crc = LibreBridgeUtils.computeCrc16(block, 0, 24)
        block[0] = (crc and 0xFF).toByte()
        block[1] = ((crc shr 8) and 0xFF).toByte()
        assertTrue(LibreBridgeUtils.checkCrc16(block, 0, 24))
        block[5] = (block[5] + 1).toByte()
        assertFalse(LibreBridgeUtils.checkCrc16(block, 0, 24))
    }

    @Test
    fun verifyLibre1Frame_acceptsValidCrcBlocks() {
        val fram = ByteArray(344)
        // Preenche regiões de dados (após CRC de cada bloco)
        for (i in fram.indices) fram[i] = ((i * 7) and 0xFF).toByte()
        // bloco 0: CRC cobre [2,24)
        val c0 = LibreBridgeUtils.computeCrc16(fram, 0, 24)
        fram[0] = (c0 and 0xFF).toByte(); fram[1] = ((c0 shr 8) and 0xFF).toByte()
        // bloco 24: CRC cobre [26,320)
        val c1 = LibreBridgeUtils.computeCrc16(fram, 24, 296)
        fram[24] = (c1 and 0xFF).toByte(); fram[25] = ((c1 shr 8) and 0xFF).toByte()
        // bloco 320: CRC cobre [322,344)
        val c2 = LibreBridgeUtils.computeCrc16(fram, 320, 24)
        fram[320] = (c2 and 0xFF).toByte(); fram[321] = ((c2 shr 8) and 0xFF).toByte()
        assertTrue(LibreBridgeUtils.verifyLibre1Frame(fram))
        fram[100] = (fram[100] + 1).toByte()
        assertFalse(LibreBridgeUtils.verifyLibre1Frame(fram))
    }

    @Test
    fun decodeSerialNumberKey_producesStableSerialFromUid() {
        // Vetor de estrutura: 8 bytes de UID -> serial base32-like (tabela sem B,I,O,S) com prefixo "0"
        val uid = byteArrayOf(0xDE.toByte(), 0xAD.toByte(), 0xBE.toByte(), 0xEF.toByte(), 0x01, 0x02, 0x03, 0x04)
        val s = LibreBridgeUtils.decodeSerialNumberKey(uid)
        assertEquals(11, s.length)
        assertTrue(s.startsWith("0"))
        assertTrue(s.all { it in "0123456789ACDEFGHJKLMNPQRTUVWXYZ" })
        // determinístico
        assertEquals(s, LibreBridgeUtils.decodeSerialNumberKey(uid))
    }

    @Test
    fun sensorReadyAndRawExtraction_matchXdripLogic() {
        assertTrue(LibreBridgeUtils.isSensorReady(0x02))
        assertTrue(LibreBridgeUtils.isSensorReady(0x03))
        assertTrue(LibreBridgeUtils.isSensorReady(0x04))
        assertFalse(LibreBridgeUtils.isSensorReady(0x01))
        assertFalse(LibreBridgeUtils.isSensorReady(0x05))

        val fram = ByteArray(344)
        fram[4] = 0x03 // pronto
        fram[26] = 5 // indexTrend
        // trend[4] = indexTrend-1 = 4 (último ponto): offset = 4*6 + 28 = 52
        val off = 4 * 6 + 28
        // raw = 0x123 & 0x1FFF -> bytes lo/hi little-endian: 0x23, 0x01
        fram[off] = 0x23
        fram[off + 1] = 0x01
        // sensor time [316]=0x10, [317]=0x27 => 10000 min
        fram[316] = 0x10; fram[317] = 0x27
        assertEquals(0x123, LibreBridgeUtils.currentRawFromFram(fram))
        assertEquals(10000, LibreBridgeUtils.sensorTimeMinutes(fram))
        // Auditoria 21/11: sem o algoritmo oficial (ponte nativa indisponível na JVM), o decodificador
        // NUNCA devolve glicemia a partir do bruto (antes convertia bruto ÷ 8,5).
        val reading = BridgeFramReading(fram, ByteArray(8), byteArrayOf(0x9D.toByte(), 0x08, 0x30, 0x01, 0, 0),
            "TESTE", 1_800_000_000_000L, "teste")
        assertNull(LibreBridgeFramDecoder.decode(reading, null))
    }

    @Test
    fun sensorAge_comesFromTheStartOrStaysUnknown() {
        val at = 1_800_000_000_000L
        assertEquals(1440, LibreBridgeFramDecoder.sensorAge(at - 1440 * 60_000L, at))
        assertNull(LibreBridgeFramDecoder.sensorAge(0L, at))
        assertNull("início no futuro", LibreBridgeFramDecoder.sensorAge(at + 60_000L * 5, at))
        assertNull("mais que a vida do Libre", LibreBridgeFramDecoder.sensorAge(at - 40L * 86_400_000L, at))
    }

    @Test
    fun tomatoDecoder_assemblesFramFromPackets() {
        val dec = TomatoDecoder(null)
        val fram = ByteArray(344) { (it * 7).toByte() }
        val patchInfo = byteArrayOf(0x9D.toByte(), 0x08, 0x30, 0x01, 0x4C, 0x15)
        // 0x28, tamanho com o byte ALTO primeiro (cabeçalho + memória + fim), cinco bytes adiante o serial, e a bateria
        val expected = 18 + 344 + 1
        val header = ByteArray(18)
        header[0] = 0x28
        header[1] = (expected shr 8).toByte()
        header[2] = expected.toByte()
        for (i in 5 until 13) header[i] = (0xA0 + i).toByte()
        header[13] = 77
        val (first, none) = dec.decode(header, 1000)
        assertTrue(first.stillWaitingForData); assertNull(none)

        val rest = fram + 0x29 + patchInfo
        val half = rest.size / 2
        assertNull(dec.decode(rest.copyOfRange(0, half), 1500).second)
        val (last, out) = dec.decode(rest.copyOfRange(half, rest.size), 1600)
        assertTrue(last.gotAllData)
        assertArrayEquals(fram, out!!.fram)
        assertArrayEquals(patchInfo, out.patchInfo)
        assertEquals(77, out.bridgeBattery)
        assertTrue(out.serial.isNotEmpty())
    }

    @Test
    fun bubbleDecoder_assemblesFramFrom82Packets() {
        val dec = BubbleDecoder(null)
        dec.decode(byteArrayOf(0x80.toByte(), 0, 2, 6, 85, 0, 1, 0)) // bateria e versão
        dec.decode(byteArrayOf(0xC0.toByte(), 0, 1, 2, 3, 4, 5, 6, 7, 8))
        // Cada pacote 0x82 leva 4 bytes de cabeçalho e um pedaço da memória; depois dela vêm 8 bytes de fim.
        val fram = ByteArray(344) { (it * 7).toByte() }
        fun packets() = (fram + ByteArray(8) { 0x55 }).toList().chunked(16).map { byteArrayOf(0x82.toByte(), 9, 9, 9) + it.toByteArray() }
        repeat(2) { round -> // a segunda leitura começa do zero
            val answers = packets().map { dec.decode(it) }
            assertTrue("leitura $round: só o último pacote completa", answers.dropLast(1).all { it.second == null })
            val (reply, out) = answers.last()
            assertTrue(reply.gotAllData)
            assertArrayEquals(fram, out!!.fram)
            assertEquals(85, out.bridgeBattery)
            assertTrue(out.serial.isNotEmpty())
        }
        assertTrue(dec.decode(byteArrayOf(0xBF.toByte())).first.hasError)
    }

    @Test
    fun atomDecoder_reportsNoSensorOnBF() {
        val dec = AtomDecoder(null)
        val (r, _) = dec.decode(byteArrayOf(0xBF.toByte()))
        assertTrue(r.hasError)
        assertEquals("NO_SENSOR_FOUND", r.errorMessage)
    }

    /**
     * Memória REAL de sensor (xDrip NFCReaderXTest.data_libre1, patchInfo 9D 08 30 08 1A 24), extraída
     * byte a byte por script: prova o porte do CRC-16 (LibreUtils.computeCRC16) e da leitura do estado e
     * da idade com dados de sensor de verdade, não só com memória montada pelo próprio teste.
     */
    @Test
    fun realSensorFram_fromXdrip_passesCrcAndGivesStatusAndAge() {
        val hex = "4599081b03000000000000000000000000000000000000004624000cd30400009d80b80400005d80c10400109d80ce0400009d80" +
            "d20400e89c80c90400dc5c80c30400c49c80c804008c5c80cb0400645c80cf0400405c80ea0400f85b80280500a85b803c0500805b8048" +
            "05009c5b80320500ec9b802b0500e05b80680400b057804a0300f49b80fd0200d09b80000300145c80420300585b80a00300fc9c802304" +
            "00785d80ca0400949d80f804006c9d80780400d49d807204005c5c80c60400009d80860400089d80580400e09d80310400389e80330400" +
            "e85b80b70400cc5a80a40400185a80dc0400fc5a80e10400905a808b0400d05980180400845980c203002459805b03009c58805b030070" +
            "58807f0300405880e303009c5880ae0400bc58805d0500c41880a50500205880140500bc1780880400fc5780811301004f6a30084b0b58" +
            "51140396805a00cda6147e1a0000f3c86b"
        val fram = ByteArray(hex.length / 2) { hex.substring(2 * it, 2 * it + 2).toInt(16).toByte() }
        assertEquals(344, fram.size)
        assertTrue(LibreBridgeUtils.verifyLibre1Frame(fram))
        assertTrue(LibreBridgeUtils.isSensorReady(fram[4]))
        assertEquals(4993, LibreBridgeUtils.sensorTimeMinutes(fram))
        val bad = fram.copyOf().also { it[100] = (it[100].toInt() xor 1).toByte() }
        assertFalse(LibreBridgeUtils.verifyLibre1Frame(bad))
    }
}
