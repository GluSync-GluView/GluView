package com.gluview.app.data.medlevensohn

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZoneOffset

/**
 * Plano 27, B1 — conferência cruzada do protocolo AiDEX X / LinX / Smart 2.0 com uma SEGUNDA
 * implementação independente, o T1DMDROID (GPL-3: núcleo em Rust `crates/t1dm-core/src/aidex_session.rs`
 * e os codecs Kotlin de teste `AidexSessionCodec`/`AidexCodec`), mais vetores reais que estão nos
 * autotestes e comentários do Juggluco 11.5.7 (`aidexx/crc.cpp`, `aidexx/java.cpp`).
 *
 * O Juggluco segue como referência absoluta. Onde os dois divergem (ID relativo do histórico, sequência
 * de ativação, bit de aquecimento, faixa da leitura ao vivo), vale o Juggluco — a lista está em
 * `Projeto DM1/GluView/13_medlevensohn_sibionics_sa_lacunas.md`. Aqui só entra o que os dois concordam.
 */
class MedLevensohnCrossCheckTest {

    private fun hex(s: String) = s.replace(" ", "").chunked(2).map { it.toInt(16).toByte() }.toByteArray()
    private fun ByteArray.toHex() = joinToString("") { "%02x".format(it) }
    private val sp: ZoneId = ZoneId.of("America/Sao_Paulo")
    private val now = LocalDateTime.of(2026, 11, 7, 15, 0, 0).toInstant(ZoneOffset.UTC).toEpochMilli()

    // T1DMDROID `aidex_session.rs` (testes): serial sintético, chave-mestra e bloco f002 de exemplo.
    private val serial = "00000T1DM1"
    private val iv = hex("47 8C E9 1D 19 6C F6 CD CE F5 62 A3 BF 93 6A 04")
    private val askKey = hex("B7 92 60 F2 0C 5F F2 05 12 C0 7C D7 A0 CC 08 0F")
    private val master = hex("00 01 02 03 04 05 06 07 08 09 0A 0B 0C 0D 0E 0F")
    private val blob = hex("AA 5C 7C E5 1D 0C 86 DB 1B 91 72 8A B9 5B 3E 63 E0")
    private val session = hex("0F 1E 2D 3C 4B 5A 69 78 87 96 A5 B4 C3 D2 E1 F0")

    // ── Chaves ──────────────────────────────────────────────────────────────────

    @Test
    fun `IV e pedido de chave do serial batem com o T1DMDROID`() {
        assertArrayEquals(iv, MedLevensohnCrypto.deriveIv(serial))
        assertArrayEquals(askKey, MedLevensohnCrypto.deriveAskKeyPayload(serial))
    }

    @Test
    fun `chave de sessao derivada do bloco f002 bate com o T1DMDROID`() {
        assertArrayEquals(session, MedLevensohnCrypto.deriveSessionKey(blob, master, iv))
        assertEquals(0xA3, MedLevensohnCrc.crc8Maxim(session))
    }

    @Test
    fun `chave de sessao com CRC8 errado ou tamanho errado e recusada`() {
        val bad = blob.copyOf().also { it[16] = (it[16].toInt() xor 0xFF).toByte() }
        assertNull(MedLevensohnCrypto.deriveSessionKey(bad, master, iv))
        assertNull(MedLevensohnCrypto.deriveSessionKey(blob.copyOf(16), master, iv))
        assertNull(MedLevensohnCrypto.deriveSessionKey(blob, master.copyOf(15), iv))
        val otherIv = MedLevensohnCrypto.deriveIv("00000T1DM0")
        assertNull(MedLevensohnCrypto.deriveSessionKey(blob, master, otherIv))
    }

    @Test
    fun `CRC8 de uma chave de sessao real do Juggluco`() {
        // aidexx/crc.cpp, bloco TEST: 16 bytes de chave + o CRC8 que veio do sensor (0x64).
        val real = hex("dd 3f a6 5f ed 53 0f 30 73 3d 2c 04 59 7b 02 78 64")
        assertEquals(0x64, MedLevensohnCrc.crc8Maxim(real, 0, 16))
    }

    // ── Quadros cifrados e comandos ─────────────────────────────────────────────

    @Test
    fun `quadro cifrado do pedido de informacoes bate com o T1DMDROID`() {
        val ct = MedLevensohnCrypto.aesCfb128Encrypt(MedLevensohnCommands.DEVICE_INFO, session, iv)
        assertEquals("50f314", ct.toHex())
        assertArrayEquals(MedLevensohnCommands.DEVICE_INFO, MedLevensohnCrypto.aesCfb128Decrypt(hex("50 f3 14"), session, iv))
    }

    @Test
    fun `tabela de comandos bate com a do T1DMDROID`() {
        val table = mapOf(
            "10c1f3" to MedLevensohnCommands.DEVICE_INFO,          // deviceInfo
            "11e0e3" to MedLevensohnCommands.GET_BROADCAST,        // getBroadcast
            "21b3d5" to MedLevensohnCommands.GET_START_TIME,       // getStartTime
            "22d0e5" to MedLevensohnCommands.GET_LAST_ID,          // getLastId
            "31018a3b" to MedLevensohnCommands.PREPARE_NEW_SENSOR, // prepareNewSensor
            "34017fc4" to MedLevensohnCommands.SET_AUTO_UPDATE,    // setAutoUpdate
            "35014ef7" to MedLevensohnCommands.SET_DYNAMIC_ADV_MODE, // setDynamicAdvMode
            "f2ad2e" to MedLevensohnCommands.UNPAIR,               // "disconnect" no T1DMDROID
        )
        table.forEach { (want, cmd) -> assertEquals(want, cmd.toHex()) }
        // Ida e volta pela cifra: o que sai decifrado é o que entrou.
        table.values.forEach { cmd ->
            val ct = MedLevensohnCrypto.aesCfb128Encrypt(cmd, session, iv)
            assertArrayEquals(cmd, MedLevensohnCrypto.aesCfb128Decrypt(ct, session, iv))
        }
    }

    @Test
    fun `pedido de historico - u16 LE do T1DMDROID e CRC real do Juggluco`() {
        assertEquals("230201", MedLevensohnCommands.getHistory(0x0102).copyOfRange(0, 3).toHex())
        // aidexx/crc.cpp, bloco TEST2: CRC16 de "23 01 00" é 0x203b (LE "3b 20").
        assertEquals("2301003b20", MedLevensohnCommands.getHistory(1).toHex())
    }

    @Test
    fun `hora local de 9 bytes e o mesmo instante do T1DMDROID`() {
        val lst = LocalStartTime(2026, 2, 15, 12, 33, 54, timeZoneQuarterHours = 4, dstQuarterHours = 0)
        assertEquals("ea07020f0c21360400", lst.toBytes().toHex())
        assertEquals(1_771_155_234L, lst.epochSeconds())
        // Fuso a oeste de UTC passa pelo byte com sinal.
        val west = LocalStartTime(2026, 7, 4, 9, 0, 0, timeZoneQuarterHours = -20, dstQuarterHours = 0).toBytes()
        assertEquals((-20).toByte(), west[7])
        assertEquals(-20, LocalStartTime.parse(west, 0)!!.timeZoneQuarterHours)
    }

    // ── Respostas do sensor ─────────────────────────────────────────────────────

    @Test
    fun `0x121 do T1DMDROID da o mesmo inicio`() {
        val step = MedLevensohnSession.onMain(MedLevensohnCommands.withCrc(hex("21 01 EA 07 02 0F 0C 21 36 04 00")),
            MedLevState(unbonded = false), true, now, sp)
        assertEquals(1_771_155_234L, step.state.startSec)
    }

    @Test
    fun `0x111 do T1DMDROID - 115 mg_dL no minuto 1418 com tendencia 8`() {
        val last = LastPastGlucose.parse(hex("8A 05 00 00 08 73 80 63"))!!
        assertEquals(1418, last.minFromStart); assertEquals(8, last.trend)
        assertEquals(115, last.glucoseMgDl); assertTrue(last.valid); assertEquals(0x63, last.quality)
        val s = MedLevState(hasTime = true, startSec = 1_771_155_234L, unbonded = false)
        val step = MedLevensohnSession.onMain(MedLevensohnCommands.withCrc(hex("11 01 8A 05 00 00 08 73 80 63")), s, true, now, sp)
        assertEquals(listOf(MedLevReading(1418, 115, 8, live = true)), step.readings)
    }

    @Test
    fun `0x122 do T1DMDROID - ultimo id 0x0457`() {
        val step = MedLevensohnSession.onMain(MedLevensohnCommands.withCrc(hex("22 01 01 00 01 00 57 04")),
            MedLevState(hasTime = true, startSec = 1L, lastReceivedId = 0x0450), true, now, sp)
        assertEquals(0x0457, step.state.lastHistoricPos)
        assertArrayEquals(MedLevensohnCommands.getHistory(0x0451), step.reply)
    }

    @Test
    fun `0x123 do T1DMDROID - ids a partir de startId e invalido fora`() {
        // startId 1000; 118 válida; 92 válida com o bit de aquecimento; 0 inválida.
        val plain = MedLevensohnCommands.withCrc(hex("23 01 E8 03 76 80 5C 84 00 00"))
        val s = MedLevState(hasTime = true, startSec = 1L, lastReceivedId = 999, lastHistoricPos = 1003)
        val step = MedLevensohnSession.onMain(plain, s, true, now, sp)
        // Juggluco não olha o bit de aquecimento no histórico (o T1DMDROID marca): os dois válidos entram.
        assertEquals(listOf(MedLevReading(1000, 118, null, false), MedLevReading(1001, 92, null, false)), step.readings)
        assertEquals(1002, step.state.lastReceivedId)
    }

    @Test
    fun `leitura ao vivo do T1DMDROID - tipo, tendencia, minuto, glicemia e aquecimento`() {
        val cur = CurrentGlucose.parse(hex("01 00 00 08 8a 05 73 80 00 00 00 00 00 00 00"))!!
        assertEquals(1, cur.type); assertEquals(8, cur.trend); assertEquals(1418, cur.minFromStart)
        assertEquals(115, cur.glucoseMgDl); assertTrue(cur.valid); assertFalse(cur.warmup)
        val warm = CurrentGlucose.parse(hex("01 00 00 00 00 00 64 84 00 00 00 00 00 00 00"))!!
        assertEquals(100, warm.glucoseMgDl); assertTrue(warm.warmup); assertTrue(warm.valid)
        assertNull(CurrentGlucose.parse(ByteArray(14)))
    }

    @Test
    fun `0x110 - exemplo real do Juggluco e o do T1DMDROID`() {
        // aidexx/java.cpp, comentário em deviceInfo: versão 1.8.2.0, 15 dias, "GX-01S".
        val jug = MedLevDeviceInfo.parse(MedLevensohnCommands.withCrc(hex("10 01 00 00 01 08 02 00 0F 00 47 58 2D 30 31 53 00 00 00 00")))
        assertEquals(MedLevDeviceInfo(model = 0, firmware = "1.8.2.0", lifeDays = 15, model2 = 0, name = "GX-01S"), jug)
        val t1 = MedLevDeviceInfo.parse(MedLevensohnCommands.withCrc(hex("10 01 02 01 01 08 02 00 0F 07") + "GX-01S".toByteArray() + ByteArray(4)))
        assertEquals(MedLevDeviceInfo(model = 0x0102, firmware = "1.8.2.0", lifeDays = 15, model2 = 7, name = "GX-01S"), t1)
        // Outro código, CRC errado ou curto demais: não é 0x110.
        assertNull(MedLevDeviceInfo.parse(MedLevensohnCommands.withCrc(hex("11 01 00 00 01 08 02 00 0F 00"))))
        assertNull(MedLevDeviceInfo.parse(hex("10 01 00 00 01 08 02 00 0F 00 00 00")))
        assertNull(MedLevDeviceInfo.parse(MedLevensohnCommands.withCrc(hex("10 01 00"))))
    }

    // ── Anúncio: soma do seed em 32 bits ────────────────────────────────────────

    @Test
    fun `anuncio com soma acima de 2^32 passa no CRC como no uint32 do Juggluco`() {
        // Anúncio real do Juggluco com o bloco protegido trocado por valores plausíveis: qualidade 0x4d
        // e 200 mg/dL na 2ª leitura anterior fazem a soma das 4 palavras passar de 2^32 (0x1_15CE_9188).
        // CRC calculado fora do GluView, em Python com soma uint32 como o C (`glucose.h: mkseed`).
        val adv = intArrayOf(
            0x02, 0x01, 0x06, 0x03, 0x02, 0x1F, 0x18, 0x17, 0xFF, 0x59, 0x00,
            0x94, 0x4B, 0x00, 0x00, 0xFB, 0x77, 0x80, 0x4D, 0x79, 0x80, 0x4D, 0xC8, 0x80, 0x4D, 0x00, 0x00,
            0x1D, 0x3E, 0x3E, 0xBF,
            0x13, 0x09, 0x41, 0x69, 0x44, 0x45, 0x58, 0x20, 0x58, 0x2D, 0x32, 0x32, 0x32, 0x32, 0x32, 0x41, 0x32, 0x57, 0x43, 0x38,
            0x08, 0xFF, 0x59, 0x00, 0x00, 0xF4, 0x05, 0x8A, 0x36, 0x00, 0x00
        ).map { it.toByte() }.toByteArray()
        val parsed = MedLevensohnAdvertisement.parse(adv)
        assertNotNull(parsed)
        assertTrue("CRC do anúncio com soma > 2^32", parsed!!.crcOk)
        assertEquals(119, parsed.last.glucoseMgDl)
        assertEquals(listOf(121, 200), parsed.previous.map { it.glucoseMgDl })
    }
}
