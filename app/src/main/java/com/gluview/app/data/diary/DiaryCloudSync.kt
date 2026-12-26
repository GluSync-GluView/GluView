package com.gluview.app.data.diary

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.gluview.app.data.datastore.AppPreferences
import com.gluview.app.data.local.dao.EventLogDao
import com.gluview.app.data.remote.ServerClock
import com.gluview.app.data.repository.CloudAccessRepository
import com.gluview.app.util.AppLogger
import com.gluview.app.util.DiaryText
import com.gluview.app.util.withAppLanguage
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.ResponseBody
import org.json.JSONArray
import org.json.JSONObject
import retrofit2.Response
import retrofit2.Retrofit
import retrofit2.http.Body
import retrofit2.http.DELETE
import retrofit2.http.GET
import retrofit2.http.POST
import retrofit2.http.PUT
import retrofit2.http.Path
import retrofit2.http.Query
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

/** Rotas Nightscout de treatments do GluSync (caminho absoluto: ficam fora de /api/glusync/v1). */
interface DiaryTreatmentsApi {
    @POST("/api/v1/treatments")
    suspend fun create(@Body body: RequestBody): Response<ResponseBody>

    @PUT("/api/v1/treatments/{id}")
    suspend fun update(@Path("id") id: String, @Body body: RequestBody): Response<ResponseBody>

    @DELETE("/api/v1/treatments/{id}")
    suspend fun delete(@Path("id") id: String): Response<ResponseBody>

    /** Do mais novo para o mais velho. O que foi apagado no servidor não vem na lista. */
    @GET("/api/v1/treatments")
    suspend fun list(
        @Query("count") count: Int,
        @Query("find[date][\$gte]") fromMs: Long,
        @Query("find[date][\$lte]") toMs: Long? = null
    ): Response<ResponseBody>

    /** 404 = não existe mais. */
    @GET("/api/v1/treatments/{id}")
    suspend fun get(@Path("id") id: String): Response<ResponseBody>
}

/**
 * Regra única de "posso usar o GluSync para o diário?" (pedido do Felipe, 10/11/2026: GluView
 * first — sem liberação de nuvem, 100% no aparelho). Pura, testável.
 */
object DiaryCloudGate {
    fun allowed(hasAccount: Boolean, localOnly: Boolean, cloudSyncState: String, blockedUntil: Long, now: Long): Boolean =
        hasAccount && !localOnly && cloudSyncState == CloudAccessRepository.STATE_APPROVED && now >= blockedUntil
}

/** Agenda a sincronização do diário. Não faz nada de rede: o worker confere a liberação antes. */
@Singleton
class DiarySyncScheduler @Inject constructor(@ApplicationContext private val context: Context) {
    private val constraints = Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()

    /** Depois de uma mudança: junta as mudanças de alguns segundos num envio só. */
    fun requestSync() {
        runCatching {
            WorkManager.getInstance(context).enqueueUniqueWork(
                ONE_SHOT, ExistingWorkPolicy.REPLACE,
                OneTimeWorkRequestBuilder<DiarySyncWorker>()
                    .setConstraints(constraints)
                    .setInitialDelay(20, TimeUnit.SECONDS)
                    .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 1, TimeUnit.MINUTES)
                    .build()
            )
        }
    }

    /** Volta periódica (pega o que veio de outro aparelho e reenvia o que falhou). */
    fun schedulePeriodic() {
        runCatching {
            WorkManager.getInstance(context).enqueueUniquePeriodicWork(
                PERIODIC, ExistingPeriodicWorkPolicy.KEEP,
                PeriodicWorkRequestBuilder<DiarySyncWorker>(6, TimeUnit.HOURS).setConstraints(constraints).build()
            )
        }
    }

    companion object {
        const val ONE_SHOT = "diary_sync_now"
        const val PERIODIC = "diary_sync_periodic"
    }
}

/**
 * Envia e recebe o diário do GluSync — só quando [DiaryCloudGate] permite. Se o servidor responder
 * que a conta não tem a liberação (403), para de tentar por um dia.
 */
@Singleton
class DiaryCloudSync @Inject constructor(
    @ApplicationContext private val context: Context,
    retrofit: Retrofit,
    private val dao: EventLogDao,
    private val preferences: AppPreferences,
    private val logger: AppLogger
) {
    private val api = retrofit.create(DiaryTreatmentsApi::class.java)
    private val json = "application/json; charset=utf-8".toMediaType()

    /** Uma rodada por vez: a periódica e a de "logo depois de mudar" podem cair juntas e criar o registro duas vezes. */
    private val mutex = Mutex()

    enum class Result { SKIPPED, OK, BLOCKED, FAILED }

    suspend fun isAllowed(now: Long = System.currentTimeMillis()): Boolean = DiaryCloudGate.allowed(
        preferences.hasAccount.first(), preferences.localOnlyMode.first(), preferences.cloudSyncState.first(),
        preferences.diaryCloudBlockedUntil.first(), now
    )

    suspend fun sync(now: Long = System.currentTimeMillis()): Result = mutex.withLock { syncOnce(now) }

    private suspend fun syncOnce(now: Long): Result {
        if (!isAllowed(now)) return Result.SKIPPED
        val owner = preferences.userEmail.first()
        if (owner.isBlank()) return Result.SKIPPED
        return try {
            val text = DiaryText(context.withAppLanguage(preferences.appLanguage.first()))
            // Recebe antes de enviar: um registro que já existe na nuvem (backup restaurado, outro
            // aparelho) adota o _id de lá em vez de ser criado de novo.
            pull(owner, now) ?: push(owner, text) ?: run {
                preferences.saveDiaryLastSyncMs(now)
                Result.OK
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logger.usage(LOG, "Falha ao sincronizar o diário", mapOf("erro" to (e.message ?: e.javaClass.simpleName)))
            Result.FAILED
        }
    }

    /** null = seguiu; senão o resultado que encerra a rodada. */
    private suspend fun push(owner: String, text: DiaryText): Result? {
        for (e in dao.getDirty(owner)) {
            // Trocou de conta no meio: o resto da fila é da conta anterior e não pode ir com o acesso da nova.
            if (preferences.userEmail.first() != owner) return Result.FAILED
            val remote = e.remoteId
            val resp: Response<ResponseBody> = when {
                e.deleted && remote == null -> { dao.hardDelete(e.id); continue }
                e.deleted -> api.delete(remote!!)
                remote == null -> api.create(body(e, text))
                else -> api.update(remote, body(e, text))
            }
            if (resp.code() == 403) return blocked()
            if (resp.code() == 401) return Result.FAILED
            when {
                e.deleted && (resp.isSuccessful || resp.code() == 404) -> dao.confirmDeleted(e)
                resp.isSuccessful -> dao.confirmSaved(e, remote ?: resp.body()?.string()?.let(::firstId),
                    java.util.UUID.randomUUID().toString(), DiaryTreatmentMapper::needsNewIdentifier)
                // Sumiu no servidor (apagado por outro cliente): cria de novo na próxima rodada.
                resp.code() == 404 && remote != null -> dao.forgetRemote(e.id)
                // Só este registro não serve para o servidor: os outros não podem ficar presos atrás dele.
                resp.code() in REFUSED -> logger.usage(LOG, "GluSync recusou um registro do diário; seguindo com os outros",
                    mapOf("codigo" to resp.code(), "tipo" to e.type, "uuid" to e.uuid))
                else -> return Result.FAILED
            }
        }
        return null
    }

    private suspend fun pull(owner: String, now: Long): Result? {
        val lastPull = preferences.diaryLastPullMs.first()
        // A lista filtra pela data do registro, não pela da mudança: o que mudou num registro antigo só aparece na
        // busca do período inteiro, feita uma vez por dia.
        val full = lastPull <= 0 || now - preferences.diaryLastFullPullMs.first() !in 0 until FULL_PULL_EVERY_MS
        val from = if (full) now - INITIAL_PULL_MS else minOf(lastPull, now) - OVERLAP_MS
        val seen = HashSet<String>()
        var to: Long? = null
        var covered = from
        var clockAgrees = false
        for (page in 1..MAX_PAGES) {
            val resp = api.list(PULL_LIMIT, from, to)
            if (resp.code() == 403) return blocked()
            if (!resp.isSuccessful) return Result.FAILED
            // Resposta sem lista não é "não há nada": tenta de novo depois, sem mexer no que está aqui.
            val arr = resp.body()?.string()?.let { runCatching { JSONArray(it) }.getOrNull() } ?: run {
                logger.usage(LOG, "GluSync respondeu sem a lista do diário; nada muda no aparelho", mapOf("pagina" to page))
                return Result.FAILED
            }
            if (preferences.userEmail.first() != owner) return Result.FAILED
            clockAgrees = ServerClock.agrees(resp.headers(), now)
            val items = (0 until arr.length()).mapNotNull { arr.optJSONObject(it) }
            val before = seen.size
            for (item in items) if (seen.add(item.optString("_id"))) takeRemote(item, owner)
            if (arr.length() < PULL_LIMIT) { covered = from; break }
            val oldest = items.mapNotNull(::dateOf).minOrNull()
            covered = oldest ?: now
            if (oldest == null || seen.size == before || page == MAX_PAGES) {
                logger.usage(LOG, "Diário da nuvem veio incompleto", mapOf("paginas" to page, "registros" to seen.size, "desde" to covered))
                break
            }
            to = oldest
        }
        removeGone(owner, covered, seen, clockAgrees)?.let { return it }
        preferences.saveDiaryLastPullMs(now)
        if (full) preferences.saveDiaryLastFullPullMs(now)
        return null
    }

    /** Um registro da nuvem: entra no diário ou, se o servidor diz que foi apagado, sai dele. */
    private suspend fun takeRemote(item: JSONObject, owner: String) {
        val incoming = DiaryTreatmentMapper.fromTreatment(item, owner) ?: return
        if (item.optBoolean("isValid", true)) { dao.mergeRemote(incoming); return }
        dao.getByUuid(incoming.uuid)?.takeIf { it.remoteId == incoming.remoteId }?.let {
            dao.deleteIfSynced(it.id)
            logger.usage(LOG, "Registro apagado em outro aparelho", mapOf("tipo" to it.type, "uuid" to it.uuid))
        }
    }

    /**
     * Já enviados que a lista não trouxe. Faltar na lista não prova que foi apagado (a rota não informa exclusões):
     * cada um é perguntado ao servidor, poucos por rodada, e só sai daqui com a resposta de que não existe mais.
     */
    private suspend fun removeGone(owner: String, from: Long, listed: Set<String>, clockAgrees: Boolean): Result? {
        val synced = dao.getSyncedFrom(owner, from).filter { !it.dirty }
        val missing = synced.filter { it.remoteId !in listed }
        if (missing.isEmpty()) return null
        val reason = when {
            listed.isEmpty() -> "lista vazia"
            !clockAgrees -> "hora do celular diferente da do servidor"
            missing.size > maxOf(MAX_GONE, synced.size / 10) -> "faltam registros demais"
            else -> null
        }
        if (reason != null) {
            logger.usage(LOG, "Registros do diário fora da lista da nuvem; nada foi apagado",
                mapOf("motivo" to reason, "faltam" to missing.size, "enviados" to synced.size))
            return null
        }
        for (e in missing.shuffled().take(ASK_PER_ROUND)) {
            val resp = api.get(e.remoteId!!)
            if (resp.code() == 403) return blocked()
            if (preferences.userEmail.first() != owner) return Result.FAILED
            when {
                resp.code() == 404 -> {
                    dao.deleteIfSynced(e.id)
                    logger.usage(LOG, "Registro apagado em outro aparelho", mapOf("tipo" to e.type, "uuid" to e.uuid))
                }
                // Existe, mas mudou de dia e saiu do período pedido.
                resp.isSuccessful -> resp.body()?.string()?.let { runCatching { JSONObject(it) }.getOrNull() }?.let { takeRemote(it, owner) }
                else -> return Result.FAILED
            }
        }
        return null
    }

    private fun dateOf(t: JSONObject): Long? = t.optLong("mills").takeIf { it > 0 } ?: t.optLong("date").takeIf { it > 0 }
        ?: runCatching { java.time.OffsetDateTime.parse(t.optString("created_at")).toInstant().toEpochMilli() }.getOrNull()

    private suspend fun blocked(): Result {
        preferences.saveDiaryCloudBlockedUntil(System.currentTimeMillis() + BLOCK_MS)
        logger.usage(LOG, "GluSync recusou o diário (sem liberação) — fica só no aparelho por 24 h")
        return Result.BLOCKED
    }

    private fun body(e: com.gluview.app.data.local.entity.EventLogEntity, text: DiaryText): RequestBody =
        DiaryTreatmentMapper.toTreatment(e, text.describe(e)).toString().toRequestBody(json)

    private fun firstId(raw: String): String? = runCatching {
        val t = raw.trim()
        if (t.startsWith("[")) JSONArray(t).getJSONObject(0).optString("_id")
        else JSONObject(t).optString("_id")
    }.getOrNull()?.takeIf { it.isNotBlank() }

    companion object {
        private const val LOG = "DIARY_SYNC"
        const val PULL_LIMIT = 2000
        /** Respostas que falam do registro, não do servidor nem do acesso. */
        private val REFUSED = setOf(400, 409, 413, 422)
        private const val INITIAL_PULL_MS = 120L * 24 * 60 * 60 * 1000
        private const val OVERLAP_MS = 24L * 60 * 60 * 1000
        private const val FULL_PULL_EVERY_MS = 24L * 60 * 60 * 1000
        private const val MAX_PAGES = 10
        /** Mais que isto (ou que um décimo dos enviados) faltando de uma vez é defeito, não a pessoa apagando. */
        private const val MAX_GONE = 20
        /** O servidor aceita 30 pedidos por minuto. */
        private const val ASK_PER_ROUND = 10
        private const val BLOCK_MS = 24L * 60 * 60 * 1000
    }
}

class DiarySyncWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {
    @EntryPoint
    @InstallIn(SingletonComponent::class)
    interface Deps {
        fun diaryCloudSync(): DiaryCloudSync
        fun ownNightscoutSync(): com.gluview.app.data.ownnightscout.OwnNightscoutSync
    }

    override suspend fun doWork(): Result {
        val deps = EntryPointAccessors.fromApplication(applicationContext, Deps::class.java)
        val cloud = deps.diaryCloudSync().sync()
        // Plano 27, E2 — o Nightscout próprio vai depois e independente do GluSync (também no
        // modo só local, quando o GluSync nem é chamado).
        val ownNs = runCatching { deps.ownNightscoutSync().syncDiary() }
            .getOrDefault(com.gluview.app.data.ownnightscout.OwnNightscoutSync.Result.FAILED)
        val failed = cloud == DiaryCloudSync.Result.FAILED ||
            ownNs == com.gluview.app.data.ownnightscout.OwnNightscoutSync.Result.FAILED
        return if (failed && runAttemptCount < 3) Result.retry() else Result.success()
    }
}
