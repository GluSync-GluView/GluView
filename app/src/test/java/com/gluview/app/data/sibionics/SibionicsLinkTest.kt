package com.gluview.app.data.sibionics

import org.robolectric.Shadows.shadowOf
import com.gluview.app.data.sensor.FakeSensor
import com.gluview.app.R
import android.bluetooth.BluetoothAdapter
import android.app.NotificationManager
import android.app.Notification
import android.app.Application
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.BluetoothLeScanner
import android.os.Looper
import android.os.PowerManager
import java.time.Duration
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

    private fun schedules() = runBlocking { store.db.appLogDao().observeRecent(5_000).first().count { it.msg == "Agenda de reconexão iniciada" } }
    private fun warning() = shadowOf(store.context.getSystemService(NotificationManager::class.java))
        .getNotification(NotificationHelper.NOTIF_ID_SENSOR)?.extras?.getCharSequence(Notification.EXTRA_TITLE)?.toString()
    private fun waitWarning(title: Int) = waitUntil("o aviso, e não ${warning()}") { warning() == store.context.getString(title) }

    /** O GS3 que não aceita a conta configurada. */
    private fun refuseAccount() {
        val plain = byteArrayOf(4, 0xE2.toByte(), 0, 0, 0).also { SibionicsGS3Protocol.computeChecksum(it) }
        source.onPacket(SibionicsGS3Protocol.ofbCrypt(SibionicsGS3Protocol.TRANSPORT_KEY,
            SibionicsGS3Protocol.makeIv(SibionicsGS3Protocol.parseMacToAddress(mac)), plain))
    }

    @Test fun `conta recusada tenta mais uma vez, e na segunda avisa e para`() {
        startConnected(); source.onReady()
        refuseAccount()
        waitUntil("tentar de novo") { schedules() == 1 }
        source.onConnectionChanged(true); source.onReady()
        refuseAccount()
        waitWarning(R.string.sensor_warn_gs3_account_title)
        source.onBluetoothTurnedOn() // o rádio religado também não insiste
        assertEquals("nada de reconectar para ouvir o mesmo não", 1 to 1, schedules() to radio.connections(mac))
    }

    @Test fun `sensor que o app nao sabe ler avisa em vez de reconectar para sempre, e a chave de avisos vale`() {
        val v2 = byteArrayOf(4, 0, 0, 0, 0xFC.toByte())
        startConnected(); source.onReady(); source.onPacket(v2)
        waitWarning(R.string.sensor_warn_gs3_version_title)
        assertEquals(0, schedules())
        source.stop()
        runBlocking { store.prefs.saveSensorWarn(enabled = false, agingDays = 60, noSignalMin = 20) }
        source.start(DataSourceType.SIBIONICS_GS3)
        waitUntil("a outra conexão") { radio.connections(mac) == 2 }
        source.onConnectionChanged(true); source.onReady(); source.onPacket(v2)
        Thread.sleep(300)
        assertNull("com os avisos desligados nada aparece", warning())
    }

    @Test fun `codigo novo no mesmo transmissor nao herda o inicio do sensor de antes`() {
        holder.restoreAnchor("", 5_000L, "VELHO123")
        runBlocking { store.prefs.saveSibionicsSetup(mac, "", "NOVO1234", null, DataSourceType.SIBIONICS_GS3.id, newSensor = true) }
        source.start(DataSourceType.SIBIONICS_GS3)
        waitUntil("a primeira conexão") { radio.connections(mac) == 1 }
        assertEquals("NOVO1234" to 0L, holder.status.value.let { it.code to it.sensorStartMs })
        source.stop()
        // Religar o mesmo sensor mantém o início que ele já tem.
        runBlocking { store.prefs.saveSibionicsSensorStart(9_000L) }
        source.start(DataSourceType.SIBIONICS_GS3)
        waitUntil("a segunda conexão") { radio.connections(mac) == 2 }
        assertEquals(9_000L, holder.status.value.sensorStartMs)
    }

    // ── A conversa com o sensor ──────────────────────────────────────────────

    private val calls = mutableListOf<String>()
    private fun pass(ms: Long) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))
    private fun sensor() = FakeSensor(mac, listOf(FakeSensor.service(SibionicsBleManager.SERVICE_UUID,
        notify = listOf(SibionicsBleManager.NOTIFY_UUID), write = listOf(SibionicsBleManager.WRITE_UUID))))
    private fun listen() {
        calls.clear()
        ble.setListener(object : SibionicsBleManager.Listener {
            override fun onConnectionChanged(connected: Boolean) { calls += if (connected) "conectou" else "caiu" }
            override fun onPacket(raw: ByteArray) { calls += "pacote" }
            override fun onRssi(rssi: Int) {}
            override fun onReady() { calls += "pronto" }
        })
    }

    @Test @Config(shadows = [FakeSensor.Gatt::class])
    fun `conexao aberta e muda por 5 minutos e derrubada, e cada pacote renova o prazo`() {
        val s = sensor(); listen()
        assertTrue(ble.connect(mac)); s.accept()
        assertEquals("só conta como conectado com os avisos ligados", listOf("conectou", "pronto"), calls)
        pass(4 * 60_000L); assertTrue(s.send(SibionicsBleManager.NOTIFY_UUID, byteArrayOf(1)))
        pass(4 * 60_000L); ble.checkLink(); assertTrue(s.isOpen)
        pass(60_000L); ble.checkLink()
        assertFalse(s.isOpen); assertEquals(listOf("conectou", "pronto", "pacote", "caiu"), calls)
        ble.checkLink(); assertEquals("uma vez só", 4, calls.size)
    }

    @Test @Config(shadows = [FakeSensor.Gatt::class])
    fun `operacao sem resposta ou recusada pelo Android derruba a conexao, e o comando espera a vez`() {
        val s = sensor(); listen()
        s.answers = false
        ble.connect(mac); s.accept()
        pass(9_000L); assertTrue(s.isOpen)
        pass(1_000L); assertFalse(s.isOpen); assertEquals(listOf("caiu"), calls)

        listen(); s.answers = true
        ble.connect(mac); s.accept()
        ble.writeCommand(byteArrayOf(1)); ble.writeCommand(byteArrayOf(2))
        assertEquals("o segundo só vai depois da resposta do primeiro", 1, s.written.size)
        s.settle(); assertEquals(listOf(1, 2), s.written.map { it.second.single().toInt() })
        s.refuses = true
        ble.writeCommand(byteArrayOf(3)); pass(0)
        assertFalse(s.isOpen); assertEquals("caiu", calls.last())
    }

    @Test @Config(shadows = [FakeSensor.Gatt::class])
    fun `sensor que recusa ligar os avisos segue, e so conta como conectado quando mandar pacote`() {
        val s = sensor(); listen()
        s.status = 3
        ble.connect(mac); s.accept()
        assertEquals(listOf("pronto"), calls); assertTrue(s.isOpen)
        pass(5 * 60_000L); ble.checkLink()
        assertFalse("não mandou nada", s.isOpen); assertEquals(listOf("pronto", "caiu"), calls)
    }

    @Test @Config(shadows = [FakeSensor.Gatt::class])
    fun `aviso atrasado da conexao anterior nao derruba a atual`() {
        val s = sensor(); listen()
        ble.connect(mac); s.accept()
        val old = s.link()
        ble.connect(mac); s.accept(); calls.clear()
        s.drop(old)
        assertTrue(s.isOpen); assertTrue("$calls", calls.isEmpty())
        s.drop(); assertEquals(listOf("caiu"), calls)
    }

    @Test fun `tentativa que nao acha o sensor deixa o Android esperando, e a espera que falha nao vira laco`() {
        runBlocking { store.prefs.saveSibionicsSensor(mac, "SERIAL") }
        source.start(DataSourceType.SIBIONICS_GS3)
        waitUntil("a primeira conexão") { radio.connections(mac) == 1 }
        source.onConnectionChanged(false)
        assertEquals("esperando, sem depender de temporizador", 2, radio.connections(mac))
        assertFalse(source.connectIfDown(mac, keepWaiting = true))
        assertEquals("a espera fica", 2, radio.connections(mac))
        source.onConnectionChanged(false)
        assertEquals("ela mesma falhou: agora é com a agenda", 2, radio.connections(mac))
        assertFalse(source.connectIfDown(mac, keepWaiting = true))
        assertEquals(3, radio.connections(mac))
    }

    @Test fun `com o celular dormindo quem faz a tentativa e a conferencia`() {
        startConnected()
        source.onConnectionChanged(false) // sem nenhuma leitura: só a agenda tenta de novo
        waitUntil("a agenda") { schedules() == 1 }
        Thread.sleep(200)
        runBlocking { source.checkLink() }
        assertEquals("ainda não passou 1 min", 1, radio.connections(mac))
        pass(60_000L) // o relógio anda, e os temporizadores das corrotinas não
        runBlocking { source.checkLink() }
        waitUntil("a tentativa") { radio.connections(mac) == 2 }
    }

    @Test fun `com a tela apagada a busca vai com filtro, senao o Android nao entrega nada`() {
        fun filters(): List<String?>? {
            ble.stopScan(); ble.startScan(knownName = "LT25081A2B") { _, _, _ -> }
            val scanner = store.context.getSystemService(android.bluetooth.BluetoothManager::class.java).adapter.bluetoothLeScanner
            return shadowOf(scanner as BluetoothLeScanner).activeScans.single().scanFilters()?.map { it.deviceName ?: it.serviceUuid?.toString() }
        }
        val screen = shadowOf(store.context.getSystemService(PowerManager::class.java))
        screen.turnScreenOn(true)
        assertTrue("acesa, sem filtro: há sensor que não anuncia o serviço", filters().isNullOrEmpty())
        screen.turnScreenOn(false)
        assertEquals(listOf(SibionicsBleManager.SERVICE_UUID.toString(), "LT25081A2B"), filters())
    }

    @Test @Config(shadows = [FakeSensor.Gatt::class])
    fun `sensor que nao e o da caixa avisa uma vez, e a leitura continua`() {
        val sensor = sensor()
        fun name(n: String) = shadowOf(BluetoothAdapter.getDefaultAdapter().getRemoteDevice(mac)).setName(n)
        runBlocking { store.prefs.saveSibionicsSetup(mac, "", "1A2B3C4D", null, DataSourceType.SIBIONICS_CHINES.id, newSensor = true) }
        // Sem a biblioteca da China aqui o protocolo não abre: a conferência do nome não depende dele.
        source.start(DataSourceType.SIBIONICS_CHINES)
        waitUntil("a fonte abrir") { holder.status.value.code == "1A2B3C4D" }
        ble.setListener(source)
        name("LT25089Z9Z"); ble.connect(mac); sensor.accept()
        waitWarning(R.string.sensor_warn_identity_title)
        assertTrue("só avisa", sensor.isOpen)
        NotificationHelper(store.context).cancelSensorWarning() // a pessoa dispensou
        ble.connect(mac); sensor.accept()
        Thread.sleep(300)
        assertNull("o mesmo aviso não volta a cada reconexão", warning())
        name("LT25081A2B"); ble.connect(mac); sensor.accept()
        waitUntil("reconhecer o certo") { runBlocking { store.prefs.sibionicsBleName.first() } == "LT25081A2B" }
        assertNull(warning())
    }
}
