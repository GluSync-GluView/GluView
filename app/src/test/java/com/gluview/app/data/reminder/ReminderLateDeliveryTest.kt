package com.gluview.app.data.reminder

import android.app.AlarmManager
import android.app.Application
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.gluview.app.data.local.AppDatabase
import com.gluview.app.data.local.entity.ReminderEntity
import com.gluview.app.service.ReminderAlarmReceiver
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.time.LocalDateTime
import java.time.ZoneId

/** Lembrete que venceu com o celular desligado, e o adiamento que o reinício apagava. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class ReminderLateDeliveryTest {
    private val context: Application = ApplicationProvider.getApplicationContext()
    private lateinit var db: AppDatabase
    private lateinit var scheduler: ReminderScheduler
    private fun at(h: Int, m: Int = 0, day: Int = 10) = LocalDateTime.of(2026, 12, day, h, m).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
    private val eight = ReminderEntity(id = 1, title = "Basal", kind = "insulin", timesCsv = "480") // 08:00

    @Before fun setUp() {
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).allowMainThreadQueries().build()
        scheduler = ReminderScheduler(context, db.reminderDao())
        runBlocking { db.reminderDao().upsert(eight) }
        scheduler.schedule(eight, at(7))
    }

    @After fun tearDown() = db.close()

    /** O Android esquece os alarmes ao desligar; o app remarca quando o celular liga. */
    private fun restart(now: Long): List<ReminderScheduler.Missed> {
        val alarms = shadowOf(context.getSystemService(AlarmManager::class.java))
        alarms.scheduledAlarms.toList().forEach { context.getSystemService(AlarmManager::class.java).cancel(it.operation!!) }
        return runBlocking { ReminderScheduler(context, db.reminderDao()).rescheduleAll(now) }
    }

    private fun marked(): Map<String?, Long> = shadowOf(context.getSystemService(AlarmManager::class.java)).scheduledAlarms
        .associate { shadowOf(it.operation).savedIntent.action to it.triggerAtMs }

    @Test fun `vencido ha pouco e entregue uma vez, e o proximo fica marcado`() {
        assertEquals(listOf(at(8)), restart(at(8, 40)).map { it.scheduledAt })
        assertEquals(at(8, day = 11), marked()[ReminderAlarmReceiver.ACTION_FIRE])
        assertEquals("a segunda conferencia nao entrega de novo", 0, restart(at(8, 41)).size)
    }

    @Test fun `vencido ha muito tempo, ou ainda por vencer, nao e entregue`() {
        assertEquals(0, restart(at(7, 30)).size)
        assertEquals(at(8), marked()[ReminderAlarmReceiver.ACTION_FIRE])
        assertEquals(0, restart(at(13)).size)
    }

    @Test fun `o alarme que faz o app nascer nao toca em dobro`() {
        // O alarme das 8h acorda o app: a remarcação da abertura entrega antes do receptor.
        assertEquals(1, restart(at(8) + 300).size)
        assertFalse(scheduler.claim(1, at(8), snooze = false))
        // Na ordem contrária, o receptor entrega e a remarcação não acha nada.
        scheduler.schedule(eight, at(7, day = 11))
        assertTrue(scheduler.claim(1, at(8, day = 11), snooze = false))
        scheduler.schedule(eight, at(8, day = 11))
        assertEquals(0, restart(at(8, 1, day = 11)).size)
    }

    @Test fun `adiamento sobrevive ao reinicio, e o vencido e entregue`() {
        assertTrue(scheduler.claim(1, at(8), snooze = false)); scheduler.schedule(eight, at(8))
        scheduler.snooze(1, at(8), 30, now = at(8, 5))
        assertEquals(0, restart(at(8, 10)).size)
        assertEquals(at(8, 35), marked()[ReminderAlarmReceiver.ACTION_SNOOZED])
        val missed = restart(at(8, 50)).single()
        assertEquals(at(8) to at(8, 35), missed.scheduledAt to missed.dueMs)
        assertFalse("ja entregue", scheduler.claim(1, at(8), snooze = true))
    }

    @Test fun `adiado numa versao anterior, sem marca, toca uma vez`() {
        assertTrue(scheduler.claim(1, at(8), snooze = true))
        assertFalse(scheduler.claim(1, at(8), snooze = true))
        scheduler.snooze(1, at(8), 30, now = at(8, 35))
        assertTrue("adiado de novo", scheduler.claim(1, at(8), snooze = true))
    }

    @Test fun `desligado ou apagado nao deixa nada para entregar`() {
        runBlocking { db.reminderDao().upsert(eight.copy(enabled = false)) }
        assertEquals(0, restart(at(8, 10)).size)
        scheduler.schedule(eight, at(7)); scheduler.cancel(1)
        assertEquals(0, marked().size)
    }
}
