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
    /** O sensor em conversa aceitou o código. */
    private fun accepted(mac: String) { source.onAuthenticated(ByteArray(16) { 1 }); waitUntil("salvar $mac") { savedMac() == mac } }
    private fun warnings() = shadowOf(store.context.getSystemService(NotificationManager::class.java)).allNotifications.size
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
        accepted(new)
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
        assertEquals("só depois de aceitar o código", "", savedMac())
        accepted(new)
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

    @Test fun `corrigir o codigo digitado errado nao volta ao sensor antigo`() {
        usingOld(); newCode()
        radio.bondG7(old, new)
        start(); waitConnected(new)
        source.onWrongCode(); assertEquals("um pacote perdido dá o mesmo erro", 0, warnings())
        source.onWrongCode(); waitConnected(old)
        source.onWrongCode(); source.onWrongCode()
        assertEquals("nenhum aceitou", 1, warnings()); assertTrue(ble.codeRefused.value)
        source.stop()

        runBlocking { store.prefs.saveDexcomG7Code("3333") }
        start()
        waitUntil("ir direto ao novo") { radio.connections(new) == 2 }
        assertEquals(1, radio.connections(old))
        accepted(new)
        assertEquals(setOf(old), runBlocking { store.prefs.dexcomG7RetiredMacs.first() })
    }

    @Test fun `varios que sairam de uso ficam para o fim, e o mesmo codigo vale para sensor novo`() = runBlocking {
        val older = "AA:BB:CC:DD:EE:03"
        store.prefs.saveDexcomG7Code("1111"); store.prefs.saveDexcomG7Mac(older)
        store.prefs.saveDexcomG7Code("2222"); store.prefs.saveDexcomG7Mac(old); store.prefs.saveDexcomG7Key("00".repeat(16))
        store.prefs.saveDexcomG7Code("2222")
        assertEquals(setOf(older, old), store.prefs.dexcomG7RetiredMacs.first())
        assertEquals("", store.prefs.dexcomG7Mac.first()); assertEquals("", store.prefs.dexcomG7Key.first())
        radio.bondG7(older, old, new)
        start(); waitConnected(new)
    }

    private fun egv(secs: Int, seq: Int, ageSec: Int = 0, mgdl: Int = 110, state: Int = 0x06) = ByteBuffer.allocate(19).order(ByteOrder.LITTLE_ENDIAN)
        .put(0x4E).put(0).putInt(secs).putShort(seq.toShort()).putShort(0)
        .putShort(ageSec.toShort()).putShort(mgdl.toShort()).put(state.toByte()).put(0).putShort(0x3FF).put(0).array()
    private fun saved() = runBlocking { store.repo.getRecentReadings(0L) }
    private fun gap() = runBlocking { store.prefs.dexcomGapFrom(old) }

    @Test fun `historico que nao chegou e pedido de novo, sem repetir leitura`() {
        usingOld(); radio.bondG7(old)
        val day = 2 * 86_400
        val now = System.currentTimeMillis()
        runBlocking { store.repo.storeExternalReading(now - 30 * 60_000L, 100.0, "", 0, makeCurrent = true, rawMmol = null, calibFactor = 1.0,
            sensorMac = old, sensorAgeMin = day / 60 - 30, confirmed = null) }
        start(); waitConnected(old)
        source.onReading(egv(day, seq = 9))
        waitUntil("anotar o buraco") { gap() > 0L }
        waitUntil("gravar a atual") { saved().size == 2 }
        // A conexão caiu, e a mesma leitura veio de novo na seguinte.
        source.onReading(egv(day + 20, seq = 9, ageSec = 21))
        Thread.sleep(200); assertEquals(2, saved().size)
        source.stop(); start(); waitUntil("religar") { radio.connections(old) == 2 }
        assertTrue("fica gravado", gap() > 0L)
        source.onReading(egv(day + 40, seq = 9, ageSec = 40))
        fun rec(secs: Int, mgdl: Int) = ByteBuffer.allocate(9).order(ByteOrder.LITTLE_ENDIAN).putInt(secs).putShort(mgdl.toShort()).put(0x06).put(0).put(0).array()
        waitUntil("pedir de novo") { DexcomG7Source::class.java.getDeclaredField("backfillWindow").run { isAccessible = true; get(source) } != null }
        source.onBackfill((1..5).map { rec(day - 1800 + it * 300, 100 + it) }.reduce { a, b -> a + b } + rec(day - 1795, 100))
        waitUntil("completar") { saved().size == 7 }
        waitUntil("nada mais falta") { gap() == 0L }
        assertEquals(listOf(100, 101, 102, 103, 104, 105, 110), saved().sortedBy { it.dateMs }.map { it.sgvMgDl.toInt() })
    }

    @Test fun `G7 de 15 dias mede aos 12 dias, com o prazo certo`() {
        usingOld(); radio.bondG7(old)
        start(); waitConnected(old)
        source.onReading(egv(12 * 86_400, seq = 9))
        waitUntil("gravar") { saved().size == 1 }
        assertFalse(holder.status.value.isExpired())
        source.onLifetime(G7Lifetime(15 * 1440 + 720, 62))
        waitUntil("salvar a duração") { runBlocking { store.prefs.dexcomG7Lifetime.first() } == "22320,62" }
        assertEquals(22_320, holder.status.value.expiryMinutes)
        source.onReading(egv(12 * 86_400 + 300, seq = 10, state = 0x18))
        waitUntil("o sensor dizer que acabou") { holder.status.value.isExpired() }
        assertEquals(1, saved().size)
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
