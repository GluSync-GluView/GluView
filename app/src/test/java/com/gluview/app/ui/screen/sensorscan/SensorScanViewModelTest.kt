package com.gluview.app.ui.screen.sensorscan

import android.app.Application
import android.os.Looper
import com.gluview.app.R
import com.gluview.app.data.remote.dto.SensorHistoryDto
import com.gluview.app.data.sensor.SetupRig
import com.gluview.app.data.sibionics.SibionicsFineTuner
import com.gluview.app.data.source.DataSourceType
import com.gluview.app.testing.silentAlerts
import com.gluview.app.util.UiText
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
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
import retrofit2.Response
import java.time.Duration

/** Tela de configuração manual do Sibionics: o que a pessoa escolheu é gravado junto, e a caixa de outro sensor não passa. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class SensorScanViewModelTest {
    @get:Rule val tmp = TemporaryFolder()
    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private lateinit var rig: SetupRig
    private lateinit var vm: SensorScanViewModel
    private val prefs get() = rig.store.prefs
    private val old = "AA:BB:CC:DD:EE:01"
    private val new = "AA:BB:CC:DD:EE:02"

    @Before fun setUp() { rig = SetupRig(tmp.root) }
    @After fun tearDown() { scope.cancel(); rig.close() }

    /** Abre a tela com este sensor já configurado (código vazio = nenhum). */
    private fun open(code: String, source: DataSourceType) {
        runBlocking {
            if (code.isNotBlank()) prefs.saveSibionicsSetup(old, "", code, null, source.id, newSensor = true) else prefs.saveDataSource(source.id)
        }
        vm = SensorScanViewModel(rig.ble, prefs, rig.status, rig.history,
            SibionicsFineTuner(prefs, rig.store.repo, rig.history, rig.store.logger), rig.store.silentAlerts(rig.status, scope), rig.store.context)
        pump("a tela abrir") { it.customerId == code && it.dataSource == source.id }
    }
    private fun pump(what: String, condition: (SensorScanUiState) -> Boolean) {
        val end = System.currentTimeMillis() + 10_000
        while (!condition(vm.uiState.value)) {
            check(System.currentTimeMillis() < end) { "não aconteceu: $what (${vm.uiState.value.scanError?.let { (it as? UiText.Res)?.id }})" }
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(50)); Thread.sleep(5)
        }
    }
    private fun configured() = runBlocking { Triple(prefs.dataSource.first(), prefs.sibionicsMac.first(), prefs.sibionicsCustomerId.first()) }
    private fun refused(why: Int) {
        val before = configured()
        pump("recusar") { it.scanError != null }
        assertEquals(UiText.Res(why), vm.uiState.value.scanError)
        assertEquals(before, configured()); assertNull("a leitura nem parou", shadowOf(rig.store.context).nextStoppedService)
    }

    @Test fun `tocar no sensor grava o modelo escolhido, o endereco e o codigo, e a leitura volta`() {
        open("", DataSourceType.GLUSYNC)
        vm.onTypeChosen(DataSourceType.SIBIONICS_NACIONAL.id)
        vm.onCustomerIdChange("NOVO1234"); vm.saveSensor(FoundDevice("LT2401ABCD", new, -50))
        pump("salvar") { it.saved }
        assertTrue(vm.uiState.value.restarted)
        assertEquals(Triple(DataSourceType.SIBIONICS_NACIONAL.id, new, "NOVO1234"), configured())
        assertEquals(new, runBlocking { rig.store.db.sensorHistoryDao().observeActive().first() }?.mac)
    }

    @Test fun `sem saber o modelo pede para escolher, em vez de salvar e nunca ler`() {
        open("", DataSourceType.GLUSYNC)
        vm.onCustomerIdChange("NOVO1234"); vm.saveSensor(FoundDevice("LT2401ABCD", new, -50))
        refused(R.string.sensorscan_model_unknown)
    }

    @Test fun `sensor novo com o codigo do anterior nos campos nao e salvo`() {
        open("VELHO123", DataSourceType.SIBIONICS_NACIONAL)
        vm.saveSensor(FoundDevice("LT25081A2B", new, -50))
        refused(R.string.sensorscan_wrong_box)
    }

    @Test fun `no chines o nome do sensor tem de bater com a caixa`() {
        open("VELHO123", DataSourceType.SIBIONICS_CHINES)
        vm.onCustomerIdChange("9Z9Z3C4D"); vm.saveSensor(FoundDevice("LT25081A2B", new, -50))
        refused(R.string.sensorscan_wrong_box)
        vm.onCustomerIdChange("1A2B3C4D"); vm.saveSensor(FoundDevice("LT25081A2B", new, -50))
        pump("salvar") { it.saved }
        assertEquals(Triple(DataSourceType.SIBIONICS_CHINES.id, new, "1A2B3C4D"), configured())
    }

    @Test fun `dados do app apagados - o mesmo sensor volta com o ajuste fino que estava na conta`() {
        rig.store.cloud = { name, _ ->
            if (name == "getActiveSensorHistory") Response.success(SensorHistoryDto(1, new, "", "1A2B3C4D", DataSourceType.SIBIONICS_CHINES.id,
                "2026-12-20T10:00:00Z", null, 1.2, null)) else error("chamada à nuvem: $name")
        }
        open("", DataSourceType.SIBIONICS_CHINES)
        vm.onCustomerIdChange("1A2B3C4D"); vm.saveSensor(FoundDevice("LT25081A2B", new, -50))
        pump("salvar") { it.saved }
        assertEquals(1.2, runBlocking { prefs.sibionicsCalFactor.first() }, 0.0)
        assertEquals("um período só, o da conta", listOf(true), runBlocking { rig.store.db.sensorHistoryDao().getAll("") }.map { it.syncedToCloud })
    }
}
