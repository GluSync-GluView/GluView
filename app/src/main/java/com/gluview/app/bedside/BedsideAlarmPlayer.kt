package com.gluview.app.bedside

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.MediaPlayer
import android.media.RingtoneManager
import android.os.Build
import android.os.VibrationAttributes
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import kotlin.math.roundToInt

/**
 * Plano 27, D3 — som do alarme da cabeceira: o som de alarme do sistema em repetição, no canal de
 * ALARME, com o volume escolhido no modo (o volume de alarme do aparelho é ajustado enquanto toca e
 * volta ao que era quando para — não depende do volume de toque, que costuma ficar no mudo à noite).
 */
class BedsideAlarmPlayer(private val context: Context) {
    private var player: MediaPlayer? = null
    private var savedAlarmVolume: Int? = null
    private val audio get() = context.getSystemService(AudioManager::class.java)

    val isPlaying: Boolean get() = player != null

    fun start(volume: Float) {
        if (player != null) return
        val am = audio
        runCatching {
            val max = am.getStreamMaxVolume(AudioManager.STREAM_ALARM)
            savedAlarmVolume = am.getStreamVolume(AudioManager.STREAM_ALARM)
            am.setStreamVolume(AudioManager.STREAM_ALARM, (max * volume).roundToInt().coerceIn(1, max), 0)
        }
        val uri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM)
            ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE)
            ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION)
        player = runCatching {
            MediaPlayer().apply {
                setAudioAttributes(AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_ALARM)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build())
                setDataSource(context, uri)
                isLooping = true
                prepare()
                start()
            }
        }.getOrNull()
        vibrate()
        // Sem som disponível (aparelho sem toque de alarme), ainda conta como tocando: vibra.
        if (player == null) player = MediaPlayer()
    }

    fun stop() {
        player?.let { p -> runCatching { if (p.isPlaying) p.stop() }; p.release() }
        player = null
        savedAlarmVolume?.let { v -> runCatching { audio.setStreamVolume(AudioManager.STREAM_ALARM, v, 0) } }
        savedAlarmVolume = null
        runCatching { vibrator()?.cancel() }
    }

    private fun vibrator(): Vibrator? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        context.getSystemService(VibratorManager::class.java)?.defaultVibrator
    } else {
        @Suppress("DEPRECATION")
        context.getSystemService(Vibrator::class.java)
    }

    private fun vibrate() {
        runCatching {
            val v = vibrator()?.takeIf { it.hasVibrator() } ?: return
            // Repete do índice 0 até o stop().
            val effect = VibrationEffect.createWaveform(longArrayOf(0, 900, 600), 0)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                v.vibrate(effect, VibrationAttributes.createForUsage(VibrationAttributes.USAGE_ALARM))
            } else {
                @Suppress("DEPRECATION")
                v.vibrate(effect, AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ALARM).build())
            }
        }
    }
}
