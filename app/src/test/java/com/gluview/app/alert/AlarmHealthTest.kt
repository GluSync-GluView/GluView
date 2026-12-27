package com.gluview.app.alert

import com.gluview.app.data.datastore.SettingsRecovery
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Cada bloqueio aparece sozinho, na gravidade certa; e nenhum aparece quando está tudo certo. */
class AlarmHealthTest {

    private val ok = AlarmHealthState(alarmVolume = 0.6f, nowMs = 1_000_000L)
    private fun issues(s: AlarmHealthState) = AlarmHealth.evaluate(s)

    @Test fun `aparelho em ordem nao tem problema`() {
        assertEquals(emptyList<AlarmIssue>(), issues(ok))
        assertNull(AlarmHealth.homeNotice(issues(ok)))
    }

    @Test fun `cada problema isolado aparece so ele`() {
        fun ch(c: AlarmChannel, s: ChannelSound) = ok.copy(channels = mapOf(c to s))
        val cases = mapOf(
            AlarmIssue.NOTIFICATIONS_OFF to ok.copy(notificationsEnabled = false),
            AlarmIssue.LOUD_CHANNEL_OFF to ch(AlarmChannel.ALARM, ChannelSound.BLOCKED),
            AlarmIssue.URGENT_LOW_OFF to ok.copy(urgentLowEnabled = false),
            AlarmIssue.SETTINGS_RESTORED to ok.copy(settingsRecovery = SettingsRecovery.RESTORED),
            AlarmIssue.SETTINGS_LOST to ok.copy(settingsRecovery = SettingsRecovery.LOST),
            AlarmIssue.SERVICE_STOPPED to ok.copy(serviceRunning = false),
            AlarmIssue.ALARM_VOLUME_LOW to ok.copy(alarmVolume = 0f),
            AlarmIssue.DND_BLOCKING to ok.copy(urgentLowDnd = DndOutcome.SUPPRESSED),
            AlarmIssue.BACKGROUND_RESTRICTED to ok.copy(backgroundRestricted = true),
            AlarmIssue.ALERT_CHANNEL_OFF to ch(AlarmChannel.ALERT, ChannelSound.BLOCKED),
            AlarmIssue.CALL_NOT_ALLOWED to ok.copy(callAllowed = false),
            AlarmIssue.SMS_NOT_ALLOWED to ok.copy(smsAllowed = false),
            AlarmIssue.SMS_FAILED to ok.copy(smsFailed = true),
            AlarmIssue.CHANNEL_SILENT to ch(AlarmChannel.ALERT, ChannelSound.SILENT),
            AlarmIssue.BATTERY_OPTIMIZED to ok.copy(batteryExempt = false),
            AlarmIssue.EXACT_ALARM_OFF to ok.copy(exactAlarmsAllowed = false),
            AlarmIssue.SILENCED to ok.copy(silencedUntilMs = ok.nowMs + 1)
        )
        assertEquals("todo problema tem caso", AlarmIssue.entries.toSet(), cases.keys)
        cases.forEach { (expected, state) -> assertEquals(listOf(expected), issues(state)) }
    }

    @Test fun `o canal so importa se alguma faixa usa aquele tipo`() {
        val blocked = AlarmChannel.entries.associateWith { ChannelSound.BLOCKED }
        assertEquals(listOf(AlarmIssue.ALERT_CHANNEL_OFF), issues(ok.copy(channels = blocked, typesInUse = setOf(AlertType.NOTIFICATION))))
        assertEquals(listOf(AlarmIssue.LOUD_CHANNEL_OFF), issues(ok.copy(channels = blocked, typesInUse = setOf(AlertType.DND))))
        assertEquals(emptyList<AlarmIssue>(), issues(ok.copy(channels = blocked, typesInUse = emptySet())))
    }

    @Test fun `do mais grave para o menos grave e a Home so mostra o critico`() {
        val all = issues(ok.copy(notificationsEnabled = false, urgentLowEnabled = false, serviceRunning = false, alarmVolume = 0f,
            batteryExempt = false, silencedUntilMs = ok.nowMs + 60_000))
        assertEquals(all.sortedBy { it.severity }, all)
        assertEquals(AlarmIssue.NOTIFICATIONS_OFF, AlarmHealth.homeNotice(all))
        assertNull(AlarmHealth.homeNotice(issues(ok.copy(alarmVolume = 0f, batteryExempt = false))))
    }

    @Test fun `ligacao ou SMS que nao vai chegar ao familiar aparece na Home`() {
        assertEquals(AlarmIssue.CALL_NOT_ALLOWED, AlarmHealth.homeNotice(issues(ok.copy(callAllowed = false))))
        assertEquals(AlarmIssue.SMS_NOT_ALLOWED, AlarmHealth.homeNotice(issues(ok.copy(smsAllowed = false, smsFailed = true))))
        assertEquals(AlarmIssue.SMS_FAILED, AlarmHealth.homeNotice(issues(ok.copy(smsFailed = true))))
    }

    @Test fun `ciencia tira da Home so a urgente baixa sem alerta e mantem na lista`() {
        val off = issues(ok.copy(urgentLowEnabled = false))
        assertEquals(AlarmIssue.URGENT_LOW_OFF, AlarmHealth.homeNotice(off))
        assertNull(AlarmHealth.homeNotice(off, urgentLowOffAcknowledged = true))
        assertEquals("a lista em Configurar alertas não muda", listOf(AlarmIssue.URGENT_LOW_OFF), off)

        val blocked = issues(ok.copy(urgentLowEnabled = false, channels = mapOf(AlarmChannel.ALARM to ChannelSound.BLOCKED)))
        assertEquals("outro bloqueio continua avisando", AlarmIssue.LOUD_CHANNEL_OFF, AlarmHealth.homeNotice(blocked, true))
        val muted = issues(ok.copy(urgentLowEnabled = false, notificationsEnabled = false))
        assertEquals(AlarmIssue.NOTIFICATIONS_OFF, AlarmHealth.homeNotice(muted, true))
        assertEquals(listOf(AlarmIssue.URGENT_LOW_OFF, AlarmIssue.SETTINGS_RESTORED, AlarmIssue.SETTINGS_LOST),
            AlarmIssue.entries.filter(AlarmHealth::canAcknowledge))
        val lost = issues(ok.copy(settingsRecovery = SettingsRecovery.LOST))
        assertEquals("a ciência da urgente baixa não cala os ajustes perdidos", AlarmIssue.SETTINGS_LOST, AlarmHealth.homeNotice(lost, true))
    }

    @Test fun `volume no primeiro passo conta como baixo e dois passos nao`() {
        assertTrue(AlarmIssue.ALARM_VOLUME_LOW in issues(ok.copy(alarmVolume = 1f / 7)))
        assertFalse(AlarmIssue.ALARM_VOLUME_LOW in issues(ok.copy(alarmVolume = 2f / 7)))
        assertFalse("sem informação não acusa", AlarmIssue.ALARM_VOLUME_LOW in issues(ok.copy(alarmVolume = null)))
    }

    @Test fun `Nao perturbe que deixa tocar nao e problema, e app nao configurado nao cobra servico`() {
        for (o in listOf(DndOutcome.NORMAL, DndOutcome.BYPASS)) assertEquals(emptyList<AlarmIssue>(), issues(ok.copy(urgentLowDnd = o)))
        assertEquals(emptyList<AlarmIssue>(), issues(ok.copy(serviceRunning = false, serviceExpected = false)))
    }
}

/** A causa do “sem sinal” só é dita quando o app tem certeza. */
class SignalLossCauseTest {
    private fun cause(bt: Boolean = false, cloud: Boolean = false, on: Boolean = true, allowed: Boolean = true,
                      online: Boolean = true, connected: Boolean = false) = SignalLossCause.of(bt, cloud, on, allowed, online, connected)

    @Test fun `sensor por Bluetooth`() {
        assertEquals(SignalLossCause.BLUETOOTH_PERMISSION, cause(bt = true, allowed = false, on = false))
        assertEquals(SignalLossCause.BLUETOOTH_OFF, cause(bt = true, on = false, connected = true))
        assertEquals(SignalLossCause.SENSOR_SILENT, cause(bt = true, connected = true))
        assertEquals("sem internet não explica sensor local", SignalLossCause.UNKNOWN, cause(bt = true, online = false))
    }

    @Test fun `leitura pela nuvem`() {
        assertEquals(SignalLossCause.OFFLINE, cause(cloud = true, online = false))
        assertEquals("com internet, a causa está do outro lado", SignalLossCause.UNKNOWN, cause(cloud = true))
        assertEquals("Bluetooth desligado não importa", SignalLossCause.UNKNOWN, cause(cloud = true, on = false))
    }

    @Test fun `leitura pelo app oficial nao afirma nada`() = assertEquals(SignalLossCause.UNKNOWN, cause(online = false, on = false))
}
