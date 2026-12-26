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
import com.gluview.app.domain.model.GlucoseReading
import com.gluview.app.domain.model.GlucoseZone
import com.gluview.app.therapy.CalibrationManager
import com.gluview.app.util.accountIdOf
import com.gluview.app.util.recentInstantOf
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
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
import org.robolectric.annotation.Config
import java.io.File
import java.io.IOException
import java.lang.reflect.Proxy
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Base64

/** Modo nuvem: cada leitura com a hora da medição, e nunca uma mais velha no lugar da mais nova. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class CloudReadingTimeTest {
    @get:Rule val tmp = TemporaryFolder()

    private val context: Application = ApplicationProvider.getApplicationContext()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val now = System.currentTimeMillis()
    private val min = 60_000L
    private lateinit var db: AppDatabase
    private lateinit var repo: GlucoseRepository
    /** O histórico que o servidor devolve; null = a consulta falha. */
    private var range: List<GlucoseEntryDto>? = null
    private var wear = WearDataDto(120.0, "→", "", "ok", 0, stale = false)

    @Before fun setUp() {
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).allowMainThreadQueries().build()
        val prefs = AppPreferences(PreferenceDataStoreFactory.create(scope = scope) { File(tmp.root, "teste.preferences_pb") }, context)
        val api = Proxy.newProxyInstance(javaClass.classLoader, arrayOf(GluSyncApi::class.java)) { _, m, _ ->
            when (m.name) {
                "getWearData" -> wear
                "getRange" -> range?.let { PagedResultDto(1, 2000, it.size, 1, it) } ?: throw IOException("sem resposta")
                else -> error("chamada inesperada: ${m.name}")
            }
        } as GluSyncApi
        repo = GlucoseRepository(api, db.glucoseDao(), prefs, db.eventLogDao(),
            CalibrationManager(prefs, db.glucoseDao(), db.sensorHistoryDao()))
    }

    @After fun tearDown() { db.close(); scope.cancel() }

    private fun entry(agoMin: Int, sgv: Double = 120.0) = GlucoseEntryDto(now - agoMin * min, sgv, "Flat", "GluView-Sibionics")
    private fun fetch(): GlucoseReading = runBlocking { repo.fetchAndStore() }!!
    private fun live(sgv: Double, agoMin: Int) = GlucoseReading(sgv, "Flat", "→", "", GlucoseZone.NORMAL, 0, false, agoMin, now - agoMin * min)

    @Test fun `o historico tem uma medicao mais nova que a do valor atual - vale ela, com a hora dela`() {
        range = listOf(entry(6, 120.0), entry(1, 62.0))
        val r = fetch()
        assertEquals(62.0, r.sgvMgDl, 0.0)
        assertEquals(now - 1 * min, r.epochMs)
        assertEquals(62.0, repo.currentReading.value!!.sgvMgDl, 0.0)
    }

    @Test fun `a consulta atrasada nao desfaz a que chegou ao vivo`() {
        range = listOf(entry(6, 120.0))
        repo.offerCloudReading(live(58.0, 1))
        assertEquals("a consulta devolve a que vale", 58.0, fetch().sgvMgDl, 0.0)
        assertEquals(58.0, repo.currentReading.value!!.sgvMgDl, 0.0)
    }

    @Test fun `busca do periodo que falha mantem a hora ja conhecida`() {
        range = listOf(entry(7))
        assertEquals(now - 7 * min, fetch().epochMs)
        range = null
        repeat(3) { assertEquals("mesmo valor, mesma hora", now - 7 * min, fetch().epochMs) }
    }

    @Test fun `sem historico, vale a hora que o proprio valor atual informa`() {
        val at = now - 9 * min
        wear = wear.copy(time = DateTimeFormatter.ofPattern("HH:mm").withZone(ZoneId.systemDefault()).format(Instant.ofEpochMilli(at)))
        assertEquals(at / min, fetch().epochMs / min)
    }

    @Test fun `leitura velha leva a idade que o servidor informa`() {
        wear = WearDataDto(120.0, "→", "", "ok", 0, stale = true, minutosAtras = 180)
        assertTrue(kotlin.math.abs(fetch().epochMs - (now - 180 * min)) < min)
    }

    @Test fun `hora sem data - so a dos ultimos minutos, inclusive na virada do dia`() {
        val sp = ZoneId.of("America/Sao_Paulo")
        fun at(s: String) = Instant.parse(s).toEpochMilli()
        val noon = at("2026-12-26T15:05:30Z")   // 12:05:30 em São Paulo
        assertEquals(at("2026-12-26T15:00:00Z"), recentInstantOf("12:00", noon, 16 * min, sp))
        assertNull("de outro fuso", recentInstantOf("15:00", noon, 16 * min, sp))
        assertNull("ainda não chegou", recentInstantOf("12:06", noon, 16 * min, sp))
        assertEquals(at("2026-12-26T02:58:00Z"), recentInstantOf("23:58", at("2026-12-26T03:02:00Z"), 16 * min, sp))
        assertNull(recentInstantOf("", noon, 16 * min, sp))
    }

    @Test fun `identificador da conta sai do token`() {
        fun token(json: String) = "x." + Base64.getUrlEncoder().withoutPadding().encodeToString(json.toByteArray()) + ".y"
        assertEquals("7b2f", accountIdOf(token("{\"sub\":\"7b2f\",\"exp\":1}")))
        assertNull(accountIdOf(token("{\"exp\":1}"))); assertNull(accountIdOf("")); assertNull(accountIdOf("sem-pontos"))
    }
}
