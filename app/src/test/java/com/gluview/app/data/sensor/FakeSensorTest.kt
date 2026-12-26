package com.gluview.app.data.sensor

import android.app.Application
import android.os.Handler
import android.os.Looper
import com.gluview.app.data.sibionics.SibionicsBleManager
import com.gluview.app.data.sibionics.SibionicsBleManager.Companion.NOTIFY_UUID
import com.gluview.app.data.sibionics.SibionicsBleManager.Companion.SERVICE_UUID
import com.gluview.app.data.sibionics.SibionicsBleManager.Companion.WRITE_UUID
import com.gluview.app.testing.FakePhoneClock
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
import org.robolectric.annotation.Config

/** A conexão e a hora de mentira, com um gerenciador de verdade: o que os testes dos sensores vão supor delas. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, shadows = [FakeSensor.Gatt::class])
class FakeSensorTest {
    @get:Rule val tmp = TemporaryFolder()
    private lateinit var store: ReadingStore
    private lateinit var radio: FakeRadio
    private lateinit var ble: SibionicsBleManager
    private val mac = "AA:BB:CC:DD:EE:01"
    private val sensor = FakeSensor(mac, listOf(FakeSensor.service(SERVICE_UUID, notify = listOf(NOTIFY_UUID), write = listOf(WRITE_UUID))))
    private val events = mutableListOf<String>()

    @Before fun setUp() {
        store = ReadingStore(tmp.root); radio = FakeRadio(store.context)
        ble = SibionicsBleManager(store.context, store.logger)
        ble.setListener(object : SibionicsBleManager.Listener {
            override fun onConnectionChanged(connected: Boolean) { events += if (connected) "conectado" else "caiu" }
            override fun onReady() { events += "pronto" }
            override fun onPacket(raw: ByteArray) { events += "pacote ${raw.size}" }
            override fun onRssi(rssi: Int) = Unit
        })
    }
    @After fun tearDown() = store.close()

    @Test fun `conversa inteira - conecta, inscreve, recebe, escreve, cai e reconecta`() {
        ble.connect(mac); sensor.accept()
        assertEquals(listOf("conectado", "pronto"), events)
        assertTrue(sensor.send(NOTIFY_UUID, ByteArray(20)))
        assertTrue(ble.writeCommand(byteArrayOf(1, 2)))
        assertEquals(listOf(1, 2), sensor.written.single().second.map { it.toInt() })
        sensor.drop()
        assertEquals(listOf("conectado", "pronto", "pacote 20", "caiu"), events)
        assertFalse("fechada: nada mais chega", sensor.isOpen || sensor.send(NOTIFY_UUID, ByteArray(20)))
        ble.connect(mac); sensor.accept()
        assertEquals("pronto", events.last()); assertEquals(2, radio.connections(mac))
    }

    @Test fun `sensor mudo aceita a conexao e nunca responde`() {
        sensor.answers = false
        ble.connect(mac); sensor.accept()
        assertTrue(sensor.isOpen)
        assertFalse("pronto" in events)
        assertFalse(sensor.send(NOTIFY_UUID, ByteArray(20)))
    }

    @Test fun `o tempo que passa vence os prazos, e mudar a hora do celular nao`() {
        val clock = FakePhoneClock(start = 1_000_000L); var fired = false
        Handler(Looper.getMainLooper()).postDelayed({ fired = true }, 5 * 60_000L)
        clock.jump(-3_600_000L); clock.pass(4 * 60_000L)
        assertFalse(fired); assertEquals(1_000_000L - 3_600_000L + 4 * 60_000L, clock())
        clock.pass(60_000L); assertTrue(fired)
    }
}
