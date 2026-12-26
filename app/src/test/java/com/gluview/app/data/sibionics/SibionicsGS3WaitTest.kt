package com.gluview.app.data.sibionics

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** GS3: o que o sensor não respondeu não pode segurar a glicemia de agora. */
class SibionicsGS3WaitTest {
    private val mac = "F6:09:FF:E2:20:B2"
    private val iv = SibionicsGS3Protocol.makeIv(SibionicsGS3Protocol.parseMacToAddress(mac))
    private var now = 1_800_000_000_000L
    private val sent = ArrayList<ByteArray>()
    private val p = SibionicsGS3Protocol(mac, clock = { now })

    private fun wire(plain: ByteArray): ByteArray {
        SibionicsGS3Protocol.computeChecksum(plain)
        return SibionicsGS3Protocol.ofbCrypt(SibionicsGS3Protocol.TRANSPORT_KEY, iv, plain)
    }
    private fun plain(wire: ByteArray) = SibionicsGS3Protocol.ofbCrypt(SibionicsGS3Protocol.TRANSPORT_KEY, iv, wire)
    private fun receive(plain: ByteArray) = p.onPacket(wire(plain)) { sent += plain(it) }
    private fun tick(afterMs: Long): List<SibionicsProtocol.Reading> { now += afterMs; return p.onTick { sent += plain(it) } }
    private fun connect() = p.onReady { sent += plain(it) }

    private fun auth(status: Int = 1, error: Int = 0) = receive(byteArrayOf(4, 0xE2.toByte(), status.toByte(), error.toByte(), 0))
    private fun answer(query: Byte) = receive(byteArrayOf(4, 0xF0.toByte(), query, 0, 0))
    private fun record(cmd: Int, index: Int, missing: Int, tenths: Int = 55) = receive(ByteArray(24).also { b ->
        b[0] = 23; b[1] = cmd.toByte(); b[2] = 1
        ByteBuffer.wrap(b).order(ByteOrder.LITTLE_ENDIAN).putShort(3, index.toShort()).putShort(9, 1500).putShort(11, tenths.toShort())
            .putShort(17, 3000).putShort(21, missing.toShort())
    })
    private fun historyEnd() = receive(byteArrayOf(7, 0x39, 0, 0, 0, 0, 0, 0))
    /** De qual minuto o app pediu o histórico; null = o último comando não foi esse. */
    private fun askedFrom(cmd: ByteArray): Int? =
        if (cmd[1] == 0x39.toByte()) ByteBuffer.wrap(cmd).order(ByteOrder.LITTLE_ENDIAN).getShort(2).toInt() else null

    private fun upToHistory() { connect(); auth(); SibionicsGS3Protocol.QUERIES.forEach { answer(it) }; assertEquals(1, askedFrom(sent.last())) }

    @Test fun `historico que nao vem e pedido de novo e depois libera as leituras ao vivo`() {
        upToHistory()
        assertTrue("o começo da regra não muda", record(0x32, 100, 0).isEmpty())
        val asked = sent.size
        assertTrue(tick(59_000).isEmpty()); assertEquals("ainda no prazo", asked, sent.size)
        assertTrue(tick(2_000).isEmpty()); assertEquals("pede de novo", asked + 1, sent.size); assertEquals(1, askedFrom(sent.last()))
        assertTrue(record(0x32, 101, 0).isEmpty())
        assertEquals(listOf(100, 101), tick(61_000).map { it.index })
        assertEquals("e a próxima já passa direto", listOf(102), record(0x32, 102, 0).map { it.index })
        assertFalse(p.needsReconnect); assertNull(p.refusal)
    }

    @Test fun `historico que chega depois do prazo ainda entra, e o que faltou e pedido na proxima conexao`() {
        upToHistory()
        record(0x32, 100, 0); tick(61_000); assertEquals(1, tick(61_000).size)
        assertEquals(listOf(98), record(0x39, 98, 1).map { it.index })
        assertEquals("sem o fim do histórico, o piso não anda", 0, p.lastProcessedIndex)
        upToHistory()
        assertTrue("a que já foi entregue não se repete", record(0x39, 98, 1).isEmpty())
        assertEquals(listOf(99), record(0x39, 99, 0).map { it.index })
        assertEquals(100, p.lastProcessedIndex)
    }

    @Test fun `historico comprido nao vence enquanto continua chegando`() {
        upToHistory()
        val asked = sent.size
        for (i in 1..5) { now += 50_000; record(0x39, i, 100 - i); assertTrue(p.onTick { sent += it }.isEmpty()) }
        assertEquals(asked, sent.size)
        tick(61_000)
        assertEquals("parou no 5: pede do 6", 6, askedFrom(sent.last()))
    }

    @Test fun `consulta sem resposta e repetida e depois pulada`() {
        connect(); auth()
        val query = sent.last()
        tick(31_000); assertArrayEquals(query, sent.last())
        tick(31_000); assertEquals("foi direto ao histórico", 1, askedFrom(sent.last()))
        record(0x32, 100, 0)
        assertEquals(listOf(100), historyEnd().map { it.index })
    }

    @Test fun `sem resposta a autenticacao abre outra conexao`() {
        connect(); tick(31_000); assertEquals(2, sent.size); assertFalse(p.needsReconnect)
        tick(31_000); assertTrue(p.needsReconnect); assertNull("não é recusa", p.refusal)
        connect(); assertFalse(p.needsReconnect)
        auth(); assertEquals(0xF0.toByte(), sent.last()[1])
    }

    @Test fun `conta recusada duas vezes seguidas encerra e avisa`() {
        connect(); auth(status = 0)
        assertTrue(p.needsReconnect); assertNull(p.refusal)
        connect(); auth(status = 1, error = 3)
        assertEquals(SibionicsProtocol.Refusal.ACCOUNT, p.refusal)
    }

    @Test fun `sensor V2 e reconhecido pela primeira resposta e recusado as claras`() {
        connect()
        assertTrue(p.onPacket(byteArrayOf(4, 0, 0, 0, 0xFC.toByte())) { sent += it }.isEmpty())
        assertEquals(SibionicsProtocol.Refusal.VERSION, p.refusal)
    }

    @Test fun `a tensao do eletrodo nao e a bateria`() {
        upToHistory(); record(0x32, 100, 0)
        assertEquals(listOf(0), historyEnd().map { it.batteryMv })
    }
}
