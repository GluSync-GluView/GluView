package com.gluview.wear.data

import android.content.ComponentName
import android.content.Context
import android.net.Uri
import android.util.Log
import androidx.annotation.VisibleForTesting
import androidx.wear.tiles.TileService
import androidx.wear.watchface.complications.datasource.ComplicationDataSourceUpdateRequester
import com.gluview.wear.complication.NextReminderComplicationService
import com.gluview.wear.contract.WearDayInfo
import com.gluview.wear.contract.WearDiaryEntry
import com.gluview.wear.contract.WearOwner
import com.gluview.wear.contract.WearPaths
import com.gluview.wear.tile.GlucoseTileService
import com.google.android.gms.wearable.DataClient
import com.google.android.gms.wearable.PutDataMapRequest
import com.google.android.gms.wearable.PutDataRequest
import com.google.android.gms.wearable.Wearable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject

/** Registro feito aqui que o celular ainda não confirmou. */
data class PendingLog(
    val uuid: String,
    /** null = registrado por uma versão do app que só guardava a hora. */
    val entry: WearDiaryEntry?,
    /** O Data Layer confirmou que ficou com ele. */
    val queued: Boolean,
    /** O celular respondeu que não vai gravar: a pessoa precisa saber. */
    val refused: Boolean = false,
)

/** A fila do Data Layer, trocada nos testes (o Google Play Services não existe fora do relógio). */
internal interface DiaryQueue {
    suspend fun put(context: Context, entry: WearDiaryEntry): Boolean
    /** uuids que ainda estão na fila; null = não deu para saber. */
    suspend fun waiting(context: Context): Set<String>?
    suspend fun dropRefusal(context: Context, uuid: String)
}

/**
 * Diário no relógio (plano 17, Fase 4): o resumo do dia que veio do celular ([WearDayInfo]) e a fila
 * dos registros feitos aqui que o celular ainda não confirmou.
 *
 * A fila é o próprio Data Layer: cada registro vira um DataItem em `DIARY_ENTRY/<uuid>`, que o
 * Google Play Services guarda e entrega quando o celular estiver ao alcance. O registro também fica guardado
 * aqui até a confirmação: se o Data Layer não aceitar na hora, [reconcile] põe na fila de novo.
 */
object DiaryStore {
    private const val TAG = "GluViewWear"
    private const val PREFS_DAY = "gluview_day"
    private const val PREFS_PENDING = "gluview_diary_pending"
    private const val PUT_LIMIT_MS = 10_000L
    private const val K_QUEUED = "queued"
    private const val K_REFUSED = "refused"

    private val _day = MutableStateFlow<WearDayInfo?>(null)
    private val _pending = MutableStateFlow<List<PendingLog>>(emptyList())
    @Volatile private var loaded = false
    private val reconciling = Mutex()

    @VisibleForTesting internal var queue: DiaryQueue = DataLayerQueue

    fun day(context: Context): StateFlow<WearDayInfo?> { ensureLoaded(context); return _day }
    /** Só os da conta de agora: os de outra esperam ela voltar, sem aparecer para quem entrou depois. */
    fun pending(context: Context): StateFlow<List<PendingLog>> { ensureLoaded(context); return _pending }
    fun loadDay(context: Context): WearDayInfo? { ensureLoaded(context); return _day.value }

    /** Sem ninguém na conta do celular não há diário para receber o registro. */
    fun canLog(context: Context): Boolean = WatchOwner.current(context) != WearOwner.NOBODY

    private fun pendingPrefs(context: Context) = context.applicationContext.getSharedPreferences(PREFS_PENDING, Context.MODE_PRIVATE)

    @Synchronized
    private fun ensureLoaded(context: Context) {
        if (loaded) return
        val app = context.applicationContext
        val all = app.getSharedPreferences(PREFS_DAY, Context.MODE_PRIVATE).all
        _day.value = if (all.isEmpty()) null else WearDayInfo.fromMap(all)
        refreshPending(app)
        loaded = true
    }

    /** Apaga o resumo do dia se ele não for de [owner]. */
    @Synchronized
    fun clearDayUnless(context: Context, owner: String) {
        val app = context.applicationContext
        refreshPending(app)
        if (loadDay(app)?.owner == owner) return
        app.getSharedPreferences(PREFS_DAY, Context.MODE_PRIVATE).edit().clear().commit()
        _day.value = null
        refreshSurfaces(app)
    }

    @Synchronized
    fun saveDay(context: Context, info: WearDayInfo) {
        val app = context.applicationContext
        if (!WatchOwner.accepts(app, info.owner)) return
        ensureLoaded(app)
        app.getSharedPreferences(PREFS_DAY, Context.MODE_PRIVATE).edit().apply {
            clear()
            info.toMap().forEach { (k, v) ->
                when (v) {
                    is Int -> putInt(k, v)
                    is Long -> putLong(k, v)
                    is String -> putString(k, v)
                }
            }
        }.commit()
        _day.value = info
        refreshSurfaces(app)
    }

    // ── Registros esperando o celular ──

    private fun all(app: Context): List<PendingLog> = pendingPrefs(app).all.map { (uuid, saved) -> decode(uuid, saved) }

    private fun decode(uuid: String, saved: Any?): PendingLog {
        // Versão anterior: só a hora, e o registro já estava no Data Layer.
        val json = (saved as? String)?.let { runCatching { JSONObject(it) }.getOrNull() } ?: return PendingLog(uuid, null, queued = true)
        return PendingLog(uuid, WearDiaryEntry.fromMap(json.keys().asSequence().associateWith { json.get(it) }),
            json.optBoolean(K_QUEUED), json.optBoolean(K_REFUSED))
    }

    private fun write(app: Context, p: PendingLog) {
        val json = JSONObject()
        p.entry?.toMap()?.forEach { (k, v) -> json.put(k, v) }
        json.put(K_QUEUED, p.queued).put(K_REFUSED, p.refused)
        pendingPrefs(app).edit().putString(p.uuid, json.toString()).commit()
        refreshPending(app)
    }

    @Synchronized
    private fun refreshPending(app: Context) {
        _pending.value = all(app).filter { WatchOwner.accepts(app, it.entry?.owner) }.sortedBy { it.entry?.occurredAtMs ?: 0L }
    }

    /**
     * Guarda o registro e põe na fila do Data Layer (urgente: vai na hora se o celular estiver perto).
     * false = ainda não saiu do relógio; [reconcile] tenta de novo sozinho.
     */
    suspend fun send(context: Context, entry: WearDiaryEntry): Boolean {
        val app = context.applicationContext
        ensureLoaded(app)
        val mine = entry.copy(owner = WatchOwner.current(app))
        synchronized(this) { write(app, PendingLog(mine.uuid, mine, queued = false)) }
        return enqueue(app, mine)
    }

    private suspend fun enqueue(app: Context, entry: WearDiaryEntry): Boolean {
        val ok = runCatching { withTimeoutOrNull(PUT_LIMIT_MS) { queue.put(app, entry) } == true }
            .onFailure { Log.w(TAG, "Registro ainda não entrou na fila: ${it.message}") }.getOrDefault(false)
        if (ok) markQueued(app, entry.uuid)
        return ok
    }

    /** Só se ainda estiver pendente: a confirmação do celular pode ter chegado antes. */
    @Synchronized
    private fun markQueued(app: Context, uuid: String) {
        all(app).firstOrNull { it.uuid == uuid && !it.queued }?.let { write(app, it.copy(queued = true)) }
    }

    /** O celular gravou: sai da fila. */
    @Synchronized
    fun acked(context: Context, uuid: String) {
        val app = context.applicationContext
        // Recusado também sai do Data Layer, mas a pessoa ainda precisa ver o aviso.
        if (all(app).any { it.uuid == uuid && it.refused }) return
        pendingPrefs(app).edit().remove(uuid).commit()
        refreshPending(app)
    }

    /** O celular não vai gravar: fica na tela até a pessoa confirmar que viu. */
    @Synchronized
    fun refused(context: Context, uuid: String, entry: WearDiaryEntry?) {
        val app = context.applicationContext
        val known = all(app).firstOrNull { it.uuid == uuid }?.entry
        write(app, PendingLog(uuid, known ?: entry, queued = true, refused = true))
        Log.w(TAG, "O celular não gravou o registro $uuid")
    }

    suspend fun dismissRefused(context: Context, uuid: String) {
        val app = context.applicationContext
        synchronized(this) {
            pendingPrefs(app).edit().remove(uuid).commit()
            refreshPending(app)
        }
        runCatching { withTimeoutOrNull(PUT_LIMIT_MS) { queue.dropRefusal(app, uuid) } }
    }

    /**
     * Confere o que ficou para trás: registro que não entrou na fila entra agora; o que já saiu dela foi tirado pelo
     * celular, que só apaga depois de gravar (a confirmação por mensagem se perde se o relógio se afasta na hora).
     */
    suspend fun reconcile(context: Context) = reconciling.withLock {
        val app = context.applicationContext
        ensureLoaded(app)
        val open = all(app).filter { !it.refused }
        if (open.isEmpty()) return@withLock
        open.filter { !it.queued }.forEach { p -> p.entry?.let { enqueue(app, it) } }
        val queued = open.filter { it.queued }
        if (queued.isEmpty()) return@withLock
        val waiting = runCatching { withTimeoutOrNull(PUT_LIMIT_MS) { queue.waiting(app) } }.getOrNull() ?: return@withLock
        queued.filter { it.uuid !in waiting }.forEach { acked(app, it.uuid) }
    }

    fun refreshSurfaces(context: Context) {
        runCatching { TileService.getUpdater(context).requestUpdate(GlucoseTileService::class.java) }
        runCatching {
            ComplicationDataSourceUpdateRequester.create(
                context, ComponentName(context, NextReminderComplicationService::class.java)
            ).requestUpdateAll()
        }
    }
}

private object DataLayerQueue : DiaryQueue {
    private fun uri(path: String): Uri = Uri.Builder().scheme(PutDataRequest.WEAR_URI_SCHEME).path(path).build()

    override suspend fun put(context: Context, entry: WearDiaryEntry): Boolean {
        val request = PutDataMapRequest.create("${WearPaths.DIARY_ENTRY}/${entry.uuid}").apply {
            entry.toMap().forEach { (k, v) ->
                when (v) {
                    is Int -> dataMap.putInt(k, v)
                    is Long -> dataMap.putLong(k, v)
                    is String -> dataMap.putString(k, v)
                }
            }
        }.asPutDataRequest().setUrgent()
        Wearable.getDataClient(context).putDataItem(request).await()
        return true
    }

    override suspend fun waiting(context: Context): Set<String> {
        val items = Wearable.getDataClient(context).getDataItems(uri(WearPaths.DIARY_ENTRY), DataClient.FILTER_PREFIX).await()
        return try { items.mapNotNull { it.uri.lastPathSegment }.toSet() } finally { items.release() }
    }

    override suspend fun dropRefusal(context: Context, uuid: String) {
        Wearable.getDataClient(context).deleteDataItems(uri("${WearPaths.DIARY_REFUSED}/$uuid")).await()
    }
}
