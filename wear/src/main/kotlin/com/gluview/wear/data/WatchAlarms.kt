package com.gluview.wear.data

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.os.Build
import android.util.Log
import com.gluview.wear.R
import com.gluview.wear.contract.SnapshotZone
import com.gluview.wear.contract.WatchFaceSnapshot
import com.gluview.wear.contract.WearAlarmConfig
import com.gluview.wear.contract.WearAlarmRules
import com.gluview.wear.contract.WearAlert
import com.gluview.wear.ui.Display
import com.google.android.gms.wearable.Wearable
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withTimeoutOrNull
import java.util.Calendar

/**
 * Avisos do próprio relógio (beta): "sem leitura" e, com o celular longe, baixa e alta pela nuvem.
 * As decisões ficam em [WearAlarmRules]; aqui só se lê o estado, busca, avisa e marca a próxima hora.
 */
object WatchAlarms {
    private const val TAG = "GluViewWear"
    private const val REQUEST = 7201
    /** Depois de ligar o relógio, tempo para o celular reconectar antes de concluir que sumiu. */
    private const val BOOT_GRACE_MS = 5 * 60_000L
    /** O sistema dá uns 10 s ao receptor: a busca na nuvem não pode segurar o aviso. */
    private const val FETCH_LIMIT_MS = 6_000L

    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private val mutex = Mutex()

    /** Leitura nova do celular: some o "sem leitura" e recomeça a contagem. */
    fun onPhoneReading(context: Context, s: WatchFaceSnapshot) {
        val now = System.currentTimeMillis()
        val cfg = AlarmStore.config(context)
        AlarmStore.update(context) { WearAlarmRules.afterReading(cfg, s, it, now).copy(cloudFailures = 0) }
        if (!s.isStale(now)) AlertNotifier.cancel(context, AlertNotifier.ID_NO_SIGNAL)
        AlertNotifier.cancel(context, AlertNotifier.ID_LOW_HIGH)
        dropPhoneAlertIfOver(context, s, now)
        scheduleNext(context, now, phoneNear = true)
    }

    /** O alerta que veio do celular também sai da tela quando a leitura nova mostra que já passou. */
    internal fun dropPhoneAlertIfOver(context: Context, s: WatchFaceSnapshot, now: Long) {
        if (!WearAlarmRules.phoneAlertOver(AlarmStore.state(context), s, now)) return
        AlertNotifier.cancel(context, AlertNotifier.ID_PHONE)
        AlarmStore.update(context) { it.copy(phoneAlertKind = null, phoneAlertAtMs = 0L) }
    }

    /** [shown] = a notificação do alerta está na tela deste relógio (e não só espelhada pelo sistema). */
    fun onPhoneAlerted(context: Context, kind: String, shown: Boolean = false) {
        val now = System.currentTimeMillis()
        AlarmStore.update(context) { state ->
            WearAlarmRules.afterPhoneAlert(kind, state, now).let { if (shown) it.copy(phoneAlertKind = kind, phoneAlertAtMs = now) else it }
        }
        // O "sem sinal" do celular chega aqui: o mostrador, o tile e as complicações são refeitos na hora.
        SnapshotStore.refreshSurfaces(context)
        scheduleNext(context, now, phoneNear = true)
    }

    fun onConfig(context: Context, config: WearAlarmConfig) {
        AlarmStore.saveConfig(context, config)
        if (System.currentTimeMillis() < config.silencedUntilMs || !config.anyOn) {
            AlertNotifier.cancel(context, AlertNotifier.ID_NO_SIGNAL)
            AlertNotifier.cancel(context, AlertNotifier.ID_LOW_HIGH)
        }
        scheduleNext(context, System.currentTimeMillis(), phoneNear = true)
        Log.i(TAG, "Avisos próprios: sem leitura=${config.noSignal}, baixa/alta=${config.lowHigh}")
    }

    /** Os dados passaram a ser de outra conta ou pessoa: some o que se avisou sobre a anterior. */
    fun onOwnerChanged(context: Context) {
        AlarmStore.resetState(context)
        for (id in listOf(AlertNotifier.ID_PHONE, AlertNotifier.ID_NO_SIGNAL, AlertNotifier.ID_LOW_HIGH, AlertNotifier.ID_ACCESS)) AlertNotifier.cancel(context, id)
        val now = System.currentTimeMillis()
        SnapshotStore.load(context)?.let { s -> AlarmStore.update(context) { WearAlarmRules.afterReading(AlarmStore.config(context), s, it, now) } }
        scheduleNext(context, now, phoneNear = true)
    }

    fun onBoot(context: Context) {
        if (AlarmStore.config(context)?.anyOn == true) schedule(context, System.currentTimeMillis() + BOOT_GRACE_MS)
    }

    /** Confere tudo agora. [fetch] = pode buscar na nuvem antes de avisar. */
    suspend fun check(context: Context, fetch: Boolean = true) = mutex.withLock {
        val cfg = AlarmStore.config(context)
        if (cfg == null || !cfg.anyOn) { cancelSchedule(context); return@withLock }
        val near = phoneNear(context)
        val start = System.currentTimeMillis()
        val before = SnapshotStore.load(context)
        val state = AlarmStore.state(context)

        val dueNoSignal = WearAlarmRules.noSignal(cfg, before, state, start).alarm
        // Também antes de dizer "sem leitura": se a nuvem tem uma leitura nova, o aviso seria falso.
        if (fetch && (dueNoSignal || WearAlarmRules.shouldFetch(cfg, before, near, start))) {
            when (fetchQuickly(context)) {
                CloudFetcher.Result.Updated, CloudFetcher.Result.NotNewer ->
                    AlarmStore.update(context) { it.copy(cloudFailures = 0, credentialWarned = false) }
                CloudFetcher.Result.NoToken -> {
                    val warn = cfg.lowHigh && !near && !state.credentialWarned
                    AlarmStore.update(context) { it.copy(cloudFailures = it.cloudFailures + 1, credentialWarned = it.credentialWarned || warn) }
                    if (warn) AlertNotifier.show(context, WearAlert(start, "INFO", context.getString(R.string.own_no_access_title),
                        context.getString(R.string.own_no_access_body), emptyList()), AlertNotifier.ID_ACCESS)
                }
                else -> {
                    AlarmStore.update(context) { it.copy(cloudFailures = it.cloudFailures + 1) }
                    CloudFetchWorker.whenOnline(context)
                }
            }
        }

        val now = System.currentTimeMillis()
        val last = SnapshotStore.load(context)
        if (last != null) dropPhoneAlertIfOver(context, last, now)
        lowHigh(context, cfg, last, now)
        if (WearAlarmRules.noSignal(cfg, last, AlarmStore.state(context), now).alarm && last != null) {
            AlarmStore.update(context) { it.copy(noSignalForMs = last.measuredAtMs) }
            AlertNotifier.show(context, WearAlert(now, WearAlarmConfig.KIND_STALE,
                Display.withSubject(last, context.getString(R.string.own_no_signal_title, last.ageMinutes(now))),
                context.getString(if (near) R.string.own_no_signal_near else R.string.own_no_signal_away),
                cfg.vibrations[WearAlarmConfig.KIND_STALE].orEmpty()), AlertNotifier.ID_NO_SIGNAL)
            Log.i(TAG, "Relógio avisou sem leitura (celular por perto=$near)")
            // Sem rede o trabalho periódico não roda: é aqui que o mostrador troca o número velho por "--".
            SnapshotStore.refreshSurfaces(context)
        }
        scheduleNext(context, now, near)
    }

    private fun lowHigh(context: Context, cfg: WearAlarmConfig, last: WatchFaceSnapshot?, now: Long) {
        if (last == null) return
        val state = AlarmStore.state(context)
        val zone = WearAlarmRules.lowHigh(cfg, last, state, now, Calendar.getInstance().get(Calendar.HOUR_OF_DAY))
        if (zone == null) {
            val after = AlarmStore.update(context) { WearAlarmRules.afterReading(cfg, last, it, now) }
            if (after.zone == null) AlertNotifier.cancel(context, AlertNotifier.ID_LOW_HIGH)
        } else {
            AlarmStore.update(context) { it.copy(zone = zone, zoneAtMs = now) }
            AlertNotifier.show(context, WearAlert(now, zone.name, Display.withSubject(last, context.getString(zoneTitle(zone))),
                context.getString(R.string.own_low_high_body, last.displayValue(now) + " " + Display.unitLabel(last) + " " + last.arrow(now),
                    Display.measuredTime(last)), cfg.vibrations[zone.name].orEmpty()), AlertNotifier.ID_LOW_HIGH)
            Log.i(TAG, "Relógio avisou ${zone.name} pela nuvem")
        }
        if (!last.isStale(now)) AlertNotifier.cancel(context, AlertNotifier.ID_NO_SIGNAL)
    }

    /** Linha da tela do relógio; null = avisos próprios desligados. */
    fun status(context: Context, now: Long): Int? {
        val cfg = AlarmStore.config(context)?.takeIf { it.anyOn } ?: return null
        return when {
            now < cfg.silencedUntilMs -> R.string.own_status_silenced
            Build.VERSION.SDK_INT >= 33 && context.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) !=
                android.content.pm.PackageManager.PERMISSION_GRANTED -> R.string.own_status_no_permission
            else -> R.string.own_status_on
        }
    }

    private fun zoneTitle(z: SnapshotZone): Int = when (z) {
        SnapshotZone.URGENT_LOW -> R.string.own_urgent_low
        SnapshotZone.LOW -> R.string.own_low
        SnapshotZone.HIGH -> R.string.own_high
        SnapshotZone.URGENT_HIGH -> R.string.own_urgent_high
        SnapshotZone.QUICK_DROP -> R.string.own_quick_drop
        SnapshotZone.NORMAL -> R.string.own_low
    }

    private suspend fun fetchQuickly(context: Context): CloudFetcher.Result {
        val online = context.getSystemService(ConnectivityManager::class.java)?.activeNetwork != null
        if (!online) return CloudFetcher.Result.Failed("sem rede")
        // Em outro escopo: a conexão bloqueante não obedece ao cancelamento, mas o aviso não espera por ela.
        val job = scope.async { CloudFetcher.fetch(context, connectTimeoutMs = 3_000, readTimeoutMs = 3_000) }
        return withTimeoutOrNull(FETCH_LIMIT_MS) { job.await() } ?: CloudFetcher.Result.Failed("demorou")
    }

    internal suspend fun phoneNear(context: Context): Boolean = runCatching {
        withTimeoutOrNull(1_500) { Wearable.getNodeClient(context).connectedNodes.await() }?.any { it.isNearby } == true
    }.getOrDefault(false)

    private fun scheduleNext(context: Context, now: Long, phoneNear: Boolean) {
        val cfg = AlarmStore.config(context)
        val state = AlarmStore.state(context)
        val last = SnapshotStore.load(context)
        val next = listOfNotNull(
            WearAlarmRules.noSignal(cfg, last, state, now).let { if (it.alarm) now + 1_000L else it.checkAtMs },
            WearAlarmRules.nextCloudCheck(cfg, last, state, phoneNear, now)
        ).minOrNull()
        if (next == null) cancelSchedule(context) else schedule(context, next)
    }

    private fun pending(context: Context) = PendingIntent.getBroadcast(context, REQUEST,
        Intent(context, WatchAlarmReceiver::class.java).setAction(WatchAlarmReceiver.ACTION_CHECK),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)

    private fun schedule(context: Context, atMs: Long) {
        val am = context.getSystemService(AlarmManager::class.java) ?: return
        runCatching {
            if (Build.VERSION.SDK_INT < 31 || am.canScheduleExactAlarms())
                am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, atMs, pending(context))
            else am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, atMs, pending(context))
        }.onFailure { Log.w(TAG, "Não marcou a próxima conferência: ${it.message}") }
    }

    private fun cancelSchedule(context: Context) {
        context.getSystemService(AlarmManager::class.java)?.cancel(pending(context))
    }

    internal fun launchCheck(context: Context, done: () -> Unit) {
        scope.launch {
            runCatching { check(context) }.onFailure { Log.w(TAG, "Conferência falhou: ${it.message}") }
            done()
        }
    }
}

/** Hora de conferir, relógio ligado ou app do relógio atualizado. */
class WatchAlarmReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            ACTION_CHECK -> { val p = goAsync(); WatchAlarms.launchCheck(context.applicationContext) { p.finish() } }
            Intent.ACTION_BOOT_COMPLETED, Intent.ACTION_MY_PACKAGE_REPLACED -> WatchAlarms.onBoot(context.applicationContext)
        }
    }

    companion object { const val ACTION_CHECK = "com.gluview.wear.CHECK_ALARMS" }
}
