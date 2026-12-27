package com.gluview.app.notification

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import android.media.AudioAttributes
import android.media.AudioManager
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestCoroutineScheduler
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** O Samsung no silencioso mostra o alarme e não toca: aí quem toca é o app, e só enquanto a notificação está na tela. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29, 35], application = Application::class)
class AlarmSoundTest {
    private val context: Application = ApplicationProvider.getApplicationContext()
    private val manager = context.getSystemService(NotificationManager::class.java)
    private val audio = context.getSystemService(AudioManager::class.java)
    private val scheduler = TestCoroutineScheduler()

    private inner class FakePlayer(val uri: Uri) : AlarmPlayer {
        var state = "tocando"
        override fun pause() { state = "pausado" }
        override fun resume() { state = "tocando" }
        override fun release() { state = "parado" }
    }

    private val players = mutableListOf<FakePlayer>()
    private var broken: (Uri) -> Boolean = { false }
    private val sound = AlarmSound(context, CoroutineScope(StandardTestDispatcher(scheduler) + SupervisorJob())) { uri ->
        if (broken(uri)) null else FakePlayer(uri).also { players += it }
    }
    private val helper = NotificationHelper(context, sound).also { it.createChannels() }

    private fun alarm(channel: String = NotificationHelper.CHANNEL_ALARM, id: Int = NotificationHelper.NOTIF_ID_ALERT_ALARM) =
        helper.showAlertNotification("Baixa urgente", "48 mg/dL", channel, id)

    private fun pass(ms: Long) { scheduler.advanceTimeBy(ms); scheduler.runCurrent() }
    private fun ringer(mode: Int) { audio.ringerMode = mode }
    private fun androidPlays(vararg usages: Int) = shadowOf(audio)
        .setActivePlaybackConfigurationsFor(usages.map { AudioAttributes.Builder().setUsage(it).build() })
    private val states get() = players.map { it.state }

    @Test fun `no silencioso e no vibrar o app toca ate a notificacao sair`() {
        for (mode in listOf(AudioManager.RINGER_MODE_SILENT, AudioManager.RINGER_MODE_VIBRATE)) {
            players.clear(); ringer(mode); alarm(); pass(2_000)
            assertEquals(listOf("tocando"), states)
            pass(10 * 60_000); assertEquals("não para sozinho", listOf("tocando"), states)
            helper.cancelAllAlerts(); pass(500)
            assertEquals(listOf("parado"), states)
        }
    }

    @Test fun `o canal que ignora o Nao perturbe tambem toca, e o aviso comum nao`() {
        ringer(AudioManager.RINGER_MODE_SILENT)
        alarm(NotificationHelper.CHANNEL_ALERT, NotificationHelper.NOTIF_ID_ALERT_NOTIFICATION); pass(5_000)
        assertEquals(emptyList<String>(), states)
        alarm(NotificationHelper.CHANNEL_DND, NotificationHelper.NOTIF_ID_ALERT_DND); pass(2_000)
        assertEquals(listOf("tocando"), states)
    }

    @Test fun `se o Android ja toca o app fica quieto`() {
        ringer(AudioManager.RINGER_MODE_NORMAL); alarm(); pass(5_000)
        assertEquals("modo Som", emptyList<String>(), states)
        ringer(AudioManager.RINGER_MODE_SILENT); androidPlays(AudioAttributes.USAGE_ALARM); alarm(); pass(5_000)
        assertEquals("outros Androids no silencioso", emptyList<String>(), states)
        androidPlays(AudioAttributes.USAGE_MEDIA); alarm(); pass(2_000)
        assertEquals("música tocando não é o alarme", listOf("tocando"), states)
    }

    @Test fun `o som do Android que comeca atrasado fica no lugar do som do app`() {
        ringer(AudioManager.RINGER_MODE_SILENT); alarm(); pass(2_000); androidPlays(AudioAttributes.USAGE_ALARM); pass(1_000)
        assertEquals("só o do app", listOf("tocando"), states)
        androidPlays(AudioAttributes.USAGE_ALARM, AudioAttributes.USAGE_ALARM); pass(1_000)
        assertEquals(listOf("parado"), states)
    }

    @Test fun `o despertador que toca bem depois nao cala o alarme`() {
        ringer(AudioManager.RINGER_MODE_SILENT); alarm(); pass(60_000)
        androidPlays(AudioAttributes.USAGE_ALARM, AudioAttributes.USAGE_ALARM); pass(5_000)
        assertEquals(listOf("tocando"), states)
    }

    @Test fun `duas faixas e a repeticao tocam um som so`() {
        ringer(AudioManager.RINGER_MODE_SILENT)
        alarm(); pass(2_000); alarm(); alarm(NotificationHelper.CHANNEL_DND, NotificationHelper.NOTIF_ID_ALERT_DND); pass(60_000)
        assertEquals(listOf("tocando"), states)
        manager.cancel(NotificationHelper.NOTIF_ID_ALERT_ALARM); pass(500)
        assertEquals("o outro alarme continua na tela", listOf("tocando"), states)
        manager.cancel(NotificationHelper.NOTIF_ID_ALERT_DND); pass(5_000)
        assertEquals(listOf("parado"), states)
        alarm(); pass(2_000)
        assertEquals("o próximo toca de novo", listOf("parado", "tocando"), states)
    }

    @Test fun `abrir o app cala, e o proximo alarme toca`() {
        ringer(AudioManager.RINGER_MODE_SILENT); alarm(); pass(2_000)
        sound.stop(); pass(500)
        assertEquals(listOf("parado"), states)
        alarm(); pass(2_000)
        assertEquals(listOf("parado", "tocando"), states)
    }

    @Test fun `em ligacao espera ela acabar`() {
        ringer(AudioManager.RINGER_MODE_SILENT); alarm(); pass(2_000)
        audio.mode = AudioManager.MODE_IN_CALL; pass(500)
        assertEquals(listOf("pausado"), states)
        audio.mode = AudioManager.MODE_NORMAL; pass(500)
        assertEquals(listOf("tocando"), states)
    }

    @Test fun `quem calou o canal ou esta em silencio total continua sem som`() {
        ringer(AudioManager.RINGER_MODE_SILENT)
        manager.setInterruptionFilter(NotificationManager.INTERRUPTION_FILTER_NONE); alarm(); pass(5_000)
        assertEquals("silêncio total", emptyList<String>(), states)
        manager.setInterruptionFilter(NotificationManager.INTERRUPTION_FILTER_ALL)
        manager.deleteNotificationChannel(NotificationHelper.CHANNEL_ALARM)
        manager.createNotificationChannel(NotificationChannel(NotificationHelper.CHANNEL_ALARM, "Alarmes", NotificationManager.IMPORTANCE_LOW))
        alarm(); pass(5_000)
        assertEquals("canal em silencioso no Android", emptyList<String>(), states)
    }

    @Test fun `som do canal que nao abre cai no som de alarme do sistema`() {
        ringer(AudioManager.RINGER_MODE_SILENT)
        val mine = Uri.parse("content://media/external/audio/media/99")
        manager.deleteNotificationChannel(NotificationHelper.CHANNEL_ALARM)
        manager.createNotificationChannel(NotificationChannel(NotificationHelper.CHANNEL_ALARM, "Alarmes", NotificationManager.IMPORTANCE_HIGH)
            .apply { setSound(mine, AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ALARM).build()) })
        broken = { it == mine }; alarm(); pass(2_000)
        assertEquals(listOf("tocando"), states)
        assertEquals("alarm_alert", players.single().uri.lastPathSegment)
    }
}
