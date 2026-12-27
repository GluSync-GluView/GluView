package com.gluview.app.data.broadcast

import android.app.Application
import android.content.ContextWrapper
import android.content.Intent
import com.gluview.app.data.notificationsource.AppBridgeStatusHolder
import com.gluview.app.data.notificationsource.AppBridgeWriter
import com.gluview.app.data.sensor.SensorWarmupState
import com.gluview.app.data.sibionics.SibionicsStatusHolder
import com.gluview.app.data.source.DataSourceType
import com.gluview.app.domain.model.GlucoseReading
import com.gluview.app.domain.model.GlucoseZone
import com.gluview.app.domain.model.ReadingQuality
import com.gluview.app.domain.model.SensorRangeMark
import com.gluview.app.testing.ReadingStore
import com.gluview.app.therapy.DoseGate
import com.gluview.therapy.GlucoseBlock
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** O que sai para o AndroidAPS e o que entra de outro app, pelo broadcast do xDrip+. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class XdripBroadcasterTest {
    @get:Rule val tmp = TemporaryFolder()
    private lateinit var store: ReadingStore
    private lateinit var out: XdripBroadcaster
    private lateinit var origin: XdripOrigin
    private lateinit var source: XdripBroadcastSource
    private val status = SibionicsStatusHolder()
    private val sent = mutableListOf<Double>()
    private val min = 60_000L
    private val xdrip = "com.eveningoutpost.dexdrip"

    @Before fun setUp() = runBlocking {
        store = ReadingStore(tmp.root)
        val counting = object : ContextWrapper(store.context) {
            override fun sendBroadcast(intent: Intent) { sent += intent.getDoubleExtra(XdripBroadcastFormat.EXTRA_BG_ESTIMATE, 0.0) }
        }
        out = XdripBroadcaster(counting, store.prefs, DoseGate(store.prefs, SensorWarmupState(store.prefs, status, store.db.sensorHistoryDao())), store.logger)
        origin = XdripOrigin(store.context, store.prefs, store.logger)
        source = XdripBroadcastSource(store.prefs, AppBridgeWriter(store.repo, store.logger), AppBridgeStatusHolder(), origin, store.logger)
        store.prefs.saveLocalBroadcastEnabled(true); store.prefs.saveLocalBroadcastPackages(setOf("info.nightscout.androidaps"))
        store.prefs.saveDataSource(DataSourceType.DEXCOM_G7.id)
        Unit
    }
    @After fun tearDown() = store.close()

    private fun reading(mgdl: Double, agoMin: Int = 0, quality: ReadingQuality = ReadingQuality.NORMAL, mark: SensorRangeMark? = null) =
        GlucoseReading(mgdl, "→", "→", "", GlucoseZone.NORMAL, 0, isStale = false, epochMs = System.currentTimeMillis() - agoMin * min,
            quality = quality, rangeMark = mark)
    /** O que saiu, e por que não saiu. */
    private fun send(r: GlucoseReading): Pair<List<Double>, Set<GlucoseBlock>> {
        sent.clear(); runBlocking { out.onNewReading(r, 0L, "G7") }
        return sent.toList() to out.blocked.value
    }

    @Test fun `so vai o que vale para dose, e a tela sabe o motivo`() {
        val nothing = emptyList<Double>()
        assertEquals("velha", nothing to setOf(GlucoseBlock.OLD), send(reading(100.0, agoMin = 20)))
        assertEquals("no futuro", nothing to setOf(GlucoseBlock.FUTURE), send(reading(101.0, agoMin = -5)))
        assertEquals(nothing to setOf(GlucoseBlock.DISPLAY_ONLY), send(reading(102.0, quality = ReadingQuality.DISPLAY_ONLY)))
        assertEquals(nothing to setOf(GlucoseBlock.CALIBRATION_PENDING), send(reading(103.0, quality = ReadingQuality.CALIBRATION_PENDING)))
        assertEquals("HI", nothing to setOf(GlucoseBlock.OUT_OF_RANGE), send(reading(401.0, mark = SensorRangeMark.HI)))
        assertEquals("nada saiu ainda", 0L, out.lastSentAtMs)
        assertEquals(listOf(110.0) to emptySet<GlucoseBlock>(), send(reading(110.0, agoMin = 10)))
        assertTrue(out.lastSentAtMs > 0)
        assertEquals("o LO vai: ele faz a bomba parar", listOf(39.0) to emptySet<GlucoseBlock>(), send(reading(39.0, agoMin = 5, mark = SensorRangeMark.LO)))
        status.onReading(20, System.currentTimeMillis() - 20 * min, System.currentTimeMillis())
        assertEquals("aquecendo", nothing to setOf(GlucoseBlock.SENSOR_WARMUP), send(reading(115.0)))
        assertEquals("a tela não diz que o AndroidAPS está em dia", 0L, out.lastSentAtMs)
        runBlocking { store.prefs.saveLocalBroadcastEnabled(false) }
        assertEquals("desligado: nada a explicar", nothing to emptySet<GlucoseBlock>(), send(reading(116.0)))
    }

    private fun receive(mgdl: Double, agoMin: Int, declared: String?, sender: String? = null) = runBlocking {
        store.prefs.saveDataSource(DataSourceType.XDRIP_BROADCAST_IN.id)
        source.handle(IncomingXdripReading(mgdl, System.currentTimeMillis() - agoMin * min, "→", declared), sender)
        store.repo.getRecentReadings(0L).maxByOrNull { it.dateMs }?.let { it.sgvMgDl to ReadingQuality.of(it.quality) }
    }
    private val state get() = runBlocking { origin.state.first() }

    @Test fun `origem - sem app escolhido, declarada diferente e identidade de outro app`() {
        assertEquals("aparece, mas fora da dose", 100.0 to ReadingQuality.UNCONFIRMED_SOURCE, receive(100.0, 40, "G7"))
        runBlocking { origin.choose(xdrip) }
        assertEquals(101.0 to ReadingQuality.NORMAL, receive(101.0, 35, "G7"))
        assertEquals(XdripOriginState(xdrip, "G7"), state)
        assertEquals(102.0 to ReadingQuality.UNCONFIRMED_SOURCE, receive(102.0, 30, "Libre2"))
        assertEquals("a tela avisa", XdripOriginState(xdrip, "G7", "Libre2"), state)
        assertEquals("a de sempre continua valendo", 103.0 to ReadingQuality.NORMAL, receive(103.0, 25, "G7"))
        receive(104.0, 20, "Libre2"); runBlocking { origin.confirmChange() }
        assertEquals(XdripOriginState(xdrip, "Libre2"), state)
        assertEquals(105.0 to ReadingQuality.NORMAL, receive(105.0, 15, "Libre2"))
        assertEquals("o Android disse que veio de outro app: recusada", 105.0 to ReadingQuality.NORMAL, receive(300.0, 10, "Libre2", sender = "app.falso"))
        assertEquals(106.0 to ReadingQuality.NORMAL, receive(106.0, 5, "Libre2", sender = xdrip))
        runBlocking { origin.choose("tk.glucodata") }
        assertEquals("trocar de app esquece a origem de antes", XdripOriginState("tk.glucodata"), state)
    }

    @Test fun `o Juggluco so manda o tipo do sensor`() {
        val now = System.currentTimeMillis()
        assertEquals("Libre3", XdripBroadcastIncoming.parse(100.0, now, "Flat", null, now, "Libre3")!!.declared)
        assertEquals("G7", XdripBroadcastIncoming.parse(100.0, now, "Flat", "G7", now, "x")!!.declared)
        assertNull(XdripBroadcastIncoming.parse(100.0, now, "Flat", null, now)!!.declared)
    }
}
