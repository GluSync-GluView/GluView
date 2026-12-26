package com.gluview.app.domain.insights

import android.app.Application
import com.gluview.app.data.health.HealthConnectMapper
import com.gluview.app.data.health.HealthPatterns
import com.gluview.app.data.local.entity.HealthRecordEntity
import com.gluview.app.domain.agp.AgpCalculator
import com.gluview.app.domain.agp.AgpRanges
import com.gluview.app.domain.model.GlucoseReading
import com.gluview.app.domain.model.GlucoseZone
import com.gluview.app.testing.ReadingStore
import com.gluview.app.ui.screen.diagnostic.DiagnosticViewModel.Companion.canBeCompared
import com.gluview.app.util.GlucoseUnit
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.ZoneOffset

/** As mesmas leituras dão o mesmo número no AGP, no calendário, no resumo e em Padrões. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class SameNumbersTest {
    @get:Rule val tmp = TemporaryFolder()
    private val min = 60_000L
    private val start = 1_795_000_000_000L

    /** 8 h por minuto em 100, e 8 h recuperadas do histórico (uma a cada 15 min) em 200. */
    private val mixed = (0 until 480).map { GlucosePoint(start + it * min, 100.0) } +
        (0 until 32).map { GlucosePoint(start + (480 + it * 15) * min, 200.0) }
    private val end = start + 960 * min

    @Test fun `trecho recuperado do historico pesa pelo tempo, e nao pela quantidade de leituras`() {
        val stats = RangeStats.compute(mixed, start, end, 70.0, 180.0)!!
        assertEquals(50.0, stats.tirPct, 1.0); assertEquals(50.0, stats.tarPct, 1.0)
        assertEquals(150.0, stats.meanMgDl, 1.5)
    }

    @Test fun `AGP e resumo dao o mesmo resultado`() {
        val agp = AgpCalculator.compute(mixed.map { AgpCalculator.Sample(it.timeMs, it.mgDl) }.shuffled(), start, end, ZoneOffset.UTC,
            AgpRanges.withTarget(80.0, 160.0))
        val stats = RangeStats.compute(mixed, start, end, 80.0, 160.0)!!
        assertEquals(stats.tirPct, agp.timeInRanges.targetPercent, 1e-9)
        assertEquals(stats.meanMgDl, agp.meanMgDl!!, 1e-9)
        assertEquals(stats.gmiPct, agp.gmiPercent!!, 1e-9)
        assertEquals(stats.cvPct, agp.cvPercent!!, 1e-9)
    }

    @Test fun `com intervalo fixo e igual a contar leituras, e um buraco nao conta como tempo`() {
        val even = (0 until 10).map { GlucosePoint(start + it * 5 * min, if (it < 3) 60.0 else 100.0) }
        assertEquals(30.0, TimeWeights(even).percent { it < 70 }, 1e-9)
        // A última antes de 5 h sem sinal não vale 5 h.
        val gap = even + even.map { it.copy(timeMs = it.timeMs + 300 * min) }
        assertEquals(30.0, TimeWeights(gap).percent { it < 70 }, 1e-9)
        assertEquals(0.0, TimeWeights(emptyList()).percent { true }, 0.0)
    }

    @Test fun `subir o alarme de alta nao melhora o tempo no alvo de Padroes`() = runBlocking {
        val store = ReadingStore(tmp.root)
        try {
            val dao = store.db.healthRecordDao()
            val patterns = HealthPatterns(store.repo, dao, store.prefs)
            dao.upsertAll(listOf(HealthRecordEntity(hcId = "sono", kind = HealthConnectMapper.KIND_SLEEP, startMs = start, endMs = start + 480 * min)))
            repeat(96) { store.repo.storeExternalReading(start + it * 5 * min, 200.0, "→", 0, makeCurrent = false, sensorMac = "AA") }
            suspend fun nightTir() = patterns.computeBetween(start - min, end).sleep
            val before = nightTir()
            assertEquals(1, before.nights)
            store.prefs.saveThresholds(urgentLow = 55f, low = 70f, high = 260f, urgentHigh = 300f)
            assertEquals(before, nightTir())
        } finally { store.close() }
    }

    @Test fun `mg por dL arredonda, como no relogio`() {
        with(GlucoseUnit.MG_DL) {
            assertEquals("71", 70.9.toDisplay()); assertEquals("70", 70.4.toDisplay()); assertEquals("154", 153.5.toDisplay())
        }
    }

    @Test fun `ponta de dedo so e comparada com leitura recente e medida`() {
        fun reading(ageMin: Int, stale: Boolean = false) = GlucoseReading(sgvMgDl = 100.0, direction = "", arrow = "", timestamp = "",
            zone = GlucoseZone.NORMAL, delta = 0, isStale = stale, epochMs = start - ageMin * min)
        assertTrue(reading(10).canBeCompared(start))
        assertFalse(reading(11).canBeCompared(start))
        assertFalse(reading(1, stale = true).canBeCompared(start))
    }
}
