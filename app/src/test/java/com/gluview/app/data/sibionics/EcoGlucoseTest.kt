package com.gluview.app.data.sibionics

import com.gluview.app.data.sibionics.v116a.SibionicsV116A
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.sin

class EcoGlucoseTest {

    /** Registros de um sensor inventado: glicemia subindo e descendo, com o sinal mais forte no começo. */
    private fun sensor(minutes: Int) = (1..minutes).map { i ->
        val signal = (7.5 + 3.0 * sin(i / 95.0) + 1.6 * sin(i / 37.0 + 1)) * 0.8 * (1 + 0.3 * exp(-i / 120.0))
        EcoRecord(i, START + i * 60L, 335, 0, Math.round(signal * 10).toInt(), 0, 0)
    }

    private class Memory(var records: List<EcoRecord>) : EcoRecordStore {
        override suspend fun resume(transmitter: String, sensorCode: String) = null
        override suspend fun open(transmitter: String, startSecs: Long, sensorCode: String) = error("não usado")
        override suspend fun indexes(sessionId: Long) = records.map { it.index }
        override suspend fun save(sessionId: Long, records: List<EcoRecord>, nextIndex: Int) = 0
        override suspend fun startOver(transmitter: String, startSecs: Long) = Unit
        override suspend fun records(sessionId: Long, from: Int, to: Int, limit: Int) =
            records.filter { it.index in from..to }.take(limit)
    }

    private fun session(next: Int, id: Long = 1, code: String = CODE) = EcoStoredSession(id, START, code, next)

    /** Roda tudo de uma vez e devolve o que saiu, com a situação final. */
    private fun run(records: List<EcoRecord>, next: Int = records.last().index + 1, code: String = CODE): Pair<List<EcoGlucose>, EcoGlucoseState> = runBlocking {
        val out = mutableListOf<EcoGlucose>()
        val tracker = EcoGlucoseTracker(Memory(records), { _, values -> out += values })
        tracker.advance(session(next, code = code))
        out to tracker.state
    }

    /** Linhas publicadas pelo JugglucoNG, tiradas da biblioteca original (sensibilidade 1,44). */
    @Test fun `algoritmo V116A da os mesmos numeros da biblioteca original`() {
        val algorithm = SibionicsV116A(1.44f)
        val rows = javaClass.getResource("/sibionics/v116a_startup.csv")!!.readText().trim().lines().drop(1).map { it.split(",") }
        assertEquals(130, rows.size)
        rows.forEach { (index, raw, temperature, expected) ->
            assertEquals("minuto $index", expected.toFloat(), algorithm.process(raw.toFloat(), temperature.toFloat(), index.toInt()), 1e-5f)
        }
    }

    @Test fun `uma glicemia a cada 5 minutos, da primeira hora em diante, com a conta do app oficial`() {
        val records = sensor(600)
        val algorithm = SibionicsV116A(EcoSensorCode.sensitivity(CODE)!!.toFloat())
        val expected = records.map { it.index to algorithm.process(it.currentRaw / 10f, 33.5f, it.index) }
            .filter { (i, v) -> i >= 60 && v > 0 }.map { (i, v) -> i to Math.round(10f * (v.toDouble() * 1.035f).toFloat()) / 10.0 }
        val (values, state) = run(records)
        assertEquals((60..600 step 5).toList(), values.map { it.index })
        assertEquals(expected, values.map { it.index to it.mmol })
        assertEquals(START + 60 * 60L, values.first().timeSecs)
        assertTrue(values.all { it.mmol in 2.0..20.0 })
        assertTrue("subiu, parou e desceu", values.map { it.arrow }.containsAll(listOf("↗", "→", "↘")))
        assertEquals(EcoGlucoseState.READING, state)
    }

    @Test fun `aos poucos ou de uma vez, e refeito ao abrir o app, o resultado e o mesmo`() = runBlocking {
        val records = sensor(3000)
        val out = mutableListOf<EcoGlucose>()
        val tracker = EcoGlucoseTracker(Memory(records), { _, values -> out += values })
        for (next in listOf(2, 61, 62, 1500, 1500, 2999, 3001)) tracker.advance(session(next))
        assertEquals(run(records).first, out)
        assertEquals("nada repetido", out.size, out.map { it.index }.toSet().size)
    }

    @Test fun `registro que ainda pode chegar nao e pulado`() {
        // O 500 se perdeu no ar: o leitor vai pedi-lo de novo, então o cálculo espera no 499.
        val (values, _) = run(sensor(900).filter { it.index != 500 }, next = 500)
        assertEquals(495, values.last().index)
    }

    @Test fun `aquecendo - nada na tela`() {
        val (values, state) = run(sensor(45))
        assertTrue(values.isEmpty())
        assertEquals(EcoGlucoseState.PREPARING, state)
    }

    @Test fun `sem o comeco do historico nao ha glicemia`() {
        val (values, state) = run(sensor(3000).drop(700))
        assertTrue(values.isEmpty())
        assertEquals(EcoGlucoseState.NO_HISTORY, state)
    }

    @Test fun `poucos minutos perdidos passam, mais de meia hora nao`() {
        val records = sensor(3000)
        val few = run(records.filter { it.index !in 1000..1029 })
        assertEquals(EcoGlucoseState.READING, few.second)
        val whole = run(records).first.associateBy { it.index }
        val worst = few.first.maxOf { abs(it.mmol - whole.getValue(it.index).mmol) }
        assertTrue("diferença máxima de $worst mmol/L", worst <= 2.0)
        val many = run(records.filter { it.index !in 1000..1030 })
        assertEquals(EcoGlucoseState.NO_HISTORY, many.second)
        assertEquals("o que veio antes do buraco vale", 995, many.first.last().index)
    }

    @Test fun `transmissor solto nao vira hipoglicemia nem estraga a leitura depois`() {
        val records = sensor(3000)
        fun loose(range: IntRange) = records.map { if (it.index in range) it.copy(currentRaw = 1) else it }
        val during = run(loose(1000..1020).take(1020))
        assertEquals(EcoGlucoseState.BAD_SIGNAL, during.second)
        assertEquals(995, during.first.last().index)
        val after = run(loose(1000..1020))
        assertEquals(EcoGlucoseState.READING, after.second)
        val whole = run(records).first.associateBy { it.index }
        val worst = after.first.maxOf { abs(it.mmol - whole.getValue(it.index).mmol) }
        assertTrue("diferença máxima de $worst mmol/L", worst <= 2.0)
    }

    @Test fun `sem o codigo do sensor nao ha glicemia, e ler a caixa resolve`() = runBlocking {
        val out = mutableListOf<EcoGlucose>()
        val tracker = EcoGlucoseTracker(Memory(sensor(600)), { _, values -> out += values })
        tracker.advance(session(601, code = ""))
        assertEquals(EcoGlucoseState.NO_CODE, tracker.state)
        assertTrue(out.isEmpty())
        // Etiqueta lida, mas sem sensibilidade: outro aviso, porque ler a caixa de novo não adianta.
        tracker.advance(session(601, code = "SENSORAAAAAAAA"))
        assertEquals(EcoGlucoseState.NO_SENSITIVITY, tracker.state)
        assertTrue(out.isEmpty())
        tracker.advance(session(601))
        assertEquals(EcoGlucoseState.READING, tracker.state)
        assertEquals(109, out.size)
    }

    @Test fun `sensor novo comeca a conta do zero`() = runBlocking {
        val out = mutableListOf<EcoGlucose>()
        val store = Memory(sensor(3000))
        val tracker = EcoGlucoseTracker(store, { _, values -> out += values })
        tracker.advance(session(3001))
        out.clear()
        store.records = sensor(600)
        tracker.advance(session(601, id = 2))
        assertEquals(run(sensor(600)).first, out)
    }

    private companion object {
        const val START = 1_790_000_000L
        /** Código público dos testes do SibionicsKit. */
        const val CODE = "2FNN4KKV1DG74N"
    }
}
