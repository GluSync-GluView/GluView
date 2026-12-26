package com.gluview.app.data.repository

import android.app.Application
import com.gluview.app.data.local.entity.GlucoseEntity
import com.gluview.app.data.local.entity.SensorHistoryEntity
import com.gluview.app.data.remote.dto.GlucoseEntryDto
import com.gluview.app.data.remote.dto.PagedResultDto
import com.gluview.app.data.remote.dto.SensorHistoryDto
import com.gluview.app.testing.FakeAndroidKeyStore
import com.gluview.app.testing.ReadingStore
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import kotlinx.coroutines.runBlocking
import okhttp3.Headers
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import retrofit2.Response
import java.time.Instant
import java.util.Date

/** Guardar 30 dias no celular: só sai daqui a leitura que o GluSync confirma que tem. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class HistoryRetentionTest {
    @get:Rule val tmp = TemporaryFolder()
    private lateinit var store: ReadingStore
    private val now = System.currentTimeMillis()
    private val day = 24L * 3_600_000
    private val inCloud = sortedMapOf<Long, Double>()
    private var serverNow = now
    private var answer: () -> Response<PagedResultDto<GlucoseEntryDto>>? = { null }
    private var acceptUpload = true
    private val uploads = mutableListOf<Long>()

    @Before fun setUp() = runBlocking {
        FakeAndroidKeyStore.install()
        store = ReadingStore(tmp.root)
        store.prefs.saveBaseUrl("https://glusync.test"); store.prefs.saveTokens("t", "r", Long.MAX_VALUE); store.prefs.saveUserEmail("a@x")
        store.prefs.saveCloudSyncState(CloudAccessRepository.STATE_APPROVED)
        store.cloud = { name, arg ->
            when (name) {
                "getRangeResponse" -> answer() ?: list(inCloud.map { (at, v) -> GlucoseEntryDto(at, v, "Flat", null) })
                "postEntries" -> @Suppress("UNCHECKED_CAST") (arg as List<GlucoseEntryDto>).let { sent ->
                    if (acceptUpload) { sent.forEach { inCloud[it.date] = it.sgv }; uploads += sent.map { it.date }; Response.success(Unit) }
                    else Response.error<Unit>(503, "".toResponseBody())
                }
                "getSensorHistory" -> sensorsThere
                else -> error(name)
            }
        }
    }
    @After fun tearDown() = store.close()

    private fun list(data: List<GlucoseEntryDto>) = answered(PagedResultDto(1, 2000, data.size, 1, data))
    private fun answered(body: PagedResultDto<GlucoseEntryDto>?) = Response.success(body, Headers.Builder().set("Date", Date(serverNow)).build())
    private val withoutData: PagedResultDto<GlucoseEntryDto> =
        Gson().fromJson("{\"page\":1,\"totalPages\":1,\"data\":null}", object : TypeToken<PagedResultDto<GlucoseEntryDto>>() {}.type)

    private suspend fun measured(at: Long, sgv: Double = 120.0, mac: String? = "AA:BB:CC:00:11:22", owner: String = "a@x", confirmed: Boolean? = null) =
        at.also { store.db.glucoseDao().insertReading(GlucoseEntity(at, sgv, "→", "→", "normal", 0, false, 0, sensorMac = mac, ownerEmail = owner, confirmed = confirmed)) }
    private suspend fun left(owner: String = "a@x") = store.db.glucoseDao().getFrom(owner, 0).map { it.dateMs }

    @Test fun `sem a nuvem liberada nada e apagado`() = runBlocking {
        val old = measured(now - 200 * day); inCloud[old] = 120.0
        store.prefs.saveCloudSyncState(CloudAccessRepository.STATE_REVOKED)
        store.repo.pruneOldReadings(30)
        assertEquals(listOf(old), left())
        store.prefs.saveCloudSyncState(CloudAccessRepository.STATE_APPROVED); store.prefs.saveLocalOnlyMode(true)
        store.repo.pruneOldReadings(30)
        assertEquals("modo só neste aparelho", listOf(old), left())
    }

    @Test fun `so sai o que a nuvem tem, e o que falta la e enviado antes`() = runBlocking {
        val there = measured(now - 60 * day); inCloud[there] = 120.0
        val missing = measured(now - 59 * day)
        val recent = measured(now - 2 * day)
        val other = measured(now - 61 * day, owner = "b@x")
        acceptUpload = false
        store.repo.pruneOldReadings(30)
        assertEquals("o envio falhou: ela fica", listOf(missing, recent), left())
        acceptUpload = true
        store.repo.pruneOldReadings(30)
        assertEquals("foi enviada agora; só sai quando a nuvem mostrar que tem", listOf(missing, recent), left())
        store.repo.pruneOldReadings(30)
        assertEquals(listOf(recent), left())
        assertEquals(listOf(missing), uploads)
        assertEquals("a da outra conta não dá para conferir", listOf(other), left("b@x"))
    }

    @Test fun `lista vazia, sem conteudo ou com erro nao apaga`() = runBlocking {
        val old = measured(now - 60 * day)
        acceptUpload = false
        for (bad in listOf({ list(emptyList()) }, { answered(withoutData) }, { answered(null) },
            { Response.error<PagedResultDto<GlucoseEntryDto>>(500, "".toResponseBody()) })) {
            answer = bad
            store.repo.pruneOldReadings(30)
            assertEquals(listOf(old), left())
        }
    }

    @Test fun `com a hora do celular adiantada nada e apagado`() = runBlocking {
        val old = measured(now - 60 * day); inCloud[old] = 120.0
        serverNow = now - 40 * day
        store.repo.pruneOldReadings(30)
        assertEquals(listOf(old), left())
    }

    @Test fun `repeticao provisoria e copia da nuvem saem sem serem enviadas`() = runBlocking {
        val base = now - 60 * day
        inCloud[base] = 120.0
        measured(base)
        measured(base + 60_000, confirmed = false)
        measured(base + 120_000, mac = null)               // cópia com a hora da consulta
        val bridge = measured(base + 180_000, 141.0, mac = null) // valor que a nuvem não tem: pode ser de outro app
        store.repo.pruneOldReadings(30)
        assertEquals(listOf(bridge), left())
        assertEquals(emptyList<Long>(), uploads)
    }

    private var sensorsThere = emptyList<SensorHistoryDto>()

    @Test fun `periodo de sensor antigo so sai quando o servidor tem`() = runBlocking {
        val dao = store.db.sensorHistoryDao()
        fun sensor(mac: String, at: Long, end: Long?) = SensorHistoryEntity(mac = mac, serial = null, customerId = null, source = "x",
            startedAt = at, endedAt = end, syncedToCloud = true, ownerEmail = "a@x")
        listOf(sensor("la", now - 200 * day, now - 190 * day), sensor("so-aqui", now - 180 * day, now - 170 * day), sensor("em-uso", now - 100 * day, null))
            .forEach { dao.insert(it) }
        val repo = SensorHistoryRepository(dao, store.api, store.prefs)
        repo.pruneOld()
        assertEquals("servidor sem nenhum", 3, dao.getAll("a@x").size)
        sensorsThere = listOf("la" to 200, "em-uso" to 100).map { (mac, d) ->
            SensorHistoryDto(1, mac, null, null, "x", Instant.ofEpochMilli(now - d * day).toString(), null, null, null) }
        repo.pruneOld()
        assertEquals(listOf("so-aqui", "em-uso"), dao.getAll("a@x").map { it.mac })
    }
}
