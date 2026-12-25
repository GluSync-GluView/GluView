package com.gluview.app.data.medlevensohn

import android.app.Application
import com.gluview.app.data.repository.SensorHistoryRepository
import com.gluview.app.data.sibionics.SibionicsStatusHolder
import com.gluview.app.data.source.DataSourceType
import com.gluview.app.notification.NotificationHelper
import com.gluview.app.testing.ReadingStore
import com.gluview.app.testing.ReadingStore.Companion.waitUntil
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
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

    @Test fun `variacao so contra a leitura anterior da mesma serie, e nao vale depois de um buraco`() {
        val store = ReadingStore(tmp.root)
        runBlocking { store.prefs.saveMedLevensohnSensor("ABCDEF1234", "AA:BB:CC:DD:EE:01") }
        val source = MedLevensohnSource(store.context, MedLevensohnBleManager(store.context, store.logger), store.repo, SibionicsStatusHolder(),
            store.prefs, SensorHistoryRepository(store.db.sensorHistoryDao(), store.api, store.prefs), NotificationHelper(store.context), store.logger)
        source.start(DataSourceType.MEDLEVENSOHN_SMART2)
        waitUntil("a fonte abrir") { runBlocking { store.db.appLogDao().observeRecent(500).first().any { "Iniciando Smart 2.0" in it.msg } } }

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
        source.stop(); store.close()
    }
}
