package com.gluview.app.data.sibionics

import com.gluview.app.data.sibionics.SibionicsV120Session.Loss
import com.gluview.app.data.sibionics.SibionicsV120Session.State
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class SibionicsV120SessionTest {

    private val accepted = V120Reply.Ack(1, 0, 3)
    private val rejected = V120Reply.Ack(1, 0, 0)

    private fun session(next: Int = 1) = SibionicsV120Session("AA:BB:CC:DD:EE:FF", V120AppKey.INTERNATIONAL, next)
    private fun data(vararg index: Int, remaining: Int = 0) =
        V120Reply.Data(index.mapIndexed { i, it -> EcoRecord(it, 1_700_000_000L + it * 60, 325, 0, 62, 0, remaining + index.size - 1 - i) })
    private fun List<V120Command>.names() = map { it.name }

    @Test fun `apresenta, continua a sessao e pede do proximo registro`() {
        val s = session(next = 101)
        assertEquals(listOf("autenticar"), s.onLinkReady().names())
        val commands = s.onReply(accepted)
        assertEquals(listOf("continuar", "pedir registros"), commands.names())
        assertTrue(commands[1].plain.contentEquals(SibionicsV120Frames.requestData(101).plain))
        assertEquals("autenticar não é sucesso: chave errada responde igual", State.WAITING_DATA, s.state)
        s.onReply(data(101))
        assertEquals(State.RECEIVING, s.state)
        assertEquals(102, s.nextIndex)
    }

    @Test fun `saudacao repete a autenticacao, resposta em dobro nao repete o pedido`() {
        val s = session()
        s.onLinkReady()
        assertEquals(listOf("autenticar"), s.onReply(V120Reply.Hello).names())
        assertEquals(2, s.onReply(accepted).size)
        assertTrue(s.onReply(accepted).isEmpty())
    }

    @Test fun `autenticacao negada tenta tres vezes e para`() {
        val s = session()
        s.onLinkReady()
        assertEquals(1, s.onReply(rejected).size)
        assertEquals(1, s.onReply(rejected).size)
        assertTrue(s.onReply(rejected).isEmpty())
        assertEquals(State.REFUSED, s.state)
        assertTrue(s.onLinkReady().isEmpty())
    }

    @Test fun `chave errada - tres conexoes sem dado viram recusa`() {
        val s = session()
        val losses = List(3) { s.onLinkReady(); s.onReply(accepted); s.onLinkLost() }
        assertEquals(listOf(Loss.NO_DATA, Loss.NO_DATA, Loss.REFUSED), losses)
    }

    @Test fun `uma conexao com dado zera a conta das recusas`() {
        val s = session()
        repeat(5) {
            s.onLinkReady(); s.onReply(accepted); assertEquals(Loss.NO_DATA, s.onLinkLost())
            s.onLinkReady(); s.onReply(accepted); s.onReply(data(it + 1)); assertEquals(Loss.SIGNAL, s.onLinkLost())
        }
    }

    @Test fun `queda no fim da pagina do historico nao e falha`() {
        val s = session()
        s.onLinkReady(); s.onReply(accepted)
        s.onReply(data(1, 2, 3, remaining = 900))
        assertEquals(Loss.PAGE_END, s.onLinkLost())
        s.onLinkReady()
        assertTrue(s.onReply(accepted)[1].plain.contentEquals(SibionicsV120Frames.requestData(4).plain))
    }

    @Test fun `queda antes da resposta e sinal, nao recusa`() {
        val s = session()
        repeat(5) { s.onLinkReady(); assertEquals(Loss.SIGNAL, s.onLinkLost()) }
    }

    @Test fun `pacote perdido no meio e pedido de novo na proxima conexao`() {
        val s = session()
        s.onLinkReady(); s.onReply(accepted)
        s.onReply(data(1, 2, remaining = 10)); s.onReply(data(5, 6, remaining = 6))
        assertEquals(3, s.nextIndex)
        // O transmissor não tem o 3 nem o 4: segue adiante, sem pedir para sempre.
        s.onLinkLost(); s.onLinkReady(); s.onReply(accepted)
        s.onReply(data(5, 6, remaining = 6))
        assertEquals(7, s.nextIndex)
    }

    @Test fun `nada recebido faz a sessao mexer no sensor`() {
        val replies = listOf(V120Reply.Hello, V120Reply.WantsReset, accepted, rejected, data(1), data(),
            V120Reply.Ack(7, 1, 0), V120Reply.Ack(3, 0, 3), V120Reply.Ack(8, 0, 3), V120Reply.Other(0xF0, 20))
        for (a in replies) for (b in replies) for (c in replies) {
            val s = session()
            val sent = s.onLinkReady() + s.onReply(a) + s.onReply(b) + s.onReply(c)
            assertFalse("$a, $b, $c", sent.any { it.changesSensor })
        }
        val s = session(); s.onLinkReady(); s.onReply(V120Reply.WantsReset)
        assertTrue("fica registrado para avisar a pessoa", s.wantsReset)
    }

    @Test fun `registro ao vivo na frente da resposta nao vira buraco`() {
        val s = session(next = 10)
        s.onLinkReady(); s.onReply(accepted)
        s.onReply(data(50))
        assertEquals("ainda espera a resposta ao pedido", 10 to false, s.nextIndex to s.needsRestart)
        s.onReply(data(10, 11, remaining = 39))
        assertEquals(12, s.nextIndex)
    }

    @Test fun `buraco que nao some em tres pedidos e pulado`() {
        val s = session(next = 10)
        s.onLinkReady(); s.onReply(accepted); s.onReply(data(10))
        repeat(2) {
            s.onReply(data(13)); assertTrue(s.needsRestart); assertEquals(11, s.nextIndex)
            s.onLinkLost(); s.onLinkReady(); assertFalse(s.needsRestart); s.onReply(accepted); s.onReply(data(13))
        }
        s.onReply(data(14))
        assertEquals(15 to false, s.nextIndex to s.needsRestart)
    }

    @Test fun `endereco invalido falha antes de enviar`() {
        assertThrows(IllegalArgumentException::class.java) {
            SibionicsV120Session("x", V120AppKey.INTERNATIONAL).onLinkReady()
        }
    }
}
