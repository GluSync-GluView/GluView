package com.gluview.app.wear

import android.content.Context
import android.net.Uri
import android.util.Log
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.gluview.app.R
import com.gluview.app.data.datastore.AppPreferences
import com.gluview.app.data.diary.DiaryRepository
import com.gluview.app.data.diary.FoodRepository
import com.gluview.app.data.local.dao.AlertLogDao
import com.gluview.app.data.local.dao.ReminderDao
import com.gluview.app.data.local.entity.EventLogEntity
import com.gluview.app.data.reminder.ReminderKind
import com.gluview.app.data.reminder.ReminderRepository
import com.gluview.app.data.reminder.ReminderSchedule
import com.gluview.app.domain.model.SensorRangeMark
import com.gluview.app.util.GlucoseUnit
import com.gluview.app.util.TimeFormat
import com.gluview.app.util.formatTime
import com.gluview.app.util.withAppLanguage
import com.gluview.wear.contract.SnapshotUnit
import com.gluview.wear.contract.WearDayInfo
import com.gluview.wear.contract.WearDiaryEntry
import com.gluview.wear.contract.WearDiaryFate
import com.gluview.wear.contract.WearDiaryLimits
import com.gluview.wear.contract.WearOwner
import com.gluview.wear.contract.WearPaths
import com.gluview.wear.contract.WearTokenRefusal
import com.google.android.gms.wearable.CapabilityClient
import com.google.android.gms.wearable.DataClient
import com.google.android.gms.wearable.DataEvent
import com.google.android.gms.wearable.DataEventBuffer
import com.google.android.gms.wearable.DataItem
import com.google.android.gms.wearable.DataMap
import com.google.android.gms.wearable.DataMapItem
import com.google.android.gms.wearable.PutDataMapRequest
import com.google.android.gms.wearable.PutDataRequest
import com.google.android.gms.wearable.Wearable
import com.google.android.gms.wearable.WearableListenerService
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.AndroidEntryPoint
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withTimeoutOrNull
import java.time.LocalDate
import java.time.ZoneId
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Diário e lembretes no relógio — lado do celular (plano 17, Fase 4).
 *
 * - [publishDayInfo]: manda ao relógio o resumo do dia, o próximo lembrete, os avisos de hoje e os
 *   cadastros (insulinas e favoritas) que os seletores do relógio usam.
 * - [receiveAll]: grava no diário (no aparelho — GluView first) o que foi registrado no relógio.
 * - [recoverPending]: o mesmo com o que ficou na fila (o app fechou no meio, o registro era de outra conta).
 *
 * Melhor esforço: sem Play Services ou sem relógio, nada quebra no celular.
 */
@Singleton
class WearDiaryBridge @Inject constructor(
    @ApplicationContext private val context: Context,
    private val preferences: AppPreferences,
    private val diary: DiaryRepository,
    private val foods: FoodRepository,
    private val reminders: ReminderDao,
    private val alerts: AlertLogDao,
) {
    private val tag = "WearDiary"
    private val receiving = Mutex()
    /** Último resumo mandado neste processo. */
    @Volatile private var published: WearDayInfo? = null
    /** uuids já gravados: um registro que a pessoa apagou logo depois não volta se o relógio o mandar de novo. */
    private val done by lazy { context.getSharedPreferences("gluview_wear_diary_done", Context.MODE_PRIVATE) }

    suspend fun buildDayInfo(now: Long = System.currentTimeMillis()): WearDayInfo {
        val zone = ZoneId.systemDefault()
        val today = LocalDate.now(zone)
        val res = context.withAppLanguage(preferences.appLanguage.first())
        val tf = TimeFormat.fromString(preferences.timeFormat.first())
        val unit = GlucoseUnit.fromString(preferences.glucoseUnit.first())
        val summary = diary.observeDaySummary(today, zone).first()
        val next = reminders.getEnabled()
            .mapNotNull { r -> ReminderSchedule.nextTrigger(r, now, zone)?.let { r to it } }
            .minByOrNull { it.second }
        val startOfDay = DiaryRepository.dayBounds(today, zone).first
        val notices = alerts.getFrom(startOfDay).map { a ->
            val what = when {
                a.kind != "glucose" -> a.title ?: res.getString(R.string.wear_notice_generic)
                else -> res.getString(R.string.wear_notice_glucose, zoneLabel(res, a.zone), glucoseText(a.sgvMgDl, a.message, unit))
            }
            formatTime(a.triggeredAt, tf, zone) + " · " + what
        }
        return WearDayInfo(
            carbsG = summary.carbsG,
            rapidU = summary.rapidU + summary.mixedU,
            basalU = summary.basalU,
            nextReminderTitle = next?.first?.let { it.title.ifBlank { kindLabel(res, it.kind) } } ?: "",
            nextReminderAtMs = next?.second ?: 0L,
            notices = notices,
            insulins = diary.observeInsulins().first().map { WearDayInfo.WearItem(it.uuid, it.name, it.kind) },
            favorites = foods.observeFavorites().first().filter { WearDiaryLimits.valid("meal", it.carbsG) }.take(10).map {
                WearDayInfo.WearItem(it.uuid, it.name, carbsText(it.carbsG))
            },
            updatedAtMs = now,
            unit = if (unit == GlucoseUnit.MMOL_L) SnapshotUnit.MMOL_L else SnapshotUnit.MG_DL,
        )
    }

    suspend fun publishDayInfo() {
        if (com.gluview.app.demo.DemoMode.active) return // Plano 24, P5: nada sai do aparelho na demonstração.
        runCatching {
            // Fora da conta, o diário guardado aqui ainda é o de quem saiu: não volta para o relógio.
            val owner = preferences.wearSource().owner.takeIf { it != WearOwner.NOBODY } ?: run { published = null; return }
            val info = buildDayInfo().copy(owner = owner)
            if (!WearDayInfo.worthSending(published, info) || !hasWatch()) return
            val request = PutDataMapRequest.create(WearPaths.DAY_INFO).apply {
                info.toMap().forEach { (k, v) ->
                    when (v) {
                        is Int -> dataMap.putInt(k, v)
                        is Long -> dataMap.putLong(k, v)
                        is String -> dataMap.putString(k, v)
                    }
                }
            }.asPutDataRequest().setUrgent()
            withTimeoutOrNull(LIMIT_MS) { Wearable.getDataClient(context).putDataItem(request).await() } ?: error("sem resposta do Data Layer")
            published = info
        }.onFailure { Log.i(tag, "Resumo do dia não enviado ao relógio: ${it.message}") }
    }

    /** Algum relógio com o GluView já pareado, mesmo longe agora (o Data Layer entrega na volta)? Na dúvida, sim. */
    private suspend fun hasWatch(): Boolean {
        val known = withTimeoutOrNull(LIMIT_MS) { Wearable.getCapabilityClient(context).getCapability(WearPaths.CAPABILITY, CapabilityClient.FILTER_ALL).await() }
            ?: return true
        // A capacidade pode vir vazia com o relógio conectado (visto no par de emuladores).
        return known.nodes.isNotEmpty() || withTimeoutOrNull(LIMIT_MS) { Wearable.getNodeClient(context).connectedNodes.await() }?.isEmpty() != true
    }

    /** Um registro na fila do relógio, como veio. */
    class WatchItem(val map: Map<String, Any?>, val node: String?, val uri: Uri)

    /** Lê de novo a fila inteira: o Data Layer só avisa uma vez, e o app pode ter fechado antes de gravar. */
    suspend fun recoverPending() {
        if (com.gluview.app.demo.DemoMode.active) return
        runCatching {
            val uri = Uri.Builder().scheme(PutDataRequest.WEAR_URI_SCHEME).path(WearPaths.DIARY_ENTRY).build()
            val items = withTimeoutOrNull(LIMIT_MS) { Wearable.getDataClient(context).getDataItems(uri, DataClient.FILTER_PREFIX).await() } ?: return
            val waiting = try { items.map { it.toWatchItem() } } finally { items.release() }
            if (waiting.isNotEmpty()) receiveAll(waiting)
        }.onFailure { Log.i(tag, "Fila do relógio não lida: ${it.message}") }
    }

    /** Cada registro por si: um que falhe ou demore não segura os outros, e fica na fila para a próxima vez. */
    suspend fun receiveAll(items: List<WatchItem>) = receiving.withLock {
        items.forEach { item ->
            runCatching { withTimeoutOrNull(ITEM_LIMIT_MS) { receive(item) } ?: error("demorou") }
                .onFailure { Log.w(tag, "Registro do relógio ${item.uri.lastPathSegment} ficou na fila: ${it.message}") }
        }
        publishDayInfo()
    }

    private suspend fun receive(item: WatchItem) {
        val entry = WearDiaryEntry.fromMap(item.map)
        when (WearDiaryFate.of(entry, preferences.wearSource().owner, System.currentTimeMillis())) {
            WearDiaryFate.SAVE -> save(entry!!, item)
            WearDiaryFate.WAIT -> Log.i(tag, "Registro do relógio é de outra conta: espera na fila")
            WearDiaryFate.REFUSE -> refuse(item)
        }
    }

    /** O relógio fica sabendo que este não entrou. Só sai da fila depois de o aviso estar no Data Layer. */
    private suspend fun refuse(item: WatchItem) {
        val uuid = item.uri.lastPathSegment ?: return
        Log.w(tag, "Registro do relógio recusado: $uuid ${item.map}")
        val request = PutDataMapRequest.create("${WearPaths.DIARY_REFUSED}/$uuid").apply {
            item.map.forEach { (k, v) ->
                when (v) {
                    is Int -> dataMap.putInt(k, v)
                    is Long -> dataMap.putLong(k, v)
                    is String -> dataMap.putString(k, v)
                }
            }
        }.asPutDataRequest().setUrgent()
        Wearable.getDataClient(context).putDataItem(request).await()
        Wearable.getDataClient(context).deleteDataItems(item.uri).await()
    }

    /** Registro vindo do relógio → diário do celular (sem duplicar: o uuid é o do relógio). */
    private suspend fun save(entry: WearDiaryEntry, item: WatchItem) {
        if (!done.contains(entry.uuid) && diary.getByUuid(entry.uuid) == null) {
            val res = context.withAppLanguage(preferences.appLanguage.first())
            diary.save(
                EventLogEntity(
                    uuid = entry.uuid, occurredAt = entry.occurredAtMs, type = entry.type, value = entry.value,
                    subtype = entry.subtype, itemName = entry.itemName, source = SOURCE_WATCH,
                    notes = res.getString(R.string.wear_from_watch), kcal = 0.0,
                )
            )
            if (entry.favoriteUuid.isNotBlank()) foods.markFavoriteUsed(entry.favoriteUuid)
        }
        remember(entry.uuid)
        runCatching { withTimeoutOrNull(LIMIT_MS) { Wearable.getDataClient(context).deleteDataItems(item.uri).await() } }
        if (item.node != null) runCatching {
            withTimeoutOrNull(LIMIT_MS) { Wearable.getMessageClient(context).sendMessage(item.node, WearPaths.DIARY_ACK, entry.uuid.toByteArray()).await() }
        }
    }

    private fun remember(uuid: String) {
        if (done.contains(uuid)) return
        val old = done.all.entries.sortedBy { it.value as? Long ?: 0L }.dropLast(DONE_MAX - 1)
        done.edit().apply { old.forEach { remove(it.key) }; putLong(uuid, System.currentTimeMillis()) }.apply()
    }

    companion object {
        const val SOURCE_WATCH = "watch"
        private const val LIMIT_MS = 5_000L
        private const val ITEM_LIMIT_MS = 15_000L
        private const val DONE_MAX = 200

        /** Glicemia do aviso na unidade escolhida; "LO"/"HI" ([mark]) quando o sensor não mediu um número. */
        fun glucoseText(mgdl: Double, mark: String?, unit: GlucoseUnit): String =
            mark?.takeIf { m -> SensorRangeMark.entries.any { it.label == m } } ?: with(unit) { mgdl.toDisplay() }

        /** Carboidrato da favorita como está no celular (12,5 g não vira 13 g), com ponto e sem zero sobrando. */
        fun carbsText(carbsG: Double): String =
            java.math.BigDecimal.valueOf(carbsG).setScale(1, java.math.RoundingMode.HALF_UP).stripTrailingZeros().toPlainString()

        fun zoneLabel(res: Context, zone: String): String = res.getString(when (zone) {
            "URGENT_LOW" -> R.string.zone_urgent_low
            "LOW" -> R.string.zone_low
            "HIGH" -> R.string.zone_high
            "URGENT_HIGH" -> R.string.zone_urgent_high
            "QUICK_DROP" -> R.string.zone_quick_drop
            "STALE" -> R.string.zone_stale
            "PREDICTIVE" -> R.string.wear_notice_predictive
            else -> R.string.zone_in_range
        })

        fun kindLabel(res: Context, kind: String): String = res.getString(when (ReminderKind.of(kind)) {
            ReminderKind.MEASURE -> R.string.reminder_kind_measure
            ReminderKind.INSULIN -> R.string.reminder_kind_insulin
            ReminderKind.MEDICATION -> R.string.reminder_kind_medication
            ReminderKind.BASAL_CHECK -> R.string.reminder_kind_basal_check
            ReminderKind.CUSTOM -> R.string.reminder_kind_custom
        })
    }
}

/** Junta pedidos de "atualizar o relógio" em um envio só, alguns segundos depois. */
@Singleton
class WearDaySync @Inject constructor(@ApplicationContext private val context: Context) {
    fun request(delaySeconds: Long = 3) {
        if (com.gluview.app.demo.DemoMode.active) return // Plano 24, P5: nada sai do aparelho na demonstração.
        runCatching {
            WorkManager.getInstance(context).enqueueUniqueWork(
                "wear_day_info", ExistingWorkPolicy.REPLACE,
                OneTimeWorkRequestBuilder<WearDayWorker>().setInitialDelay(delaySeconds, TimeUnit.SECONDS).build()
            )
        }
    }
}

class WearDayWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {
    @EntryPoint
    @InstallIn(SingletonComponent::class)
    interface Deps { fun bridge(): WearDiaryBridge }

    override suspend fun doWork(): Result {
        val bridge = EntryPointAccessors.fromApplication(applicationContext, Deps::class.java).bridge()
        // Roda ao abrir o app e de 5 em 5 min com leitura: pega também o que o relógio mandou e não foi gravado.
        bridge.recoverPending()
        bridge.publishDayInfo()
        return Result.success()
    }
}

/** Recebe do relógio os registros do diário (o Play Services acorda o app para isto). */
@AndroidEntryPoint
class WearDiaryListenerService : WearableListenerService() {
    @Inject lateinit var bridge: WearDiaryBridge
    @Inject lateinit var wearBridge: WearBridge

    override fun onDataChanged(events: DataEventBuffer) {
        val changed = events.filter { it.type == DataEvent.TYPE_CHANGED }.map { it.dataItem.toWatchItem() }
        val items = changed.filter { it.uri.path?.startsWith(WearPaths.DIARY_ENTRY) == true }
        val refusal = changed.filter { it.uri.path == WearPaths.TOKEN_REFUSED }.firstNotNullOfOrNull { WearTokenRefusal.fromMap(it.map) }
        if (items.isEmpty() && refusal == null) return
        // O que não couber no tempo continua na fila: WearDayWorker lê de novo.
        runBlocking {
            withTimeoutOrNull(20_000) {
                if (items.isNotEmpty()) bridge.receiveAll(items)
                refusal?.let { wearBridge.onCredentialRefused(it) }
            }
        }
    }
}

/** Item ilegível vira mapa vazio: é recusado com aviso, em vez de derrubar os outros. */
private fun DataItem.toWatchItem() = WearDiaryBridge.WatchItem(
    runCatching { DataMapItem.fromDataItem(this).dataMap.toPlain() }.getOrDefault(emptyMap()), uri.host, uri)

private fun DataMap.toPlain(): Map<String, Any?> = keySet().associateWith { key ->
    @Suppress("DEPRECATION")
    when (val v = get<Any?>(key)) {
        is Int, is Long, is Boolean, is String -> v
        else -> null
    }
}
