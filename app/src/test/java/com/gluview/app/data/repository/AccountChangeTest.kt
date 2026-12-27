package com.gluview.app.data.repository

import android.app.Application
import androidx.room.withTransaction
import com.gluview.app.alert.AlertType
import com.gluview.app.data.aaps.clientcontrol.AapsPairingStore
import com.gluview.app.data.datastore.OwnerItem
import com.gluview.app.data.local.entity.GlucoseEntity
import com.gluview.app.data.local.entity.WatchFaceEntity
import com.gluview.app.data.ownnightscout.OwnNsSettings
import com.gluview.app.data.remote.HistoryBackfillService
import com.gluview.app.data.remote.dto.AlertPreferencesDto
import com.gluview.app.data.remote.dto.GlucoseEntryDto
import com.gluview.app.data.remote.dto.SaveWatchfaceProjectRequestDto
import com.gluview.app.data.remote.dto.TokenResponseDto
import com.gluview.app.data.remote.dto.UserProfileDto
import com.gluview.app.data.remote.dto.WatchfaceProjectDto
import com.gluview.app.data.sibionics.GlucoseDisplayMode
import com.gluview.app.data.source.DataSourceType
import com.gluview.app.domain.model.GlucoseZone
import com.gluview.app.domain.profile.PatientProfile
import com.gluview.app.mirror.MirrorStore
import com.gluview.app.mirror.SharedFollower
import com.gluview.app.testing.FakeAndroidKeyStore
import com.gluview.app.testing.ReadingStore
import com.gluview.app.testing.ReadingStore.Companion.waitUntil
import com.gluview.app.util.GluSyncConstants
import com.gluview.app.watchface.miband.MiBandUploader
import com.gluview.app.wearables.HuamiBandLink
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

    // ── Outra pessoa neste celular ──
    private val mirror by lazy { MirrorStore(store.context) }
    private val pairing by lazy { AapsPairingStore(store.context) }
    private val handover by lazy { AccountHandover(store.prefs, mirror, pairing) }
    private fun auth() = AuthRepository(store.api, store.prefs, store.logger,
        HistoryBackfillService(store.prefs, store.repo, store.logger), store.repo, alerts, handover)

    private suspend fun enter(email: String) = handover.enter(email, "acesso-$email", "renovacao-$email", Long.MAX_VALUE)

    /** Tudo o que a pessoa pode ter ligado. */
    private suspend fun everythingOn() = with(store.prefs) {
        saveDexcomUpload(true, "conta-a", "SENHA-A", "SM12345678", us = false)
        saveOwnNs(OwnNsSettings(enabled = true, url = "https://ns-a.exemplo"), "SEGREDO-A")
        saveIftttEnabled(true); saveIftttApiKey("CHAVE-IFTTT-A")
        saveLocalBroadcastEnabled(true); saveLocalBroadcastPackages(setOf("info.nightscout.androidaps"))
        saveAapsIntegration(true); pairing.save(AapsPairingStore.Pairing("cliente", ByteArray(4), null, null, 1L, true))
        saveDoseFeatures(true)
        savePatientProfile(PatientProfile(displayName = "Pessoa A", diagnosisYear = 1999, targetLowMgDl = 80f, targetHighMgDl = 150f))
        mirror.update { it.copy(shareEnabled = true, httpEnabled = true, httpSecret = "senha-do-servidor",
            shared = listOf(SharedFollower("aa", "bb", "Mãe", 1L))) }
        saveTermsAccepted(4, "a@x"); saveTermsRecordedVersion(4)
    }

    /** O que mandaria dados ou faria contas agora. */
    private suspend fun running(): List<String> = with(store.prefs) {
        buildList {
            if (dexcomUploadEnabled.first()) add("dexcom")
            if (ownNsSettings.first().enabled) add("nightscout")
            if (iftttEnabled.first()) add("ifttt")
            if (localBroadcastEnabled.first()) add("broadcast")
            if (aapsIntegration.first()) add("aaps")
            if (doseFeatures.first()) add("calculadora")
            if (patientProfile.first().displayName.isNotEmpty()) add("perfil")
            if (mirror.load().shareEnabled) add("espelho")
            if (mirror.load().httpEnabled) add("servidor")
        }
    }

    @Test fun `entrar com outra conta desliga os destinos da anterior antes de o acesso dela valer`() = runBlocking {
        enter("a@x"); everythingOn(); store.prefs.saveCloudSyncState(CloudAccessRepository.STATE_APPROVED)
        assertEquals(9, running().size)
        assertEquals("era outra pessoa", true, enter("b@x"))
        assertEquals(emptyList<String>(), running())
        assertEquals("b@x" to "acesso-b@x", store.prefs.userEmail.first() to store.prefs.accessToken.first())
        assertEquals("a liberação da nuvem era da outra", false, store.prefs.cloudUploadAllowed.first())
        assertEquals("a faixa alvo é da pessoa", 70f to 180f, store.prefs.targetLowMgDl.first() to store.prefs.targetHighMgDl.first())
        assertEquals("quem entrou ainda não aceitou os termos", 0 to 0, store.prefs.termsAcceptedVersion.first() to store.prefs.termsRecordedVersion.first())
        with(store.prefs.previousOwner.first()!!) {
            assertEquals("a@x", email)
            assertEquals(OwnerItem.entries.toSet() - OwnerItem.HEALTH_CONNECT, items)
        }
    }

    @Test fun `o que a pessoa marca volta como estava, e do resto somem os dados de acesso`() = runBlocking {
        enter("a@x"); everythingOn(); enter("b@x")
        handover.settle(setOf(OwnerItem.NIGHTSCOUT, OwnerItem.PROFILE))
        assertEquals(listOf("nightscout", "perfil"), running())
        assertEquals("SEGREDO-A", store.prefs.ownNsCredential())
        assertEquals(PatientProfile(displayName = "Pessoa A", diagnosisYear = 1999, targetLowMgDl = 80f, targetHighMgDl = 150f), store.prefs.patientProfile.first())
        assertEquals("", store.prefs.dexcomUploadPassword() + store.prefs.dexcomUploadUsername.first() + store.prefs.iftttApiKey.first())
        assertEquals(emptySet<String>(), store.prefs.localBroadcastPackages.first())
        assertEquals(null, pairing.current())
        assertEquals(emptyList<SharedFollower>() to "", mirror.load().shared to mirror.load().httpSecret)
        assertEquals("não pergunta de novo", null, store.prefs.previousOwner.first())
    }

    @Test fun `o espelho mantido volta com os seguidores, e o que a pessoa nova configurou antes de responder fica`() = runBlocking {
        enter("a@x"); everythingOn(); enter("b@x")
        store.prefs.saveDexcomUpload(true, "conta-b", "SENHA-B", "SM87654321", us = true)
        handover.settle(setOf(OwnerItem.MIRROR, OwnerItem.CALCULATOR))
        assertEquals(listOf("dexcom", "calculadora", "espelho", "servidor"), running())
        assertEquals("conta-b" to "SENHA-B", store.prefs.dexcomUploadUsername.first() to store.prefs.dexcomUploadPassword())
        assertEquals(1, mirror.load().shared.size)
    }

    @Test fun `a mesma pessoa que sai e volta, ou quem usava sem conta, nao perde nada nem e perguntada`() = runBlocking {
        everythingOn(); assertEquals("a primeira conta", false, enter("a@x"))
        store.prefs.clearSession(); assertEquals(false, enter("A@x"))
        assertEquals(9, running().size)
        assertEquals(null, store.prefs.previousOwner.first())
        assertEquals(4, store.prefs.termsRecordedVersion.first())
    }

    @Test fun `sem nada ligado nao ha pergunta`() = runBlocking {
        enter("a@x"); enter("b@x")
        assertEquals(null, store.prefs.previousOwner.first())
    }

    @Test fun `terceira pessoa antes da resposta continua sem os destinos da primeira`() = runBlocking {
        enter("a@x"); everythingOn(); enter("b@x"); enter("c@x")
        assertEquals(emptyList<String>(), running())
        assertEquals("a@x", store.prefs.previousOwner.first()!!.email)
        handover.settle(emptySet())
        assertEquals("" to "", store.prefs.ownNsCredential() to store.prefs.dexcomUploadPassword())
    }

    @Test fun `quem volta depois de outra pessoa encontra tudo ligado como deixou`() = runBlocking {
        enter("a@x"); everythingOn(); enter("b@x"); store.prefs.clearSession()
        assertEquals(true, enter("A@x"))
        assertEquals(9, running().size)
        assertEquals("nada para perguntar", null, store.prefs.previousOwner.first())
        assertEquals("SEGREDO-A" to "https://ns-a.exemplo", store.prefs.ownNsCredential() to store.prefs.ownNsSettings.first().url)
        assertEquals(listOf("conta-a", "SENHA-A", "CHAVE-IFTTT-A"),
            listOf(store.prefs.dexcomUploadUsername.first(), store.prefs.dexcomUploadPassword(), store.prefs.iftttApiKey.first()))
        assertEquals("cliente", pairing.current()?.clientId)
        assertEquals("aa" to "senha-do-servidor", mirror.load().shared.single().pairIdHex to mirror.load().httpSecret)
        assertEquals(80f, store.prefs.targetLowMgDl.first())
    }

    @Test fun `na volta, o que a outra pessoa ligou nao recebe nada de quem voltou`() = runBlocking {
        enter("a@x"); everythingOn(); enter("b@x")
        with(store.prefs) {
            saveOwnNs(OwnNsSettings(enabled = true, url = "https://ns-b.exemplo"), "SEGREDO-B")
            saveAapsIntegration(true); savePatientProfile(PatientProfile(displayName = "Pessoa B"))
        }
        pairing.save(AapsPairingStore.Pairing("cliente-b", ByteArray(4), null, null, 2L, true))
        mirror.update { it.copy(shareEnabled = true, shared = listOf(SharedFollower("cc", "dd", "Filho", 2L))) }
        enter("a@x")
        assertEquals("https://ns-a.exemplo" to "SEGREDO-A", store.prefs.ownNsSettings.first().url to store.prefs.ownNsCredential())
        assertEquals("cliente", pairing.current()?.clientId)
        assertEquals(listOf("aa"), mirror.load().shared.map { it.pairIdHex })
        assertEquals("Pessoa A", store.prefs.patientProfile.first().displayName)
        assertEquals(9, running().size)
        with(store.prefs.previousOwner.first()!!) {
            assertEquals("b@x" to setOf(OwnerItem.NIGHTSCOUT, OwnerItem.AAPS, OwnerItem.MIRROR, OwnerItem.PROFILE), email to items)
        }
        handover.settle(setOf(OwnerItem.NIGHTSCOUT, OwnerItem.AAPS))
        assertEquals("o que já está ligado fica", "https://ns-a.exemplo" to "cliente", store.prefs.ownNsSettings.first().url to pairing.current()?.clientId)
    }

    @Test fun `terceira pessoa so ve o que era de quem saiu por ultimo, com o endereco certo`() = runBlocking {
        enter("a@x"); everythingOn(); enter("b@x")
        store.prefs.saveOwnNs(OwnNsSettings(enabled = true, url = "https://ns-b.exemplo"), "SEGREDO-B")
        enter("c@x")
        assertEquals("b@x" to setOf(OwnerItem.NIGHTSCOUT), store.prefs.previousOwner.first()!!.let { it.email to it.items })
        assertEquals("" to "", store.prefs.ownNsSettings.first().url to store.prefs.ownNsCredential())
        assertEquals("o espelho e o AndroidAPS da primeira não sobram", null to null, mirror.load().aside to pairing.current())
        handover.settle(setOf(OwnerItem.NIGHTSCOUT))
        assertEquals("https://ns-b.exemplo" to "SEGREDO-B", store.prefs.ownNsSettings.first().url to store.prefs.ownNsCredential())
    }

    @Test fun `os desenhos de visor recomecam sem o numero da conta anterior e nao se repetem na volta`() = runBlocking {
        val ids = mutableListOf<String?>()
        var library = emptyList<WatchfaceProjectDto>()
        fun dto(id: String, name: String) = WatchfaceProjectDto(id = id, userId = "u", visibility = "private", name = name, wearableId = "mi_band_6", wearableName = "Mi Band 6",
            wearableWidthPx = 152, wearableHeightPx = 486, componentsJson = "[]", schemaVersion = 1,
            createdAt = "2026-12-01T00:00:00Z", updatedAt = "2026-12-01T00:00:00Z")
        store.cloud = { name, body ->
            when (name) {
                "createWatchfaceProject" -> { ids += null; dto("novo-${ids.size}", (body as SaveWatchfaceProjectRequestDto).name) }
                "updateWatchfaceProject" -> { ids += body as String; dto(body, "x") }
                "listWatchfaceProjects" -> library
                else -> error(name)
            }
        }
        val dao = store.db.watchFaceDao()
        val faces = WatchFaceRepository(dao, store.api, store.context, store.prefs, MiBandUploader(store.context, HuamiBandLink()))
        enter("a@x")
        val id = dao.insert(WatchFaceEntity(name = "Meu visor", wearableId = "mi_band_6", wearableName = "Mi Band 6",
            wearableWidthPx = 152, wearableHeightPx = 486, componentsJson = "[]"))
        assertTrue(faces.syncToServer(dao.getById(id)!!)); assertTrue(faces.syncToServer(dao.getById(id)!!))
        assertEquals(listOf(null, "novo-1"), ids)
        val edited = dao.getById(id)!!
        enter("b@x"); assertTrue(faces.syncToServer(edited))
        assertEquals("projeto novo na conta nova", listOf(null, "novo-1", null), ids)
        library = listOf(dto("novo-1", "Meu visor")); enter("a@x"); faces.pullFromServer()
        assertEquals(listOf("novo-1"), dao.observeAll().first().map { it.serverId })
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
        val auth = auth()
        store.prefs.saveUserEmail("a@x"); store.prefs.clearSession(); store.prefs.saveLocalOnlyMode(true)
        assertTrue(auth.finishPasskeyLogin(GluSyncConstants.BASE_URL, "{}").isFailure)
        assertEquals("o acesso novo não foi guardado", "" to "", store.prefs.accessToken.first() to store.prefs.refreshToken.first())
        assertEquals(false, store.prefs.hasAccount.first())
        assertEquals("quem usava sem conta continua com o sensor", true, store.prefs.localOnlyMode.first())
        // Com a sessão da anterior ainda aberta, a falha não mexe nela.
        store.prefs.saveTokens("acesso-a", "renovacao-a", Long.MAX_VALUE)
        assertTrue(auth.finishPasskeyLogin(GluSyncConstants.BASE_URL, "{}").isFailure)
        assertEquals("a@x" to "acesso-a", store.prefs.userEmail.first() to store.prefs.accessToken.first())
        profile = { UserProfileDto("1", "b@x") }
        assertTrue(auth.finishPasskeyLogin(GluSyncConstants.BASE_URL, "{}").isSuccess)
        assertEquals("b@x" to "acesso-b", store.prefs.userEmail.first() to store.prefs.accessToken.first())
        assertEquals(false, store.prefs.localOnlyMode.first())
    }
}
