package com.gluview.app.data

import android.app.Application
import com.gluview.app.data.accuchek.cgm.SmartGuideRules
import com.gluview.app.data.dexcom.DexcomG6BleManager
import com.gluview.app.data.dexcom.DexcomG6Source
import com.gluview.app.data.dexcom.DexcomG7BleManager
import com.gluview.app.data.dexcom.DexcomG7Source
import com.gluview.app.data.dexcom.DexcomGlucose
import com.gluview.app.data.dexcom.TransmitterTime
import com.gluview.app.data.notificationsource.AppBridgeWriter
import com.gluview.app.data.sibionics.SibionicsStatusHolder
import com.gluview.app.data.source.DataSourceType
import com.gluview.app.domain.model.GlucoseZone
import com.gluview.app.domain.model.ReadingQuality
import com.gluview.app.domain.model.SensorRangeMark
import com.gluview.app.notification.NotificationHelper
import com.gluview.app.notification.buildPersistentNotificationContent
import com.gluview.app.testing.ReadingStore
import com.gluview.app.testing.ReadingStore.Companion.waitUntil
import com.gluview.app.util.GlucoseUnit
import com.gluview.app.util.TimeFormat
import com.gluview.app.util.toGraphReading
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
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * "LO" é a leitura mais importante de todas: o sensor diz que a glicemia caiu abaixo do que ele mede.
 * Cada fonte tem de gravar, tornar atual e mostrar "LO", nunca descartar nem escrever 39.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, qualifiers = "pt-rBR")
class LoHiReadingsTest {
    @get:Rule val tmp = TemporaryFolder()
    private lateinit var store: ReadingStore
    @Before fun setUp() { store = ReadingStore(tmp.root) }
    @After fun tearDown() = store.close()

    private val current get() = store.repo.currentReading.value
    private fun notification() = buildPersistentNotificationContent(store.context, current!!, emptyList(), GlucoseUnit.MG_DL, TimeFormat.H24,
        hipo = 70f, hiper = 180f, hours = 3)
    private fun shown() = notification().sgvArrowText
    private fun saved() = runBlocking { store.repo.getRecentReadings(0L) }.sortedBy { it.dateMs }

    private fun assertLo(arrow: String) {
        assertEquals(SensorRangeMark.LO, current!!.rangeMark)
        assertEquals(GlucoseZone.URGENT_LOW, current!!.zone)
        assertEquals("39 não foi medido: sem variação", 0, current!!.delta)
        assertEquals(arrow, current!!.arrow)
        assertTrue("mostrou: ${shown()}", shown()!!.startsWith("LO"))
        assertTrue("\"0 mg/dL\" pareceria a glicemia: ${notification().detailText}", "mg/dL" !in notification().detailText.orEmpty())
        assertEquals("LO mg/dL $arrow".trim(), notification().text)
        assertEquals(SensorRangeMark.LO.code, saved().last().rangeMark)
        assertEquals("depois de reiniciar continua LO", SensorRangeMark.LO, runBlocking { store.repo.getLatestOnce() }!!.rangeMark)
        assertEquals(SensorRangeMark.LO, saved().last().toGraphReading().mark)
    }

    // ── Dexcom G7 ────────────────────────────────────────────────────────────

    private fun g7(mgdl: Int, seq: Int, ageSec: Int, trend: Int = -25) = ByteBuffer.allocate(19).order(ByteOrder.LITTLE_ENDIAN)
        .put(0x4E).put(0).putInt(2 * 86_400 + seq * 300).putShort(seq.toShort()).putShort(0)
        .putShort(ageSec.toShort()).putShort(mgdl.toShort()).put(0x06).put(trend.toByte()).putShort(0x3FF).put(0).array()

    @Test fun `Dexcom G7 abaixo de 40 vira LO`() {
        val source = DexcomG7Source(DexcomG7BleManager(store.context, store.logger), store.repo, SibionicsStatusHolder(), store.prefs,
            NotificationHelper(store.context).also { it.createChannels() }, store.logger)
        source.start(DataSourceType.fromId("dexcom_g7"))
        source.onReading(g7(62, seq = 1, ageSec = 600)); waitUntil("leitura de 62") { current?.sgvMgDl == 62.0 }
        source.onReading(g7(39, seq = 2, ageSec = 300)); waitUntil("LO") { current?.rangeMark != null }
        assertLo("↓")
        source.onReading(g7(58, seq = 3, ageSec = 0)); waitUntil("leitura de 58") { current?.sgvMgDl == 58.0 }
        assertNull(current!!.rangeMark); assertEquals("nem a partir do LO", 0, current!!.delta)
        source.stop()
    }

    @Test fun `Dexcom G7 codigo de erro continua fora`() {
        val source = DexcomG7Source(DexcomG7BleManager(store.context, store.logger), store.repo, SibionicsStatusHolder(), store.prefs,
            NotificationHelper(store.context).also { it.createChannels() }, store.logger)
        source.start(DataSourceType.fromId("dexcom_g7"))
        source.onReading(g7(0, 1, 900)); source.onReading(g7(12, 2, 600)); source.onReading(g7(0xFFF, 3, 300)); source.onReading(g7(90, 4, 0))
        waitUntil("leitura de 90") { current?.sgvMgDl == 90.0 }
        assertEquals(listOf(90.0), saved().map { it.sgvMgDl })
        source.stop()
    }

    // ── Dexcom G6 ────────────────────────────────────────────────────────────

    @Test fun `Dexcom G6 abaixo de 40 vira LO e acima de 400 vira HI`() {
        val source = DexcomG6Source(store.context, DexcomG6BleManager(store.context, store.logger), store.repo, SibionicsStatusHolder(),
            store.prefs, NotificationHelper(store.context).also { it.createChannels() }, store.logger)
        source.start(DataSourceType.fromId("dexcom_g6"))
        Thread.sleep(200) // o início lê as preferências em segundo plano e zera a sequência
        val t = 10 * 86_400
        source.onTransmitterTime(TransmitterTime(status = 0, currentTimeSec = t, sessionStartTimeSec = t - 86_400))
        fun arrive(mgdl: Int, seq: Int, trend: Int) = source.onGlucose(g6(mgdl, seq, t - 1200 + seq * 300, trend))
        arrive(61, 1, -20); waitUntil("leitura de 61") { current?.sgvMgDl == 61.0 }
        arrive(39, 2, 127); waitUntil("LO") { current?.rangeMark == SensorRangeMark.LO }
        assertLo("")
        arrive(401, 3, 127); waitUntil("HI") { current?.rangeMark == SensorRangeMark.HI }
        assertEquals(GlucoseZone.URGENT_HIGH, current!!.zone); assertTrue(shown()!!.startsWith("HI"))
        source.stop()
    }

    @Test fun `Dexcom com a marca de so exibicao aparece, mas fica fora da dose`() {
        val notifications = NotificationHelper(store.context).also { it.createChannels() }
        val g7 = DexcomG7Source(DexcomG7BleManager(store.context, store.logger), store.repo, SibionicsStatusHolder(), store.prefs, notifications, store.logger)
        g7.start(DataSourceType.fromId("dexcom_g7"))
        g7.onReading(g7(120, seq = 1, ageSec = 600)); waitUntil("leitura de 120") { current?.sgvMgDl == 120.0 }
        assertEquals(ReadingQuality.NORMAL, current!!.quality)
        g7.onReading(g7(125, seq = 2, ageSec = 300).also { it[18] = 0x10 }); waitUntil("leitura de 125") { current?.sgvMgDl == 125.0 }
        assertEquals(ReadingQuality.DISPLAY_ONLY, current!!.quality); assertEquals(ReadingQuality.DISPLAY_ONLY.code, saved().last().quality)
        g7.stop()

        val g6 = DexcomG6Source(store.context, DexcomG6BleManager(store.context, store.logger), store.repo, SibionicsStatusHolder(),
            store.prefs, notifications, store.logger)
        g6.start(DataSourceType.fromId("dexcom_g6"))
        Thread.sleep(200)
        val t = 10 * 86_400
        g6.onTransmitterTime(TransmitterTime(status = 0, currentTimeSec = t, sessionStartTimeSec = t - 86_400))
        g6.onGlucose(g6(131, 1, t - 60, 0).copy(displayOnly = true)); waitUntil("leitura de 131") { current?.sgvMgDl == 131.0 }
        assertEquals(ReadingQuality.DISPLAY_ONLY, current!!.quality)
        g6.stop()
    }

    private fun g6(mgdl: Int, seq: Int, atSec: Int, trend: Int) = DexcomGlucose(
        sequence = seq, timestampSec = atSec, mgdl = mgdl, displayOnly = false, state = 0x06, trend = trend, predictedMgdl = null)

    // ── Notificação de outro app e broadcast (mesmo gravador) ────────────────

    @Test fun `notificacao e broadcast gravam LO sem inventar variacao nem seta`() = runBlocking {
        val writer = AppBridgeWriter(store.repo, store.logger)
        val t = System.currentTimeMillis() - 15 * 60_000L
        writer.store(60.0, t, null, "app:x")
        writer.store(39.0, t + 5 * 60_000L, null, "app:x", SensorRangeMark.LO)
        assertLo("")
        writer.store(55.0, t + 10 * 60_000L, null, "app:x")
        assertEquals(0, current!!.delta); assertEquals("", current!!.arrow); assertNull(current!!.rangeMark)
        writer.store(50.0, t + 15 * 60_000L, null, "app:x")
        assertEquals("entre dois números volta ao normal", -5, current!!.delta); assertEquals("↘", current!!.arrow)
    }

    @Test fun `39 medido de verdade continua sendo 39`() = runBlocking {
        AppBridgeWriter(store.repo, store.logger).store(39.0, System.currentTimeMillis(), "→", "app:x")
        assertNull(current!!.rangeMark)
        assertTrue(shown()!!.startsWith("39"))
    }

    @Test fun `marca so para valor de glicemia fora da faixa`() {
        fun m(v: Int) = SensorRangeMark.outside(v, 40..400)
        for (v in listOf(-1, 0, 5, 12, 601, 4095)) assertNull("$v", m(v))
        for (v in listOf(13, 38, 39)) assertEquals("$v", SensorRangeMark.LO, m(v))
        for (v in listOf(401, 600)) assertEquals("$v", SensorRangeMark.HI, m(v))
        for (v in listOf(40, 120, 400)) assertNull("$v", m(v))
        assertEquals(SmartGuideRules.LOW_MGDL, SensorRangeMark.LO.storedMgDl)
        assertEquals(SmartGuideRules.HIGH_MGDL, SensorRangeMark.HI.storedMgDl)
    }
}
