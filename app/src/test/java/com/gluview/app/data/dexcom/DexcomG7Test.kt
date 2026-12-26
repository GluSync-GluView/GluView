package com.gluview.app.data.dexcom

import com.eveningoutpost.dexdrip.plugin.IPluginDA
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** PT-3 — Dexcom G7: mensagens, estados do sensor, histórico e tradução da autenticação. */
class DexcomG7Test {

    /** Registro 0x4E no layout do `EGlucoseRxMessage2` do xDrip. */
    private fun egv(secsSinceStart: Int, seq: Int, ageSec: Int, mgdl: Int, state: Int, trend: Int, predicted: Int = 0x3FF): ByteArray =
        ByteBuffer.allocate(19).order(ByteOrder.LITTLE_ENDIAN)
            .put(0x4E).put(0).putInt(secsSinceStart).putShort(seq.toShort()).putShort(0)
            .putShort(ageSec.toShort()).putShort(mgdl.toShort()).put(state.toByte()).put(trend.toByte())
            .putShort(predicted.toShort()).put(0).array()

    @Test fun `pedidos de glicemia e de historico`() {
        assertArrayEquals(byteArrayOf(0x4E), DexcomG7Tx.eGlucose())
        val b = DexcomG7Tx.backfill(0x01020304, 0x0A0B0C0D)
        assertArrayEquals(byteArrayOf(0x59, 4, 3, 2, 1, 0x0D, 0x0C, 0x0B, 0x0A), b)
    }

    @Test fun `leitura valida com horario pela idade`() {
        val now = 1_800_000_000_000L
        val r = DexcomG7Data.reading(egv(secsSinceStart = 2 * 86_400, seq = 576, ageSec = 30, mgdl = 123, state = 0x06, trend = -15), now)!!
        assertEquals(now - 30_000, r.atMs)
        assertEquals("o relógio do sensor é o do envio, não o da medida", now - 2 * 86_400_000L, r.sensorStartMs)
        assertEquals(123, r.mgdl)
        assertEquals(-1.5, r.ratePerMin!!, 1e-9)
        assertEquals("↘", DexcomG7Data.arrow(r.ratePerMin))
        assertTrue(r.valid)
        assertNull(r.predictedMgdl)
    }

    @Test fun `aquecimento, expirado e falha nunca viram glicemia`() {
        val now = 1_800_000_000_000L
        // Sensor diz aquecendo.
        assertFalse(DexcomG7Data.reading(egv(600, 2, 10, 110, 0x02, 0), now)!!.valid)
        // Sensor diz OK, mas com 10 min de vida: ainda é aquecimento.
        assertEquals(G7SensorState.WARMING_UP, DexcomG7Data.reading(egv(600, 2, 10, 110, 0x06, 0), now)!!.state)
        // Quem diz que acabou é o sensor: o de 15 dias continua valendo aos 12.
        assertTrue(DexcomG7Data.reading(egv(12 * 86_400, 9, 10, 110, 0x06, 0), now)!!.valid)
        // Expirado, fim e falhas informados pelo sensor.
        assertEquals(G7SensorState.EXPIRED, G7SensorState.fromByte(0x18))
        assertEquals(G7SensorState.ENDED, G7SensorState.fromByte(0x0f))
        listOf(0x0b, 0x0c, 0x10, 0x16, 0x19, 0x1e).forEach { assertEquals(G7SensorState.FAILED, G7SensorState.fromByte(it)) }
        listOf(0x03, 0x12).forEach { assertEquals("passageiro, não é para trocar", G7SensorState.UNSTABLE, G7SensorState.fromByte(it)) }
        listOf(0x00, 0x03, 0x04, 0x0e, 0x12, 0xC1).forEach { assertFalse(G7SensorState.fromByte(it).usable) }
        // Abaixo de 40 e acima de 400 o G7 está dizendo LO/HI; código de erro e "sem valor" não valem.
        assertTrue(DexcomG7Data.reading(egv(86_400, 2, 10, 39, 0x06, 0), now)!!.valid)
        for (v in listOf(0, 12, 0xFFF)) assertFalse(DexcomG7Data.reading(egv(86_400, 2, 10, v, 0x06, 0), now)!!.valid)
        assertFalse("LO no aquecimento não vale", DexcomG7Data.reading(egv(600, 2, 10, 39, 0x06, 0), now)!!.valid)
    }

    @Test fun `o sensor informa quanto dura`() {
        fun hex(s: String) = s.chunked(2).map { it.toInt(16).toByte() }.toByteArray()
        // Respostas de um G7 de 10 e de um de 15 dias (G7SensorKit, ExtendedVersionMessage).
        assertEquals(G7Lifetime(10 * 1440 + 720, 27), G7Lifetime.parse(hex("5200c0d70d00540600020404ff0c00")))
        assertEquals(G7Lifetime(15 * 1440 + 720, 62), G7Lifetime.parse(hex("5200406f1400880e00010a04ff1100")))
        for (bad in listOf("52", "5201c0d70d005406", "5200000000005406", "5200ffffffffffff")) assertNull(bad, G7Lifetime.parse(hex(bad)))
        assertEquals(G7Lifetime(22_320, 62), G7Lifetime.decode(G7Lifetime(22_320, 62).encode())); assertNull(G7Lifetime.decode(""))
        assertEquals(3, DexcomG7Tx.lifetime().size); assertTrue(DexcomCrc.isValid(DexcomG7Tx.lifetime()))
    }

    @Test fun `tenta um pareado de cada vez, os que sairam de uso por ultimo`() {
        val picker = DexcomG7Picker(trialMs = 100)
        fun pick(at: Long, bonded: List<String>, saved: String = "", retired: Set<String> = setOf("velho")) = picker.pick(bonded, saved, retired, at)
        val all = listOf("velho", "a", "b")
        assertEquals("a", pick(0, all)); assertEquals("a", pick(99, all))
        assertEquals("b", pick(100, all)); assertEquals("velho", pick(200, all)); assertEquals("a", pick(300, all))
        assertTrue("recusou: há outro", picker.refused()); assertEquals("b", pick(301, all))
        assertTrue(picker.refused()); assertEquals("velho", pick(302, all)); assertFalse("ninguém aceitou", picker.refused())
        // O que saiu de uso cede a vez na hora em que um novo é pareado.
        picker.reset()
        assertEquals("velho", pick(0, listOf("velho"))); assertEquals("velho", pick(500, listOf("velho"))); assertEquals("a", pick(501, listOf("velho", "a")))
        // O que já aceitou o código é o único.
        assertEquals("b", pick(502, all, saved = "b")); assertEquals("b", pick(9_999, all, saved = "b")); assertFalse(picker.refused())
        assertNull(pick(10_000, emptyList(), saved = "b"))
    }

    @Test fun `tendencia invalida e setas`() {
        assertNull(DexcomG7Data.trendRate(127))
        assertEquals("", DexcomG7Data.arrow(null))
        assertEquals("→", DexcomG7Data.arrow(0.5))
        assertEquals("↑↑", DexcomG7Data.arrow(3.5))
        assertEquals("↓↓", DexcomG7Data.arrow(-3.0))
    }

    @Test fun `historico em registros de 9 bytes so com estado usavel`() {
        val start = 1_800_000_000_000L
        fun rec(dexTime: Int, mgdl: Int, state: Int, trend: Int) =
            ByteBuffer.allocate(9).order(ByteOrder.LITTLE_ENDIAN).putInt(dexTime).putShort(mgdl.toShort())
                .put(state.toByte()).put(0).put(trend.toByte()).array()
        val stream = rec(3_600, 100, 0x06, 0) + rec(3_900, 105, 0x02, 0) + rec(4_200, 110, 0x06, 10) + rec(0, 120, 0x06, 0) + byteArrayOf(1, 2)
        val out = DexcomG7Data.backfill(stream, start)
        assertEquals(listOf(100, 110), out.map { it.mgdl })
        assertEquals(start + 3_600_000L, out[0].atMs)
        assertEquals(1.0, out[1].ratePerMin!!, 1e-9)
        assertEquals(3_600, DexcomG7Data.dexTime(start, start + 3_600_000L))
    }

    @Test fun `codigo de pareamento tem 4 digitos`() {
        assertTrue(DexcomG7Auth.isValidPairingCode("1234"))
        listOf("123", "12345", "12a4", "").forEach { assertFalse(DexcomG7Auth.isValidPairingCode(it)) }
    }

    /** Plugin falso: devolve as respostas programadas. */
    private class FakePlugin(var next: Array<ByteArray?>?, var respond: Boolean = true, var throwOnResponse: Exception? = null,
                             var bond: Boolean = false, var key: ByteArray? = null) : IPluginDA {
        var connected = false
        override fun aNext() = next
        override fun bNext() = arrayOf<ByteArray>()
        override fun cNext() = arrayOf<ByteArray>()
        override fun amConnected() { connected = true }
        override fun bondNow(data: ByteArray?) = bond
        override fun receivedResponse(data: ByteArray?): Boolean { throwOnResponse?.let { throw it }; return respond }
        override fun receivedResponse2(data: ByteArray?) = false
        override fun receivedResponse3(data: ByteArray?) = false
        override fun receivedData(data: ByteArray?) = respond
        override fun receivedData2(data: ByteArray?) = false
        override fun receivedData3(data: ByteArray?) = false
        override fun getPersistence(channel: Int) = if (channel == 1) key else ByteArray(0)
        override fun setPersistence(channel: Int, data: ByteArray?) = true
        override fun getStatus() = ""
        override fun getName() = "fake"
    }

    @Test fun `dados longos vao em pedacos de 20 na ExtraData e depois o comando`() {
        val data = ByteArray(45) { it.toByte() }
        val plugin = FakePlugin(arrayOf(byteArrayOf(0x0A, 0), data))
        val ops = DexcomG7Auth(plugin).onReady()
        assertTrue(plugin.connected)
        assertEquals(listOf(20, 20, 5), ops.filterIsInstance<G7AuthOp.WriteExtraData>().map { it.chunk.size })
        assertArrayEquals(byteArrayOf(0x0A, 0), (ops.last() as G7AuthOp.WriteAuth).command)
    }

    @Test fun `autenticado devolve a chave para guardar`() {
        val key = ByteArray(16) { 7 }
        val ops = DexcomG7Auth(FakePlugin(arrayOf(byteArrayOf(0x4E)), key = key)).onAuthentication(byteArrayOf(5, 1, 1))
        assertArrayEquals(key, (ops.single() as G7AuthOp.Authenticated).sharedKey)
    }

    @Test fun `bond pedido pelo sensor`() {
        val ops = DexcomG7Auth(FakePlugin(null, respond = false, bond = true)).onAuthentication(byteArrayOf(6, 0x19))
        assertEquals(listOf(G7AuthOp.CreateBond), ops)
    }

    @Test fun `sem pareamento do app oficial pede o app oficial`() {
        val missingCert = DexcomG7Auth(FakePlugin(null, throwOnResponse = java.security.InvalidParameterException("Missing QR code")))
        assertEquals(listOf(G7AuthOp.NeedsOfficialPairing), missingCert.onAuthentication(byteArrayOf(5, 1, 0)))
        val bondFailure = DexcomG7Auth(FakePlugin(arrayOf(byteArrayOf(1), null, null)))
        assertEquals(listOf(G7AuthOp.NeedsOfficialPairing), bondFailure.onAuthentication(byteArrayOf(5, 0, 0)))
    }

    @Test fun `codigo errado`() {
        val ops = DexcomG7Auth(FakePlugin(null, throwOnResponse = SecurityException("Mismatch"))).onAuthentication(byteArrayOf(3))
        assertEquals(listOf(G7AuthOp.WrongCode), ops)
    }

    @Test fun `chave salva recusada e esquecida, sem culpar o codigo nem o pareamento`() {
        val key = ByteArray(16) { 9 }
        // Biblioteca de verdade: com a chave salva ela pula as rodadas e pede o desafio direto.
        val plugin = jamorham.keks.Plugin("1234")
        val auth = DexcomG7Auth(plugin).also { it.loadSavedKey(key) }
        assertEquals(0x02, auth.onReady().filterIsInstance<G7AuthOp.WriteAuth>().single().command[0].toInt())
        auth.onAuthentication(ByteArray(17).also { it[0] = 3 }) // desafio do sensor
        for (status in listOf(byteArrayOf(5, 0, 0), byteArrayOf(5, 0, 1), byteArrayOf(5, 1, 3)))
            assertTrue(DexcomG7Auth.isRefusal(status))
        assertEquals(listOf(G7AuthOp.SavedKeyRefused), auth.onAuthentication(byteArrayOf(5, 0, 0)))
        // Na conexão seguinte, sem a chave, começa pela primeira rodada do pareamento.
        val again = DexcomG7Auth(plugin).onReady().filterIsInstance<G7AuthOp.WriteAuth>().single().command
        assertEquals(0x0A, again[0].toInt()); assertEquals(0, again[1].toInt())
    }

    @Test fun `chave salva aceita nao e recusa, e sem chave a recusa segue pedindo o app oficial`() {
        assertFalse(DexcomG7Auth.isRefusal(byteArrayOf(5, 1, 1)))
        assertFalse(DexcomG7Auth.isRefusal(byteArrayOf(3, 0, 0))); assertFalse(DexcomG7Auth.isRefusal(byteArrayOf(5, 0)))
        val key = ByteArray(16) { 7 }
        val ok = DexcomG7Auth(FakePlugin(arrayOf(byteArrayOf(0x4E)), key = key)).also { it.loadSavedKey(key) }
        assertTrue(ok.onAuthentication(byteArrayOf(5, 1, 1)).single() is G7AuthOp.Authenticated)
    }

    @Test fun `com dois G7 pareados o antigo fica para tras`() {
        assertEquals("NOVO", pickG7(listOf("VELHO", "NOVO"), saved = "", retired = "VELHO"))
        assertEquals("VELHO", pickG7(listOf("VELHO"), saved = "", retired = "VELHO")) // só tem ele: segue
        assertEquals("SALVO", pickG7(listOf("OUTRO", "SALVO"), saved = "SALVO", retired = ""))
        assertEquals("OUTRO", pickG7(listOf("OUTRO"), saved = "SALVO", retired = ""))
        assertNull(pickG7(emptyList(), saved = "SALVO", retired = ""))
    }

    @Test fun `libkeks de verdade abre a primeira rodada do EC-JPAKE`() {
        val plugin = jamorham.keks.Plugin("1234")
        val first = DexcomG7Auth(plugin).onReady()
        // Rodada 1: só o comando de chave (0x0A, 0x00), sem dados.
        val cmd = first.filterIsInstance<G7AuthOp.WriteAuth>().single().command
        assertEquals(2, cmd.size)
        assertEquals(0, cmd[1].toInt())
        // Pacote da rodada vindo do sensor ainda incompleto: nada a fazer.
        assertTrue(DexcomG7Auth(plugin).onExtraData(ByteArray(20)).isEmpty())
    }
}
