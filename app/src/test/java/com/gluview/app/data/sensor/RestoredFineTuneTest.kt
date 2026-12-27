package com.gluview.app.data.sensor

import android.app.Application
import android.bluetooth.BluetoothManager
import android.bluetooth.le.ScanResult
import com.gluview.app.data.remote.dto.SensorHistoryDto
import com.gluview.app.data.source.DataSourceType
import com.gluview.app.testing.ReadingStore.Companion.waitUntil
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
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
import retrofit2.Response
import java.util.concurrent.CopyOnWriteArrayList

/** App reinstalado com o sensor no braço: o assistente recupera do servidor o ajuste fino que valia. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class RestoredFineTuneTest {
    @get:Rule val tmp = TemporaryFolder()
    private lateinit var rig: SetupRig
    private val calls = CopyOnWriteArrayList<String>()
    private val mac = "C4:7C:8D:00:00:01"

    @Before fun setUp() { rig = SetupRig(tmp.root) }
    @After fun tearDown() = rig.close()

    /** O servidor tem o sensor [code] aberto com o ajuste [factor]; a pessoa lê a caixa do 1A2B3C4D. */
    private fun setUpSensor(code: String, factor: Double?): SetupState.Ready {
        rig.store.cloud = { name, _ ->
            calls += name
            when (name) {
                "getActiveSensorHistory" -> Response.success(SensorHistoryDto(7, mac, "", code, DataSourceType.SIBIONICS_NACIONAL.id,
                    "2026-12-20T10:00:00Z", null, factor, null))
                else -> Response.success(Unit)
            }
        }
        rig.setup.chooseSensor(DataSourceType.SIBIONICS_NACIONAL)
        rig.setup.readyToScan(); rig.setup.onPackageScanned("1A2B3C4D")
        waitUntil("procurar o sensor: ${rig.setup.state.value}") { rig.radio.scans().isNotEmpty() }
        val device = rig.store.context.getSystemService(BluetoothManager::class.java).adapter.getRemoteDevice(mac)
        shadowOf(device).setName("LT25081A2B")
        rig.radio.scans().forEach { it.onScanResult(0, ScanResult(device, null, -60, 0L)) }
        return rig.waitFor("configurar o sensor")
    }
    private fun factor() = runBlocking { rig.store.prefs.sibionicsCalFactor.first() }

    @Test fun `o mesmo sensor volta com o ajuste fino que tinha, sem abrir outro periodo`() {
        setUpSensor("1A2B3C4D", 1.12)
        assertEquals(1.12, factor(), 0.0)
        assertEquals(listOf("getActiveSensorHistory"), calls.filter { "ensor" in it }.distinct())
        assertEquals("o período do servidor passa a valer aqui", 1.12, runBlocking { rig.store.db.sensorHistoryDao().getActive() }!!.calibrationFactor!!, 0.0)
    }

    @Test fun `ajuste fora dos limites guardado por uma versao antiga nao volta`() {
        setUpSensor("1A2B3C4D", 2.0)
        assertEquals(1.0, factor(), 0.0)
    }

    @Test fun `outro sensor comeca no valor de fabrica`() {
        setUpSensor("9Z8Y7X6W", 1.12)
        assertEquals(1.0, factor(), 0.0)
        assertEquals(true, "startSensorHistory" in calls)
    }
}
