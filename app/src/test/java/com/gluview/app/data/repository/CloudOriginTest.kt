package com.gluview.app.data.repository

import android.app.Application
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.gluview.app.data.datastore.AppPreferences
import com.gluview.app.data.local.AppDatabase
import com.gluview.app.data.remote.GluSyncApi
import com.gluview.app.data.remote.dto.GlucoseEntryDto
import com.gluview.app.data.remote.dto.PagedResultDto
import com.gluview.app.data.remote.dto.WearDataDto
import com.gluview.app.therapy.CalibrationManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.io.IOException
import java.lang.reflect.Proxy

/** A glicemia atual da nuvem não diz de que sensor veio: sem saber, ela não pode passar por confiável para dose. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class CloudOriginTest {
    @get:Rule val tmp = TemporaryFolder()

    private val context: Application = ApplicationProvider.getApplicationContext()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val now = System.currentTimeMillis()
    private val min = 60_000L
    private lateinit var db: AppDatabase
    private lateinit var repo: GlucoseRepository
    /** O histórico que o servidor devolve; null = a consulta falha. */
    private var range: List<GlucoseEntryDto>? = emptyList()

    @Before fun setUp() {
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).allowMainThreadQueries().build()
        val prefs = AppPreferences(PreferenceDataStoreFactory.create(scope = scope) { File(tmp.root, "teste.preferences_pb") }, context)
        val api = Proxy.newProxyInstance(javaClass.classLoader, arrayOf(GluSyncApi::class.java)) { _, m, _ ->
            when (m.name) {
                "getWearData" -> WearDataDto(120.0, "→", "", "ok", 0, stale = false)
                "getRange" -> range?.let { PagedResultDto(1, 2000, it.size, 1, it) } ?: throw IOException("sem resposta")
                else -> error("chamada inesperada: ${m.name}")
            }
        } as GluSyncApi
        repo = GlucoseRepository(api, db.glucoseDao(), prefs, db.eventLogDao(),
            CalibrationManager(prefs, db.glucoseDao(), db.sensorHistoryDao()))
    }

    @After fun tearDown() { db.close(); scope.cancel() }

    private fun entry(agoMin: Int, device: String?) = GlucoseEntryDto(now - agoMin * min, 120.0, "Flat", device)
    private fun unproven(history: List<GlucoseEntryDto>?): Boolean { range = history; return runBlocking { repo.fetchAndStore() }!!.unproven }

    @Test fun `vale o que o historico diz do sensor`() {
        assertEquals("outro sensor", false, unproven(listOf(entry(2, "GluView-Sibionics"))))
        assertEquals("GS1 Eco", true, unproven(listOf(entry(1, "GluView-Eco"))))
    }

    @Test fun `consulta que falha deixa a origem desconhecida, mesmo com leitura antiga de outro sensor`() {
        assertEquals(false, unproven(listOf(entry(6, "GluView-Sibionics"))))
        assertEquals("outro celular pode ter trocado para o Eco", true, unproven(null))
        assertEquals("a próxima consulta resolve", false, unproven(listOf(entry(1, "GluView-Sibionics"))))
    }

    @Test fun `sem historico nenhum a origem tambem e desconhecida`() = assertEquals(true, unproven(emptyList()))
}
