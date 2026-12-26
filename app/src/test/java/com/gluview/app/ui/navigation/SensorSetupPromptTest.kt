package com.gluview.app.ui.navigation

import android.app.Application
import android.os.Looper
import com.gluview.app.data.datastore.AppPreferences
import com.gluview.app.data.source.DataSourceType
import com.gluview.app.testing.ReadingStore
import com.gluview.app.testing.ReadingStore.Companion.waitUntil
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** Entrar no app só abre a configuração de sensor para quem não tem nenhum. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class SensorSetupPromptTest {
    @get:Rule val tmp = TemporaryFolder()

    @Test fun `sensor de qualquer marca ja configurado nao pede configuracao de novo`() {
        val brands: List<Pair<String, suspend AppPreferences.() -> Unit>> = listOf(
            "Sibionics" to { saveSibionicsMac("AA:BB") },
            "Accu-Chek" to { saveAccuChekSerial("S1") },
            "Smart 2.0" to { saveMedLevensohnSensor("S1", "AA:BB") },
            "G6" to { setDexcomG6Transmitter("8ABC12") },
            "G7" to { saveDexcomG7Code("1234") },
            "transmissor do Libre" to { saveLibreBridge("AA:BB", "bubble") })
        for ((brand, save) in brands) {
            val store = ReadingStore(tmp.newFolder())
            val scope = CoroutineScope(Dispatchers.IO)
            runBlocking { store.prefs.saveDataSource(DataSourceType.ACCU_CHEK_SMARTGUIDE.id) }
            val vm = AppNavigationViewModel(store.prefs)
            var asks = false
            scope.launch { vm.needsSensorSetup.collect { asks = it } }
            fun wait(expected: Boolean) = waitUntil("$brand: pedir configuração = $expected") {
                shadowOf(Looper.getMainLooper()).idle(); asks == expected
            }
            wait(true); runBlocking { store.prefs.save() }; wait(false)
            scope.cancel(); store.close()
        }
    }
}
