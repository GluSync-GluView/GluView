package com.gluview.app.data.repository

import android.app.Application
import com.gluview.app.data.local.entity.SensorHistoryEntity
import com.gluview.app.data.remote.dto.SensorHistoryDto
import com.gluview.app.data.remote.dto.SensorHistoryStartRequestDto
import com.gluview.app.testing.ReadingStore
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import retrofit2.Response
import java.time.Instant

/** Os sensores de uma conta não aparecem nem sobem na seguinte, e sobem com a data de verdade. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class SensorHistoryOwnerTest {
    @get:Rule val tmp = TemporaryFolder()
    private lateinit var store: ReadingStore
    private lateinit var repo: SensorHistoryRepository
    private val started = mutableListOf<SensorHistoryStartRequestDto>()
    private val calls = mutableListOf<String>()
    private var online = true

    @Before fun setUp() {
        store = ReadingStore(tmp.root)
        store.cloud = { name, body ->
            calls += name
            when {
                !online -> error("sem internet")
                name == "startSensorHistory" -> Response.success<Any>(null).also { started += body as SensorHistoryStartRequestDto }
                name == "getSensorHistory" -> started.mapIndexed { i, s ->
                    SensorHistoryDto(i.toLong(), s.mac, s.serial, s.customerId, s.source, s.startedAt!!, s.endedAt, null, null) }
                else -> Response.success<Any>(null)
            }
        }
        repo = SensorHistoryRepository(store.db.sensorHistoryDao(), store.api, store.prefs)
    }

    @After fun tearDown() = store.close()

    @Test fun `troca de conta nao mostra nem envia os sensores da anterior`() = runBlocking<Unit> {
        store.prefs.saveUserEmail("a@example.invalid")
        online = false
        repo.startNew("AA", "SN-A", null, "SIBIONICS_CHINES")
        store.prefs.saveUserEmail("b@example.invalid"); online = true
        repo.flushPending(); repo.reconcileWithServer()
        assertTrue(started.isEmpty()); assertTrue(repo.observeAll().first().isEmpty())
        // O sensor continua em uso neste celular, mas a nuvem de B não tem nada a ver com ele.
        assertNotNull(repo.observeActive().first())
        repo.updateCalibration(1.1); repo.endActive()
        assertTrue(calls.none { it == "endSensorHistory" || it == "updateSensorCalibration" })
        assertNull(repo.observeActive().first())
        // De volta à conta A, ele aparece e sobe.
        store.prefs.saveUserEmail("a@example.invalid")
        repo.flushPending()
        assertEquals("AA", started.single().mac); assertNotNull(started.single().endedAt)
        assertEquals(1, repo.observeAll().first().size)
    }

    @Test fun `sensores sem dono ficam com a conta que entrou`() = runBlocking<Unit> {
        store.db.sensorHistoryDao().insert(SensorHistoryEntity(mac = "AA", serial = null, customerId = null, source = "X", startedAt = 1000, endedAt = 2000))
        assertEquals("sem conta", 1, repo.observeAll().first().size)
        store.prefs.saveUserEmail("a@example.invalid")
        assertEquals("a@example.invalid", repo.observeAll().first().single().ownerEmail)
        store.prefs.saveUserEmail("b@example.invalid")
        assertTrue(repo.observeAll().first().isEmpty())
    }

    @Test fun `o que ficou sem internet sobe com inicio e fim, sem repetir na conferencia`() = runBlocking<Unit> {
        store.prefs.saveUserEmail("a@example.invalid")
        online = false
        repo.startNew("AA", null, null, "X"); Thread.sleep(5); repo.startNew("BB", null, null, "X")
        online = true
        repo.flushPending()
        val rows = store.db.sensorHistoryDao().getAll("a@example.invalid")
        assertEquals(rows.map { Instant.ofEpochMilli(it.startedAt).toString() to it.endedAt?.let { e -> Instant.ofEpochMilli(e).toString() } },
            started.map { it.startedAt to it.endedAt })
        // Só o de agora vai sem fim: é ele que o servidor marca como "em uso".
        assertEquals(listOf(false, true), started.map { it.endedAt == null })
        repo.startNew("CC", null, null, "X"); repo.reconcileWithServer()
        assertEquals(listOf("AA", "BB", "CC"), started.map { it.mac })
    }
}
