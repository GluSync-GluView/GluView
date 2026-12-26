package com.gluview.app.testing

import android.app.Application
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.gluview.app.data.datastore.AppPreferences
import com.gluview.app.data.local.AppDatabase
import com.gluview.app.data.remote.GluSyncApi
import com.gluview.app.data.repository.GlucoseRepository
import com.gluview.app.therapy.CalibrationManager
import com.gluview.app.util.AppLogger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import java.io.File
import java.lang.reflect.Proxy

/** Banco, preferências e repositório de verdade para os testes das fontes de leitura; a nuvem recusa tudo. */
class ReadingStore(folder: File) {
    val context: Application = ApplicationProvider.getApplicationContext()
    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    val db: AppDatabase = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).allowMainThreadQueries().build()
        // Aberto já: se o primeiro uso (uma linha de log) coincidir com o fechamento, o Room trava os dois para sempre.
        .also { it.openHelper.writableDatabase }
    val prefs = AppPreferences(PreferenceDataStoreFactory.create(scope = scope) { File(folder, "teste.preferences_pb") }, context)
    val logger = AppLogger(context, db.appLogDao())
    /** Resposta da nuvem para uma chamada (nome do método, corpo); sem isto, ela recusa tudo. */
    @Volatile var cloud: (String, Any?) -> Any? = { name, _ -> error("chamada à nuvem: $name") }
    val api = Proxy.newProxyInstance(javaClass.classLoader, arrayOf(GluSyncApi::class.java)) { _, m, args ->
        cloud(m.name, args?.firstOrNull())
    } as GluSyncApi
    val repo = GlucoseRepository(api, db.glucoseDao(), prefs, db.eventLogDao(),
        CalibrationManager(prefs, db.glucoseDao(), db.sensorHistoryDao()))

    fun close() { scope.cancel(); db.close() }

    companion object {
        /** As fontes gravam em segundo plano: espera a condição valer. */
        fun waitUntil(what: String, timeoutMs: Long = 5_000, condition: () -> Boolean) {
            val end = System.currentTimeMillis() + timeoutMs
            while (!condition()) {
                check(System.currentTimeMillis() < end) { "não aconteceu: $what" }
                Thread.sleep(10)
            }
        }
    }
}
