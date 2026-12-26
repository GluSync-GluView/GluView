package com.gluview.app.data.libre2

import android.app.Application
import android.os.Looper
import com.gluview.app.data.sensor.FakeRadio
import com.gluview.app.data.sensor.FakeSensor
import com.gluview.app.testing.ReadingStore
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.time.Duration

/** Libre 2 europeu: a conexão muda é refeita, e o sensor que recusa o streaming é procurado cada vez mais devagar. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, shadows = [FakeSensor.Gatt::class])
class Libre2EuLinkTest {
    @get:Rule val tmp = TemporaryFolder()
    private lateinit var store: ReadingStore
    private lateinit var radio: FakeRadio
    private lateinit var ble: Libre2EuBleManager
    private val mac = "AA:BB:CC:DD:EE:06"
    private val sensor = FakeSensor(mac, listOf(FakeSensor.service(Libre2BleManager.SERVICE_UUID,
        notify = listOf(Libre2BleManager.DATA_UUID), write = listOf(Libre2BleManager.LOGIN_UUID))))
    private val events = mutableListOf<String>()

    @Before fun setUp() {
        store = ReadingStore(tmp.root); radio = FakeRadio(store.context)
        ble = Libre2EuBleManager(store.context, store.logger).also { it.euUnlock = { ByteArray(12) } }
        ble.setListener(object : Libre2EuBleManager.Listener {
            override fun onConnectionChanged(connected: Boolean) { events += if (connected) "conectado" else "caiu" }
            override fun onReading(reading: Libre2Reading, atMs: Long) { events += "glicemia" }
            override fun onRssi(rssi: Int) = Unit
            override fun onReady() { events += "pronto" }
            override fun onStreamingRejected() { events += "recusou" }
        })
    }
    @After fun tearDown() = store.close()

    private fun pass(seconds: Long) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(seconds))
    private fun check() { ble.checkLink(); pass(0) }

    @Test fun `ligado e sem nenhum pacote, a conexao e refeita`() {
        ble.connect(mac); sensor.accept()
        assertEquals(listOf("conectado", "pronto"), events)
        pass(899); check(); assertEquals(0, sensor.rejoins)
        pass(1); check()
        assertEquals("caiu", events.last()); assertEquals(1, sensor.rejoins)
    }

    @Test fun `atendeu e parou no meio, a conexao e derrubada no prazo`() {
        sensor.answers = false
        ble.connect(mac); sensor.accept()
        assertEquals("nao diz conectado antes da glicemia ligar", emptyList<String>(), events)
        pass(31)   // 20 s da descoberta e mais 10 s sem o aviso de queda
        assertEquals(listOf("caiu"), events); assertEquals(1, sensor.rejoins)
    }

    @Test fun `streaming recusado e tentado cada vez mais devagar`() {
        ble.connect(mac); sensor.accept(); sensor.drop(status = 19)
        assertEquals(listOf("conectado", "pronto", "recusou", "caiu"), events)
        assertEquals(1, radio.connections(mac)); assertEquals("sem laco no mesmo GATT", 0, sensor.rejoins)
        pass(59); assertEquals(1, radio.connections(mac))
        pass(1); assertEquals(2, radio.connections(mac))
        sensor.accept(); sensor.drop(status = 19)
        pass(299); assertEquals(2, radio.connections(mac))
        pass(1); assertEquals(3, radio.connections(mac))
    }

    @Test fun `queda comum volta na hora, no mesmo GATT`() {
        ble.connect(mac); sensor.accept(); pass(60); sensor.drop()
        assertEquals(1, sensor.rejoins); assertEquals(1, radio.connections(mac))
    }

    @Test fun `queda atrasada da conexao antiga nao mexe na nova`() {
        ble.connect(mac); sensor.accept()
        val old = sensor.link()
        ble.connect(mac); sensor.accept()
        events.clear()
        sensor.drop(old, status = 19)
        assertEquals(emptyList<String>(), events); assertEquals(0, sensor.rejoins)
    }
}
