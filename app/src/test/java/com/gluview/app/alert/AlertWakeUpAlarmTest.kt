package com.gluview.app.alert

import android.app.AlarmManager
import android.app.Application
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowAlarmManager

/** O que fica de fato marcado no AlarmManager. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class AlertWakeUpAlarmTest {
    private val context: Application = ApplicationProvider.getApplicationContext()
    private val wakeUp = AlertWakeUpAlarm(context)
    @Suppress("DEPRECATION")
    private fun marked() = shadowOf(context.getSystemService(AlarmManager::class.java)).scheduledAlarms.map { it.triggerAtTime }.sorted()

    @Test fun `cada um tem um horario so e nao apaga o do outro`() {
        wakeUp.at(1_000); wakeUp.at(2_000)
        assertEquals("remarcar troca o horário", listOf(2_000L), marked())
        wakeUp.at(3_000, WakeUpSlot.MIRROR)
        assertEquals(listOf(2_000L, 3_000L), marked())
        wakeUp.cancel()
        assertEquals(listOf(3_000L), marked())
        wakeUp.cancel(WakeUpSlot.MIRROR)
        assertEquals(emptyList<Long>(), marked())
    }

    @Test fun `sem permissao de alarme exato marca do mesmo jeito`() {
        ShadowAlarmManager.setCanScheduleExactAlarms(false)
        try {
            wakeUp.at(5_000)
            assertEquals(listOf(5_000L), marked())
        } finally { ShadowAlarmManager.setCanScheduleExactAlarms(true) }
    }
}
