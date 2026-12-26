package com.gluview.app.data.libre2

import android.app.Application
import com.gluview.app.data.sibionics.SibionicsStatusHolder
import com.gluview.app.testing.ReadingStore
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** O histórico que o Libre 2 repete em vários pacotes entra uma vez só, e só onde falta leitura. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class Libre2HistoryTest {
    @get:Rule val tmp = TemporaryFolder()
    private lateinit var store: ReadingStore
    private lateinit var history: Libre2History
    private val mac = "AA:BB:CC:DD:EE:05"
    private val min = 60_000L
    private val now = System.currentTimeMillis() / min * min
    private val status = SibionicsStatusHolder().apply { adoptSensor("", now - 3 * 24 * 60 * min) }

    @Before fun setUp() { store = ReadingStore(tmp.root); history = Libre2History(store.repo, status, store.logger) }
    @After fun tearDown() = store.close()

    private fun point(minutesAgo: Int, mgdl: Int, seconds: Int = 0) =
        Libre2Reading(mgdl = mgdl, rate = 0f, alarm = 0) to now - minutesAgo * min + seconds * 1000L
    private fun live(minutesAgo: Int, mgdl: Double) = runBlocking {
        store.repo.storeExternalReading(now - minutesAgo * min, mgdl, "→", 0, makeCurrent = true, sensorMac = mac)
    }
    private fun stored() = runBlocking { store.db.glucoseDao().getFrom("", 0L) }.map { ((now - it.dateMs + min / 2) / min).toInt() to it.sgvMgDl.toInt() }

    @Test fun `o mesmo ponto com segundos diferentes entra uma vez`() = runBlocking {
        assertEquals(2, history.store(listOf(point(30, 110), point(15, 120)), mac))
        assertEquals(0, history.store(listOf(point(30, 110, seconds = 7), point(15, 120, seconds = 20)), mac))
        assertEquals(listOf(30 to 110, 15 to 120), stored())
    }

    @Test fun `onde ja ha leitura ao vivo o historico nao entra, e no buraco entra`() = runBlocking {
        live(46, 100.0); live(45, 101.0); live(1, 140.0)
        assertEquals(2, history.store(listOf(point(45, 99, seconds = 30), point(30, 115), point(15, 128), point(200, 5)), mac))
        assertEquals(listOf(46 to 100, 45 to 101, 30 to 115, 15 to 128, 1 to 140), stored())
        assertEquals("a leitura atual continua a ao vivo", 140.0, store.repo.currentReading.value!!.sgvMgDl, 0.0)
    }

    @Test fun `ponto de historico sai sem seta, com a idade certa e com a calibracao do europeu`() = runBlocking {
        history.store(listOf(point(30, 100)), mac) { raw, _ -> raw + 10 }
        val row = store.db.glucoseDao().getFrom("", 0L).single()
        assertEquals("", row.arrow); assertEquals(110.0, row.sgvMgDl, 0.0); assertEquals(100.0, row.uncalibratedMgDl!!, 0.0)
        assertEquals(3 * 24 * 60 - 30, row.sensorAgeMin)
    }

    @Test fun `o que o nativo separa vira valor e hora`() {
        val packed = ((now / 1000) shl 32) or 1234L
        assertEquals(listOf(123 to now), decodeLibre2History(longArrayOf(packed, (now / 1000) shl 32)).map { it.first.mgdl to it.second })
        assertEquals(0, decodeLibre2History(null).size)
    }
}
