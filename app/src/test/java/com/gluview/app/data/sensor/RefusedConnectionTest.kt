package com.gluview.app.data.sensor

import android.app.Application
import android.bluetooth.le.ScanCallback
import com.gluview.app.data.accuchek.AccuChekBleManager
import com.gluview.app.data.accuchek.AccuChekSource
import com.gluview.app.data.dexcom.DexcomG6BleManager
import com.gluview.app.data.dexcom.DexcomG6Source
import com.gluview.app.data.medlevensohn.MedLevensohnBleManager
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
import java.lang.reflect.Proxy

/** Permissão de Bluetooth tirada (ou rádio desligado): o app não pode cair nem deixar de tentar de novo. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class RefusedConnectionTest {
    @get:Rule val tmp = TemporaryFolder()
    private lateinit var store: ReadingStore
    private lateinit var radio: FakeRadio
    private val mac = "AA:BB:CC:DD:EE:01"

    @Before fun setUp() { store = ReadingStore(tmp.root); radio = FakeRadio(store.context); radio.watch(mac) }
    @After fun tearDown() = store.close()

    private fun logged(text: String) = runBlocking { store.db.appLogDao().observeRecent(500).first().any { text in it.msg } }

    /** Só interessa quantas quedas o gerente avisou. */
    private inline fun <reified T : Any> countingDrops(drops: MutableList<Boolean>): T =
        Proxy.newProxyInstance(T::class.java.classLoader, arrayOf(T::class.java)) { _, m, args ->
            if (m.name == "onConnectionChanged") drops += args[0] as Boolean
            null
        } as T

    @Test fun `SmartGuide sem permissao avisa a queda em vez de fechar o app`() {
        val drops = mutableListOf<Boolean>()
        val ble = AccuChekBleManager(store.context, store.logger)
        ble.setListener(countingDrops<AccuChekBleManager.Listener>(drops))
        radio.deny()
        ble.connect(mac)
        assertEquals(listOf(false), drops)
        radio.allow()
        ble.connect(mac)
        assertEquals("com a permissão, conecta", 1, radio.connections(mac)); assertEquals(1, drops.size)
    }

    @Test fun `SmartGuide sem permissao ao abrir deixa a reconexao agendada`() {
        runBlocking { store.prefs.saveAccuChekSerial("S"); store.prefs.saveAccuChekMac(mac) }
        val source = AccuChekSource(store.context, AccuChekBleManager(store.context, store.logger), store.repo, SibionicsStatusHolder(), store.prefs,
            SensorHistoryRepository(store.db.sensorHistoryDao(), store.api, store.prefs), NotificationHelper(store.context), store.logger)
        radio.deny()
        source.start(DataSourceType.ACCU_CHEK_SMARTGUIDE)
        waitUntil("agendar a reconexão") { logged("agendando reconexão") }
        source.stop()
    }

    @Test fun `SmartGuide avisa na hora quando o Android nao deixa procurar`() {
        var over = 0
        radio.turn(on = false)
        AccuChekBleManager(store.context, store.logger).startScan("S", onTimeout = { over++ }) { _, _, _ -> }
        assertEquals(1, over)
    }

    @Test fun `Medlevensohn sem permissao avisa a queda`() {
        val drops = mutableListOf<Boolean>()
        val ble = MedLevensohnBleManager(store.context, store.logger)
        ble.setListener(countingDrops<MedLevensohnBleManager.Listener>(drops))
        radio.deny()
        ble.connect(mac)
        assertEquals(listOf(false), drops)
    }

    @Test fun `Dexcom G6 sem endereco repete a busca recusada`() {
        runBlocking { store.prefs.setDexcomG6Transmitter("8ABC12") }
        val source = DexcomG6Source(store.context, DexcomG6BleManager(store.context, store.logger), store.repo, SibionicsStatusHolder(),
            store.prefs, NotificationHelper(store.context), store.logger)
        source.refusedRetryMs = 50
        radio.turn(on = false)
        source.start(DataSourceType.DEXCOM_G6)
        waitUntil("a busca ser recusada") { logged("bluetoothLeScanner indisponível") }
        radio.turn(on = true)
        waitUntil("procurar de novo") { radio.scans().size == 1 }

        // A recusa também pode vir depois, pelo próprio Android.
        val refused = radio.scans().single()
        refused.onScanFailed(ScanCallback.SCAN_FAILED_APPLICATION_REGISTRATION_FAILED)
        waitUntil("abrir outra busca") { radio.scans().singleOrNull().let { it != null && it !== refused } }

        source.stop()
        Thread.sleep(200)
        assertTrue("parou: nenhuma busca aberta", radio.scans().isEmpty())
    }
}
