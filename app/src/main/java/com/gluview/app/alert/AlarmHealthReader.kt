package com.gluview.app.alert

import android.Manifest
import android.app.ActivityManager
import android.app.AlarmManager
import android.content.Context
import android.content.pm.PackageManager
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
    private val serviceMonitor: ServiceMonitor,
    private val alerts: AlertManager
) {
    suspend fun issues(): List<AlarmIssue> = AlarmHealth.evaluate(read())

    private suspend fun read(): AlarmHealthState {
        val toggles = preferences.alertToggles.first()
        val used = AlarmHealth.PHONE_ALERT_TYPES.filter { type -> ALERT_ZONES.any { toggles[it to type] == true } }.toSet()
        val dnd = notificationHelper.currentDndState()
        val bypass = toggles[GlucoseZone.URGENT_LOW to AlertType.DND] == true
        val decision = DndPolicy.decide(
            dnd = dnd, wantsBypass = bypass,
            vibrateWhenQuiet = toggles[GlucoseZone.URGENT_LOW to AlertType.DND_VIBRATE] == true,
            bypassReady = dnd.active && bypass && notificationHelper.dndBypassReady(),
            alarmsAllowed = dnd == DndState.PRIORITY && notificationHelper.dndAllowsAlarms(),
            alarmOn = toggles[GlucoseZone.URGENT_LOW to AlertType.ALARM] == true
        )
        return AlarmHealthState(
            notificationsEnabled = notificationHelper.notificationsEnabled(),
            channels = AlarmChannel.entries.associateWith { notificationHelper.channelSound(it) },
            typesInUse = used,
            urgentLowEnabled = AlarmHealth.PHONE_ALERT_TYPES.any { toggles[GlucoseZone.URGENT_LOW to it] == true },
            settingsRecovery = preferences.settingsRecovery.first(),
            serviceRunning = serviceMonitor.serviceRunning.value,
            serviceExpected = preferences.isConfigured.first(),
            alarmVolume = alarmVolume(),
            urgentLowDnd = decision.outcome,
            backgroundRestricted = Build.VERSION.SDK_INT >= Build.VERSION_CODES.P &&
                runCatching { context.getSystemService(ActivityManager::class.java).isBackgroundRestricted }.getOrDefault(false),
            batteryExempt = runCatching {
                context.getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(context.packageName)
            }.getOrDefault(true),
            exactAlarmsAllowed = Build.VERSION.SDK_INT < Build.VERSION_CODES.S ||
                runCatching { context.getSystemService(AlarmManager::class.java).canScheduleExactAlarms() }.getOrDefault(true),
            callAllowed = !preferences.callAlertEnabled.first() || granted(Manifest.permission.CALL_PHONE),
            smsAllowed = !preferences.smsAlertEnabled.first() || granted(Manifest.permission.SEND_SMS),
            smsFailed = preferences.smsAlertEnabled.first() && alerts.lastSmsFailed,
            silencedUntilMs = preferences.alertSilencedUntilMs.first(),
            nowMs = System.currentTimeMillis()
        )
    }

    private fun granted(permission: String) =
        context.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED

    private fun alarmVolume(): Float? = runCatching {
        val audio = context.getSystemService(AudioManager::class.java)
        val max = audio.getStreamMaxVolume(AudioManager.STREAM_ALARM)
        if (max <= 0) null
        else if (audio.isStreamMute(AudioManager.STREAM_ALARM)) 0f
        else audio.getStreamVolume(AudioManager.STREAM_ALARM).toFloat() / max
    }.getOrNull()
}
