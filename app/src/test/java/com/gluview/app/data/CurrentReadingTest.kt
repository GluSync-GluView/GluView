package com.gluview.app.data

import android.app.Application
import com.gluview.app.data.sibionics.GlucoseDisplayMode
import com.gluview.app.domain.model.GlucoseReading
import com.gluview.app.domain.model.GlucoseZone
import com.gluview.app.domain.model.ReadingQuality
import com.gluview.app.testing.ReadingStore
import com.gluview.app.util.agedFor
import com.gluview.app.util.isFromFuture
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Uma só regra diz qual é a glicemia de agora, para a tela, a voz, os widgets, a notificação e o início do app. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class CurrentReadingTest {
    @get:Rule val tmp = TemporaryFolder()
    private lateinit var store: ReadingStore
    private val now = System.currentTimeMillis()
    private val min = 60_000L

    @Before fun setUp() { store = ReadingStore(tmp.root) }
    @After fun tearDown() = store.close()

    private fun save(mgdl: Double, atMs: Long, current: Boolean = false, confirmed: Boolean? = null, quality: ReadingQuality = ReadingQuality.NORMAL) =
        runBlocking { store.repo.storeExternalReading(atMs, mgdl, "→", 0, current, sensorMac = "AA", confirmed = confirmed, quality = quality) }
    private fun shown() = runBlocking {
        val once = store.repo.getLatestOnce()
        assertEquals("a tela e a consulta única dão a mesma", once, store.repo.latestFromDb.first())
        store.repo.latest()
    }

    @Test fun `relogio que voltou uma hora - vale a leitura de agora, nao a do futuro`() {
        save(250.0, now + 60 * min, current = true)
        save(62.0, now - min)
        assertEquals(62.0, shown()!!.sgvMgDl, 0.0)
        save(64.0, now, current = true)
        assertEquals(64.0, shown()!!.sgvMgDl, 0.0)
    }

    @Test fun `so ha leitura do futuro - nenhuma e a atual`() {
        save(250.0, now + 60 * min, current = true)
        assertNull(shown())
        runBlocking { store.repo.onWallClockJump() }
        assertNull("sai da memória também", store.repo.currentReading.value)
    }

    @Test fun `sensor no minuto 5 - o valor que ainda nao assentou nao vira a atual ao reabrir o app`() {
        save(110.0, now - 90 * min, confirmed = true)
        save(36.0, now - min, confirmed = true, quality = ReadingQuality.UNSETTLED)
        save(41.0, now, confirmed = true, quality = ReadingQuality.ALGORITHM_WARNING)
        assertEquals(110.0, shown()!!.sgvMgDl, 0.0)
        assertEquals("continua no gráfico", 3, runBlocking { store.repo.getRecentReadings(0L) }.size)
    }

    @Test fun `provisoria so e a atual no modo que mostra todas`() {
        save(110.0, now - 4 * min, confirmed = true)
        save(110.0, now - min, confirmed = false)
        assertEquals(now - 4 * min, shown()!!.epochMs)
        assertEquals("mas o sensor está mandando", now - min, runBlocking { store.repo.newestMeasurementMs.first() })
        runBlocking { store.prefs.saveGlucoseDisplayMode(GlucoseDisplayMode.ALL.id) }
        assertEquals(now - min, shown()!!.epochMs)
    }

    @Test fun `datada no futuro nunca parece atual`() {
        fun at(ms: Long) = GlucoseReading(100.0, "Flat", "→", "", GlucoseZone.NORMAL, 0, false, 0, ms)
        assertTrue(at(now + 10 * min).agedFor(20, now).isStale)
        assertFalse("um minuto à frente é o relógio de quem mandou", at(now + min).agedFor(20, now).isStale)
        assertTrue(at(now + 3 * min).isFromFuture(now)); assertFalse(at(now).isFromFuture(now))
    }
}
