package com.gluview.app.data.medlevensohn

import android.app.Application
import com.gluview.app.data.repository.SensorHistoryRepository
import com.gluview.app.data.sibionics.SibionicsStatusHolder
import com.gluview.app.data.source.DataSourceType
import com.gluview.app.domain.model.ReadingQuality
import com.gluview.app.notification.NotificationHelper
import com.gluview.app.testing.ReadingStore
import com.gluview.app.testing.ReadingStore.Companion.waitUntil
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Smart 2.0 de volta ao alcance: a leitura de agora chega antes do histórico, e a variação não mistura os dois. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class MedLevensohnDeltaTest {
    @get:Rule val tmp = TemporaryFolder()

    private lateinit var store: ReadingStore
    private lateinit var source: MedLevensohnSource
    private val status = SibionicsStatusHolder()

    @Before fun setUp() {
        store = ReadingStore(tmp.root)
        runBlocking { store.prefs.saveMedLevensohnSensor("ABCDEF1234", "AA:BB:CC:DD:EE:01") }
        open(1)
    }
    @After fun tearDown() { source.stop(); store.close() }

    private fun open(times: Int) {
        source = MedLevensohnSource(store.context, MedLevensohnBleManager(store.context, store.logger), store.repo, status,
            store.prefs, SensorHistoryRepository(store.db.sensorHistoryDao(), store.api, store.prefs), NotificationHelper(store.context), store.logger)
        source.start(DataSourceType.MEDLEVENSOHN_SMART2)
        waitUntil("a fonte abrir") { runBlocking { store.db.appLogDao().observeRecent(500).first().count { "Iniciando Smart 2.0" in it.msg } } == times }
    }
    private fun startedMinutesAgo(minutes: Int) = System.currentTimeMillis() / 1000 - minutes * 60
    private fun rows() = runBlocking { store.repo.getRecentReadings(0L) }

    @Test fun `na primeira hora a leitura vai para o historico marcada e nao vira a glicemia atual`() {
        source.onReadings(listOf(MedLevReading(59, 45, trendTenths = 0, live = true)), MedLevState(hasTime = true, startSec = startedMinutesAgo(59)))
        waitUntil("gravar") { rows().size == 1 }
        assertEquals(ReadingQuality.UNSETTLED.code, rows().single().quality)
        assertNull(store.repo.currentReading.value)
        source.onReadings(listOf(MedLevReading(60, 110, trendTenths = 0, live = true)), MedLevState(hasTime = true, startSec = startedMinutesAgo(60)))
        waitUntil("a do minuto 60 virar a atual") { store.repo.currentReading.value?.sgvMgDl == 110.0 }
    }

    @Test fun `leitura ja guardada nao e gravada outra vez, nem depois de reabrir`() {
        val state = MedLevState(hasTime = true, startSec = startedMinutesAgo(500))
        source.onReadings(listOf(MedLevReading(498, 100, null, live = false), MedLevReading(499, 101, null, live = false)), state)
        waitUntil("gravar") { rows().size == 2 }
        source.stop(); open(2)
        source.onReadings(listOf(MedLevReading(498, 100, null, live = false), MedLevReading(499, 101, null, live = false), MedLevReading(500, 102, 0, live = true)), state)
        waitUntil("gravar a que faltava") { rows().any { it.sensorAgeMin == 500 } }
        assertEquals(listOf(498, 499, 500), rows().mapNotNull { it.sensorAgeMin }.sorted())
    }

    @Test fun `variacao so contra a leitura anterior da mesma serie, e nao vale depois de um buraco`() {
        // Sensor no minuto 1003 agora.
        val state = MedLevState(hasTime = true, startSec = System.currentTimeMillis() / 1000 - 1003 * 60, lastReceivedId = 900)
        fun stored() = runBlocking { store.repo.getRecentReadings(0L) }.associateBy { it.sensorAgeMin }
        fun arrive(vararg r: MedLevReading) {
            val expected = stored().size + r.size
            source.onReadings(r.toList(), state)
            waitUntil("gravar ${r.toList()}") { stored().size == expected }
        }
        arrive(MedLevReading(1000, 200, trendTenths = 0, live = true))
        arrive(MedLevReading(905, 100, null, live = false), MedLevReading(910, 110, null, live = false), MedLevReading(990, 180, null, live = false))
        arrive(MedLevReading(1001, 206, trendTenths = 0, live = true))

        val s = stored()
        assertEquals(mapOf(1000 to 0, 905 to 0, 910 to 10, 990 to 0, 1001 to 6), listOf(1000, 905, 910, 990, 1001).associateWith { s[it]!!.delta })
        assertEquals("sem nada próximo para comparar, sem seta", listOf("", "↑", ""), listOf(905, 910, 990).map { s[it]!!.arrow })
        assertEquals("a de agora usa a tendência do sensor", "→", s[1001]!!.arrow)
    }
}
