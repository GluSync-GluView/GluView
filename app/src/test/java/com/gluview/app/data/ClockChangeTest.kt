package com.gluview.app.data

import android.app.Application
import com.gluview.app.data.dexcom.DexcomG7BleManager
import com.gluview.app.data.dexcom.DexcomG7Source
import com.gluview.app.data.libre3.Libre3BleManager
import com.gluview.app.data.libre3.Libre3Protocol
import com.gluview.app.data.libre3.Libre3Source
import com.gluview.app.data.medlevensohn.MedLevReading
import com.gluview.app.data.medlevensohn.MedLevState
import com.gluview.app.data.medlevensohn.MedLevensohnBleManager
import com.gluview.app.data.medlevensohn.MedLevensohnSource
import com.gluview.app.data.notificationsource.AppBridgeWriter
import com.gluview.app.data.notificationsource.NotificationReadingGate
import com.gluview.app.data.repository.SensorHistoryRepository
import com.gluview.app.data.sibionics.SibionicsStatusHolder
import com.gluview.app.data.source.DataSourceType
import com.gluview.app.notification.NotificationHelper
import com.gluview.app.testing.ReadingStore
import com.gluview.app.testing.ReadingStore.Companion.waitUntil
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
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

/** A hora do celular foi acertada com o sensor em uso: a leitura seguinte é a atual e nenhuma fica no futuro. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class ClockChangeTest {
    @get:Rule val tmp = TemporaryFolder()
    private lateinit var store: ReadingStore
    private val now = System.currentTimeMillis()
    private val min = 60_000L
    private val hour = 60 * min
    private val mac = "AA:BB:CC:DD:EE:01"

    @Before fun setUp() { store = ReadingStore(tmp.root) }
    @After fun tearDown() = store.close()

    private val current get() = store.repo.currentReading.value
    private fun rows() = runBlocking { store.repo.getRecentReadings(0L) }.sortedBy { it.dateMs }
    private fun logged(text: String) = runBlocking { store.db.appLogDao().observeRecent(500).first().any { text in it.msg } }

    // ── Smart 2.0 ────────────────────────────────────────────────────────────

    private fun smart2() = MedLevensohnSource(store.context, MedLevensohnBleManager(store.context, store.logger), store.repo, SibionicsStatusHolder(),
        store.prefs, SensorHistoryRepository(store.db.sensorHistoryDao(), store.api, store.prefs), NotificationHelper(store.context), store.logger)

    @Test fun `Smart 2 - relogio adiantado com o app fechado se acerta na terceira leitura`() {
        runBlocking { store.prefs.saveMedLevensohnSensor("ABCDEF1234", mac) }
        val source = smart2()
        source.start(DataSourceType.MEDLEVENSOHN_SMART2)
        waitUntil("a fonte abrir") { logged("Iniciando Smart 2.0") }
        // Pelo início que o sensor informa, o minuto 1003 foi há uma hora.
        val state = MedLevState(hasTime = true, startSec = (now - hour) / 1000 - 1003 * 60, lastReceivedId = 900)
        source.onReadings(listOf(MedLevReading(1001, 62, 0, live = true)), state)
        waitUntil("gravar a primeira") { rows().size == 1 }
        assertEquals("ainda não dá para saber que é de agora", null, current)
        // As leituras chegam uma por minuto; aqui a hora do teste não anda, então o início recua junto (quase: duas não têm a mesma hora).
        source.onReadings(listOf(MedLevReading(1002, 60, 0, live = true)), state.copy(startSec = state.startSec - 55))
        waitUntil("gravar a segunda") { rows().size == 2 }
        source.onReadings(listOf(MedLevReading(1003, 58, 0, live = true)), state.copy(startSec = state.startSec - 110))
        waitUntil("a de agora vira a atual") { current?.sgvMgDl == 58.0 }
        assertTrue(kotlin.math.abs(current!!.epochMs - now) < 2 * min)
        assertTrue("diferença guardada", runBlocking { store.prefs.medLevensohnClockOffsetSec.first() } in 3700..3740)
        source.stop()
    }

    // ── Libre 3 ──────────────────────────────────────────────────────────────

    @Test fun `Libre 3 - hora corrigida leva o inicio e as leituras junto`() {
        runBlocking { store.prefs.saveLibre3Session("0M00000001", mac, "01020304", now - 1000 * min, 60, 20160) }
        val source = Libre3Source(Libre3BleManager(store.context, store.logger), store.repo, SibionicsStatusHolder(), store.prefs,
            NotificationHelper(store.context), store.logger)
        val f = Libre3Source::class.java
        fun set(name: String, v: Any) = f.getDeclaredField(name).apply { isAccessible = true }.set(source, v)
        // Sem a biblioteca nativa no computador a fonte não abre: monta o estado que ela leria.
        set("startMs", now - 1000 * min); set("mac", mac)
        set("scope", kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.IO))
        fun minute(life: Int, mgdl: Int) = Libre3Protocol.OneMinute(lifeCount = life, readingMgDl = mgdl, rateOfChange = 0,
            esaDuration = 0, projectedGlucose = 0, historicalLifeCount = 0, historicalReading = 0, trend = 3, uncappedCurrentMgDl = mgdl,
            uncappedHistoricMgDl = 0, temperature = 0)
        source.onMinute(minute(1000, 90), now); waitUntil("90") { current?.sgvMgDl == 90.0 }
        runBlocking { source.onWallClockJump(-2 * hour); store.repo.onWallClockJump() }
        assertEquals("a gravada foi para a hora nova", now - 2 * hour, rows().single().dateMs)
        source.onMinute(minute(1001, 58), now - 2 * hour + min); waitUntil("58") { current?.sgvMgDl == 58.0 }
        assertEquals(now - 2 * hour + min, current!!.epochMs)
        runBlocking { source.onWallClockJump(2 * hour) }
        assertEquals(listOf(now), rows().filter { it.sensorAgeMin == 1000 }.map { it.dateMs })
        assertEquals(now - 1000 * min, runBlocking { store.prefs.libre3SensorStartMs.first() })
        source.stop()
    }

    // ── Dexcom G7 ────────────────────────────────────────────────────────────

    private fun g7(mgdl: Int, seq: Int) = ByteBuffer.allocate(19).order(ByteOrder.LITTLE_ENDIAN)
        .put(0x4E).put(0).putInt(2 * 86_400 + seq * 300).putShort(seq.toShort()).putShort(0)
        .putShort(0).putShort(mgdl.toShort()).put(0x06).put(0).putShort(0x3FF).put(0).array()

    @Test fun `Dexcom G7 - relogio que voltou nao deixa leitura no futuro`() {
        val source = DexcomG7Source(DexcomG7BleManager(store.context, store.logger), store.repo, SibionicsStatusHolder(), store.prefs,
            NotificationHelper(store.context).also { it.createChannels() }, store.logger)
        source.start(DataSourceType.fromId("dexcom_g7"))
        DexcomG7Source::class.java.getDeclaredField("currentMac").apply { isAccessible = true }.set(source, mac)
        source.onReading(g7(90, 1)); waitUntil("90") { current?.sgvMgDl == 90.0 }
        runBlocking { source.onWallClockJump(-hour) }
        assertTrue("${rows().map { it.dateMs - now }}", rows().all { it.dateMs in now - hour - 3 * min..now - hour + 3 * min })
        source.stop()
    }

    // ── Pontes ───────────────────────────────────────────────────────────────

    @Test fun `notificacao e broadcast voltam a gravar depois que o relogio volta`() = runBlocking {
        val writer = AppBridgeWriter(store.repo, store.logger)
        // Gravada com o relógio duas horas adiantado, já corrigido.
        assertTrue(writer.store(180.0, now + 2 * hour, null, "app:x"))
        assertTrue("a de agora é a atual", writer.store(65.0, now, null, "app:x"))
        assertEquals(65.0, store.repo.latest()!!.sgvMgDl, 0.0)
        assertEquals("sem variação contra a do futuro", 0 to "", current!!.delta to current!!.arrow)
        writer.onWallClockJump(-2 * hour)
        assertTrue(rows().all { it.dateMs <= now })

        val gate = NotificationReadingGate(); val pkg = "com.dexcom.g7"
        assertTrue(gate.offer(pkg, 180.0, now + 2 * hour, now + 2 * hour, now + 2 * hour, ongoing = true).accepted)
        assertTrue(gate.offer(pkg, 65.0, now, now, now, ongoing = true).accepted)
    }
}
