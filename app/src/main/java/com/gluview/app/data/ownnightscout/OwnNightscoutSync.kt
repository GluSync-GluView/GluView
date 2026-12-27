package com.gluview.app.data.ownnightscout

import android.content.Context
import com.gluview.app.data.datastore.AppPreferences
import com.gluview.app.data.diary.DiaryTreatmentMapper
import com.gluview.app.data.local.dao.EventLogDao
import com.gluview.app.data.local.dao.OwnNsTreatmentDao
import com.gluview.app.data.local.entity.EventLogEntity
import com.gluview.app.data.local.entity.OwnNsTreatmentEntity
import com.gluview.app.data.local.entity.unreliable
import com.gluview.app.data.repository.GlucoseRepository
import com.gluview.app.data.source.DataSourceType
import com.gluview.app.data.sibionics.EcoGlucoseEngine
import com.gluview.app.util.AppLogger
import com.gluview.app.util.ArrowMapper
import com.gluview.app.util.DiaryText
import com.gluview.app.util.withAppLanguage
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

/** Uma chamada ao servidor da pessoa → (código HTTP, corpo). */
fun interface OwnNsTransport {
    fun call(request: Request): Pair<Int, String>
}

/** Onde o envio guarda e lê o seu estado. Em produção, o [AppPreferences] (segredo cifrado). */
interface OwnNsStore {
    suspend fun settings(): OwnNsSettings
    suspend fun credential(): String
    /** Servidor a que o cursor pertence e o cursor (data da última leitura aceita lá). */
    suspend fun cursor(): Pair<String, Long>
    suspend fun saveCursor(url: String, ms: Long)
    /** Tudo o que o sensor entregou até esta hora já foi tratado (ver [OwnNsReadingQueue.late]). */
    suspend fun handledUpTo(): Long
    suspend fun saveHandledUpTo(ms: Long)
    /** Servidor a que a tabela own_ns_treatment pertence. */
    suspend fun diaryUrl(): String
    suspend fun saveDiaryUrl(url: String)
    /** [error] vazio = deu certo; senão um código de [OwnNsError]. */
    suspend fun saveResult(atMs: Long, error: String)
    /** A fonte atual é o GluSync (a leitura veio da nuvem, não deste celular). */
    suspend fun fromCloud(): Boolean
    suspend fun owner(): String
}

/** De onde sai o que vai: leituras gravadas neste celular e o texto legível do diário. */
interface OwnNsSource {
    suspend fun readings(fromMs: Long): List<OwnNsReadingQueue.Row>
    suspend fun describe(entries: List<EventLogEntity>): Map<String, String>
}

fun interface OwnNsLog {
    fun log(error: Boolean, msg: String, data: Map<String, Any>)
}

/**
 * Plano 27, E1/E2 — envio ao Nightscout próprio, em paralelo ao GluSync e com fila própria:
 *
 *  - glicemia: cursor por servidor; a cada leitura nova manda o que está depois dele (até 24 h,
 *    lotes de 100, para na 1ª falha). Só leitura feita NESTE celular: com a fonte GluSync (seguir
 *    alguém, Dexcom/Nightscout puxados pela nuvem) nada volta para o Nightscout — o cursor só
 *    acompanha o relógio. Funciona também no modo só local.
 *  - diário: tabela própria (registro ↔ `_id` de lá, [OwnNsDiaryPlanner]); cria, recria o que
 *    mudou e apaga o que sumiu daqui. Roda junto com a sincronização do diário do GluSync.
 *
 * Cliente HTTP próprio: nunca o do GluSync, para o token do GluSync não ir a outro servidor.
 * Só API v1 (é a que cgm-remote-monitor e Nocturne têm em comum); o `identifier` do registro vai
 * junto, e o servidor já faz upsert ({sysTime, type} nas entradas, {created_at, eventType} nos
 * tratamentos), então reenviar não duplica.
 */
@Singleton
class OwnNightscoutSync(
    private val store: OwnNsStore,
    private val source: OwnNsSource,
    private val eventDao: EventLogDao,
    private val linkDao: OwnNsTreatmentDao,
    private val log: OwnNsLog,
    transport: OwnNsTransport? = null
) {
    @Inject constructor(
        store: AppOwnNsStore,
        source: AppOwnNsSource,
        eventDao: EventLogDao,
        linkDao: OwnNsTreatmentDao,
        logger: AppLogger
    ) : this(store, source, eventDao, linkDao, OwnNsLog { error, msg, data ->
        if (error) logger.error(LOG, msg, data) else logger.usage(LOG, msg, data)
    })

    private val transport: OwnNsTransport = transport ?: run {
        val http = OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .callTimeout(40, TimeUnit.SECONDS)
            // A credencial vai no cabeçalho: seguindo um redirecionamento, ela iria parar em outro servidor.
            .followRedirects(false).followSslRedirects(false)
            .build()
        OwnNsTransport { req -> http.newCall(req).execute().use { it.code to (it.body?.string() ?: "") } }
    }

    private val mutex = Mutex()

    enum class Result { SKIPPED, OK, FAILED }

    data class Pending(val readings: Int, val diary: Int)

    sealed interface TestResult {
        data class Ok(val info: OwnNsPayload.ServerInfo, val access: OwnNsPayload.Access) : TestResult
        /** Respondeu, mas não como um Nightscout (endereço errado, página de erro do provedor…). */
        data class NotNightscout(val code: Int) : TestResult
        data class Unreachable(val issue: OwnNsNetIssue) : TestResult
        /** O servidor exigiu login e recusou a credencial já no status. */
        data object Denied : TestResult
    }

    /** Configuração salva e completa, ou null (desligado, sem endereço ou sem credencial). */
    suspend fun savedConfig(): OwnNsConfig? {
        val s = store.settings()
        if (!s.enabled) return null
        val url = OwnNsUrl.normalize(s.url) ?: return null
        val credential = store.credential()
        if (credential.isBlank()) return null
        return OwnNsConfig(url, s.auth, credential)
    }

    // ── Glicemia ───────────────────────────────────────────────────────────────

    /** A cada leitura nova (E2) — e serve também de reenvio do que ficou para trás. */
    suspend fun onNewReading(now: Long = System.currentTimeMillis()): Result = mutex.withLock {
        if (com.gluview.app.demo.DemoMode.active) return@withLock Result.SKIPPED // P5: nada sai na demonstração
        if (!store.settings().sendGlucose) return@withLock Result.SKIPPED
        val cfg = savedConfig() ?: return@withLock Result.SKIPPED
        var cursor = cursorFor(cfg, now)
        if (store.fromCloud()) {
            if (now > cursor) store.saveCursor(cfg.baseUrl, now)
            store.saveHandledUpTo(now)
            return@withLock Result.SKIPPED
        }
        val rows = source.readings(now - OwnNsReadingQueue.WINDOW_MS)
        val pending = OwnNsReadingQueue.pending(rows, cursor, now)
        val late = OwnNsReadingQueue.late(rows, cursor, store.handledUpTo(), now)
        // Limitada pelo relógio: uma hora adiantada aqui calaria as próximas atrasadas.
        val handled = minOf(rows.maxOfOrNull { it.savedAtMs } ?: 0L, now)
        if (pending.isEmpty() && late.isEmpty()) return@withLock Result.OK
        var sent = 0
        // As atrasadas vão todas de uma vez (no máximo as 24 h da janela); numa falha, recomeçam na próxima.
        for (batch in late.chunked(OwnNsReadingQueue.BATCH) + OwnNsReadingQueue.batches(pending)) {
            val r = send(cfg, "POST", "/api/v1/entries", OwnNsPayload.entries(batch).toString(), now)
                ?: return@withLock Result.FAILED
            if (r.first !in 200..299) { fail(r.first, now); return@withLock Result.FAILED }
            if (batch.last().dateMs > cursor) {
                cursor = batch.last().dateMs
                store.saveCursor(cfg.baseUrl, cursor)
            }
            sent += batch.size
        }
        if (handled > 0L) store.saveHandledUpTo(handled)
        ok(now)
        log.log(false, "Glicemia enviada ao Nightscout próprio", mapOf("qtd" to sent))
        Result.OK
    }

    private suspend fun cursorFor(cfg: OwnNsConfig, now: Long): Long {
        val (url, ms) = store.cursor()
        // Uma leitura datada no futuro deixava o cursor adiantado, e nada mais subia até a data chegar.
        return if (url == cfg.baseUrl && ms <= now + 60_000L) ms else 0L
    }

    private suspend fun pendingCount(cursor: Long, now: Long): Int {
        val rows = source.readings(now - OwnNsReadingQueue.WINDOW_MS)
        return OwnNsReadingQueue.pending(rows, cursor, now).size + OwnNsReadingQueue.late(rows, cursor, store.handledUpTo(), now).size
    }

    // ── Diário ─────────────────────────────────────────────────────────────────

    /** Chamado pelo worker do diário (E2), depois da parte do GluSync e independente dela. */
    suspend fun syncDiary(now: Long = System.currentTimeMillis()): Result = mutex.withLock {
        if (com.gluview.app.demo.DemoMode.active) return@withLock Result.SKIPPED
        if (!store.settings().sendDiary) return@withLock Result.SKIPPED
        val cfg = savedConfig() ?: return@withLock Result.SKIPPED
        val actions = diaryPlan(cfg, now, commit = true)
        if (actions.isEmpty()) return@withLock Result.OK
        val notes = source.describe(actions.mapNotNull {
            when (it) {
                is OwnNsDiaryPlanner.Action.Create -> it.entry
                is OwnNsDiaryPlanner.Action.Replace -> it.entry
                is OwnNsDiaryPlanner.Action.Remove -> null
            }
        })
        for (a in actions) {
            val done = when (a) {
                is OwnNsDiaryPlanner.Action.Remove -> removeRemote(cfg, a.link, now).also { if (it) linkDao.delete(a.link.uuid) }
                is OwnNsDiaryPlanner.Action.Create -> create(cfg, a.entry, notes[a.entry.uuid].orEmpty(), now)
                is OwnNsDiaryPlanner.Action.Replace ->
                    removeRemote(cfg, a.link, now) && create(cfg, a.entry, notes[a.entry.uuid].orEmpty(), now)
            }
            if (!done) return@withLock Result.FAILED
        }
        ok(now)
        log.log(false, "Diário enviado ao Nightscout próprio", mapOf("acoes" to actions.size))
        Result.OK
    }

    /** [commit] = rodada de verdade: outro servidor limpa as ligações (não valem lá); na prévia só as ignora. */
    private suspend fun diaryPlan(cfg: OwnNsConfig, now: Long, commit: Boolean): List<OwnNsDiaryPlanner.Action> {
        val sameServer = store.diaryUrl() == cfg.baseUrl
        if (!sameServer && commit) {
            linkDao.clear()
            store.saveDiaryUrl(cfg.baseUrl)
        }
        if (commit) linkDao.deleteOlderThan(now - LINK_KEEP_MS)
        val live = eventDao.getLiveForExport(store.owner(), now - OwnNsDiaryPlanner.WINDOW_MS)
        val links = if (sameServer || commit) linkDao.getAll() else emptyList()
        val liveUuids = live.mapTo(HashSet()) { it.uuid }
        val aliveOutside = links.map { it.uuid }.filter { it !in liveUuids }.chunked(500)
            .flatMapTo(HashSet()) { eventDao.getAliveUuids(it) }
        return OwnNsDiaryPlanner.plan(live, links, isAlive = { it in aliveOutside })
    }

    private suspend fun create(cfg: OwnNsConfig, e: EventLogEntity, note: String, now: Long): Boolean {
        val body = DiaryTreatmentMapper.toTreatment(e, note).toString()
        val r = send(cfg, "POST", "/api/v1/treatments", body, now) ?: return false
        if (r.first !in 200..299) { fail(r.first, now); return false }
        linkDao.upsert(OwnNsTreatmentEntity(e.uuid, OwnNsPayload.firstId(r.second), e.updatedAt, e.occurredAt))
        return true
    }

    /**
     * Apaga lá. Sem `_id` guardado, procura pelo `identifier` e só apaga o documento que for mesmo
     * deste registro. Já sumido = feito. Servidor que não aceita esse filtro (400, como o GluSync)
     * também conta como feito — o de lá fica, mas a fila do diário não trava para sempre.
     */
    private suspend fun removeRemote(cfg: OwnNsConfig, link: OwnNsTreatmentEntity, now: Long): Boolean {
        val id = link.nsId ?: run {
            val r = send(cfg, "GET", "/api/v1/treatments.json", null, now,
                listOf("find[identifier]" to link.uuid, "count" to "10")) ?: return false
            if (r.first == 400) {
                log.log(false, "Nightscout próprio não busca por identifier; registro fica lá", emptyMap())
                return true
            }
            if (r.first !in 200..299) { fail(r.first, now); return false }
            OwnNsPayload.idForIdentifier(r.second, link.uuid)
        } ?: return true
        val r = send(cfg, "DELETE", "/api/v1/treatments/$id", null, now) ?: return false
        if (r.first in 200..299 || r.first == 404) return true
        fail(r.first, now)
        return false
    }

    // ── Tela ───────────────────────────────────────────────────────────────────

    /** Quanto falta mandar com a configuração salva (glicemia, diário). */
    suspend fun pending(now: Long = System.currentTimeMillis()): Pending = mutex.withLock {
        val cfg = savedConfig() ?: return@withLock Pending(0, 0)
        val s = store.settings()
        val readings = if (s.sendGlucose && !store.fromCloud()) pendingCount(cursorFor(cfg, now), now) else 0
        val diary = if (s.sendDiary) diaryPlan(cfg, now, commit = false).size else 0
        Pending(readings, diary)
    }

    /** "Testar conexão" (E3): `/api/v1/status.json` e `/api/v1/verifyauth` com a credencial dada. */
    suspend fun test(cfg: OwnNsConfig): TestResult {
        val status = call(cfg, "GET", "/api/v1/status.json", null, emptyList())
            .getOrElse { return unreachable(it) }
        if (status.first == 401 || status.first == 403) return TestResult.Denied
        val info = OwnNsPayload.status(status.second)
        if (status.first !in 200..299 || info == null) return TestResult.NotNightscout(status.first)
        val auth = call(cfg, "GET", "/api/v1/verifyauth", null, emptyList())
            .getOrElse { return unreachable(it) }
        return TestResult.Ok(info, OwnNsPayload.access(auth.second))
    }

    /** A tela mostra só o motivo; a mensagem crua da exceção fica no registro. */
    private fun unreachable(error: Throwable): TestResult {
        val issue = OwnNsNetIssue.of(error)
        log.log(false, "Nightscout próprio: teste sem resposta",
            mapOf("motivo" to issue.name, "erro" to (error.message ?: error.javaClass.simpleName)))
        return TestResult.Unreachable(issue)
    }

    // ── Rede e estado ──────────────────────────────────────────────────────────

    private suspend fun call(
        cfg: OwnNsConfig, method: String, path: String, json: String?, query: List<Pair<String, String>>
    ): kotlin.Result<Pair<Int, String>> = withContext(Dispatchers.IO) {
        runCatching { transport.call(OwnNsRequests.build(cfg, method, path, json, query)) }
    }

    /** null = sem rede/erro de conexão (já registrado). */
    private suspend fun send(
        cfg: OwnNsConfig, method: String, path: String, json: String?, now: Long,
        query: List<Pair<String, String>> = emptyList()
    ): Pair<Int, String>? = call(cfg, method, path, json, query).getOrElse {
        val detail = it.message ?: it.javaClass.simpleName
        store.saveResult(now, OwnNsError.network(detail))
        log.log(false, "Nightscout próprio sem conexão", mapOf("erro" to detail))
        null
    }

    private suspend fun fail(code: Int, now: Long) {
        store.saveResult(now, if (code == 401 || code == 403) OwnNsError.AUTH else OwnNsError.http(code))
        log.log(true, "Nightscout próprio recusou o envio", mapOf("http" to code))
    }

    private suspend fun ok(now: Long) = store.saveResult(now, "")

    companion object {
        const val LOG = "OWN_NS"
        /** Passado isto, o registro lá não é mais editado nem apagado por aqui, e a ligação com ele sai da lista. */
        const val LINK_KEEP_MS = 4 * OwnNsDiaryPlanner.WINDOW_MS
    }
}

/** Estado do envio no [AppPreferences] (segredo/token no armazenamento cifrado). */
class AppOwnNsStore @Inject constructor(private val preferences: AppPreferences) : OwnNsStore {
    override suspend fun settings() = preferences.ownNsSettings.first()
    override suspend fun credential() = preferences.ownNsCredential()
    override suspend fun cursor() = preferences.ownNsCursor.first()
    override suspend fun saveCursor(url: String, ms: Long) { preferences.saveOwnNsCursor(url, ms) }
    override suspend fun handledUpTo() = preferences.ownNsHandledUpToMs.first()
    override suspend fun saveHandledUpTo(ms: Long) { preferences.saveOwnNsHandledUpToMs(ms) }
    override suspend fun diaryUrl() = preferences.ownNsDiaryUrl.first()
    override suspend fun saveDiaryUrl(url: String) { preferences.saveOwnNsDiaryUrl(url) }
    override suspend fun saveResult(atMs: Long, error: String) { preferences.saveOwnNsResult(atMs, error) }
    override suspend fun fromCloud() = DataSourceType.fromId(preferences.dataSource.first()) == DataSourceType.GLUSYNC
    override suspend fun owner() = preferences.userEmail.first()
}

/** Leituras do banco local e o texto do diário no idioma do app (o mesmo do GluSync). */
class AppOwnNsSource @Inject constructor(
    @ApplicationContext private val context: Context,
    private val preferences: AppPreferences,
    private val glucose: GlucoseRepository
) : OwnNsSource {
    // O AndroidAPS pode ler deste Nightscout: a glicemia do GS1 Eco, em teste, não sai por aqui.
    override suspend fun readings(fromMs: Long) = glucose.getRecentReadings(fromMs)
        .filterNot { EcoGlucoseEngine.isEcoSensor(it.sensorMac) || it.unreliable }
        .map { OwnNsReadingQueue.Row(it.dateMs, it.sgvMgDl, ArrowMapper.toAssetName(it.arrow),
            savedAtMs = if (it.sensorMac != null) it.fetchedAt else 0L) }

    override suspend fun describe(entries: List<EventLogEntity>): Map<String, String> {
        if (entries.isEmpty()) return emptyMap()
        val text = DiaryText(context.withAppLanguage(preferences.appLanguage.first()))
        return entries.associate { it.uuid to text.describe(it) }
    }
}
