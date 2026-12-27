package com.gluview.app.ui.screen.libre2

import android.app.Application
import android.content.Intent
import androidx.work.Configuration
import androidx.work.WorkManager
import com.gluview.app.alert.AlertManager
import com.gluview.app.alert.AlertWakeUp
import com.gluview.app.alert.AlertWearables
import com.gluview.app.alert.SignalLossReader
import com.gluview.app.alert.WakeUpSlot
import com.gluview.app.data.libre2.Libre2EuCalibrator
import com.gluview.app.data.libre2.Libre2EuScanOutcome
import com.gluview.app.data.libre2.Libre2EuScanner
import com.gluview.app.data.libre2.Libre2History
import com.gluview.app.data.libre2.Libre2NfcActivator
import com.gluview.app.data.libre2.Libre2NfcController
import com.gluview.app.data.libre2.Libre2Reading
import com.gluview.app.data.libre2.Libre2SessionRestorer
import com.gluview.app.data.remote.IftttWebhookClient
import com.gluview.app.data.sibionics.SibionicsStatusHolder
import com.gluview.app.data.source.DataSourceType
import com.gluview.app.notification.NotificationHelper
import com.gluview.app.service.GluSyncService
import com.gluview.app.testing.ReadingStore
import com.gluview.app.testing.ReadingStore.Companion.waitUntil
import com.gluview.wearables.core.WearableAlertKind
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableSharedFlow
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

/** Ativação do Libre 2: girar a tela ou sair dela não corta a leitura, e esquecer o sensor só para o que é dele. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class Libre2ActivationViewModelTest {
    @get:Rule val tmp = TemporaryFolder()
    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private lateinit var store: ReadingStore
    private lateinit var vm: Libre2ActivationViewModel
    private val nfc = Libre2NfcController()
    private val status = SibionicsStatusHolder()

    @Before fun setUp() {
        store = ReadingStore(tmp.root)
        // Parar a leitura desliga também o vigia do serviço, que usa o WorkManager.
        if (!WorkManager.isInitialized()) WorkManager.initialize(store.context, Configuration.Builder().build())
        val (app, log, prefs) = Triple(store.context, store.logger, store.prefs)
        val noAlarm = object : AlertWakeUp {
            override fun at(atMs: Long, slot: WakeUpSlot) = Unit
            override fun cancel(slot: WakeUpSlot) = Unit
        }
        val noWrist = object : AlertWearables {
            override val snoozeRequests = MutableSharedFlow<Int>()
            override fun alert(kind: WearableAlertKind, title: String, body: String, alsoAs: WearableAlertKind?) = Unit
            override fun silenceUntil(untilMs: Long) = Unit
            override fun clearSilence() = Unit
        }
        val alerts = AlertManager(NotificationHelper(app), prefs, store.repo, store.db.alertLogDao(), IftttWebhookClient(app, prefs),
            noWrist, log, SignalLossReader(app, prefs, status), noAlarm, app, scope) { System.currentTimeMillis() }
        vm = Libre2ActivationViewModel(nfc, Libre2NfcActivator(prefs, log, Libre2EuScanner(prefs, log, app), Libre2SessionRestorer(prefs, log)),
            prefs, store.repo, status, app, Libre2EuCalibrator(prefs, store.db.glucoseDao(), store.db.eventLogDao(), log),
            Libre2History(store.repo, status, log), alerts)
        runBlocking { prefs.saveLibre2Session("AA:BB:CC:DD:EE:04", "0M00A1B2C3D", "e007", "2b0a", "00", "{}", "", 1L, 1L) }
    }
    @After fun tearDown() { scope.cancel(); store.close() }

    private fun forgetWith(source: DataSourceType): Intent? {
        runBlocking { store.prefs.saveDataSource(source.id) }
        status.onReading(100, 5_000L)
        vm.forget()
        waitUntil("sensor esquecido") {
            shadowOf(android.os.Looper.getMainLooper()).idle()
            runBlocking { store.prefs.libre2Uid.first() }.isBlank() && vm.uiState.value.savedSerial.isBlank()
        }
        return shadowOf(store.context).nextStoppedService
    }

    @Test fun `lendo outro sensor, esquecer o Libre 2 nao para a leitura`() {
        assertNull(forgetWith(DataSourceType.ACCU_CHEK_SMARTGUIDE))
        assertEquals("o estado e do sensor em uso", 5_000L, status.status.value.sensorStartMs)
    }

    @Test fun `lendo o Libre 2, esquecer para a leitura e o proximo sensor nao herda a idade`() {
        assertEquals(GluSyncService::class.java.name, forgetWith(DataSourceType.LIBRE2_PLUS)?.component?.className)
        assertEquals(0L, status.status.value.sensorStartMs); assertEquals(-1, status.status.value.lastIndex)
    }

    @Test fun `com o sensor encostado, sair da tela nao desliga o leitor`() {
        nfc.setReaderMode(true); nfc.busy = true
        vm.stopNfc()
        assertTrue(nfc.readerMode.value)
        nfc.busy = false
        vm.stopNfc()
        assertFalse(nfc.readerMode.value)
    }

    private fun scanned(noStreaming: Boolean = false) = runBlocking {
        vm.onEuScan(Libre2EuScanOutcome(Libre2EuScanOutcome.Kind.GLUCOSE, "OUTRO", Libre2Reading(135, 0f, 0), noStreaming = noStreaming), emptyList())
        vm.uiState.value.euScan!!
    }
    private fun stored() = runBlocking { store.repo.getRecentReadings(0L) }.map { it.sgvMgDl }

    @Test fun `europeu de outra pessoa aparece na tela e nao vira a glicemia desta`() {
        runBlocking { store.prefs.saveDataSource(DataSourceType.LIBRE2_PLUS.id) }
        val ui = scanned(noStreaming = true)
        assertTrue(ui.notFollowed); assertTrue("135" in ui.glucoseText)
        assertEquals(emptyList<Double>(), stored()); assertNull(store.repo.currentReading.value)
    }

    @Test fun `europeu que nao transmite vale quando nao ha outro sensor`() {
        runBlocking { store.prefs.clearLibre2Sensor(); store.prefs.saveDataSource(DataSourceType.GLUSYNC.id) }
        assertFalse(scanned(noStreaming = true).notFollowed)
        assertEquals(listOf(135.0), stored())
    }

    @Test fun `sensor europeu novo so e ativado depois de confirmado`() {
        runBlocking { vm.onEuScan(Libre2EuScanOutcome(Libre2EuScanOutcome.Kind.NEW_SENSOR, "NOVO", uidHex = "E0AA"), emptyList()) }
        assertEquals(Libre2EuScanOutcome.Kind.NEW_SENSOR, vm.uiState.value.euScan?.kind)
        assertEquals("o acompanhado continua o mesmo", "e007", runBlocking { store.prefs.libre2Uid.first() })
    }

    @Test fun `a geracao do sensor e gravada junto com a sessao`() = runBlocking {
        store.prefs.saveLibre2Session("AA:BB:CC:DD:EE:05", "EU", "e008", "9d08", "", "", "", 1L, gen = 1, blueStartSec = 5L, euFramTimeSec = 7L)
        assertEquals(1 to 7L, store.prefs.libre2Gen.first() to store.prefs.libre2EuFramTimeSec.first())
        store.prefs.saveLibre2Session("AA:BB:CC:DD:EE:04", "BR", "e007", "2b0a", "00", "{}", "", 1L, 1L)
        assertEquals(2, store.prefs.libre2Gen.first())
    }
}
