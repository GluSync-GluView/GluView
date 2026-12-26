package com.gluview.app.data.sibionics

import android.app.Application
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.nio.ByteBuffer

/** O que o protocolo da China faz com o que a biblioteca responde. A biblioteca é um dublê; os números dela têm teste à parte. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class SibionicsV112AlgorithmTest {
    private val mac = "AA:BB:CC:DD:EE:FF"
    private var now = 1_800_000_000_000L
    private val made = ArrayList<FakeAlgorithm>()
    private val sent = ArrayList<ByteArray>()

    /** Glicemia = corrente. Com corrente zero repete a última e avisa, como a biblioteca de verdade. */
    private class FakeAlgorithm(private val initRc: Int, private val takesState: Boolean) : SibionicsAlgorithm {
        val seen = ArrayList<Int>()
        var released = false
        private var state = "novo"
        private var last = 0.0
        override fun init(code: String) = initRc
        override fun process(index: Int, current: Double, temperature: Double, targetLow: Double, targetHigh: Double): AlgorithmOutput {
            seen += index
            if (current == 0.0) return AlgorithmOutput(last, currentWarning = 1)
            last = current
            return AlgorithmOutput(current, temperatureWarning = if (temperature < 20.0) 1 else 0, glucoseWarning = if (current < 4.4) 1 else 0)
        }
        override fun version() = "teste"
        override fun stateJson() = state
        override fun setStateJson(json: String): Int { if (takesState) state = json; return 1 }
        override fun release() { released = true }
    }

    private fun protocol(saved: String? = null, savedIndex: Int = -1, initRc: Int = 1, takesState: Boolean = true, reuse: Boolean = false) =
        SibionicsV112Protocol(mac, "1A2B3C4D", "S", saved, savedIndex, null, reuseTransmitter = reuse,
            newAlgorithm = { FakeAlgorithm(initRc, takesState).also { made += it } }, clock = { now })

    /** Registros de 14 bytes: minuto e corrente (em décimos), a 34,5 °C ou à temperatura dada. */
    private fun packet(vararg r: Pair<Int, Int>, temp: Int = 345) = ByteBuffer.allocate(4 + 14 * r.size + 1)
        .put(0xAA.toByte()).put(0x55).put(0x09).put(r.size.toByte()).apply {
            for ((index, current) in r) putShort(index.toShort()).putShort(temp.toShort()).putShort(3010).putShort(current.toShort()).putShort(1).putShort(0).putShort(7)
        }.array()

    private fun SibionicsV112Protocol.receive(raw: ByteArray) = onPacket(raw) { sent += it }
    private fun opened(from: Int) = SibionicsV112Protocol.buildOpenCommand(mac, from)

    @Test fun `corrente zero repete o valor e sai marcada, e a hipoglicemia nao e aviso`() {
        val p = protocol(); p.onReady { sent += it }
        assertEquals(listOf(false), p.receive(packet(100 to 83)).map { it.unreliable })
        val zero = p.receive(packet(101 to 0, 102 to 0))
        assertEquals("o valor continua o que a biblioteca deu", listOf(8.3, 8.3), zero.map { it.mmol })
        assertEquals(listOf(true, true), zero.map { it.unreliable })
        assertEquals("voltou a medir", listOf(false), p.receive(packet(103 to 30)).map { it.unreliable })
        assertEquals("sensor frio: mediu, e o valor sai deslocado", listOf(false to true),
            p.receive(packet(104 to 83, temp = 190)).map { it.unreliable to it.shifted })
    }

    @Test fun `codigo recusado libera o estado nativo e nao pede nada ao sensor`() {
        val p = protocol(initRc = 0); p.onReady { sent += it }
        assertEquals(SibionicsProtocol.Refusal.CODE, p.refusal)
        assertTrue(made.single().released); assertTrue(sent.isEmpty())
        assertTrue(p.receive(packet(100 to 83)).isEmpty())
    }

    @Test fun `estado guardado aceito segue do minuto seguinte`() {
        val p = protocol(saved = "guardado", savedIndex = 499); p.onReady { sent += it }
        assertNull(p.refusal); assertEquals("guardado", p.getContextJson())
        assertArrayEquals(opened(500), sent.single())
    }

    @Test fun `estado guardado que a biblioteca nao entende e refeito desde o minuto 1`() {
        val p = protocol(saved = "lixo", savedIndex = 499, takesState = false); p.onReady { sent += it }
        assertEquals("a que recebeu o lixo não é usada", listOf(true, false), made.map { it.released })
        assertEquals(-1, p.lastProcessedIndex)
        assertArrayEquals(opened(1), sent.single())
    }

    @Test fun `lacuna que o sensor nao preenche nao perde o pacote que a encerrou`() {
        val p = protocol(); p.onReady { sent += it }
        p.receive(packet(10 to 80)); sent.clear()
        repeat(3) {
            assertTrue(p.receive(packet(20 to 90, 21 to 91, 22 to 92)).isEmpty())
            now += 16_000
        }
        assertEquals("pediu três vezes, sempre do 11", listOf(opened(11), opened(11), opened(11)).map { it.toList() }, sent.map { it.toList() })
        assertEquals(listOf(20, 21, 22), p.receive(packet(20 to 90, 21 to 91, 22 to 92)).map { it.index })
        assertEquals("cada minuto uma vez, em ordem", listOf(10, 20, 21, 22), made.single().seen)
        assertEquals("e o seguinte entra direto", listOf(23), p.receive(packet(23 to 93)).map { it.index })
        assertEquals(3, sent.size)
    }

    @Test fun `lacuna preenchida a tempo segue em ordem`() {
        val p = protocol(); p.onReady { sent += it }
        p.receive(packet(10 to 80)); p.receive(packet(12 to 90))
        assertEquals(listOf(11, 12), p.receive(packet(12 to 90, 11 to 85)).map { it.index })
        assertEquals(listOf(10, 11, 12), made.single().seen)
    }

    @Test fun `reset do GS2 so com o pedido exato, uma vez, e a transmissao e reaberta`() {
        val noSession = byteArrayOf(0x04, 0x00, 0x00, 0x00, 0xFC.toByte())
        val p = protocol(reuse = true); p.onReady { sent += it }; sent.clear()
        p.receive(byteArrayOf(0x01, 0x02, 0x0A, 0x04, 0x05))
        assertTrue("terceiro byte 0A não quer dizer nada", sent.isEmpty())
        p.receive(noSession); p.receive(noSession)
        assertArrayEquals(SibionicsV112Protocol.GS2_RESET_BYTES, sent.single())
        p.onTick { sent += it }
        assertEquals("ainda assentando", 1, sent.size)
        now += 6_000; p.onTick { sent += it }; p.onTick { sent += it }
        assertEquals(2, sent.size); assertArrayEquals(opened(1), sent.last())
        assertEquals("os dados seguem normais", listOf(1), p.receive(packet(1 to 80)).map { it.index })
    }

    @Test fun `sem a opcao de transmissor reaproveitado nada e apagado`() {
        val p = protocol(); p.onReady { sent += it }; sent.clear()
        p.receive(byteArrayOf(0x04, 0x00, 0x00, 0x00, 0xFC.toByte()))
        assertTrue(sent.isEmpty()); assertFalse(p.needsReconnect)
    }
}
