package com.gluview.app.data.sibionics

import com.algorithm.v1_1_0.CGMReplyPacketContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Sibionics do Brasil: cada minuto entra uma vez no algoritmo, em ordem, e só vale o que ele aceitou. */
class SibionicsV110DecoderTest {
    /** Cada byte do pacote é um minuto, e a glicemia dele é 5,0 mmol/L mais um décimo por minuto. */
    private class FakeLibrary(private val rc: (Int) -> Int = { 1 }, private val out: (Int) -> AlgorithmOutput = { AlgorithmOutput(5.0 + it / 10.0) }) :
        SibionicsDecoder.V110Library {
        val seen = ArrayList<Int>()
        override fun split(raw: ByteArray, out: ArrayList<CGMReplyPacketContext>): Int {
            raw.forEach { b -> out += CGMReplyPacketContext().apply { reply_resule_or_index = b.toInt() } }
            return raw.size
        }
        override fun process(index: Int, packet: CGMReplyPacketContext): Pair<Int, AlgorithmOutput> { seen += index; return rc(index) to out(index) }
        override fun stateJson() = "estado ate ${seen.lastOrNull()}"
        override fun setStateJson(json: String) = 1
        override fun release() {}
    }
    private fun minutes(vararg i: Int) = ByteArray(i.size) { i[it].toByte() }

    @Test fun `minuto recusado pela biblioteca nao vira leitura com o valor do anterior`() {
        val lib = FakeLibrary(rc = { if (it == 11) -2 else 1 })
        val d = SibionicsDecoder(lib, null)
        assertEquals(listOf(10, 12), d.decode(minutes(10, 11, 12)).map { it.index })
        assertEquals(12, d.lastIndex)
    }

    @Test fun `repetido e fora de ordem nao entram duas vezes no algoritmo`() {
        val lib = FakeLibrary(); val d = SibionicsDecoder(lib, null)
        assertEquals(listOf(10, 11, 12), d.decode(minutes(12, 10, 11)).map { it.index })
        assertTrue(d.decode(minutes(10, 11, 12)).isEmpty())
        assertEquals("este sensor não reenvia: a lacuna é aceita na hora", listOf(20), d.decode(minutes(12, 20)).map { it.index })
        assertEquals(listOf(10, 11, 12, 20), lib.seen)
    }

    @Test fun `continua do minuto guardado, e o aviso do algoritmo passa adiante`() {
        val lib = FakeLibrary(out = { AlgorithmOutput(5.0, currentWarning = if (it == 52) 2 else 0) })
        val d = SibionicsDecoder(lib, null, startIndex = 50)
        assertEquals(listOf(51 to false, 52 to true), d.decode(minutes(49, 50, 51, 52)).map { it.index to it.unreliable })
        assertEquals("estado ate 52", d.stateJson())
        val warm = SibionicsDecoder(FakeLibrary(out = { AlgorithmOutput(3.0, temperatureWarning = 2) }), null)
        assertEquals(listOf(false to true), warm.decode(minutes(10)).map { it.unreliable to it.shifted })
    }

    @Test fun `ordem do algoritmo - o primeiro vale, repetido sai, pulo e lacuna`() {
        fun step(index: Int, last: Int) = SibionicsOrder.stepFor(index, last)
        assertEquals(SibionicsOrder.Step.PROCESS, step(7000, -1))
        assertEquals(SibionicsOrder.Step.PROCESS, step(11, 10))
        assertEquals(listOf(SibionicsOrder.Step.SKIP, SibionicsOrder.Step.SKIP), listOf(step(10, 10), step(3, 10)))
        assertEquals(SibionicsOrder.Step.GAP, step(12, 10))
    }
}
