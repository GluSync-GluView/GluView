package com.gluview.app.data.sensor

import android.app.Application
import android.bluetooth.BluetoothAdapter
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanResult
import com.gluview.app.data.source.DataSourceType
import com.gluview.app.service.GluSyncService
import com.gluview.app.testing.ReadingStore.Companion.waitUntil
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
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

/** Trocar de Sibionics pela caixa: a configuração muda inteira ou não muda. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class SibionicsSetupTest {
    @get:Rule val tmp = TemporaryFolder()
    private lateinit var rig: SetupRig
    private val prefs get() = rig.store.prefs
    private val mac = "AA:BB:CC:DD:EE:01"
    private val app get() = shadowOf(rig.store.context)

    /** O sensor em uso: configurado, com estado do algoritmo, início e ajuste fino. */
    @Before fun setUp() {
        rig = SetupRig(tmp.root)
        runBlocking {
            rig.history.startLocal(mac, "", "VELHO123", DataSourceType.SIBIONICS_CHINES.id)
            prefs.saveSibionicsSetup(mac, "", "VELHO123", "LT2508VELH", DataSourceType.SIBIONICS_CHINES.id, newSensor = true)
            prefs.saveAlgoContext("VELHO123", "estado", 900); prefs.saveSibionicsSensorStart(5_000L); prefs.saveSibionicsCalFactor(1.1)
        }
    }
    @After fun tearDown() = rig.close()

    private data class Saved(val source: String, val mac: String, val code: String, val name: String, val algo: Triple<String, String, Int>, val startMs: Long, val factor: Double)
    private fun saved() = runBlocking {
        Saved(prefs.dataSource.first(), prefs.sibionicsMac.first(), prefs.sibionicsCustomerId.first(), prefs.sibionicsBleName.first(),
            Triple(prefs.sibionicsAlgoCode.first(), prefs.sibionicsAlgoCtx.first(), prefs.sibionicsAlgoIdx.first()),
            prefs.sibionicsSensorStartMs.first(), prefs.sibionicsCalFactor.first())
    }
    private fun periods() = runBlocking { rig.store.db.sensorHistoryDao().getAll("") }.sortedBy { it.id }

    private fun scanBox(code: String, type: DataSourceType = DataSourceType.SIBIONICS_CHINES) {
        rig.setup.chooseSensor(type); rig.setup.readyToScan(); rig.setup.onPackageScanned(code)
    }
    private fun search(): ScanCallback { waitUntil("procurar: ${rig.setup.state.value}") { rig.radio.scans().isNotEmpty() }; return rig.radio.scans().single() }
    @Suppress("DEPRECATION") private fun ScanCallback.sees(name: String) {
        val device = BluetoothAdapter.getDefaultAdapter().getRemoteDevice(mac).also { shadowOf(it).setName(name) }
        onScanResult(0, ScanResult(device, null, -60, 0L))
    }

    @Test fun `sensor novo no mesmo transmissor - tudo dele muda junto, com a leitura parada`() {
        var toldTheCloud: Boolean? = null
        rig.store.cloud = { name, _ -> if (name == "startSensorHistory") toldTheCloud = app.peekNextStartedService() != null; error("sem internet") }
        scanBox("1A2B3C4D", DataSourceType.SIBIONICS_NACIONAL)
        search().sees("LT25081A2B")
        rig.waitFor<SetupState.Ready>("configurar")
        assertEquals(Saved(DataSourceType.SIBIONICS_NACIONAL.id, mac, "1A2B3C4D", "LT25081A2B", Triple("", "", -1), 0L, 1.0), saved())
        val (old, new) = periods()
        assertEquals("o anterior termina quando o novo começa", new.startedAt, old.endedAt)
        assertEquals("1A2B3C4D" to null, new.customerId to new.endedAt)
        assertEquals("a internet só depois de a leitura voltar", true, toldTheCloud)
        assertEquals(GluSyncService::class.java.name, app.nextStartedService?.component?.className)
    }

    @Test fun `sair da tela no meio da busca nao troca o sensor`() {
        val before = saved()
        scanBox("1A2B3C4D")
        val callback = search()
        assertTrue(rig.setup.state.value.isRunning)
        rig.setup.cancel()
        callback.sees("LT25081A2B")
        Thread.sleep(2_000) // a espera curta depois do primeiro achado
        assertEquals(before, saved()); assertEquals(1, periods().size)
        assertNull("a leitura nem parou", app.nextStoppedService)
        assertEquals(SetupState.Idle, rig.setup.state.value)
    }

    @Test fun `sair da tela enquanto grava nao deixa metade de cada sensor`() {
        scanBox("1A2B3C4D")
        search().sees("LT25081A2B")
        waitUntil("parar a leitura") { app.nextStoppedService != null }
        rig.setup.cancel()
        waitUntil("religar a leitura") { app.peekNextStartedService() != null }
        assertEquals(Saved(DataSourceType.SIBIONICS_CHINES.id, mac, "1A2B3C4D", "LT25081A2B", Triple("", "", -1), 0L, 1.0), saved())
        assertEquals(2, periods().size)
        assertEquals("a tela não volta sozinha", SetupState.Idle, rig.setup.state.value)
    }

    @Test fun `caixa do sensor que ja esta conectado usa o endereco salvo`() {
        val before = saved()
        rig.status.onConnectionChanged(true) // conectado ele não anuncia: a busca não acharia nada
        scanBox("VELHO123")
        rig.waitFor<SetupState.Ready>("reconhecer o conectado")
        assertTrue(rig.radio.scans().isEmpty())
        assertEquals("o estado dele continua", before, saved()); assertEquals(1, periods().size)
    }
}
