package com.gluview.app.data.repository

import android.app.Application
import androidx.room.withTransaction
import com.gluview.app.alert.AlertType
import com.gluview.app.data.local.entity.GlucoseEntity
import com.gluview.app.data.remote.HistoryBackfillService
import com.gluview.app.data.remote.dto.AlertPreferencesDto
import com.gluview.app.data.remote.dto.GlucoseEntryDto
import com.gluview.app.data.remote.dto.TokenResponseDto
import com.gluview.app.data.remote.dto.UserProfileDto
import com.gluview.app.data.sibionics.GlucoseDisplayMode
import com.gluview.app.data.source.DataSourceType
import com.gluview.app.domain.model.GlucoseZone
import com.gluview.app.testing.FakeAndroidKeyStore
import com.gluview.app.testing.ReadingStore
import com.gluview.app.testing.ReadingStore.Companion.waitUntil
import com.gluview.app.util.GluSyncConstants
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import okhttp3.ResponseBody.Companion.toResponseBody
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import retrofit2.HttpException
import retrofit2.Response

/** O que acompanha a conta, o que fica no celular e o que um arquivo de backup não pode mudar. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class AccountChangeTest {
    @get:Rule val tmp = TemporaryFolder()
    private lateinit var store: ReadingStore
    private lateinit var alerts: AlertPreferencesRepository
    private val sent = mutableListOf<AlertPreferencesDto>()
    private var inCloud: () -> AlertPreferencesDto = { AlertPreferencesDto() }
    private val phoneTypes = AlertType.entries - AlertType.PUSHOVER

    @Before fun setUp() {
        FakeAndroidKeyStore.install()
        store = ReadingStore(tmp.root)
        alerts = AlertPreferencesRepository(store.api, store.prefs)
        store.cloud = { name, body ->
            when (name) {
                "getAlertPreferences" -> inCloud()
                "putAlertPreferences" -> { sent += body as AlertPreferencesDto; Response.success(Unit) }
                else -> error(name)
            }
        }
    }
    @After fun tearDown() = store.close()

    private suspend fun phoneAlarms() = GlucoseZone.entries.flatMap { z -> phoneTypes.map { t -> store.prefs.isAlertEnabled(z, t) } }

    @Test fun `o Pushover e os seguidores de uma conta nao vao para a outra`() = runBlocking {
        store.prefs.saveUserEmail("a@x"); alerts.adoptFromAccount().getOrThrow()
        store.prefs.savePushover(true, "CHAVE-A", "[]"); store.prefs.saveNotifyFollowers(true, "[\"seguidor-a\"]")
        store.prefs.clearSession()
        store.prefs.saveUserEmail("b@x")
        assertTrue(alerts.syncToServer().isSuccess)
        assertEquals(listOf(Triple(false, "", emptyList<String>())), sent.map { Triple(it.pushoverEnabled, it.pushoverUserKey, it.notifyFollowersSpecific) })
        assertEquals(false, sent.single().notifyFollowersEnabled)
    }

    @Test fun `sair e voltar com a mesma conta nao perde nada`() = runBlocking {
        store.prefs.saveUserEmail("a@x"); alerts.adoptFromAccount().getOrThrow()
        store.prefs.savePushover(true, "CHAVE-A", "[]")
        store.prefs.clearSession(); store.prefs.saveUserEmail("A@x")
        inCloud = { error("não precisa perguntar") }
        assertTrue(alerts.syncToServer().isSuccess)
        assertEquals("CHAVE-A", sent.single().pushoverUserKey)
    }

    @Test fun `celular novo le os avisos da conta antes de enviar os dele`() = runBlocking {
        store.prefs.saveUserEmail("a@x")
        inCloud = { throw java.io.IOException("sem rede") }
        assertTrue("sem ler, não envia", alerts.syncToServer().isFailure)
        assertEquals(0, sent.size)
        inCloud = { AlertPreferencesDto(60f, 80f, 160f, 240f, mapOf("low_pushover" to true, "urgent_low_pushover" to false),
            true, "CHAVE-A", true, listOf("seguidor-a"), 10) }
        assertTrue(alerts.syncToServer().isSuccess)
        with(sent.single()) {
            assertEquals(listOf(60f, 80f, 160f, 240f), listOf(urgentLow, low, high, urgentHigh))
            assertEquals("CHAVE-A" to listOf("seguidor-a"), pushoverUserKey to notifyFollowersSpecific)
            assertEquals(true to false, zoneToggles["low_pushover"] to zoneToggles["urgent_low_pushover"])
        }
    }

    @Test fun `a nuvem nao liga nem desliga alarme do celular, e o que a pessoa ja mexeu vence`() = runBlocking {
        for (z in GlucoseZone.entries) for (t in phoneTypes) store.prefs.setAlertEnabled(z, t, false)
        store.prefs.saveThresholds(50f, 65f, 200f, 300f)
        store.prefs.saveUserEmail("a@x")
        val everything = GlucoseZone.entries.flatMap { z -> AlertType.entries.map { "${z.name.lowercase()}_${it.name.lowercase()}" to true } }.toMap()
        inCloud = { AlertPreferencesDto(60f, 80f, 160f, 240f, everything) }
        alerts.adoptFromAccount().getOrThrow()
        assertTrue("alarme desligado continua desligado", phoneAlarms().none { it })
        assertEquals(50f, store.prefs.urgentLowThreshold.first())
    }

    @Test fun `alarme de fabrica continua ligado mesmo se a conta diz desligado, e limite sem sentido nao entra`() = runBlocking {
        val before = phoneAlarms()
        store.prefs.saveUserEmail("a@x")
        val nothing = GlucoseZone.entries.flatMap { z -> AlertType.entries.map { "${z.name.lowercase()}_${it.name.lowercase()}" to false } }.toMap()
        inCloud = { AlertPreferencesDto(0f, 0f, 0f, 0f, nothing) }
        alerts.adoptFromAccount().getOrThrow()
        assertEquals(before, phoneAlarms())
        assertEquals(55f, store.prefs.urgentLowThreshold.first())
    }

    @Test fun `conta que nunca configurou avisos nao trava o envio`() = runBlocking {
        store.prefs.saveUserEmail("a@x")
        inCloud = { throw HttpException(Response.error<Any>(404, "".toResponseBody())) }
        assertTrue(alerts.syncToServer().isSuccess)
        assertEquals(1, sent.size)
    }

    // ── Backup ──
    private fun backup(vararg changes: Pair<String, Any>) = runBlocking {
        JSONObject(store.prefs.toJsonString()).apply { changes.forEach { (k, v) -> put(k, v) } }.toString()
    }

    @Test fun `o endereco do servidor que vem no arquivo nao e aceito`() = runBlocking {
        store.prefs.saveBaseUrl(GluSyncConstants.BASE_URL)
        for (other in listOf("https://outro.exemplo", "", "http://10.0.0.1")) {
            store.prefs.fromJsonString(backup("base_url" to other))
            assertEquals(GluSyncConstants.BASE_URL, store.prefs.baseUrl.first())
        }
    }

    @Test fun `guardar menos dias pelo backup espera os 7 dias, guardar mais vale na hora`() = runBlocking {
        store.prefs.fromJsonString(backup("data_retention_days" to 30))
        assertEquals(100 to 30, store.prefs.dataRetentionDays.first() to store.prefs.pendingRetentionDays.first())
        assertTrue(System.currentTimeMillis() - store.prefs.pendingRetentionChangeAtMs.first() < 60_000)
        store.prefs.fromJsonString(backup("data_retention_days" to 100)) // igual ao de hoje: não mexe na escolha pendente
        assertEquals(30, store.prefs.pendingRetentionDays.first())
        store.prefs.fromJsonString(backup("data_retention_days" to 180))
        assertEquals(180 to 0, store.prefs.dataRetentionDays.first() to store.prefs.pendingRetentionDays.first())
        store.prefs.fromJsonString(backup("data_retention_days" to -1))
        assertEquals(-1, store.prefs.dataRetentionDays.first())
        store.prefs.fromJsonString(backup("data_retention_days" to 0))
        assertEquals("valor sem sentido é ignorado", -1 to 0, store.prefs.dataRetentionDays.first() to store.prefs.pendingRetentionDays.first())
        assertEquals(false, store.prefs.requestDataRetention(60))
        assertEquals(-1 to 60, store.prefs.dataRetentionDays.first() to store.prefs.pendingRetentionDays.first())
    }

    // ── Histórico quando a nuvem é liberada ──
    private suspend fun addReadings(owner: String, n: Int) = repeat(n) { i ->
        store.db.glucoseDao().insertIfNotExists(GlucoseEntity(dateMs = 1_765_000_000_000L + i * 300_000L, sgvMgDl = 100.0 + i, direction = "Flat",
            arrow = "→", status = "", delta = 0, isStale = false, minutesAgo = 0, ownerEmail = owner, sensorMac = "AA"))
    }

    @Test fun `o historico sobe quando a nuvem e liberada, uma vez so`() = runBlocking {
        val posts = mutableListOf<Int>(); var accept = true
        store.cloud = { name, body ->
            check(name == "postEntries") { name }
            posts += (body as List<*>).size
            if (accept) Response.success(Unit) else Response.error<Any>(500, "".toResponseBody())
        }
        val backfill = HistoryBackfillService(store.prefs, store.repo, store.logger)
        suspend fun run(): Int { val n = posts.size; backfill.backfillIfNeeded("a@x"); Thread.sleep(300); return posts.size - n }
        store.prefs.saveUserEmail("a@x"); addReadings("a@x", 3); store.prefs.saveDataSource(DataSourceType.SIBIONICS_CHINES.id)
        assertEquals("sem liberação nada sai", 0, run())
        store.prefs.saveCloudSyncState(CloudAccessRepository.STATE_APPROVED)
        accept = false; assertEquals("falhou: não dá por feito", 1, run())
        accept = true; assertEquals(1, run()); assertEquals(listOf(3, 3), posts)
        assertEquals("só uma vez", 0, run())
        store.prefs.saveUserEmail("b@x")
        assertEquals("pedido da conta anterior", 0, run())
    }

    @Test fun `copia da nuvem nao volta para ela, e quem passa a usar um sensor ainda envia o seu`() = runBlocking {
        val posts = mutableListOf<List<Long>>()
        store.cloud = { name, body ->
            check(name == "postEntries") { name }
            posts.add((body as List<*>).map { (it as GlucoseEntryDto).date }); Response.success(Unit)
        }
        val backfill = HistoryBackfillService(store.prefs, store.repo, store.logger)
        suspend fun add(ms: Long, mac: String?, sgv: Double = 100.0, stale: Boolean = false, confirmed: Boolean? = null) =
            store.db.glucoseDao().insertIfNotExists(GlucoseEntity(dateMs = ms, sgvMgDl = sgv, direction = "Flat", arrow = "→", status = "",
                delta = 0, isStale = stale, minutesAgo = 0, ownerEmail = "a@x", sensorMac = mac, confirmed = confirmed))
        store.prefs.saveUserEmail("a@x"); store.prefs.saveCloudSyncState(CloudAccessRepository.STATE_APPROVED)
        add(1_000, mac = null); add(2_000, mac = null, stale = true)
        store.prefs.saveDataSource(DataSourceType.GLUSYNC.id)
        backfill.backfillIfNeeded("a@x"); Thread.sleep(300)
        assertEquals("modo nuvem: nada sai", 0, posts.size)
        // Passou a usar um sensor neste celular.
        store.prefs.saveDataSource(DataSourceType.SIBIONICS_CHINES.id)
        store.prefs.saveGlucoseDisplayMode(GlucoseDisplayMode.CONFIRMED_ONLY.id)
        add(3_000, "AA", confirmed = true); add(4_000, "AA", confirmed = false); add(5_000, "AA", sgv = 0.0); add(6_000, "AA", stale = true)
        add(7_000, "AA", confirmed = true)
        backfill.backfillIfNeeded("a@x"); waitUntil("envio do histórico") { posts.isNotEmpty() }
        backfill.backfillIfNeeded("a@x"); Thread.sleep(300)
        assertEquals("só o do sensor, uma vez", listOf(listOf(3_000L, 7_000L)), posts)
    }

    @Test fun `nuvem suspensa e liberada de novo recebe o que foi medido nesse meio tempo`() = runBlocking {
        val posts = mutableListOf<List<Long>>()
        store.cloud = { name, body ->
            check(name == "postEntries") { name }
            posts.add((body as List<*>).map { (it as GlucoseEntryDto).date }); Response.success(Unit)
        }
        val backfill = HistoryBackfillService(store.prefs, store.repo, store.logger)
        suspend fun run() { backfill.backfillIfNeeded("a@x"); Thread.sleep(300) }
        suspend fun add(ms: Long) = store.db.glucoseDao().insertIfNotExists(GlucoseEntity(dateMs = ms, sgvMgDl = 100.0, direction = "Flat",
            arrow = "→", status = "", delta = 0, isStale = false, minutesAgo = 0, ownerEmail = "a@x", sensorMac = "AA"))
        val day = 24 * 3_600_000L; val stop = System.currentTimeMillis() - 20 * day
        store.prefs.saveUserEmail("a@x"); store.prefs.saveDataSource(DataSourceType.LIBRE3.id)
        store.prefs.saveCloudSyncState(CloudAccessRepository.STATE_APPROVED)
        add(stop - 5 * day); add(stop - day / 2); run()
        assertEquals(listOf(listOf(stop - 5 * day, stop - day / 2)), posts)

        store.prefs.saveCloudSyncState(CloudAccessRepository.STATE_REVOKED, stop)
        store.prefs.saveCloudSyncState(CloudAccessRepository.STATE_PENDING) // outra consulta não muda a data da suspensão
        add(stop + 3 * day); add(stop + 19 * day); run()
        assertEquals("suspensa: nada sai", 1, posts.size)
        store.prefs.saveCloudSyncState(CloudAccessRepository.STATE_APPROVED); run()
        assertEquals("com um dia de folga, sem repetir o resto", listOf(stop - day / 2, stop + 3 * day, stop + 19 * day), posts.last())
        run(); assertEquals("uma vez só", 2, posts.size)
    }

    @Test fun `historico grande vai em lotes que o servidor aceita, e continua de onde parou`() = runBlocking {
        val posts = mutableListOf<List<GlucoseEntryDto>>(); var accept = 1
        store.cloud = { name, body ->
            check(name == "postEntries") { name }
            if (accept-- <= 0) Response.error<Any>(500, "".toResponseBody())
            else { posts.add((body as List<*>).map { it as GlucoseEntryDto }); Response.success(Unit) }
        }
        val backfill = HistoryBackfillService(store.prefs, store.repo, store.logger)
        store.prefs.saveUserEmail("a@x"); store.prefs.saveDataSource(DataSourceType.DEXCOM_G7.id)
        store.prefs.saveCloudSyncState(CloudAccessRepository.STATE_APPROVED)
        val total = CloudUpload.BATCH + 10; val t0 = System.currentTimeMillis() - total * 60_000L
        store.db.withTransaction { repeat(total) { i ->
            store.db.glucoseDao().insertIfNotExists(GlucoseEntity(dateMs = t0 + i * 60_000L, sgvMgDl = 100.0, direction = "Flat", arrow = "→",
                status = "", delta = 0, isStale = false, minutesAgo = 0, ownerEmail = "a@x", sensorMac = "AA"))
        } }
        backfill.backfillIfNeeded("a@x"); waitUntil("segundo lote recusado", 15_000) { accept < 0 }
        Thread.sleep(300); accept = 5
        backfill.backfillIfNeeded("a@x"); waitUntil("resto do histórico", 15_000) { posts.size == 2 }
        assertEquals(listOf(CloudUpload.BATCH, 10), posts.map { it.size })
        assertEquals(total, posts.flatten().distinctBy { it.date }.size)
        assertEquals("o sensor em uso tem nome", setOf("GluView-DexcomG7"), posts.flatten().map { it.device }.toSet())
    }

    @Test fun `alerta mudado sem rede chega a nuvem depois`() = runBlocking {
        store.prefs.saveBaseUrl(GluSyncConstants.BASE_URL); store.prefs.saveTokens("acesso", "renovacao", Long.MAX_VALUE)
        store.prefs.saveUserEmail("a@x"); alerts.adoptFromAccount().getOrThrow()
        val works = store.cloud; val now = System.currentTimeMillis()
        store.cloud = { _, _ -> throw java.io.IOException("sem rede") }
        store.prefs.saveThresholds(60f, 85f, 200f, 300f)
        assertTrue(alerts.syncToServer().isFailure)
        alerts.retryUnsent(now) // continua sem rede
        store.cloud = works
        alerts.retryUnsent(now + 60_000); assertEquals("espera entre as tentativas", 0, sent.size)
        alerts.retryUnsent(now + 16 * 60_000)
        assertEquals(85f, sent.single().low)
        alerts.retryUnsent(now + 60 * 60_000); assertEquals("já chegou", 1, sent.size)
    }

    // ── Entrada por passkey ──
    @Test fun `passkey que nao descobre de quem e a conta nao deixa o acesso dela com o e-mail da anterior`() = runBlocking {
        var profile: () -> UserProfileDto = { throw HttpException(Response.error<Any>(503, "".toResponseBody())) }
        store.cloud = { name, _ ->
            when (name) {
                "finishPasskeyLogin" -> TokenResponseDto("acesso-b", "renovacao-b")
                "getMe" -> profile()
                "getAlertPreferences" -> AlertPreferencesDto()
                else -> error(name)
            }
        }
        val auth = AuthRepository(store.api, store.prefs, store.logger, HistoryBackfillService(store.prefs, store.repo, store.logger), store.repo, alerts)
        store.prefs.saveUserEmail("a@x"); store.prefs.clearSession(); store.prefs.saveLocalOnlyMode(true)
        assertTrue(auth.finishPasskeyLogin(GluSyncConstants.BASE_URL, "{}").isFailure)
        assertEquals("nenhum acesso guardado", "" to "", store.prefs.accessToken.first() to store.prefs.refreshToken.first())
        assertEquals(false, store.prefs.hasAccount.first())
        assertEquals("quem usava sem conta continua com o sensor", true, store.prefs.localOnlyMode.first())
        profile = { UserProfileDto("1", "b@x") }
        assertTrue(auth.finishPasskeyLogin(GluSyncConstants.BASE_URL, "{}").isSuccess)
        assertEquals("b@x" to "acesso-b", store.prefs.userEmail.first() to store.prefs.accessToken.first())
        assertEquals(false, store.prefs.localOnlyMode.first())
    }
}
