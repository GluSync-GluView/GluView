package com.gluview.app.data.sensor

import androidx.room.Room
import androidx.work.Configuration
import androidx.work.WorkManager
import com.gluview.app.data.accuchek.AccuChekBleManager
import com.gluview.app.data.dexcom.DexcomG6BleManager
import com.gluview.app.data.dexcom.DexcomG7BleManager
import com.gluview.app.data.local.eco.EcoRecordDatabase
import com.gluview.app.data.local.eco.RoomEcoRecordStore
import com.gluview.app.data.medlevensohn.MedLevensohnBleManager
import com.gluview.app.data.repository.SensorHistoryRepository
import com.gluview.app.data.sibionics.EcoBleManager
import com.gluview.app.data.sibionics.SibionicsBleManager
import com.gluview.app.data.sibionics.SibionicsEcoSource
import com.gluview.app.data.sibionics.SibionicsStatusHolder
import com.gluview.app.testing.ReadingStore
import com.gluview.app.testing.ReadingStore.Companion.waitUntil
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.job
import java.io.File

/** O assistente de sensor de verdade, com o Bluetooth e a nuvem de mentira. */
internal class SetupRig(folder: File) {
    val store = ReadingStore(folder)
    val radio = FakeRadio(store.context)
    private val ecoDb = Room.inMemoryDatabaseBuilder(store.context, EcoRecordDatabase::class.java).allowMainThreadQueries().build()
    val setup: SensorSetupCoordinator
    val status = SibionicsStatusHolder()
    val ble: SibionicsBleManager
    val history: SensorHistoryRepository

    /** O assistente religa o serviço, e o vigia dele usa o WorkManager. */
    private val ownWorkManager = !WorkManager.isInitialized()

    init {
        if (ownWorkManager) WorkManager.initialize(store.context, Configuration.Builder().build())
        val (app, log) = store.context to store.logger
        history = SensorHistoryRepository(store.db.sensorHistoryDao(), store.api, store.prefs)
        ble = SibionicsBleManager(app, log)
        val eco = EcoBleManager(app, log)
        setup = SensorSetupCoordinator(store.prefs, SensorDiscovery(ble, log), history,
            AccuChekBleManager(app, log), MedLevensohnBleManager(app, log), DexcomG6BleManager(app, log), DexcomG7BleManager(app, log), eco,
            SibionicsEcoSource(app, eco, RoomEcoRecordStore(ecoDb.dao()), store.prefs, status, store.repo, history, log), status, log, app)
        setup.startSensorChange()
    }

    fun close() {
        setup.cancel()
        // O reinício do serviço vai até o fim mesmo cancelado: sem esperar, ele acabava no meio do teste seguinte.
        val scope = SensorSetupCoordinator::class.java.getDeclaredField("scope").run { isAccessible = true; get(setup) as CoroutineScope }
        scope.coroutineContext.job.cancelChildren()
        waitUntil("assistente terminar", timeoutMs = 10_000) { scope.coroutineContext.job.children.none() }
        ecoDb.close(); store.close()
        // É um por processo, e o banco dele fecha no fim do teste: o próximo que precisar abre o seu.
        if (ownWorkManager) for (name in listOf("sDelegatedInstance", "sDefaultInstance"))
            Class.forName("androidx.work.impl.WorkManagerImpl").getDeclaredField(name).run { isAccessible = true; set(null, null) }
    }

    inline fun <reified T : SetupState> waitFor(what: String): T {
        waitUntil("$what: ${setup.state.value}", timeoutMs = 10_000) { setup.state.value is T }
        return setup.state.value as T
    }
}
