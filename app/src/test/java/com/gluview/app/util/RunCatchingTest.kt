package com.gluview.app.util

import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

class RunCatchingTest {

    /** O caso das telas: `loadJob?.cancel()` seguido de uma carga nova. */
    @Test
    fun `carga cancelada nao vira erro na tela`() = runBlocking {
        var erro = false
        val carga = launch(start = CoroutineStart.UNDISPATCHED) {
            runCatchingCancellable { awaitCancellation() }.onFailure { erro = true }
        }
        carga.cancelAndJoin()
        assertTrue(carga.isCancelled)
        assertFalse("a carga cancelada marcou erro", erro)
    }

    @Test
    fun `falha de verdade continua virando erro`() = runBlocking {
        val r = runCatchingCancellable { throw IOException("sem rede") }
        assertEquals("sem rede", r.exceptionOrNull()?.message)
    }

    @Test
    fun `tempo esgotado continua virando erro`() = runBlocking {
        val r = runCatchingCancellable { withTimeout(1) { awaitCancellation() } }
        assertTrue(r.exceptionOrNull() is TimeoutCancellationException)
    }

    @Test
    fun `sucesso passa direto`() = runBlocking {
        assertEquals(7, runCatchingCancellable { 7 }.getOrNull())
    }
}
