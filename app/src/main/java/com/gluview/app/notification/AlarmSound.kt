package com.gluview.app.notification

import android.app.NotificationManager
import android.content.Context
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.MediaPlayer
import android.media.RingtoneManager
import android.net.Uri
import android.os.PowerManager
import com.gluview.app.alert.DndState
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton

/** O som em laço do alarme. */
internal interface AlarmPlayer {
    fun pause()
    fun resume()
    fun release()
}

/**
 * O som do alarme quando o Android mostra a notificação e não toca.
 *
 * Com o celular no silencioso ou no vibrar, o Samsung (visto no Galaxy M20, Android 10: o `playSound` do sistema exige o
 * modo "Som") cala até o canal com som de ALARME, que nos outros Androids toca. A baixa urgente aparecia na tela e mais
 * nada. Aqui o app espera um instante, confere se alguém está tocando com som de alarme e, se não, toca ele mesmo, no
 * volume de alarme, até a notificação sair (dispensada, tocada, vencida ou retirada) ou a pessoa abrir o app.
 *
 * Quem desligou o som do canal no Android, zerou o volume de alarme ou está num Não perturbe que barra alarmes continua
 * sem som. No modo "Som" nada muda: quem toca é o Android.
 */
@Singleton
class AlarmSound internal constructor(
    private val context: Context,
    private val scope: CoroutineScope,
    private val newPlayer: (Uri) -> AlarmPlayer?
) {
    @Inject constructor(@ApplicationContext context: Context) :
        this(context, CoroutineScope(SupervisorJob() + Dispatchers.Default), { loopingPlayer(context, it) })

    private val manager = context.getSystemService(NotificationManager::class.java)
    private val audio = context.getSystemService(AudioManager::class.java)
    /** Os alarmes na tela que podem precisar do som: id da notificação e canal. */
    private val alarms = ConcurrentHashMap<Int, String>()
    private var job: Job? = null
    /** Chegou outro alarme com este ainda sendo cuidado. */
    private var again = false

    /** O Android não tocou: true = o app está tocando, false = nem ele achou um som. Vai para o log. */
    @Volatile var onTakeOver: (Boolean) -> Unit = {}

    /** Chamar logo depois de publicar o alarme [notifId] em [channelId]. */
    @Synchronized fun ensure(notifId: Int, channelId: String) {
        if (audio.ringerMode == AudioManager.RINGER_MODE_NORMAL || !mayRing(channelId)) return
        alarms[notifId] = channelId
        if (job?.isActive == true) { again = true; return }
        again = false
        job = scope.launch {
            // Sem isto o celular voltaria a dormir antes da conferência; tocando, quem o mantém acordado é o som.
            val awake = context.getSystemService(PowerManager::class.java)
                ?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "gluview:som-do-alarme")?.apply { setReferenceCounted(false); acquire(AWAKE_MS) }
            try { do ring() while (anotherCame()) } finally { runCatching { awake?.release() } }
        }
    }

    @Synchronized private fun anotherCame(): Boolean = again.also { again = false; if (!it) { alarms.clear(); job = null } }

    /** A pessoa abriu o app: o alarme cala, como diz a ajuda dos alertas. A notificação fica. */
    @Synchronized fun stop() { job?.cancel(); job = null; alarms.clear() }

    private suspend fun ring() {
        repeat((WAIT_FOR_ANDROID_MS / STEP_MS).toInt()) {
            delay(STEP_MS)
            if (alarmsRinging() > 0) return
        }
        var late = 0
        while (shownChannel() == null) { if (late++ * STEP_MS >= LATE_NOTIFICATION_MS) return; delay(STEP_MS) }
        val channel = shownChannel() ?: return
        val sound = manager.getNotificationChannel(channel)?.sound ?: return
        val player = sounds(sound).firstNotNullOfOrNull(newPlayer)
        onTakeOver(player != null)
        if (player == null) return
        var paused = false
        var playedMs = 0L
        try {
            while (shownChannel() != null) {
                // Celular lento: o som do Android começou depois da espera. Um só basta, e o dele obedece ao resto do sistema.
                if (!paused && playedMs in 1..LATE_ANDROID_MS && alarmsRinging() > 1) return
                playedMs += STEP_MS
                val call = audio.mode != AudioManager.MODE_NORMAL
                if (call != paused) { paused = call; if (call) player.pause() else player.resume() }
                delay(STEP_MS)
            }
        } finally { player.release() }
    }

    /** O canal de um alarme que ainda está na tela; null = todos saíram. */
    private fun shownChannel(): String? = runCatching { manager.activeNotifications.firstNotNullOfOrNull { alarms[it.id] } }.getOrNull()

    /** Quantos sons de alarme estão tocando no celular, contando o do app. */
    private fun alarmsRinging(): Int = runCatching {
        audio.activePlaybackConfigurations.count { it.audioAttributes.usage == AudioAttributes.USAGE_ALARM }
    }.getOrDefault(0)

    /** O canal tem som, e o Não perturbe de agora deixa este alarme passar. */
    private fun mayRing(channelId: String): Boolean = runCatching {
        val channel = manager.getNotificationChannel(channelId) ?: return false
        if (channel.importance < NotificationManager.IMPORTANCE_DEFAULT || channel.sound == null) return false
        when (DndState.fromInterruptionFilter(manager.currentInterruptionFilter)) {
            DndState.OFF, DndState.ALARMS_ONLY -> true
            DndState.PRIORITY -> channel.canBypassDnd() ||
                (manager.notificationPolicy.priorityCategories and NotificationManager.Policy.PRIORITY_CATEGORY_ALARMS) != 0
            DndState.TOTAL_SILENCE -> false
        }
    }.getOrDefault(false)

    companion object {
        private const val STEP_MS = 250L
        /** O Android começa a tocar bem antes disto. */
        internal const val WAIT_FOR_ANDROID_MS = 1_500L
        private const val LATE_ANDROID_MS = 10_000L
        /** Com o celular ocupado, a notificação demora a aparecer: desistir cedo seria perder o alarme. */
        private const val LATE_NOTIFICATION_MS = 4_000L
        private const val AWAKE_MS = 10_000L

        /** O som do canal e, se ele não abrir (arquivo apagado ou de outro app), os do sistema. */
        private fun sounds(channel: Uri): Sequence<Uri> = sequence {
            yield(channel)
            for (type in listOf(RingtoneManager.TYPE_ALARM, RingtoneManager.TYPE_RINGTONE, RingtoneManager.TYPE_NOTIFICATION))
                RingtoneManager.getDefaultUri(type)?.let { yield(it) }
        }

        private fun loopingPlayer(context: Context, uri: Uri): AlarmPlayer? {
            val player = MediaPlayer()
            return runCatching {
                player.setWakeMode(context, PowerManager.PARTIAL_WAKE_LOCK)
                player.setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ALARM)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build())
                player.setDataSource(context, uri)
                player.isLooping = true
                player.prepare()
                player.start()
                object : AlarmPlayer {
                    override fun pause() { runCatching { player.pause() } }
                    override fun resume() { runCatching { player.start() } }
                    override fun release() { runCatching { player.stop() }; player.release() }
                }
            }.onFailure { player.release() }.getOrNull()
        }
    }
}
