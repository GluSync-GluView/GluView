package com.gluview.app.wearables

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** O alerta não espera o visor, e os dois nunca falam com a pulseira ao mesmo tempo. */
@OptIn(ExperimentalCoroutinesApi::class)
class BandLinkTest {
    private val link = BandLink(graceMs = 15_000)
    private val events = mutableListOf<String>()
    private var talking = 0

    private suspend fun TestScope.talk(name: String, ms: Long): String {
        assertEquals("duas conexões ao mesmo tempo", 0, talking++)
        try {
            events += "$name@${currentTime / 1000}"
            delay(ms)
            events += "$name ok@${currentTime / 1000}"
            return name
        } finally { talking-- }
    }

    @Test fun `visor longo e interrompido pelo alerta e recomeca depois`() = runTest {
        val face = async { link.face("tempo") { talk("visor", 120_000) } }
        delay(10_000)
        link.alert { talk("alerta", 3_000) }
        assertEquals("visor", face.await())
        assertEquals(listOf("visor@0", "alerta@25", "alerta ok@28", "visor@28", "visor ok@148"), events)
    }

    @Test fun `o prazo e de cada tentativa e nao conta o alerta`() = runTest {
        val link = BandLink(graceMs = 15_000, attemptMs = 60_000)
        val face = async { link.face("tempo") { talk("visor", 50_000) } }
        delay(20_000)
        link.alert { talk("alerta", 30_000) }
        assertEquals("visor", face.await())
        assertEquals(listOf("visor@0", "alerta@35", "alerta ok@65", "visor@65", "visor ok@115"), events)
    }

    @Test fun `visor que nao termina solta a pulseira no prazo`() = runTest {
        val link = BandLink(graceMs = 15_000, attemptMs = 60_000)
        assertEquals("tempo", link.face("tempo") { talk("visor", 600_000) })
        assertEquals("não tenta de novo", 60_000L, currentTime)
        assertEquals("alerta", link.alert { talk("alerta", 1_000) })
        // Alerta que não acaba: o visor desiste de esperar a vez.
        val stuck = launch { link.alert { talk("alerta", 600_000) } }
        delay(1_000)
        assertNull(link.face("tempo") { talk("visor", 1_000) })
        stuck.cancelAndJoin()
    }

    @Test fun `visor quase pronto termina antes do alerta`() = runTest {
        val face = async { link.face("tempo") { talk("visor", 12_000) } }
        delay(5_000)
        link.alert { talk("alerta", 1_000) }
        assertEquals("visor", face.await())
        assertEquals(listOf("visor@0", "visor ok@12", "alerta@12", "alerta ok@13"), events)
    }

    @Test fun `com alertas seguidos o visor desiste, e volta a funcionar`() = runTest {
        val face = async { link.face("tempo") { talk("visor", 120_000) } }
        repeat(2) { delay(5_000); link.alert { talk("alerta", 1_000) } }
        assertNull(face.await())
        assertEquals("visor", link.face("tempo") { talk("visor", 1_000) })
    }

    @Test fun `alertas ao mesmo tempo e varios visores vao um de cada vez`() = runTest {
        val faces = (1..3).map { async { link.face("tempo") { talk("visor$it", 4_000) } } }
        delay(1_000)
        (1..3).map { async { link.alert { talk("alerta$it", 1_000) } } }.awaitAll()
        assertEquals(listOf("visor1", "visor2", "visor3"), faces.awaitAll().sortedBy { it })
        // Os alertas passaram na frente dos visores que ainda esperavam.
        assertTrue(events.indexOf("alerta3 ok@7") in 0 until events.indexOfFirst { it.startsWith("visor2") })
    }

    @Test fun `quem pediu o visor desistiu ou ele deu erro - a pulseira fica livre`() = runTest {
        val job = launch { link.face("tempo") { talk("visor", 120_000) } }
        delay(1_000); job.cancelAndJoin()
        assertEquals("falhou", runCatching { link.face("") { error("falhou") } }.exceptionOrNull()?.message)
        assertEquals("falhou", runCatching { link.alert<String> { error("falhou") } }.exceptionOrNull()?.message)
        assertEquals("visor", link.face("tempo") { talk("visor", 1_000) })
    }
}
