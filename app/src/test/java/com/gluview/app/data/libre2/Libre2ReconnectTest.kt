package com.gluview.app.data.libre2

import android.app.Application
import android.bluetooth.BluetoothGatt
import android.os.Looper
import com.gluview.app.data.sensor.FakeRadio
import com.gluview.app.data.sensor.FakeSensor
import com.gluview.app.testing.ReadingStore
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

/** Libre 2 brasileiro (Gen2): a queda volta na hora, e o sensor que atende e recusa é procurado cada vez mais devagar. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, shadows = [FakeSensor.Gatt::class])
class Libre2ReconnectTest {
    @get:Rule val tmp = TemporaryFolder()
    private lateinit var store: ReadingStore
    private lateinit var radio: FakeRadio
    private lateinit var ble: Libre2BleManager
    private val mac = "AA:BB:CC:DD:EE:03"
    private val login = Libre2BleManager.LOGIN_UUID
    private val data = Libre2BleManager.DATA_UUID
    private val sensor = FakeSensor(mac, listOf(FakeSensor.service(Libre2BleManager.SERVICE_UUID, notify = listOf(login, data))))
    private val events = mutableListOf<String>()
    private val abbott = Abbott()

    /** A biblioteca da Abbott aceita qualquer desafio, menos quando [refuses]. */
    private class Abbott : Libre2BleManager.Bridge {
        var refuses = false
        /** Contextos abertos na biblioteca e ainda não liberados. */
        val open = mutableListOf<Int>()
        private var last = 6
        override fun sensorIdent() = ByteArray(8)
        override fun streamingAuthData() = ByteArray(12)
        override fun v1(op: Int, i2: Int, a: ByteArray?, b: ByteArray?) = when (op) {
            28960 -> (++last).also { open += it }
            29465 -> if (refuses) 1 else 0
            37400 -> { open -= i2; 0 }
            else -> 0
        }
        override fun v2(op: Int, i2: Int, a: ByteArray?, b: ByteArray?) = if (op == 6505) ByteArray(19) else ByteArray(46)
        override fun processTooth(packet: ByteArray) = 1200L
        override fun consumeHistory(): LongArray? = null
    }

    @Before fun setUp() {
        store = ReadingStore(tmp.root); radio = FakeRadio(store.context)
        ble = Libre2BleManager(store.context, store.logger).also { it.bridge = abbott }
        ble.setListener(object : Libre2BleManager.Listener {
            override fun onConnectionChanged(connected: Boolean) { events += if (connected) "conectado" else "caiu" }
            override fun onReading(reading: Libre2Reading, atMs: Long) { events += "glicemia ${reading.mgdl}" }
            override fun onRssi(rssi: Int) = Unit
            override fun onReady() { events += "pronto" }
            override fun onHandshakeFailed() { events += "recusou" }
        })
    }
    @After fun tearDown() = store.close()

    private fun pass(seconds: Long) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(seconds))

    /** Desafio, resposta e sessão: a conversa do Gen2 até a glicemia ligar. */
    private fun talk() {
        sensor.accept()
        sensor.send(login, ByteArray(14)); sensor.send(login, ByteArray(7)); sensor.send(login, ByteArray(18))
    }
    private fun packet() { sensor.send(data, ByteArray(20)); sensor.send(data, ByteArray(18)); sensor.send(data, ByteArray(8)) }

    @Test fun `queda depois de ligado volta na hora, sem esperar 60 segundos`() {
        ble.connect(mac); talk(); packet()
        assertEquals(listOf("conectado", "pronto", "glicemia 120"), events)
        pass(120)
        sensor.drop()
        assertEquals("a mesma conexao ja espera o sensor", 1, sensor.rejoins)
        talk(); packet()
        assertEquals(listOf("caiu", "conectado", "pronto", "glicemia 120"), events.drop(3))
        assertEquals(1, radio.connections(mac))
    }

    @Test fun `so diz conectado com a glicemia ligada`() {
        ble.connect(mac); sensor.accept()
        assertEquals(emptyList<String>(), events)
        sensor.send(login, ByteArray(14))
        assertEquals(emptyList<String>(), events)
    }

    @Test fun `sensor que recusa a conversa e procurado cada vez mais devagar`() {
        abbott.refuses = true
        ble.connect(mac); talk()
        assertEquals(listOf("recusou", "caiu"), events)
        assertEquals(0, sensor.rejoins)
        pass(1); assertEquals(1, sensor.rejoins)
        talk(); pass(4); assertEquals(1, sensor.rejoins)
        pass(1); assertEquals(2, sensor.rejoins)
        talk(); pass(14); assertEquals(2, sensor.rejoins)
        pass(1); assertEquals(3, sensor.rejoins)
        // Uma conversa boa zera a espera.
        abbott.refuses = false
        talk(); pass(120); sensor.drop()
        assertEquals(4, sensor.rejoins)
    }

    @Test fun `cada conexao libera o contexto da anterior, e a prioridade alta dura so a conversa`() {
        ble.connect(mac); sensor.accept()
        assertEquals(BluetoothGatt.CONNECTION_PRIORITY_HIGH, sensor.priority)
        repeat(3) { talk(); sensor.drop() }
        talk()
        assertEquals(1, abbott.open.size)
        assertEquals(BluetoothGatt.CONNECTION_PRIORITY_BALANCED, sensor.priority)
    }

    @Test fun `parada de vez nao reconecta`() {
        ble.connect(mac); talk(); ble.disconnect()
        pass(600)
        assertEquals(0, sensor.rejoins); assertEquals(1, radio.connections(mac))
        assertFalse(sensor.isOpen)
    }

    @Test fun `reforco da agenda nao corta uma conversa em andamento`() {
        ble.connect(mac); sensor.accept()
        assertFalse(ble.retry(mac)); assertEquals(1, radio.connections(mac))
    }

    @Test fun `conversa que para no meio e derrubada no prazo e tentada de novo`() {
        ble.connect(mac); sensor.accept()
        pass(12)
        assertEquals("o desafio nao veio em 12 s", listOf("recusou", "caiu"), events)
        pass(1); assertEquals(1, sensor.rejoins)
        talk(); assertEquals(listOf("recusou", "caiu", "conectado", "pronto"), events)
    }

    @Test fun `ligado e mudo por 5 minutos, a conexao e refeita`() {
        ble.connect(mac); talk(); packet()
        pass(299); ble.checkLink(); pass(0)
        assertEquals("ainda no prazo", 0, sensor.rejoins)
        packet(); pass(299); ble.checkLink(); pass(0)
        assertEquals("cada pacote recomeca a conta", 0, sensor.rejoins)
        pass(1); ble.checkLink(); pass(0)
        assertEquals("caiu", events.last()); assertEquals(1, sensor.rejoins)
        talk(); packet(); assertEquals("glicemia 120", events.last())
    }

    @Test fun `mudo e sem aviso de queda do Android, a conexao tambem e refeita`() {
        ble.connect(mac); talk(); packet()
        sensor.answers = false
        pass(300); ble.checkLink()
        pass(9); assertEquals(0, sensor.rejoins)
        pass(1); assertEquals("caiu", events.last()); assertEquals(1, sensor.rejoins)
    }

    @Test fun `o primeiro pacote depois de ligar tem 15 minutos`() {
        ble.connect(mac); talk()
        pass(899); ble.checkLink(); pass(0); assertEquals(0, sensor.rejoins)
        pass(1); ble.checkLink(); pass(0); assertEquals(1, sensor.rejoins)
    }

    @Test fun `com o celular dormindo, a conferencia faz a reconexao que passou da hora`() {
        abbott.refuses = true
        ble.connect(mac); talk(); pass(1); talk()          // segunda recusa: espera 5 s
        assertEquals(1, sensor.rejoins)
        ShadowSystemClock.advanceBy(Duration.ofMinutes(3)) // o relogio anda e os temporizadores nao
        assertEquals(1, sensor.rejoins)
        ble.checkLink()
        assertEquals(2, sensor.rejoins)
        pass(10); assertEquals("a marcada nao se repete", 2, sensor.rejoins)
    }

    @Test fun `esperando o sensor aparecer, a conferencia nao mexe na conexao pendente`() {
        ble.connect(mac)
        repeat(30) { pass(60); ble.checkLink() }
        assertEquals(1, radio.connections(mac)); assertEquals(emptyList<String>(), events)
    }

    @Test fun `queda atrasada da conexao antiga nao mexe na nova`() {
        ble.connect(mac); talk()
        val old = sensor.link()
        pass(61); ble.retry(mac); talk()
        events.clear()
        sensor.drop(old)
        assertEquals(emptyList<String>(), events)
        packet(); assertEquals(listOf("glicemia 120"), events)
    }

    @Test @Config(sdk = [29]) fun `antes do Android 13 abre outra conexao, na hora`() {
        ble.connect(mac); talk(); pass(120)
        sensor.drop()
        assertEquals(2, radio.connections(mac)); assertEquals(0, sensor.rejoins)
    }
}
