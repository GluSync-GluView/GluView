package com.gluview.app.data.accuchek

import android.app.Application
import com.gluview.app.data.accuchek.cgm.CgmMeasurement
import com.gluview.app.data.accuchek.cgm.CrcState
import com.gluview.app.data.accuchek.cgm.Racp
import com.gluview.app.data.accuchek.cgm.SensorAnnunciation
import com.gluview.app.data.repository.SensorHistoryRepository
import com.gluview.app.data.sibionics.SibionicsStatusHolder
import com.gluview.app.data.source.DataSourceType
import com.gluview.app.data.remote.GluSyncApi
import com.gluview.app.domain.model.ReadingQuality
import com.gluview.app.notification.NotificationHelper
import com.gluview.app.testing.ReadingStore
import com.gluview.app.testing.ReadingStore.Companion.waitUntil
import kotlinx.coroutines.flow.first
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
import java.lang.reflect.Proxy

/** Celular longe do SmartGuide por um tempo: ao voltar, o sensor manda a leitura de agora antes do histórico. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class AccuChekHistoryTest {
    @get:Rule val tmp = TemporaryFolder()
    private lateinit var store: ReadingStore
    private lateinit var source: AccuChekSource
    private val mac = "AA:BB:CC:DD:EE:FF"
    private val min = 60_000L
    /** Sensor no minuto 1000 agora. */
    private val startMs = System.currentTimeMillis() - 1000 * min - 5_000

    @Before fun setUp() = runBlocking {
        store = ReadingStore(tmp.root)
        store.prefs.saveAccuChekSerial("S"); store.prefs.saveAccuChekMac(mac)
        store.prefs.saveAccuChekStartMs(startMs); store.prefs.saveAccuChekLastMinute(900)
        source = open()
    }
    @After fun tearDown() { source.stop(); store.close() }

    private fun open(): AccuChekSource {
        val noCloud = Proxy.newProxyInstance(javaClass.classLoader, arrayOf(GluSyncApi::class.java)) { _, m, _ -> error("nuvem: ${m.name}") } as GluSyncApi
        val s = AccuChekSource(store.context, AccuChekBleManager(store.context, store.logger), store.repo, SibionicsStatusHolder(), store.prefs,
            SensorHistoryRepository(store.db.sensorHistoryDao(), noCloud, store.prefs), NotificationHelper(store.context), store.logger)
        val before = searches()
        s.start(DataSourceType.ACCU_CHEK_SMARTGUIDE)
        waitUntil("a fonte abrir") { searches() > before }
        return s
    }
    /** "Procurando o sensor" sai no log depois que a fonte leu tudo o que estava guardado. */
    private fun searches() = runBlocking { store.db.appLogDao().observeRecent(500).first().count { "Procurando o sensor" in it.toString() } }
    private fun m(minute: Int, mgdl: Float = 100f) = CgmMeasurement(mgdl, minute, SensorAnnunciation(0), null, null, CrcState.ABSENT, ByteArray(0))
    private fun send(vararg minutes: Int) = source.onMeasurements(minutes.map { m(it) }, System.currentTimeMillis())
    private fun stored() = runBlocking { store.repo.getRecentReadings(0L).mapNotNull { it.sensorAgeMin }.sorted() }
    private fun saved() = runBlocking { store.prefs.accuChekLastMinute.first() }
    private fun done(code: Int) = source.onHistoryComplete(Racp.Response.Code(1, code))
    private fun waitStored(vararg minutes: Int) = waitUntil("gravar ${minutes.toList()}: ${stored()}") { stored() == minutes.toList() }

    @Test fun `o buraco e preenchido mesmo com a leitura de agora chegando antes`() {
        send(1000); waitStored(1000)
        source.onConnectionChanged(true); source.onReady(mac, null)
        send(905, 910, 915); send(995); send(1000)
        waitStored(905, 910, 915, 995, 1000)
        assertEquals("com histórico pendente, só até onde não falta nada", 900, saved())
        assertEquals("a atual continua sendo a de agora", 1000, ((store.repo.currentReading.value!!.epochMs - startMs) / min).toInt())
        done(Racp.CODE_SUCCESS)
        waitUntil("guardar o último minuto") { saved() == 1000 }
        send(905); send(1005)
        waitUntil("a próxima leitura") { 1005 in stored() }
        assertEquals("depois do histórico, o que é velho não entra de novo", listOf(905, 910, 915, 995, 1000, 1005), stored())
    }

    @Test fun `em Modo Tendencia a leitura aparece, mas fica fora da dose ate calibrar`() {
        val required = SensorAnnunciation(1 shl 11)
        source.onMeasurements(listOf(CgmMeasurement(120f, 1000, required, null, null, CrcState.ABSENT, ByteArray(0))), System.currentTimeMillis())
        waitStored(1000)
        waitUntil("virar a atual") { store.repo.currentReading.value?.sgvMgDl == 120.0 }
        assertEquals(ReadingQuality.CALIBRATION_PENDING, store.repo.currentReading.value!!.quality)
        send(1005); waitStored(1000, 1005)
        assertEquals("calibrado", listOf(ReadingQuality.CALIBRATION_PENDING.code, ReadingQuality.NORMAL.code),
            runBlocking { store.repo.getRecentReadings(0L).sortedBy { it.dateMs }.map { it.quality } })
    }

    @Test fun `queda no meio do historico - o app reaberto pede o resto e nao duplica`() {
        send(1000); source.onConnectionChanged(true); source.onReady(mac, null); send(905, 910)
        waitStored(905, 910, 1000)
        source.onConnectionChanged(false); source.stop()
        assertEquals(900, saved())
        source = open()
        send(1000); source.onConnectionChanged(true); source.onReady(mac, null); send(905, 910, 915, 920); done(Racp.CODE_SUCCESS)
        waitStored(905, 910, 915, 920, 1000)
        waitUntil("guardar o último minuto") { saved() == 1000 }
    }

    @Test fun `historico recusado continua pendente e o vazio encerra`() {
        send(1000); source.onConnectionChanged(true); source.onReady(mac, null)
        waitStored(1000)
        done(Racp.CODE_NOT_COMPLETED); Thread.sleep(200)
        assertEquals(900, saved())
        done(Racp.CODE_NO_RECORDS)
        waitUntil("guardar o último minuto") { saved() == 1000 }
    }

    @Test fun `variacao do historico e contra a leitura anterior dele, e nao vale depois de um buraco`() {
        source.onMeasurements(listOf(m(1000, 200f)), System.currentTimeMillis()); waitStored(1000)
        source.onConnectionChanged(true); source.onReady(mac, null)
        source.onMeasurements(listOf(m(905, 100f), m(910, 110f), m(990, 180f)), System.currentTimeMillis())
        waitStored(905, 910, 990, 1000)
        val delta = runBlocking { store.repo.getRecentReadings(0L).associate { it.sensorAgeMin to it.delta } }
        assertEquals(10, delta[910]); assertEquals(0, delta[905]); assertEquals("80 min depois", 0, delta[990])
        // O sensor não mandou tendência: sem uma leitura próxima para comparar, "→" diria "estável" sem ninguém ter medido.
        val arrow = runBlocking { store.repo.getRecentReadings(0L).associate { it.sensorAgeMin to it.arrow } }
        assertEquals("↑", arrow[910]); assertEquals("", arrow[905]); assertEquals("", arrow[990]); assertEquals("", arrow[1000])
    }
}
