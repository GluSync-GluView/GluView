package com.gluview.app.data.sensor

import android.Manifest
import android.app.Application
import android.location.LocationManager
import com.gluview.app.data.source.DataSourceType
import com.gluview.app.testing.ReadingStore.Companion.waitUntil
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** O assistente diz o que falta para usar o Bluetooth, em vez de culpar o sensor. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class SensorSetupBluetoothTest {
    @get:Rule val tmp = TemporaryFolder()
    private lateinit var rig: SetupRig
    private val store get() = rig.store
    private val radio get() = rig.radio
    private val setup get() = rig.setup

    @Before fun setUp() { rig = SetupRig(tmp.root) }
    @After fun tearDown() = rig.close()

    private fun failure(): SetupState.Failed = rig.waitFor("o assistente falhar")

    private fun typeG7Code() { setup.chooseSensor(DataSourceType.DEXCOM_G7); setup.onSerialEntered("1234") }

    @Test fun `G7 com o Bluetooth desligado manda ligar, nao parear`() {
        radio.turn(on = false)
        typeG7Code()
        assertEquals(FailureReason.BLUETOOTH_UNAVAILABLE, failure().reason)
    }

    @Test fun `G7 sem permissao - depois de permitir, tentar de novo segue sem redigitar o codigo`() {
        radio.deny()
        typeG7Code()
        assertEquals(FailureReason.BLUETOOTH_PERMISSION, failure().reason)
        assertEquals("1234", failure().code?.connectionCode)
        radio.allow()
        assertFalse("não abre a câmera", setup.retry())
        waitUntil("procurar o G7 pareado: ${setup.state.value}") { (setup.state.value as? SetupState.Failed)?.reason == FailureReason.G7_NOT_PAIRED }
    }

    @Test @Config(sdk = [30])
    fun `Android 11 com a localizacao desligada - o assistente manda ligar a localizacao`() {
        shadowOf(store.context).grantPermissions(Manifest.permission.ACCESS_FINE_LOCATION)
        shadowOf(store.context.getSystemService(LocationManager::class.java)).setLocationEnabled(false)
        setup.chooseSensor(DataSourceType.DEXCOM_G6); setup.onSerialEntered("8ABC12")
        assertEquals("LOCATION_OFF", failure().reason.name)
        // O G7 já pareado não depende de busca, então a localização não importa.
        setup.cancel(); typeG7Code()
        assertEquals(FailureReason.G7_NOT_PAIRED, failure().reason)
    }

    @Test fun `do Android 12 em diante a localizacao desligada nao atrapalha`() {
        shadowOf(store.context.getSystemService(LocationManager::class.java)).setLocationEnabled(false)
        setup.chooseSensor(DataSourceType.DEXCOM_G6); setup.onSerialEntered("8ABC12")
        waitUntil("procurar o G6: ${setup.state.value}") { setup.state.value is SetupState.Pairing }
    }

    @Test fun `Smart 2_0 sem o numero de serie - a pessoa escolhe qual dos que estao por perto e o dela`() {
        setup.chooseSensor(DataSourceType.MEDLEVENSOHN_SMART2); setup.searchNearby()
        waitUntil("procurar: ${setup.state.value}") { radio.scans().size == 1 }
        radio.found("AA:BB:CC:DD:EE:21", "Smart-AAAA111111"); radio.found("AA:BB:CC:DD:EE:22", "Smart-BBBB222222")
        val choice = rig.waitFor<SetupState.ChooseNearby>("mostrar os achados")
        assertEquals(setOf("AAAA111111", "BBBB222222"), choice.found.map { it.serial }.toSet())
        assertEquals("nada gravado antes da escolha", "", runBlocking { store.prefs.medLevensohnMac.first() })
        setup.onNearbyChosen(choice.found.first { it.serial == "BBBB222222" })
        waitUntil("gravar o escolhido: ${setup.state.value}") { runBlocking { store.prefs.medLevensohnMac.first() } == "AA:BB:CC:DD:EE:22" }
    }

    @Test fun `codigo do G7 recusado volta para digitar, e nao repete o mesmo`() {
        @Suppress("UNCHECKED_CAST")
        val state = SensorSetupCoordinator::class.java.getDeclaredField("_state").apply { isAccessible = true }
            .get(rig.setup) as kotlinx.coroutines.flow.MutableStateFlow<SetupState>
        state.value = SetupState.Failed(FailureReason.WRONG_G7_CODE, DataSourceType.DEXCOM_G7, SensorCode(connectionCode = "1234", serial = ""))
        assertEquals("não abre a câmera", false, rig.setup.retry())
        assertEquals(SetupState.EnteringSerial(DataSourceType.DEXCOM_G7), rig.setup.state.value)
    }
}
