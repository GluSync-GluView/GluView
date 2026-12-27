package com.gluview.app.data.reminder

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import com.gluview.app.data.local.dao.ReminderDao
import com.gluview.app.data.local.entity.ReminderEntity
import com.gluview.app.service.ReminderAlarmReceiver
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Põe os lembretes no AlarmManager (F2.1). Exato quando o Android deixa
 * ([AlarmManager.canScheduleExactAlarms]); senão `setAndAllowWhileIdle`, que pode atrasar alguns
 * minutos — a tela avisa. Decisão D3: SCHEDULE_EXACT_ALARM (a Play reserva USE_EXACT_ALARM a apps
 * de despertador e calendário).
 */
@Singleton
class ReminderScheduler @Inject constructor(
    @ApplicationContext private val context: Context,
    private val dao: ReminderDao
) {
    private val alarms: AlarmManager get() = context.getSystemService(AlarmManager::class.java)

    fun canScheduleExact(): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.S || alarms.canScheduleExactAlarms()

    /**
     * O que está marcado no Android e ainda não tocou: o horário de cada lembrete e o adiamento. O Android esquece
     * os alarmes ao reiniciar, e sem isto o que venceu com o celular desligado era trocado pelo seguinte.
     */
    private val marks by lazy { context.getSharedPreferences("reminder_alarms", Context.MODE_PRIVATE) }

    /** Lembrete que venceu e não tocou. [dueMs]: a hora em que devia (a do adiamento, se foi adiado). */
    data class Missed(val reminder: ReminderEntity, val scheduledAt: Long, val dueMs: Long)

    /**
     * Remarca todos (boot, atualização do app, mudança de hora/fuso, permissão concedida), com os adiamentos.
     * Devolve os que venceram há pouco sem tocar: quem chama entrega.
     */
    suspend fun rescheduleAll(now: Long = System.currentTimeMillis()): List<Missed> =
        dao.getAll().mapNotNull { reschedule(it, now) }

    @Synchronized
    private fun reschedule(r: ReminderEntity, now: Long): Missed? {
        val due = marks.getLong(nextKey(r.id), 0L).takeIf { it > 0L }
        val snoozed = snoozeOf(r.id)
        schedule(r, now)
        if (!r.enabled) return null
        if (snoozed != null) {
            if (snoozed.dueMs > now) setAlarm(snoozed.dueMs, pending(r.id, snoozed.scheduledAt, snooze = true))
            else marks.edit().remove(snoozeKey(r.id)).putLong(snoozeDoneKey(r.id), snoozed.scheduledAt).apply()
        }
        // Vencidos os dois, um aviso só: o mais recente.
        return listOfNotNull(due?.let { Missed(r, it, it) }, snoozed?.let { Missed(r, it.scheduledAt, it.dueMs) })
            .filter { ReminderSchedule.isWorthDelivering(it.dueMs, now) }.maxByOrNull { it.dueMs }
    }

    /**
     * O alarme do Android chegou. false = este disparo já foi entregue por [rescheduleAll], que roda quando o app
     * nasce — e quem faz o app nascer costuma ser o próprio alarme.
     */
    @Synchronized
    fun claim(reminderId: Long, scheduledAt: Long, snooze: Boolean): Boolean {
        if (snooze) {
            // Sem marca: adiado numa versão anterior do app, a não ser que a remarcação já o tenha entregado.
            val marked = snoozeOf(reminderId)?.scheduledAt
            if (marked != null && marked != scheduledAt) return false
            if (marked == null && marks.getLong(snoozeDoneKey(reminderId), 0L) == scheduledAt) return false
            marks.edit().remove(snoozeKey(reminderId)).putLong(snoozeDoneKey(reminderId), scheduledAt).apply()
            return true
        }
        val key = nextKey(reminderId)
        // Sem marca: alarme posto por uma versão anterior do app.
        if (marks.getLong(key, scheduledAt) != scheduledAt) return false
        marks.edit().remove(key).apply()
        return true
    }

    /** Agenda o próximo disparo (ou cancela, se desligado/sem horário). */
    @Synchronized
    fun schedule(r: ReminderEntity, now: Long = System.currentTimeMillis()) {
        val next = ReminderSchedule.nextTrigger(r, now)
        if (next == null) { cancel(r.id); return }
        marks.edit().putLong(nextKey(r.id), next).apply()
        setAlarm(next, pending(r.id, next, snooze = false))
    }

    /** Adiar: um disparo avulso daqui a [minutes] (não mexe no próximo horário normal). */
    @Synchronized
    fun snooze(reminderId: Long, scheduledAt: Long, minutes: Int, now: Long = System.currentTimeMillis()) {
        val at = now + minutes * 60_000L
        marks.edit().putString(snoozeKey(reminderId), "$scheduledAt,$at").remove(snoozeDoneKey(reminderId)).apply()
        setAlarm(at, pending(reminderId, scheduledAt, snooze = true))
    }

    @Synchronized
    fun cancel(reminderId: Long) {
        marks.edit().remove(nextKey(reminderId)).remove(snoozeKey(reminderId)).remove(snoozeDoneKey(reminderId)).apply()
        alarms.cancel(pending(reminderId, 0, snooze = false))
        alarms.cancel(pending(reminderId, 0, snooze = true))
    }

    private class Snoozed(val scheduledAt: Long, val dueMs: Long)

    private fun snoozeOf(id: Long): Snoozed? = marks.getString(snoozeKey(id), null)?.split(',')?.mapNotNull { it.toLongOrNull() }
        ?.takeIf { it.size == 2 }?.let { (scheduled, due) -> Snoozed(scheduled, due) }

    private fun nextKey(id: Long) = "next_$id"
    private fun snoozeKey(id: Long) = "snooze_$id"
    private fun snoozeDoneKey(id: Long) = "snooze_done_$id"

    private fun setAlarm(at: Long, pi: PendingIntent) {
        try {
            if (canScheduleExact()) alarms.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi)
            else alarms.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi)
        } catch (_: SecurityException) {
            alarms.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi)
        }
    }

    private fun pending(reminderId: Long, scheduledAt: Long, snooze: Boolean): PendingIntent {
        val intent = Intent(context, ReminderAlarmReceiver::class.java)
            .setAction(if (snooze) ReminderAlarmReceiver.ACTION_SNOOZED else ReminderAlarmReceiver.ACTION_FIRE)
            .putExtra(ReminderAlarmReceiver.EXTRA_ID, reminderId)
            .putExtra(ReminderAlarmReceiver.EXTRA_SCHEDULED_AT, scheduledAt)
        val code = requestCode(reminderId, snooze)
        return PendingIntent.getBroadcast(context, code, intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
    }

    companion object {
        fun requestCode(reminderId: Long, snooze: Boolean): Int = (reminderId * 2 + if (snooze) 1 else 0).toInt() + 50_000
    }
}
