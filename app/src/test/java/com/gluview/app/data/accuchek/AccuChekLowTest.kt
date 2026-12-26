package com.gluview.app.data.accuchek

import android.app.Application
import com.gluview.app.data.accuchek.cgm.CgmMeasurement
import com.gluview.app.data.accuchek.cgm.CrcState
import com.gluview.app.data.accuchek.cgm.Racp
import com.gluview.app.data.accuchek.cgm.SensorAnnunciation
import com.gluview.app.data.remote.GluSyncApi
import com.gluview.app.data.repository.SensorHistoryRepository
import com.gluview.app.data.sibionics.SibionicsStatusHolder
import com.gluview.app.data.source.DataSourceType
import com.gluview.app.domain.model.SensorRangeMark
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
import java.lang.reflect.Proxy

/** "LO" do SmartGuide depois de um buraco, com o app reaberto e sem leitura para confirmar: vira a glicemia atual, que é a que os alarmes olham. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class AccuChekLowTest {
    @get:Rule val tmp = TemporaryFolder()
    private lateinit var store: ReadingStore
    private lateinit var source: AccuChekSource
    private val mac = "AA:BB:CC:DD:EE:FF"
    private val min = 60_000L
    private val low = Float.NEGATIVE_INFINITY
    private val high = Float.POSITIVE_INFINITY

    @Before fun setUp() { store = ReadingStore(tmp.root) }
    @After fun tearDown() { source.stop(); store.close() }

    /** Sensor no minuto [now] agora; tudo até [saved] já estava gravado. */
    private fun begin(now: Int, saved: Int) {
        runBlocking {
            store.prefs.saveAccuChekSerial("S"); store.prefs.saveAccuChekMac(mac)
            store.prefs.saveAccuChekStartMs(startAt(now)); store.prefs.saveAccuChekLastMinute(saved)
        }
        source = open()
    }
    private fun startAt(now: Int) = System.currentTimeMillis() - now * min - 5_000
    /** O tempo passa: o sensor agora está no minuto [now]. O que já foi gravado fica mais velho junto. */
    private fun open(): AccuChekSource {
        val noCloud = Proxy.newProxyInstance(javaClass.classLoader, arrayOf(GluSyncApi::class.java)) { _, m, _ -> error("nuvem: ${m.name}") } as GluSyncApi
        val s = AccuChekSource(store.context, AccuChekBleManager(store.context, store.logger), store.repo, SibionicsStatusHolder(), store.prefs,
            SensorHistoryRepository(store.db.sensorHistoryDao(), noCloud, store.prefs), NotificationHelper(store.context), store.logger)
        val before = lines("Procurando o sensor")
        s.start(DataSourceType.ACCU_CHEK_SMARTGUIDE)
        waitUntil("a fonte abrir") { lines("Procurando o sensor") > before }
        return s
    }
    private fun lines(text: String) = runBlocking { store.db.appLogDao().observeRecent(500).first().count { text in it.toString() } }
    private fun send(minute: Int, mgdl: Float) =
        source.onMeasurements(listOf(CgmMeasurement(mgdl, minute, SensorAnnunciation(0), null, null, CrcState.ABSENT, ByteArray(0))), System.currentTimeMillis())
    private fun refused(times: Int) = waitUntil("recusar") { lines("Leitura sem valor para gravar") >= times }
    private fun rows() = runBlocking { store.repo.getRecentReadings(0L).filter { it.sensorAgeMin != null }.sortedBy { it.sensorAgeMin } }
    private fun marks() = rows().associate { it.sensorAgeMin!! to it.rangeMark }
    private fun current() = store.repo.currentReading.value
    private fun assertLowNow() {
        waitUntil("o LO virar a glicemia atual: ${rows().map { it.sensorAgeMin to it.sgvMgDl }}") { current()?.rangeMark == SensorRangeMark.LO }
        assertEquals("é o valor que passa pelo alarme de urgente baixa", 39.0, current()!!.sgvMgDl, 0.0)
    }

    @Test fun `LO chega antes do historico depois de 35 minutos sem sinal - o historico confirma`() {
        begin(now = 1000, saved = 960)
        source.onConnectionChanged(true); source.onReady(mac, null)
        send(1000, low); refused(1)
        assertNull("ainda sem leitura recente para confirmar", current())
        listOf(965 to 90f, 970 to 84f, 975 to 78f, 980 to 71f, 985 to 64f, 990 to 57f, 995 to 49f).forEach { (m, v) -> send(m, v) }
        send(1000, low)
        source.onHistoryComplete(Racp.Response.Code(1, Racp.CODE_SUCCESS))
        assertLowNow()
        assertEquals("gravado uma vez só", listOf(965, 970, 975, 980, 985, 990, 995, 1000), rows().map { it.sensorAgeMin })
    }

    @Test fun `LO com o app reaberto e confirmado pela leitura que ficou no banco`() {
        begin(now = 1000, saved = 960)
        send(995, 52f)
        waitUntil("gravar a leitura") { rows().size == 1 }
        source.stop()
        store.repo.clearCurrentReadingCache()
        source = open()
        send(1000, low)
        assertLowNow()
    }

    @Test fun `LO que se repete sem leitura para confirmar vale na terceira vez`() {
        begin(now = 1000, saved = 900)
        source.onHistoryComplete(Racp.Response.Code(1, Racp.CODE_NO_RECORDS))
        send(996, low); send(998, low); refused(2)
        assertNull(current())
        send(1000, low)
        assertLowNow()
    }

    @Test fun `LO logo depois de uma leitura boa continua recusado, e HI repetido tambem`() {
        begin(now = 1000, saved = 900)
        source.onHistoryComplete(Racp.Response.Code(1, Racp.CODE_NO_RECORDS))
        send(985, 160f); waitUntil("gravar a leitura") { rows().size == 1 }
        send(996, low); send(998, low); send(1000, low); refused(3)
        assertEquals("160 há 15 minutos desmente o LO", mapOf<Int, Int?>(985 to null), marks())
        source.stop(); store.prefs.let { runBlocking { it.saveAccuChekStartMs(startAt(1100)) } }
        source = open()
        source.onHistoryComplete(Racp.Response.Code(1, Racp.CODE_NO_RECORDS))
        send(1096, high); send(1098, high); send(1100, high); refused(6)
        assertEquals(mapOf<Int, Int?>(985 to null), marks())
    }

    @Test fun `no aquecimento o LO repetido nao vale`() {
        begin(now = 30, saved = 0)
        source.onHistoryComplete(Racp.Response.Code(1, Racp.CODE_NO_RECORDS))
        send(26, low); send(28, low); send(30, low); refused(3)
        assertEquals(emptyMap<Int, Int?>(), marks())
    }
}
