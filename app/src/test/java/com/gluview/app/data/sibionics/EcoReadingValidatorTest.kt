package com.gluview.app.data.sibionics

import com.gluview.app.data.sibionics.EcoReadingValidator.Verdict
import org.junit.Assert.assertEquals
import org.junit.Test

class EcoReadingValidatorTest {

    private val start = 1_790_000_000L
    private val now = start + 30_000 * 60L

    private fun record(index: Int, shiftSecs: Long = 0) = EcoRecord(index, start + index * 60L + shiftSecs, 325, 0, 62, 0, 0)
    private fun Verdict.indexes() = (this as Verdict.Accepted).records.map { it.index }

    @Test fun `aceita em ordem, inclusive aquecimento e depois do prazo`() {
        val v = EcoReadingValidator()
        assertEquals(listOf(1, 2, 59), v.check(listOf(record(59), record(1), record(2)), now).indexes())
        assertEquals(start, v.startSecs)
        assertEquals("fim do prazo é aviso, não corte", listOf(20_161), v.check(listOf(record(20_161)), now).indexes())
    }

    @Test fun `ignora o que ja foi gravado, e so o que foi gravado`() {
        val v = EcoReadingValidator(start, storedIndexes = listOf(1, 2))
        val new = v.check(listOf(record(1), record(2), record(3)), now)
        assertEquals(listOf(3), new.indexes())
        assertEquals("gravação falhou: continua novo", listOf(3), v.check(listOf(record(3)), now).indexes())
        v.markStored((new as Verdict.Accepted).records)
        assertEquals(emptyList<Int>(), v.check(listOf(record(3)), now).indexes())
    }

    @Test fun `diferenca pequena do relogio mantem o inicio salvo`() {
        val v = EcoReadingValidator(start)
        assertEquals(listOf(100), v.check(listOf(record(100, shiftSecs = 600)), now).indexes())
        assertEquals(start, v.startSecs)
    }

    @Test fun `inicio que muda mais de 10 minutos e outro sensor`() {
        val v = EcoReadingValidator(start)
        assertEquals(Verdict.OtherSession(start + 601), v.check(listOf(record(100, shiftSecs = 601)), now))
        assertEquals(Verdict.OtherSession(start - 601), v.check(listOf(record(100, shiftSecs = -601)), now))
        assertEquals("a sessão conhecida não muda sozinha", start, v.startSecs)
    }

    @Test fun `hora impossivel nao fixa o inicio`() {
        val v = EcoReadingValidator()
        val future = record(1).copy(timeSecs = now + 601)
        assertEquals(Verdict.WrongClock(now + 601), v.check(listOf(future), now))
        assertEquals("relógio nunca acertado", Verdict.WrongClock(60), v.check(listOf(record(1).copy(timeSecs = 60)), now))
        assertEquals(null, v.startSecs)
    }

    @Test fun `pacote vazio ou com indice zero nao vira leitura`() {
        val v = EcoReadingValidator()
        assertEquals(emptyList<Int>(), v.check(emptyList(), now).indexes())
        assertEquals(emptyList<Int>(), v.check(listOf(record(0)), now).indexes())
        assertEquals(null, v.startSecs)
    }
}
