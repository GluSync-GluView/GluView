package com.gluview.app.data.dexcom

import android.app.Application
import android.app.NotificationManager
import com.gluview.app.data.sensor.FakeRadio
import com.gluview.app.data.sibionics.SibionicsStatusHolder
import com.gluview.app.data.source.DataSourceType
import com.gluview.app.notification.NotificationHelper
import com.gluview.app.testing.ReadingStore
import com.gluview.app.testing.ReadingStore.Companion.waitUntil
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Dexcom G7: permissão de Bluetooth que some e volta, e a troca de sensor com o antigo ainda pareado. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, qualifiers = "pt-rBR")
class DexcomG7SwapTest {
    @get:Rule val tmp = TemporaryFolder()
    private lateinit var store: ReadingStore
    private lateinit var radio: FakeRadio
    private lateinit var ble: DexcomG7BleManager
    private lateinit var source: DexcomG7Source
    private val holder = SibionicsStatusHolder()
    private val old = "AA:BB:CC:DD:EE:01"
    private val new = "AA:BB:CC:DD:EE:02"

    @Before fun setUp() {
        store = ReadingStore(tmp.root); radio = FakeRadio(store.context)
        ble = DexcomG7BleManager(store.context, store.logger)
        source = DexcomG7Source(ble, store.repo, holder, store.prefs, NotificationHelper(store.context).also { it.createChannels() }, store.logger)
        source.lookAgainMs = 50
    }
    @After fun tearDown() { source.stop(); store.close() }

    private fun savedMac() = runBlocking { store.prefs.dexcomG7Mac.first() }
    private fun logged(text: String) = runBlocking { store.db.appLogDao().observeRecent(500).first().any { text in it.msg } }
    private fun start() = source.start(DataSourceType.DEXCOM_G7)
    private fun usingOld() = runBlocking { store.prefs.saveDexcomG7Code("1111"); store.prefs.saveDexcomG7Mac(old) }
    private fun newCode() = runBlocking { store.prefs.saveDexcomG7Code("2222") }
    private fun waitConnected(mac: String) = waitUntil("conectar em $mac") { radio.connections(mac) == 1 }

    @Test fun `sem permissao nao manda parear, e conecta quando ela volta`() {
        runBlocking { store.prefs.saveDexcomG7Code("1111") }
        radio.bondG7(new); radio.deny()
        assertNull("não dá para saber, que é diferente de nenhum", ble.bondedG7s())
        start()
        waitUntil("perceber a falta da permissão") { logged("Sem permissão de Bluetooth") }
        assertFalse(logged("Nenhum G7 pareado"))
        assertTrue(shadowOf(store.context.getSystemService(NotificationManager::class.java)).allNotifications.isEmpty())
        radio.allow()
        waitConnected(new)
        assertEquals(new, savedMac())
    }

    @Test fun `G7 pareado depois do aviso entra sozinho`() {
        runBlocking { store.prefs.saveDexcomG7Code("1111") }
        radio.bondG7()
        start()
        waitUntil("avisar que falta parear") { logged("Nenhum G7 pareado") }
        radio.bondG7(new)
        waitConnected(new)
    }

    @Test fun `so o antigo pareado - tenta com ele sem salvar, e troca quando o novo aparece`() {
        usingOld(); newCode()
        radio.bondG7(old)
        start()
        waitConnected(old)
        Thread.sleep(300)
        assertEquals("o que saiu de uso não vira o novo", "", savedMac())
        assertEquals("uma conexão só: olhar de novo não derruba a que espera", 1, radio.connections(old))
        radio.bondG7(old, new)
        waitConnected(new)
        assertEquals(new, savedMac())
        Thread.sleep(200)
        assertEquals(1, radio.connections(new)); assertEquals(1, radio.connections(old))
    }

    @Test fun `codigo so corrigido - o mesmo sensor volta a ser o salvo quando aceita`() {
        usingOld(); newCode()
        radio.bondG7(old)
        start()
        waitConnected(old)
        source.onAuthenticated(ByteArray(16) { 1 })
        waitUntil("salvar o endereço") { savedMac() == old }
        waitUntil("salvar a chave") { runBlocking { store.prefs.dexcomG7Key.first() }.length == 32 }
        radio.bondG7(old, new)
        Thread.sleep(200)
        assertEquals("já tem o sensor certo", 0, radio.connections(new))
    }

    /** Registro 0x4E de um sensor com 10 dias e 13 h: expirado. */
    private fun expired() = ByteBuffer.allocate(19).order(ByteOrder.LITTLE_ENDIAN)
        .put(0x4E).put(0).putInt(10 * 86_400 + 13 * 3_600).putShort(9).putShort(0)
        .putShort(10).putShort(110).put(0x18).put(0).putShort(0x3FF).put(0).array()

    @Test fun `sensor novo nao herda a idade nem o expirado do anterior`() {
        usingOld()
        radio.bondG7(old)
        start(); waitConnected(old)
        source.onReading(expired())
        waitUntil("o antigo expirar") { holder.status.value.sessionEnded }
        val oldStart = holder.status.value.sensorStartMs
        source.stop()

        // O mesmo sensor continua com o que já se sabia dele.
        start()
        waitUntil("conectar de novo") { radio.connections(old) == 2 }
        assertTrue(holder.status.value.sessionEnded); assertEquals(oldStart, holder.status.value.sensorStartMs)
        source.stop()

        newCode(); radio.bondG7(old, new)
        start(); waitConnected(new)
        holder.status.value.let { assertFalse(it.sessionEnded); assertEquals(0L, it.sensorStartMs); assertEquals(-1, it.lastIndex) }
    }
}
