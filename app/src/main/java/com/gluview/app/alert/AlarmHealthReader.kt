package com.gluview.app.alert

import android.app.ActivityManager
import android.content.Context
import android.media.AudioManager
import android.os.Build
import android.os.PowerManager
import com.gluview.app.data.datastore.AppPreferences
import com.gluview.app.domain.model.GlucoseZone
import com.gluview.app.notification.NotificationHelper
import com.gluview.app.util.ServiceMonitor
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.first
import javax.inject.Inject
import javax.inject.Singleton

/** Lê do Android e dos ajustes o que a regra pura [AlarmHealth] precisa. Não muda nada. */
@Singleton
class AlarmHealthReader @Inject constructor(
    @ApplicationContext private val context: Context,
    private val preferences: AppPreferences,
    private val notificationHelper: NotificationHelper,
    private val serviceMonitor: ServiceMonitor
) {
    suspend fun issues(): List<AlarmIssue> = AlarmHealth.evaluate(read())

    private suspend fun read(): AlarmHealthState {
        val toggles = preferences.alertToggles.first()
        val used = LOUD_TYPES.filter { type -> ALERT_ZONES.any { toggles[it to type] == true } }.toSet()
        val dnd = notificationHelper.currentDndState()
        val bypass = toggles[GlucoseZone.URGENT_LOW to AlertType.DND] == true
        val decision = DndPolicy.decide(
            dnd = dnd, wantsBypass = bypass,
            vibrateWhenQuiet = toggles[GlucoseZone.URGENT_LOW to AlertType.DND_VIBRATE] == true,
            bypassReady = dnd.active && bypass && notificationHelper.dndBypassReady(),
            alarmsAllowed = dnd == DndState.PRIORITY && notificationHelper.dndAllowsAlarms()
        )
        return AlarmHealthState(
            notificationsEnabled = notificationHelper.notificationsEnabled(),
            channels = AlarmChannel.entries.associateWith { notificationHelper.channelSound(it) },
            typesInUse = used,
            urgentLowEnabled = LOUD_TYPES.any { toggles[GlucoseZone.URGENT_LOW to it] == true },
            serviceRunning = serviceMonitor.serviceRunning.value,
            serviceExpected = preferences.isConfigured.first(),
            alarmVolume = alarmVolume(),
            urgentLowDnd = decision.outcome,
            backgroundRestricted = Build.VERSION.SDK_INT >= Build.VERSION_CODES.P &&
                runCatching { context.getSystemService(ActivityManager::class.java).isBackgroundRestricted }.getOrDefault(false),
            batteryExempt = runCatching {
                context.getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(context.packageName)
            }.getOrDefault(true),
            silencedUntilMs = preferences.alertSilencedUntilMs.first(),
            nowMs = System.currentTimeMillis()
        )
    }

    private fun alarmVolume(): Float? = runCatching {
        val audio = context.getSystemService(AudioManager::class.java)
        val max = audio.getStreamMaxVolume(AudioManager.STREAM_ALARM)
        if (max <= 0) null
        else if (audio.isStreamMute(AudioManager.STREAM_ALARM)) 0f
        else audio.getStreamVolume(AudioManager.STREAM_ALARM).toFloat() / max
    }.getOrNull()

    private companion object {
        val LOUD_TYPES = listOf(AlertType.NOTIFICATION, AlertType.ALARM, AlertType.DND)
    }
}
