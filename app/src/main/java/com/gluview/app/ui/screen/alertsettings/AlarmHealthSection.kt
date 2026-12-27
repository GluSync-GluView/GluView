package com.gluview.app.ui.screen.alertsettings

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.gluview.app.R
import com.gluview.app.alert.AlarmChannel
import com.gluview.app.alert.AlarmIssue
import com.gluview.app.alert.AlarmSeverity
import com.gluview.app.ui.components.kit.GluCallout
import com.gluview.app.ui.components.kit.GluSection
import com.gluview.app.ui.components.kit.Tone

/** Texto e botão de cada problema. [action] null = resolve-se na própria tela de Alertas. */
internal enum class AlarmIssueText(@StringRes val title: Int, @StringRes val body: Int, @StringRes val action: Int?) {
    NOTIFICATIONS_OFF(R.string.alarm_health_notifications_title, R.string.alarm_health_notifications_body, R.string.alarm_health_open),
    LOUD_CHANNEL_OFF(R.string.alarm_health_loud_title, R.string.alarm_health_loud_body, R.string.alarm_health_open),
    URGENT_LOW_OFF(R.string.alarm_health_urgent_low_title, R.string.alarm_health_urgent_low_body, null),
    SETTINGS_RESTORED(R.string.alarm_health_settings_restored_title, R.string.alarm_health_settings_restored_body, R.string.alarm_health_acknowledge),
    SETTINGS_LOST(R.string.alarm_health_settings_lost_title, R.string.alarm_health_settings_lost_body, R.string.alarm_health_acknowledge),
    SERVICE_STOPPED(R.string.alarm_health_service_title, R.string.alarm_health_service_body, R.string.alarm_health_restart),
    ALARM_VOLUME_LOW(R.string.alarm_health_volume_title, R.string.alarm_health_volume_body, R.string.alarm_health_open),
    DND_BLOCKING(R.string.alarm_health_dnd_title, R.string.alarm_health_dnd_body, R.string.alarm_health_open),
    BACKGROUND_RESTRICTED(R.string.alarm_health_background_title, R.string.alarm_health_background_body, R.string.alarm_health_open),
    ALERT_CHANNEL_OFF(R.string.alarm_health_alert_channel_title, R.string.alarm_health_alert_channel_body, R.string.alarm_health_open),
    CALL_NOT_ALLOWED(R.string.alarm_health_call_title, R.string.alarm_health_call_body, R.string.alarm_health_open),
    SMS_NOT_ALLOWED(R.string.alarm_health_sms_title, R.string.alarm_health_sms_body, R.string.alarm_health_open),
    SMS_FAILED(R.string.alarm_health_sms_failed_title, R.string.alarm_health_sms_failed_body, null),
    CHANNEL_SILENT(R.string.alarm_health_silent_title, R.string.alarm_health_silent_body, R.string.alarm_health_open),
    EXACT_ALARM_OFF(R.string.alarm_health_exact_title, R.string.alarm_health_exact_body, R.string.alarm_health_open),
    BATTERY_OPTIMIZED(R.string.alarm_health_battery_title, R.string.alarm_health_battery_body, R.string.alarm_health_open),
    SILENCED(R.string.alarm_health_silenced_title, R.string.alarm_health_silenced_body, R.string.alarm_health_unsilence);

    companion object { fun of(issue: AlarmIssue): AlarmIssueText = valueOf(issue.name) }
}

internal fun AlarmSeverity.tone(): Tone = when (this) {
    AlarmSeverity.CRITICAL, AlarmSeverity.HIGH -> Tone.Danger
    AlarmSeverity.MEDIUM -> Tone.Warning
    AlarmSeverity.INFO -> Tone.Info
}

/**
 * Saúde dos alarmes: o que, neste celular, pode impedir um alerta de ser ouvido, com o botão que leva
 * ao ajuste certo, e o teste de verdade (mesmo canal e som do alarme). [issues] null = ainda lendo.
 */
@Composable
internal fun AlarmHealthSection(issues: List<AlarmIssue>?, testRunning: Boolean, onFix: (AlarmIssue) -> Unit, onTest: () -> Unit) {
    GluSection(stringResource(R.string.alarm_health_section), description = stringResource(R.string.alarm_health_section_desc)) {
        issues?.forEach { issue ->
            val t = AlarmIssueText.of(issue)
            GluCallout(stringResource(t.body), tone = issue.severity.tone(), title = stringResource(t.title),
                actionLabel = t.action?.let { stringResource(it) }, onAction = { onFix(issue) })
        }
        if (issues != null && issues.isEmpty()) GluCallout(stringResource(R.string.alarm_health_ok), tone = Tone.Success)
        OutlinedButton(onClick = onTest, enabled = !testRunning, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
            Text(stringResource(R.string.alarm_health_test))
        }
        if (testRunning) {
            Text(stringResource(R.string.alarm_health_test_waiting), style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

/** Abre a tela do Android que resolve [issue]; se o aparelho não tiver aquela, a de informações do app. */
internal fun openAlarmIssueSetting(context: Context, issue: AlarmIssue, channelId: (AlarmChannel) -> String, blockedChannel: AlarmChannel?) {
    val pkg = Uri.parse("package:${context.packageName}")
    fun channel(c: AlarmChannel) = Intent(Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS)
        .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName).putExtra(Settings.EXTRA_CHANNEL_ID, channelId(c))
    val intent = when (issue) {
        AlarmIssue.NOTIFICATIONS_OFF -> Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
        AlarmIssue.LOUD_CHANNEL_OFF -> channel(blockedChannel ?: AlarmChannel.ALARM)
        AlarmIssue.ALERT_CHANNEL_OFF -> channel(AlarmChannel.ALERT)
        AlarmIssue.CHANNEL_SILENT -> channel(blockedChannel ?: AlarmChannel.ALERT)
        AlarmIssue.ALARM_VOLUME_LOW -> Intent(Settings.ACTION_SOUND_SETTINGS)
        AlarmIssue.DND_BLOCKING -> Intent("android.settings.ZEN_MODE_SETTINGS")
        // A tela só existe do Android 12 em diante, o mesmo em que o problema pode aparecer.
        AlarmIssue.EXACT_ALARM_OFF -> Intent("android.settings.REQUEST_SCHEDULE_EXACT_ALARM", pkg)
        AlarmIssue.BATTERY_OPTIMIZED -> @Suppress("BatteryLife") Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, pkg)
        AlarmIssue.BACKGROUND_RESTRICTED, AlarmIssue.CALL_NOT_ALLOWED, AlarmIssue.SMS_NOT_ALLOWED -> Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, pkg)
        AlarmIssue.URGENT_LOW_OFF, AlarmIssue.SERVICE_STOPPED, AlarmIssue.SILENCED, AlarmIssue.SMS_FAILED,
        AlarmIssue.SETTINGS_RESTORED, AlarmIssue.SETTINGS_LOST -> return
    }
    runCatching { context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
        .onFailure {
            runCatching { context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, pkg).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
        }
}
