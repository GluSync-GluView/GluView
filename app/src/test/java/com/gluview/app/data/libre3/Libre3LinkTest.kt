package com.gluview.app.data.libre3

import android.app.Application
import android.app.NotificationManager
import android.bluetooth.BluetoothAdapter
import android.bluetooth.le.ScanResult
import com.gluview.app.R
import com.gluview.app.data.sensor.FakeRadio
import com.gluview.app.data.sensor.FakeSensor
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
import org.robolectric.shadows.ShadowSystemClock
import java.time.Duration

/** Libre 3: conexão muda, celular dormindo, sensor que recusa este celular e sensor que acabou. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, shadows = [FakeSensor.Gatt::class])
class Libre3LinkTest {
    @get:Rule val tmp = TemporaryFolder()
    private lateinit var store: ReadingStore
    private lateinit var radio: FakeRadio
    private lateinit var ble: Libre3BleManager
    private val mac = "AA:BB:CC:DD:EE:03"
    private val p = Libre3Protocol
    private val sensor = FakeSensor(mac, listOf(
        FakeSensor.service(p.DATA_SERVICE, notify = listOf(p.CHAR_PATCH_CONTROL, p.CHAR_PATCH_STATUS, p.CHAR_EVENT_LOG,
            p.CHAR_GLUCOSE_DATA, p.CHAR_HISTORIC_DATA, p.CHAR_CLINICAL_DATA, p.CHAR_FACTORY_DATA)),
        FakeSensor.service(p.SECURITY_SERVICE, notify = listOf(p.SEC_CHAR_COMMAND_RESPONSE, p.SEC_CHAR_CHALLENGE_DATA, p.SEC_CHAR_CERT_DATA))))
    private val key = ByteArray(16) { 7 }
    private val iv = ByteArray(8) { 9 }
    private val saved = ByteArray(Libre3Native.LEN_SAVED_AUTHORIZATION)
    private val events = mutableListOf<String>()

    @Before fun setUp() {
        store = ReadingStore(tmp.root); radio = FakeRadio(store.context); radio.watch(mac)
        ble = Libre3BleManager(store.context, store.logger).also { it.openSecurity = { true } }
        ble.setListener(object : Libre3BleManager.Listener {
            override fun onConnectionChanged(connected: Boolean) { events += if (connected) "conectado" else "caiu" }
            override fun onRssi(rssi: Int) = Unit
            override fun onAuthorized(kAuth: ByteArray) = Unit
            override fun onSavedAuthorizationRejected() { events += "esquece a autorizacao" }
            override fun onMinute(minute: Libre3Protocol.OneMinute, receivedAtMs: Long) { events += "minuto ${minute.lifeCount}" }
            override fun onHistory(points: List<Libre3Protocol.Point>) = Unit
            override fun onClinical(fast: Libre3Protocol.FastData) = Unit
            override fun onPatchStatus(status: Libre3Protocol.PatchStatus) = Unit
            override fun onEvents(lastIndex: Int) = Unit
            override fun onFailure(reason: String, refused: Boolean) { events += if (refused) "recusou" else "falhou" }
        }, null)
    }
    @After fun tearDown() = store.close()

    private fun pass(seconds: Long) = ShadowSystemClock.advanceBy(Duration.ofSeconds(seconds))
    private fun check(ble: Libre3BleManager = this.ble) { ble.checkLink(); sensor.settle() }
    private fun found() = radio.scans().single().onScanResult(1,
        ScanResult(BluetoothAdapter.getDefaultAdapter().getRemoteDevice(mac), 0, 1, 0, 0, 0, -60, 0, null, 0L))

    /** Até a conversa de segurança, que no teste termina com [authorize]. */
    private fun answer(kAuth: ByteArray? = null) { ble.connect(mac, ByteArray(4), kAuth); found(); sensor.accept() }
    private fun authorize() { ble.authorized(key, iv, saved); sensor.settle() }
    private fun minute(life: Int): Boolean {
        val plain = ByteArray(Libre3Protocol.MINUTE_PLAIN_LEN).also { it[0] = life.toByte(); it[1] = (life shr 8).toByte(); it[15] = 110 }
        return sensor.send(p.CHAR_GLUCOSE_DATA, Libre3Crypto(key, iv).encrypt(Libre3Protocol.Kind.GLUCOSE, plain)!!)
    }

    @Test fun `so diz conectado com a glicemia ligada`() {
        answer(); assertEquals(emptyList<String>(), events)
        authorize(); assertTrue(minute(100))
        assertEquals(listOf("conectado", "minuto 100"), events)
    }

    @Test fun `ligado e mudo, a conexao cai no prazo`() {
        answer(); authorize()
        pass(599); check(); assertTrue(sensor.isOpen)
        assertTrue(minute(1))
        pass(299); check(); assertTrue(sensor.isOpen)
        pass(1); check()
        assertFalse(sensor.isOpen); assertEquals("caiu", events.last())
    }

    @Test fun `parou no meio da conversa, a conexao cai no prazo`() {
        sensor.answers = false
        answer(); pass(90); check()
        assertFalse(sensor.isOpen); assertEquals(listOf("falhou"), events)
    }

    @Test fun `queda antes da autorizacao so conta como recusa quando foi o sensor que desligou`() {
        answer(); sensor.drop(status = 8)
        assertEquals("falhou", events.last())
        ble.connect(mac, ByteArray(4), null); sensor.accept(); sensor.drop(status = 19)
        assertEquals("recusou", events.last())
    }

    @Test fun `autorizacao salva com defeito e trocada por uma nova na mesma conexao`() {
        ble.openSecurity = { it == null }
        answer(saved)
        assertEquals(listOf("esquece a autorizacao"), events)
        val commands = sensor.written.mapNotNull { it.second.singleOrNull()?.toInt() }
        assertEquals("pede o certificado, como na primeira vez", Libre3BleManager.CMD_GET_CERT_CHAIN, commands.first())
        assertFalse("sem o atalho da autorização salva", Libre3BleManager.CMD_CHALLENGE in commands)
    }

    @Test fun `depois de visto, a conexao espera o sensor sem buscar, e a espera longa e refeita com busca`() {
        answer(); authorize(); sensor.drop()
        ble.connect(mac, ByteArray(4), null)
        assertTrue(radio.scans().isEmpty()); assertEquals(2, radio.connections(mac))
        pass(899); check(); assertEquals(2, radio.connections(mac))
        pass(1); check(); assertEquals(1, radio.scans().size)
        // Com o celular dormindo, o prazo da busca também depende da conferência.
        pass(20); check()
        assertTrue(radio.scans().isEmpty()); assertEquals(3, radio.connections(mac))
    }

    private fun warnings() = shadowOf(store.context.getSystemService(NotificationManager::class.java)).allNotifications
        .map { it.extras.getCharSequence("android.title").toString() }

    private fun source(): Libre3Source {
        runBlocking { store.prefs.saveLibre3Session("SERIE1", mac, "01020304", System.currentTimeMillis() - 3_600_000L, 60, 20_160) }
        val status = SibionicsStatusHolder()
        return Libre3Source(ble, store.repo, status, store.prefs, NotificationHelper(store.context), store.logger).also {
            it.loadNative = { true }
            it.start(DataSourceType.LIBRE3)
            waitUntil("abrir a busca") { radio.scans().size == 1 }
        }
    }

    @Test fun `tres recusas seguidas geram um aviso so, e a tentativa atrasada e feita pela conferencia`() {
        val source = source()
        found()
        val before = radio.connections(mac)
        repeat(4) { source.onFailure("teste", refused = true) }
        assertEquals(listOf(store.context.getString(R.string.libre3_warn_refused_title)), warnings())
        runBlocking { source.checkLink() }
        assertEquals("a quarta tentativa espera 15 min", before, radio.connections(mac))
        pass(15 * 60L); runBlocking { source.checkLink() }
        assertEquals(before + 1, radio.connections(mac))
        source.stop()
    }

    @Test fun `sensor encerrado avisa uma vez e passa a ser procurado de meia em meia hora`() {
        val source = source()
        found()
        val over = Libre3Protocol.PatchStatus(0, 0, 0, 0, patchState = 6, currentLifeCount = 20_160, stackDisconnectReason = 0, appDisconnectReason = 0)
        source.onPatchStatus(over); source.onPatchStatus(over)
        assertEquals(listOf(store.context.getString(R.string.libre3_warn_over_title)), warnings())
        val before = radio.connections(mac)
        source.onConnectionChanged(false)
        pass(29 * 60L); runBlocking { source.checkLink() }; assertEquals(before, radio.connections(mac))
        pass(60); runBlocking { source.checkLink() }; assertEquals(before + 1, radio.connections(mac))
        source.stop()
    }

    @Test fun `o mesmo pacote recebido duas vezes conta uma`() {
        answer(); authorize()
        val plain = ByteArray(Libre3Protocol.MINUTE_PLAIN_LEN).also { it[0] = 100; it[15] = 110 }
        val packet = Libre3Crypto(key, iv).encrypt(Libre3Protocol.Kind.GLUCOSE, plain)!!
        repeat(2) { assertTrue(sensor.send(p.CHAR_GLUCOSE_DATA, packet)) }
        assertEquals(listOf("conectado", "minuto 100"), events)
    }

    @Test fun `historico repetido depois de reabrir o app nao e gravado outra vez`() {
        fun minutes() = runBlocking { store.repo.getRecentReadings(0L) }.mapNotNull { it.sensorAgeMin }.sorted()
        val first = source()
        first.onHistory(listOf(Libre3Protocol.Point(10, 100), Libre3Protocol.Point(15, 110)))
        waitUntil("gravar o histórico") { minutes() == listOf(10, 15) }
        first.stop()
        val second = source()
        second.onHistory(listOf(Libre3Protocol.Point(10, 100), Libre3Protocol.Point(15, 110), Libre3Protocol.Point(20, 120)))
        waitUntil("gravar o que faltava: ${minutes()}") { 20 in minutes() }
        assertEquals(listOf(10, 15, 20), minutes())
        second.stop()
    }
}
