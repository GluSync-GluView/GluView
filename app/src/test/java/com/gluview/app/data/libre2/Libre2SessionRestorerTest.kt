package com.gluview.app.data.libre2

import android.app.Application
import com.gluview.app.testing.ReadingStore
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Libre 2 Gen2 (EUA/Brasil): o que volta para a biblioteca da Abbott quando o serviço inicia e quando
 * outro sensor é encostado e não ativa. A biblioteca só existe no celular; aqui um dublê anota as chamadas.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class Libre2SessionRestorerTest {
    @get:Rule val tmp = TemporaryFolder()
    private lateinit var store: ReadingStore
    private lateinit var restorer: Libre2SessionRestorer
    private val bridge = FakeBridge()

    private class FakeBridge : Libre2SessionRestorer.Bridge {
        val calls = mutableListOf<String>()
        var address = ByteArray(0)
        override fun usEnabledStreaming(uid: ByteArray, patchInfo: ByteArray, auth: ByteArray, address: ByteArray) {
            calls += "sessao ${uid.toHex()} ${patchInfo.toHex()} ${auth.toHex()}"
            this.address = address
        }
        override fun processScan(uid: ByteArray, patchInfo: ByteArray, fram: ByteArray, scanEpochSec: Long): Libre2ScanResult? {
            calls += "memoria ${uid.toHex()} ${fram.size} $scanEpochSec"
            return null
        }
        override fun setSensorStart(epochSec: Long) { calls += "inicio $epochSec" }
    }

    @Before fun setUp() {
        store = ReadingStore(tmp.root)
        restorer = Libre2SessionRestorer(store.prefs, store.logger).also { it.bridge = bridge }
    }

    @After fun tearDown() = store.close()

    private val dayMs = 86_400_000L
    private val startMs = System.currentTimeMillis() / 1000 * 1000 - 5 * dayMs
    private val readMs = startMs + 3 * dayMs
    private val inUse = "e007a00000000001"
    private val other = "e007a00000000002"
    private val fram = "ab".repeat(344)
    private val session = "sessao $inUse 2b0a3a081fe1 000102030405060708090a0b"

    private fun save(framHex: String = fram, framTimeMs: Long = readMs, auth: String = "000102030405060708090a0b",
                     uid: String = inUse) = runBlocking {
        store.prefs.saveLibre2Session("C1:B2:A3:94:85:76", "0M00A1B2C3D", uid, "2b0a3a081fe1", auth, "{}",
            framHex, startMs, framTimeMs)
    }

    private fun framTime() = runBlocking { store.prefs.libre2FramTimeMs.first() }

    @Test fun `ao iniciar o servico, a memoria entra com a hora em que foi lida`() {
        save()
        assertTrue(runBlocking { restorer.restore() })
        assertEquals(listOf(session, "memoria $inUse 344 ${readMs / 1000}", "inicio ${startMs / 1000}"), bridge.calls)
        assertArrayEquals(byteArrayOf(0x76, 0x85.toByte(), 0x94.toByte(), 0xA3.toByte(), 0xB2.toByte(), 0xC1.toByte()), bridge.address)
    }

    @Test fun `sessao de antes de guardar a hora continua como era`() {
        save(framTimeMs = 0L)
        runBlocking { restorer.restore() }
        assertEquals("memoria $inUse 344 ${startMs / 1000}", bridge.calls[1])
    }

    @Test fun `hora impossivel volta ao inicio do sensor`() {
        val now = startMs + 5 * dayMs
        val f = Libre2SessionRestorer::scanEpochSec
        assertEquals(readMs / 1000, f(readMs, startMs, now))
        assertEquals("lida antes de o sensor comecar", startMs / 1000, f(startMs - 60_000, startMs, now))
        assertEquals("lida no futuro", startMs / 1000, f(now + 60_000, startMs, now))
        assertEquals("sem inicio, mas com hora", readMs / 1000, f(readMs, 0L, now))
        assertEquals("sem nada", now / 1000, f(0L, 0L, now))
    }

    @Test fun `sem memoria salva, so a sessao e o inicio voltam`() {
        save(framHex = "")
        runBlocking { restorer.restore() }
        assertEquals(listOf(session, "inicio ${startMs / 1000}"), bridge.calls)
    }

    @Test fun `sessao incompleta nao chega na biblioteca`() {
        assertFalse(runBlocking { restorer.restore() })
        save(auth = "")
        assertFalse(runBlocking { restorer.restore() })
        assertTrue(bridge.calls.isEmpty())
    }

    @Test fun `outro sensor encostado que nao ativa devolve o sensor em uso`() {
        save()
        runBlocking { restorer.restoreSensorInUse(other) }
        assertEquals(listOf(session, "memoria $inUse 344 ${readMs / 1000}", "inicio ${startMs / 1000}"), bridge.calls)
    }

    @Test fun `o mesmo sensor encostado nao mexe na sessao`() {
        save()
        runBlocking { restorer.restoreSensorInUse(inUse.uppercase()) }
        assertTrue(bridge.calls.isEmpty())
    }

    @Test fun `sem sensor em uso nao ha o que devolver`() {
        runBlocking { restorer.restoreSensorInUse(other) }
        assertTrue(bridge.calls.isEmpty())
    }

    @Test fun `sensor europeu em uso nao passa por aqui`() {
        save()
        runBlocking { store.prefs.saveLibre2Session("C1:B2:A3:94:85:76", "0M00A1B2C3D", inUse, "2b0a3a081fe1", "", "{}", "", 1L, gen = 1, blueStartSec = 1L); restorer.restoreSensorInUse(other) }
        assertTrue(bridge.calls.isEmpty())
    }

    @Test fun `regravar a mesma memoria sem ler o sensor mantem a hora`() {
        save()
        save(framTimeMs = 0L)
        assertEquals(readMs, framTime())
    }

    @Test fun `memoria nova sem hora nao herda a hora da anterior`() {
        save()
        save(framHex = "cd".repeat(344), framTimeMs = 0L)
        assertEquals(0L, framTime())
    }

    @Test fun `ler de novo o sensor troca a hora, e esquecer o sensor apaga`() {
        save()
        save(framHex = "cd".repeat(344), framTimeMs = readMs + dayMs)
        assertEquals(readMs + dayMs, framTime())
        runBlocking { store.prefs.clearLibre2Sensor() }
        assertEquals(0L, framTime())
    }
}
