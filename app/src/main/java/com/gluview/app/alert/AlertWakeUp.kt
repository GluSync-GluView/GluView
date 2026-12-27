package com.gluview.app.alert

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import com.gluview.app.data.repository.GlucoseRepository
import com.gluview.app.data.sensor.SensorWarmupState
import com.gluview.app.mirror.MirrorManager
import com.gluview.app.service.GluSyncService
import com.gluview.app.service.SourceHeartbeat
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.android.AndroidEntryPoint
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Acorda o celular na hora do próximo aviso com prazo (repetição, ligação, fim da soneca, "Sem sinal").
 * O `delay()` das corrotinas para enquanto o processador dorme: sem isto, a repetição de 10 min podia
 * sair muito depois. É um horário só: o mais próximo.
 */
interface AlertWakeUp {
    fun at(atMs: Long, slot: WakeUpSlot = WakeUpSlot.GLUCOSE)
    fun cancel(slot: WakeUpSlot = WakeUpSlot.GLUCOSE)
}

/** Quem pediu para acordar: cada um tem o seu horário, sem apagar o do outro. */
enum class WakeUpSlot(internal val requestCode: Int) { GLUCOSE(49_001), MIRROR(49_002), SOURCE(49_003) }

@Singleton
class AlertWakeUpAlarm @Inject constructor(@ApplicationContext private val context: Context) : AlertWakeUp {
    private val alarms: AlarmManager? get() = context.getSystemService(AlarmManager::class.java)

    private fun pending(slot: WakeUpSlot): PendingIntent =
        PendingIntent.getBroadcast(context, slot.requestCode, Intent(context, AlertWakeUpReceiver::class.java).setAction(slot.name),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)

    /** Exato quando a pessoa liberou "Alarmes e lembretes"; senão o Android pode atrasar alguns minutos. */
    override fun at(atMs: Long, slot: WakeUpSlot) {
        val am = alarms ?: return
        val pending = pending(slot)
        val exact = Build.VERSION.SDK_INT < Build.VERSION_CODES.S || am.canScheduleExactAlarms()
        runCatching {
            if (exact) am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, atMs, pending)
            else am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, atMs, pending)
        }.onFailure { runCatching { am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, atMs, pending) } }
    }

    override fun cancel(slot: WakeUpSlot) { runCatching { alarms?.cancel(pending(slot)) } }
}

@Module
@InstallIn(SingletonComponent::class)
abstract class AlertWakeUpModule {
    @Binds abstract fun bind(alarm: AlertWakeUpAlarm): AlertWakeUp
}

/** Chegou a hora marcada em [AlertWakeUpAlarm]. Não exportado: só o PendingIntent do próprio app chega aqui. */
@AndroidEntryPoint
class AlertWakeUpReceiver : BroadcastReceiver() {
    @Inject lateinit var alerts: AlertManager
    @Inject lateinit var repository: GlucoseRepository
    @Inject lateinit var warmup: SensorWarmupState
    @Inject lateinit var mirror: MirrorManager
    @Inject lateinit var heartbeat: SourceHeartbeat

    override fun onReceive(context: Context, intent: Intent) {
        // goAsync segura o celular acordado até terminar; o Android dá ~10 s.
        val result = goAsync()
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            try {
                if (intent.action == WakeUpSlot.MIRROR.name) { withTimeoutOrNull(MAX_MS) { mirror.checkAlerts() }; return@launch }
                val source = intent.action == WakeUpSlot.SOURCE.name
                // O processo morreu com o serviço no ar: o alarme exato é uma das poucas horas em que o Android
                // deixa religá-lo daqui. Recusado, o vigia de 15 min tenta de novo.
                if (source && withTimeoutOrNull(SOURCE_MS) { heartbeat.beat() } == false)
                    runCatching { context.startForegroundService(Intent(context, GluSyncService::class.java)) }
                // Com prazo próprio: a fonte lenta não pode pular a conferência dos alertas.
                withTimeoutOrNull(if (source) MAX_MS - SOURCE_MS else MAX_MS) { alerts.checkNow(repository.latest(), warmup.isWarmingUp()) }
            } catch (_: Exception) {
                // O serviço confere tudo de novo no próximo minuto.
            } finally { result.finish() }
        }
    }

    private companion object {
        const val MAX_MS = 9_000L
        const val SOURCE_MS = 7_000L
    }
}
