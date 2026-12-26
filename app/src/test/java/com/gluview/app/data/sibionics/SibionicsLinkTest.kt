package com.gluview.app.data.sibionics

import android.app.Application
import android.bluetooth.le.ScanCallback
import com.gluview.app.data.sensor.FakeRadio
import com.gluview.app.data.sensor.SensorCode
import com.gluview.app.data.sensor.SensorDiscovery
import com.gluview.app.data.sensor.SibionicsIdentityMatcher
import com.gluview.app.data.sibionics.oracle.OracleLog
import com.gluview.app.data.sibionics.oracle.SibionicsOracle
import com.gluview.app.data.source.DataSourceType
import com.gluview.app.notification.NotificationHelper
import com.gluview.app.testing.ReadingStore
import com.gluview.app.testing.ReadingStore.Companion.waitUntil
import com.gluview.app.watchface.miband.MiBandUploader
import com.gluview.app.watchface.miband.MiBandWatchFacePusher
import com.gluview.app.wearables.HuamiBandLink
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.CyclicBarrier
import kotlin.concurrent.thread

/** Sibionics: a reconexão não derruba uma conexão boa nem a busca que a pessoa abriu na tela. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class SibionicsLinkTest {
    @get:Rule val tmp = TemporaryFolder()
    private lateinit var store: ReadingStore
    private lateinit var radio: FakeRadio
    private lateinit var ble: SibionicsBleManager
    private lateinit var discovery: SensorDiscovery
    private lateinit var source: SibionicsBleSource
    private val holder = SibionicsStatusHolder()
    private val mac = "AA:BB:CC:DD:EE:01"

    @Before fun setUp() {
        store = ReadingStore(tmp.root); radio = FakeRadio(store.context)
        ble = SibionicsBleManager(store.context, store.logger)
        discovery = SensorDiscovery(ble, store.logger)
        source = SibionicsBleSource(ble, store.repo, holder, store.prefs, NotificationHelper(store.context), store.logger,
            SibionicsOracle(OracleLog(store.context)),
            MiBandWatchFacePusher(store.context, store.prefs, store.repo, MiBandUploader(store.context, HuamiBandLink()), SibionicsStatusHolder()),
            store.db.sensorHistoryDao(), discovery)
    }
    @After fun tearDown() { source.stop(); store.close() }

    /** O GS3 é o único que não precisa de biblioteca nativa; a conexão é a mesma para os três. */
    private fun startConnected() {
        runBlocking { store.prefs.saveSibionicsSensor(mac, "SERIAL") }
        source.start(DataSourceType.SIBIONICS_GS3)
        waitUntil("a primeira conexão") { radio.connections(mac) == 1 }
        source.onConnectionChanged(true)
    }

    @Test fun `tentativa nao derruba a conexao boa, e leitura atrasada nao se passa por conexao`() {
        startConnected()
        assertTrue(source.connectIfDown(mac))
        assertEquals("a conexão aberta continua a mesma", 1, radio.connections(mac))
        source.onConnectionChanged(false)
        holder.onReading(100, System.currentTimeMillis() - 100 * 60_000L) // estava na fila quando caiu
        assertTrue(holder.status.value.connected)
        assertFalse(source.connectIfDown(mac))
        assertEquals("caiu: tenta de novo", 2, radio.connections(mac))
    }

    @Test fun `quedas ao mesmo tempo deixam uma agenda so`() {
        startConnected()
        fun schedules() = runBlocking { store.db.appLogDao().observeRecent(5_000).first().count { it.msg == "Agenda de reconexão iniciada" } }
        val rounds = 25
        for (round in 1..rounds) {
            source.onConnectionChanged(true)
            val barrier = CyclicBarrier(8)
            List(8) { thread { barrier.await(); source.onConnectionChanged(false) } }.forEach { it.join() }
            waitUntil("a agenda da queda $round") { schedules() >= round }
        }
        Thread.sleep(200)
        assertEquals(rounds, schedules())
    }

    private val box = SensorCode(connectionCode = "ABCD1234")
    private fun automatic(windowMs: Long) = runBlocking { discovery.findSensor(box, SibionicsIdentityMatcher(), windowMs, onlyIfFree = true) }

    @Test fun `busca automatica nao derruba a da tela`() {
        assertTrue(ble.startScan { _, _, _ -> })
        val screen = radio.scans().single()
        assertNull(automatic(windowMs = 200))
        assertSame(screen, radio.scans().single())
        ble.stopScan()
        assertTrue(radio.scans().isEmpty())
    }

    @Test fun `tela aberta no meio da busca automatica fica com a busca so para ela`() {
        val search = thread { automatic(windowMs = 600) }
        waitUntil("a busca automática abrir") { radio.scans().size == 1 }
        val first = radio.scans().single()
        assertTrue(ble.startScan { _, _, _ -> })
        val screen = radio.scans().single()
        assertTrue(screen !== first)
        search.join()
        assertSame("a automática acabou e não levou a da tela junto", screen, radio.scans().single())
    }

    @Test fun `busca recusada pelo Android nao conta como em andamento`() {
        var failed = 0
        ble.startScan(onFailed = { failed++ }) { _, _, _ -> }
        radio.scans().single().onScanFailed(ScanCallback.SCAN_FAILED_INTERNAL_ERROR)
        assertEquals(1, failed)
        assertTrue(ble.startScan(onlyIfFree = true) { _, _, _ -> })
    }
}
