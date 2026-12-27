package com.gluview.app.data.sensor

import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** A espera entre reconexões, que precisa vencer também com o celular dormindo (o `delay()` parado). */
@OptIn(ExperimentalCoroutinesApi::class)
class LongWaitTest {
    private var now = 0L
    private val pause = LongWait { now }

    @Test fun `dormindo, a conferencia solta a espera vencida, e so ela`() = runTest {
        val job = launch { pause.wait(60_000) }
        runCurrent()
        now = 59_999; pause.wakeIfDue(); assertTrue(job.isActive)
        now = 60_000; pause.wakeIfDue(); assertFalse(job.isActive)
    }

    @Test fun `a espera cancelada nao apaga a hora da que veio no lugar dela`() = runTest {
        val old = launch { pause.wait(5_000) }
        runCurrent()
        old.cancel()
        val new = launch(start = CoroutineStart.UNDISPATCHED) { pause.wait(5_000) }
        runCurrent() // só agora a cancelada termina
        now = 5_000; pause.wakeIfDue()
        assertFalse("ficaria parada até o celular acordar", new.isActive)
    }

    @Test fun `sem ninguem esperando a conferencia nao demora`() = runTest {
        pause.wakeIfDue()
        assertEquals(0L, testScheduler.currentTime)
    }
}
