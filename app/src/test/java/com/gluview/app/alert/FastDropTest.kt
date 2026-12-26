package com.gluview.app.alert

import android.app.Application
import com.gluview.app.domain.model.GlucoseThresholds
import com.gluview.app.domain.model.ReadingQuality
import com.gluview.app.testing.ReadingStore
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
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

/** "Queda rápida" pela velocidade medida nas leituras gravadas, com qualquer sensor. O alarme segue a seta dupla. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class FastDropTest {
    @get:Rule val tmp = TemporaryFolder()
    private lateinit var store: ReadingStore
    private val min = 60_000L
    private val start = System.currentTimeMillis() - 300 * 60_000L

    @Before fun setUp() { store = ReadingStore(tmp.root) }
    @After fun tearDown() = store.close()

    /** Grava a leitura do minuto [at] e devolve se ela ficou em queda rápida. */
    private fun drop(at: Int, mgdl: Double, arrow: String = "↓", confirmed: Boolean? = null, mac: String = "AA", live: Boolean = true,
                     derive: Boolean = true, quality: ReadingQuality = ReadingQuality.NORMAL, raw: Double? = null, factor: Double? = null): Boolean = runBlocking {
        val r = store.repo.storeExternalReading(start + at * min, mgdl, arrow, 0, makeCurrent = live, rawMmol = raw, calibFactor = factor,
            sensorMac = mac, confirmed = confirmed, quality = quality, deriveFastDrop = derive)
        if (live) assertEquals(r, store.repo.currentReading.value)
        val saved = store.repo.getRecentReadings(0L).maxBy { it.dateMs }
        assertEquals("o gráfico mostra a mesma seta", r.arrow, saved.arrow)
        r.arrow == GlucoseThresholds.FAST_DROP_ARROW
    }

    @Test fun `Sibionics - 3 por minuto em degraus de 5 minutos toca, com a biblioteca dizendo so caindo`() {
        val fast = (0..30).filter { m -> drop(m, 250.0 - 15 * (m / 5), confirmed = m % 5 == 0) }
        assertTrue("$fast", fast.isNotEmpty() && fast.first() <= 15)
        assertEquals("sem piscar", (fast.first()..30).toList(), fast)
    }

    @Test fun `Libre 3 minuto a minuto, SmartGuide e Smart 2,0 a cada 5`() {
        val libre3 = (0..30).filter { drop(it, 250.0 - 3 * it, mac = "L3") }
        assertEquals((libre3.first()..30).toList(), libre3); assertTrue("$libre3", libre3.first() <= 12)
        val smartGuide = (40..70 step 5).filter { drop(it, 250.0 - 3 * (it - 40), mac = "AC") }
        assertEquals((smartGuide.first()..70 step 5).toList(), smartGuide); assertTrue("$smartGuide", smartGuide.first() <= 55)
    }

    @Test fun `queda comum nao toca`() {
        assertFalse((0..30).any { drop(it, 250.0 - 2 * it) })
        assertFalse("degrau solto de 15 num sensor estável", (60..90).any { drop(it, if (it < 75) 200.0 else 185.0, confirmed = it % 5 == 0, mac = "BB") })
    }

    @Test fun `duas horas sem sinal nao sao queda rapida`() {
        for (m in 0..10) drop(m, 300.0)
        assertFalse("300 para 90 em 2 horas", drop(130, 90.0))
        assertFalse((131..160).any { drop(it, 90.0) })
        // Depois do buraco só contam as leituras de depois dele.
        val after = (161..180).filter { drop(it, 300.0 - 3 * (it - 160), mac = "CC") }
        assertTrue("$after", after.first() >= 169)
    }

    @Test fun `parou de cair, o aviso sai em poucos minutos`() {
        for (m in 0..20) drop(m, 250.0 - 3 * m)
        val still = (21..40).filter { drop(it, 190.0, arrow = "→") }
        assertTrue("$still", still.all { it <= 24 })
    }

    @Test fun `leitura sem garantia, historico e outro sensor nao entram na conta`() {
        for (m in 0..9) drop(m, 250.0 - 3 * m)
        assertFalse("com aviso do algoritmo", drop(10, 100.0, quality = ReadingQuality.ALGORITHM_WARNING, live = false))
        assertFalse("histórico não muda de seta", drop(11, 217.0, live = false))
        assertFalse("sensor trocado", drop(12, 120.0, mac = "BB"))
        assertTrue("e a queda de verdade continua", drop(12 + 1, 211.0))
    }

    @Test fun `ajuste fino novo no meio nao vira queda`() {
        for (m in 0..12) drop(m, 180.0, raw = 180 / 18.0182, factor = 1.0)
        assertFalse((13..30).any { drop(it, 126.0, raw = 180 / 18.0182, factor = 0.7) })
    }

    @Test fun `Libre 2 brasileiro continua so com a seta do sensor`() {
        assertFalse((0..30).any { drop(it, 250.0 - 4 * it, derive = false) })
        assertTrue(drop(31, 120.0, arrow = "↓↓", derive = false))
    }

    @Test fun `a queda calculada classifica a leitura como queda rapida`() = runBlocking {
        for (m in 0..15) drop(m, 250.0 - 3 * m)
        val zones = store.prefs.glucoseThresholds.first()
        val r = store.repo.currentReading.value!!
        assertEquals(zones.classify(r.sgvMgDl, "↓↓"), r.zone)
        assertTrue(r.zone != zones.classify(r.sgvMgDl, "↓"))
    }
}
