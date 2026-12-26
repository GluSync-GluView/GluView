package com.gluview.app.data.sensor

import android.app.Application
import android.app.NotificationManager
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGattService
import android.os.Looper
import com.gluview.app.R
import com.gluview.app.data.accuchek.AccuChekBleManager
import com.gluview.app.data.accuchek.cgm.SmartGuideGatt
import com.gluview.app.data.dexcom.DexcomG6BleManager
import com.gluview.app.data.dexcom.DexcomG6Source
import com.gluview.app.data.dexcom.DexcomG7BleManager
import com.gluview.app.data.dexcom.DexcomCalibrationState
import com.gluview.app.data.dexcom.DexcomGatt
import com.gluview.app.data.dexcom.DexcomGlucose
import com.gluview.app.data.medlevensohn.MedLevNotice
import com.gluview.app.data.medlevensohn.MedLevReading
import com.gluview.app.data.medlevensohn.MedLevState
import com.gluview.app.data.medlevensohn.MedLevensohnBleManager
import com.gluview.app.data.medlevensohn.MedLevensohnGatt
import com.gluview.app.data.medlevensohn.MedLevensohnSource
import com.gluview.app.data.repository.SensorHistoryRepository
import com.gluview.app.data.sibionics.SibionicsStatusHolder
import com.gluview.app.data.source.DataSourceType
import com.gluview.app.notification.NotificationHelper
import com.gluview.app.testing.ReadingStore
import com.gluview.app.testing.ReadingStore.Companion.waitUntil
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.lang.reflect.Proxy
import java.time.Duration

/** SmartGuide, Smart 2.0, Dexcom G6 e G7: conexão que fica muda, operação recusada, sensor que acabou ou recusa. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, shadows = [FakeSensor.Gatt::class])
class QuietLinkTest {
    @get:Rule val tmp = TemporaryFolder()
    private lateinit var store: ReadingStore
    private lateinit var radio: FakeRadio
    private val mac = "AA:BB:CC:DD:EE:0A"
    private val calls = mutableListOf<String>()

    @Before fun setUp() { store = ReadingStore(tmp.root); radio = FakeRadio(store.context); radio.watch(mac) }
    @After fun tearDown() = store.close()

    private fun pass(ms: Long) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))
    private fun sensor(vararg services: BluetoothGattService) = FakeSensor(mac, services.toList())
    private fun bond(state: Int) = shadowOf(BluetoothAdapter.getDefaultAdapter().getRemoteDevice(mac)).setBondState(state)

    /** Guarda "nome" ou "nome=booleano" de cada aviso do gerente. */
    private inline fun <reified T : Any> recorder(): T =
        Proxy.newProxyInstance(T::class.java.classLoader, arrayOf(T::class.java)) { _, m, args ->
            calls += m.name + (args?.firstOrNull() as? Boolean)?.let { "=$it" }.orEmpty()
            null
        } as T

    private fun warnings() = shadowOf(store.context.getSystemService(NotificationManager::class.java)).allNotifications
        .map { it.extras.getCharSequence("android.title").toString() }

    // ── SmartGuide ───────────────────────────────────────────────────────────

    private fun smartGuide(): Pair<AccuChekBleManager, FakeSensor> {
        val s = sensor(FakeSensor.service(SmartGuideGatt.CGM_SERVICE, notify = listOf(SmartGuideGatt.CGM_MEASUREMENT, SmartGuideGatt.RACP)))
        bond(BluetoothDevice.BOND_BONDED)
        return AccuChekBleManager(store.context, store.logger).also { it.setListener(recorder<AccuChekBleManager.Listener>()) } to s
    }

    @Test fun `SmartGuide mudo por 11 minutos e reconectado`() {
        val (ble, s) = smartGuide()
        ble.connect(mac); s.accept(); pass(700)
        assertEquals(listOf("onConnectionChanged=true", "onReady"), calls)
        pass(10 * 60_000L); ble.checkLink(); pass(0); assertTrue(s.isOpen)
        pass(60_000L); ble.checkLink(); pass(0)
        assertFalse(s.isOpen); assertEquals("onConnectionChanged=false", calls.last())
    }

    @Test fun `SmartGuide nao fica pronto sem a inscricao obrigatoria`() {
        val (ble, s) = smartGuide()
        s.refuses = true
        ble.connect(mac); s.accept(); pass(3_000)
        assertEquals(listOf("onConnectionChanged=false"), calls); assertFalse(s.isOpen)
    }

    // ── Smart 2.0 ────────────────────────────────────────────────────────────

    private fun smart2(): Pair<MedLevensohnBleManager, FakeSensor> {
        val s = sensor(FakeSensor.service(MedLevensohnGatt.SERVICE,
            notify = listOf(MedLevensohnGatt.CHAR_MAIN, MedLevensohnGatt.CHAR_PRIVATE_UNBONDED, MedLevensohnGatt.CHAR_PRIVATE_BONDED)))
        return MedLevensohnBleManager(store.context, store.logger).also {
            it.setListener(recorder<MedLevensohnBleManager.Listener>())
            it.configure("SERIE12345", null, MedLevState())
        } to s
    }

    @Test fun `Smart 2_0 com operacao recusada tenta algumas vezes e desiste`() {
        val (ble, s) = smart2()
        s.refuses = true
        ble.connect(mac); s.accept()
        pass(800); assertTrue("ainda tentando", s.isOpen)
        pass(200); assertFalse(s.isOpen); assertEquals(listOf("onConnectionChanged=false"), calls)
    }

    @Test fun `Smart 2_0 que nao abre a sessao em 60 s e reconectado`() {
        val (ble, s) = smart2()
        s.answers = false
        ble.connect(mac); s.accept()
        pass(59_000); assertTrue(s.isOpen)
        pass(1_000); assertFalse(s.isOpen); assertEquals(listOf("onConnectionChanged=false"), calls)
    }

    private fun smart2Source(): MedLevensohnSource {
        runBlocking { store.prefs.saveMedLevensohnSensor("SERIE12345", mac) }
        val ble = MedLevensohnBleManager(store.context, store.logger)
        return MedLevensohnSource(store.context, ble, store.repo, SibionicsStatusHolder(), store.prefs,
            SensorHistoryRepository(store.db.sensorHistoryDao(), store.api, store.prefs), NotificationHelper(store.context), store.logger)
            .also { it.start(DataSourceType.MEDLEVENSOHN_SMART2); waitUntil("conectar") { radio.connections(mac) == 1 } }
    }

    @Test fun `Smart 2_0 encerrado nao e mais procurado, nem com o Bluetooth religado`() {
        val source = smart2Source()
        source.onNotice(MedLevNotice.SENSOR_ENDED)
        source.onConnectionChanged(false); source.onBluetoothTurnedOn()
        pass(3_600_000L); runBlocking { source.checkLink() }
        assertEquals(1, radio.connections(mac))
        assertEquals(listOf(store.context.getString(R.string.medlev_warn_ended_title)), warnings())
        source.stop()
    }

    @Test fun `Smart 2_0 que recusa e tentado cada vez mais devagar, com o aviso parado na tela`() {
        val source = smart2Source()
        fun refused() { source.onConnectionChanged(true); source.onNotice(MedLevNotice.ACTIVATION_REFUSED); source.onConnectionChanged(false) }
        repeat(3) { refused() }
        source.onConnectionChanged(true)
        assertEquals("conectar não apaga o aviso", 1, warnings().size)
        source.onNotice(MedLevNotice.ACTIVATION_REFUSED); source.onConnectionChanged(false)
        Thread.sleep(200)
        val before = radio.connections(mac)
        pass(59_000); runBlocking { source.checkLink() }; assertEquals("a quarta já não espera só 5 s", before, radio.connections(mac))
        pass(1_000); runBlocking { source.checkLink() }; assertEquals(before + 1, radio.connections(mac))
        source.onReadings(listOf(MedLevReading(10, 110, null, live = true)), MedLevState())
        assertTrue(warnings().isEmpty())
        source.stop()
    }

    // ── Dexcom G6 ────────────────────────────────────────────────────────────

    private fun g6Source(savedMac: Boolean = true): DexcomG6Source {
        runBlocking { store.prefs.setDexcomG6Transmitter("8ABC12"); if (savedMac) store.prefs.saveDexcomG6Mac(mac) }
        return DexcomG6Source(store.context, DexcomG6BleManager(store.context, store.logger), store.repo, SibionicsStatusHolder(),
            store.prefs, NotificationHelper(store.context), store.logger).also { it.start(DataSourceType.DEXCOM_G6) }
    }
    private fun glucose(seq: Int) = DexcomGlucose(seq, seq, mgdl = 110, displayOnly = false, state = DexcomCalibrationState.OK.code, trend = 0, predictedMgdl = null)

    @Test fun `G6 volta a esperar na hora depois da leitura, e com folga se ela for repetida`() {
        val source = g6Source()
        waitUntil("conectar") { radio.connections(mac) == 1 }
        source.onGlucose(glucose(1)); source.onConnectionChanged(false)
        assertEquals("sem depender de temporizador", 2, radio.connections(mac))
        source.onGlucose(glucose(1)); source.onConnectionChanged(false)
        Thread.sleep(200); assertEquals(2, radio.connections(mac))
        pass(30_000); runBlocking { source.checkLink() }
        assertEquals("dormindo, quem solta a espera é a conferência", 3, radio.connections(mac))
        source.stop()
    }

    @Test fun `G6 sem pareamento avisa na segunda falha e apaga o aviso com a leitura`() {
        val source = g6Source()
        source.onBondLost(); assertTrue(warnings().isEmpty())
        source.onBondLost(); assertEquals(listOf(store.context.getString(R.string.dexcom_warn_bond_title)), warnings())
        source.onGlucose(glucose(1)); assertTrue(warnings().isEmpty())
        source.stop()
    }

    @Test fun `G6 que nao aparece na busca avisa e a busca e refeita`() {
        val source = g6Source(savedMac = false)
        waitUntil("procurar") { radio.scans().size == 1 }
        val first = radio.scans().single()
        pass(15 * 60_000L); runBlocking { source.checkLink() }
        assertEquals(listOf(store.context.getString(R.string.dexcom_warn_not_found_title)), warnings())
        waitUntil("procurar de novo") { radio.scans().singleOrNull().let { it != null && it !== first } }
        source.stop()
    }

    @Test fun `G6 recusado por seguranca avisa a perda do pareamento, e a conexao presa e fechada`() {
        val s = sensor(FakeSensor.service(DexcomGatt.CGM_SERVICE, notify = listOf(DexcomGatt.AUTHENTICATION, DexcomGatt.CONTROL, DexcomGatt.BACKFILL)))
        val ble = DexcomG6BleManager(store.context, store.logger).also { it.configure("8ABC12"); it.setListener(recorder<DexcomG6BleManager.Listener>()) }
        s.status = 5
        ble.connect(mac, waitForAdvert = true); s.accept(); pass(0)
        assertTrue("onBondLost" in calls); assertEquals("onConnectionChanged=false", calls.last())

        calls.clear(); s.answers = false
        ble.connect(mac, waitForAdvert = true); s.accept(); pass(89_000); ble.checkLink(); pass(0); assertTrue(s.isOpen)
        pass(1_000); ble.checkLink(); pass(0)
        assertFalse(s.isOpen); assertEquals(listOf("onConnectionChanged=false"), calls)
    }

    // ── Dexcom G7 ────────────────────────────────────────────────────────────

    @Test fun `G7 sem o servico de glicemia e muda e largado para conectar de novo`() {
        val s = sensor(FakeSensor.service(MedLevensohnGatt.SERVICE))
        val ble = DexcomG7BleManager(store.context, store.logger).also { it.configure("1234", null); it.setListener(recorder<DexcomG7BleManager.Listener>()) }
        ble.connect(mac); s.accept()
        assertFalse(s.isOpen); assertEquals(listOf("onConnectionChanged=false", "onLinkFailed"), calls)

        calls.clear(); s.answers = false
        ble.connect(mac); s.accept(); pass(179_000); ble.checkLink(); assertTrue(s.isOpen)
        pass(1_000); ble.checkLink(); assertFalse(s.isOpen); assertEquals("onLinkFailed", calls.last())
    }

    @Test fun `queda atrasada da conexao antiga do G7 nao mexe na nova`() {
        val s = sensor(FakeSensor.service(MedLevensohnGatt.SERVICE)); s.answers = false
        val ble = DexcomG7BleManager(store.context, store.logger).also { it.configure("1234", null); it.setListener(recorder<DexcomG7BleManager.Listener>()) }
        ble.connect(mac); s.accept(); val old = s.link()
        ble.connect(mac); calls.clear()
        s.drop(old)
        assertEquals(emptyList<String>(), calls)
    }
}
