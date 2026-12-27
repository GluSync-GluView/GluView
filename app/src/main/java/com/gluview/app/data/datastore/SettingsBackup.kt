package com.gluview.app.data.datastore

import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.Preferences
import com.gluview.app.alert.AlertType
import com.gluview.app.domain.model.GlucoseZone
import com.gluview.app.util.GraphTheme
import org.json.JSONObject

/**
 * O arquivo de backup dos ajustes: o que entra nele, com que nome, e como volta. Ajuste novo que deva ir no backup
 * entra nas duas funções. Senhas, chaves e o pareamento dos sensores ficam de fora.
 */
internal object SettingsBackup {

    fun write(p: Preferences): String = with(AppPreferences) {
        val o = JSONObject()
        o.put("version", 2)
        // Conexão (sem tokens por segurança)
        o.put("base_url",                  p[KEY_BASE_URL]              ?: "")
        // Display
        o.put("polling_interval_minutes",  p[KEY_POLLING_INTERVAL]      ?: 3)
        o.put("glucose_unit",              p[KEY_GLUCOSE_UNIT]          ?: "MG_DL")
        o.put("theme_mode",                p[KEY_THEME_MODE]            ?: "SYSTEM")
        o.put("graph_theme_mode",          p[KEY_GRAPH_THEME]           ?: GraphTheme.FOLLOW_APP)
        o.put("glucose_display_mode",      p[KEY_GLUCOSE_DISPLAY_MODE]  ?: "CONFIRMED_ONLY")
        o.put("time_format",               p[KEY_TIME_FORMAT]           ?: "H24")
        // Faixas
        val limits = limits(p)
        o.put("threshold_urgent_low",      limits.urgentLow)
        o.put("threshold_low",             limits.low)
        o.put("threshold_high",            limits.high)
        o.put("threshold_urgent_high",     limits.urgentHigh)
        // Preditivo + re-alarme
        o.put("predictive_enabled",        p[KEY_PREDICTIVE_ENABLED]    ?: true)
        o.put("predictive_minutes",        p[KEY_PREDICTIVE_MINUTES]    ?: 15)
        o.put("realarm_enabled",           p[KEY_REALARM_ENABLED]       ?: false)
        o.put("realarm_interval",          p[KEY_REALARM_INTERVAL]      ?: 5)
        o.put("alert_after_snooze",        p[KEY_ALERT_AFTER_SNOOZE]    ?: true)
        o.put("keep_low_alarm_no_signal",  p[KEY_KEEP_LOW_NO_SIGNAL]    ?: true)
        // TTS + silêncio noturno
        o.put("tts_enabled",               p[KEY_TTS_ENABLED]           ?: false)
        o.put("quiet_period_enabled",      p[KEY_QUIET_PERIOD_ENABLED]  ?: false)
        o.put("quiet_start_hour",          p[KEY_QUIET_START_HOUR]      ?: 23)
        o.put("quiet_end_hour",            p[KEY_QUIET_END_HOUR]        ?: 7)
        // Alerta por ligação
        o.put("call_alert_enabled",        p[KEY_CALL_ALERT_ENABLED]    ?: false)
        o.put("call_alert_phone",          p[KEY_CALL_ALERT_PHONE]      ?: "")
        o.put("call_alert_delay",          p[KEY_CALL_ALERT_DELAY]      ?: 5)
        // SMS
        o.put("sms_alert_enabled",         p[KEY_SMS_ALERT_ENABLED]     ?: false)
        o.put("sms_contact",               p[KEY_SMS_CONTACT]           ?: "")
        o.put("sms_message",               p[KEY_SMS_MESSAGE]           ?: "")
        // Dados + gráficos + logs
        o.put("data_retention_days",       p[KEY_DATA_RETENTION_DAYS]   ?: 100)
        o.put("home_graph_hours",          p[KEY_HOME_GRAPH_HOURS]      ?: 3)
        o.put("chart_range_hours",         p[KEY_CHART_RANGE_HOURS]     ?: 3)
        o.put("widget_graph_hours",        p[KEY_WIDGET_GRAPH_HOURS]    ?: 3)
        o.put("notif_graph_hours",         p[KEY_NOTIF_GRAPH_HOURS]     ?: 3)
        o.put("logs_enabled",              p[KEY_LOGS_ENABLED]          ?: false)
        // Android Auto
        o.put("auto_show_graph",           p[KEY_AUTO_SHOW_GRAPH]       ?: false)
        o.put("auto_graph_hours",          p[KEY_AUTO_GRAPH_HOURS]      ?: 3)
        o.put("auto_graph_theme",          p[KEY_AUTO_GRAPH_THEME]      ?: "AUTO")
        o.put("smart_meal_prompt",         p[KEY_SMART_MEAL_PROMPT]     ?: false)
        o.put("notif_quick_add",           p[KEY_NOTIF_QUICK_ADD]       ?: true)
        o.put("aaps_queue_notify",         p[KEY_AAPS_QUEUE_NOTIFY]     ?: true)
        o.put("notif_live_update",         p[KEY_NOTIF_LIVE_UPDATE]     ?: false)
        o.put("home_show_stats",           p[KEY_HOME_SHOW_STATS]       ?: true)
        o.put("home_show_diary",           p[KEY_HOME_SHOW_DIARY]       ?: true)
        p[KEY_FLOATING_CONFIG]?.let { o.put("floating_config", it) }
        p[KEY_BEDSIDE_CONFIG]?.let { o.put("bedside_config", it) }
        p[KEY_THERAPY_PROFILE]?.let { o.put("therapy_profile", it) }
        p[KEY_SMOOTHING]?.let { o.put("smoothing_method", it) }
        // Perfil do paciente (Plano 24)
        o.put("profile_target_low", p[KEY_TARGET_LOW] ?: 70f)
        o.put("profile_target_high", p[KEY_TARGET_HIGH] ?: 180f)
        p[KEY_PROFILE_DISPLAY_NAME]?.let { o.put("profile_display_name", it) }
        p[KEY_REPORT_PATIENT_NAME]?.let { o.put("report_patient_name", it) }
        p[KEY_PROFILE_DIABETES_TYPE]?.let { o.put("profile_diabetes_type", it) }
        p[KEY_PROFILE_DIAGNOSIS_YEAR]?.let { o.put("profile_diagnosis_year", it) }
        o.put("profile_wake_min", p[KEY_PROFILE_WAKE_MIN] ?: 390)
        o.put("profile_breakfast_min", p[KEY_PROFILE_BREAKFAST_MIN] ?: 420)
        o.put("profile_lunch_min", p[KEY_PROFILE_LUNCH_MIN] ?: 750)
        o.put("profile_dinner_min", p[KEY_PROFILE_DINNER_MIN] ?: 1170)
        o.put("profile_bed_min", p[KEY_PROFILE_BED_MIN] ?: 1380)
        o.put("profile_post_meal_hours", p[KEY_PROFILE_POST_MEAL_HOURS] ?: 2)
        o.put("calendar_color_by_mean", p[KEY_CALENDAR_COLOR_BY_MEAN] ?: false)
        // Toggles de alerta (21 chaves)
        val alertZones = listOf(GlucoseZone.URGENT_LOW, GlucoseZone.LOW, GlucoseZone.HIGH,
            GlucoseZone.URGENT_HIGH, GlucoseZone.STALE, GlucoseZone.QUICK_DROP)
        val alertObj = JSONObject()
        for (zone in alertZones) {
            for (type in AlertType.entries) {
                val key = "alert_${type.name.lowercase()}_${zone.name.lowercase()}"
                alertObj.put(key, p[alertKey(zone, type)] ?: defaultAlertEnabled(zone, type))
            }
        }
        o.put("alert_toggles", alertObj)
        o.toString(2)
    }

    /** Lança [InvalidBackup] ou o erro do JSON se algum valor não serve; quem chama descarta [p] nesse caso. */
    fun apply(p: MutablePreferences, o: JSONObject): Unit = with(AppPreferences) {
        // O endereço do servidor é um só. O do arquivo não é aceito: um backup antigo deixaria o app
        // sem conta, e um adulterado mandaria o acesso e as glicemias para outro lugar.
        if (o.has("polling_interval_minutes"))  p[KEY_POLLING_INTERVAL]      = o.getInt("polling_interval_minutes")
        if (o.has("glucose_unit"))              p[KEY_GLUCOSE_UNIT]          = o.getString("glucose_unit")
        if (o.has("theme_mode"))                p[KEY_THEME_MODE]            = o.getString("theme_mode")
        if (o.has("graph_theme_mode"))           p[KEY_GRAPH_THEME]           = o.getString("graph_theme_mode")
        if (o.has("glucose_display_mode"))      p[KEY_GLUCOSE_DISPLAY_MODE]  = o.getString("glucose_display_mode")
        if (o.has("time_format"))               p[KEY_TIME_FORMAT]           = o.getString("time_format")
        if (o.has("threshold_urgent_low"))      p[KEY_THRESHOLD_URGENT_LOW]  = o.getDouble("threshold_urgent_low").toFloat()
        if (o.has("threshold_low"))             p[KEY_THRESHOLD_LOW]         = o.getDouble("threshold_low").toFloat()
        if (o.has("threshold_high"))            p[KEY_THRESHOLD_HIGH]        = o.getDouble("threshold_high").toFloat()
        if (o.has("threshold_urgent_high"))     p[KEY_THRESHOLD_URGENT_HIGH] = o.getDouble("threshold_urgent_high").toFloat()
        if (o.has("predictive_enabled"))        p[KEY_PREDICTIVE_ENABLED]    = o.getBoolean("predictive_enabled")
        if (o.has("predictive_minutes"))        p[KEY_PREDICTIVE_MINUTES]    = o.getInt("predictive_minutes")
        if (o.has("realarm_enabled"))           p[KEY_REALARM_ENABLED]       = o.getBoolean("realarm_enabled")
        if (o.has("realarm_interval"))          p[KEY_REALARM_INTERVAL]      = o.getInt("realarm_interval")
        if (o.has("alert_after_snooze"))        p[KEY_ALERT_AFTER_SNOOZE]    = o.getBoolean("alert_after_snooze")
        if (o.has("keep_low_alarm_no_signal"))  p[KEY_KEEP_LOW_NO_SIGNAL]    = o.getBoolean("keep_low_alarm_no_signal")
        if (o.has("tts_enabled"))               p[KEY_TTS_ENABLED]           = o.getBoolean("tts_enabled")
        if (o.has("quiet_period_enabled"))      p[KEY_QUIET_PERIOD_ENABLED]  = o.getBoolean("quiet_period_enabled")
        if (o.has("quiet_start_hour"))          p[KEY_QUIET_START_HOUR]      = o.getInt("quiet_start_hour")
        if (o.has("quiet_end_hour"))            p[KEY_QUIET_END_HOUR]        = o.getInt("quiet_end_hour")
        if (o.has("call_alert_enabled"))        p[KEY_CALL_ALERT_ENABLED]    = o.getBoolean("call_alert_enabled")
        if (o.has("call_alert_phone"))          p[KEY_CALL_ALERT_PHONE]      = o.getString("call_alert_phone")
        if (o.has("call_alert_delay"))          p[KEY_CALL_ALERT_DELAY]      = o.getInt("call_alert_delay")
        if (o.has("sms_alert_enabled"))         p[KEY_SMS_ALERT_ENABLED]     = o.getBoolean("sms_alert_enabled")
        if (o.has("sms_contact"))               p[KEY_SMS_CONTACT]           = o.getString("sms_contact")
        if (o.has("sms_message"))               p[KEY_SMS_MESSAGE]           = o.getString("sms_message")
        // Guardar menos dias que hoje apagaria leituras que podem existir só aqui: espera os 7 dias.
        if (o.has("data_retention_days")) o.getInt("data_retention_days").takeIf { it == -1 || it > 0 }
            ?.takeIf { it != (p[KEY_DATA_RETENTION_DAYS] ?: 100) }?.let { applyRetention(p, it) }
        if (o.has("home_graph_hours"))          p[KEY_HOME_GRAPH_HOURS]      = o.getInt("home_graph_hours")
        if (o.has("chart_range_hours"))         p[KEY_CHART_RANGE_HOURS]     = o.getInt("chart_range_hours")
        if (o.has("widget_graph_hours"))        p[KEY_WIDGET_GRAPH_HOURS]    = o.getInt("widget_graph_hours")
        if (o.has("notif_graph_hours"))         p[KEY_NOTIF_GRAPH_HOURS]     = o.getInt("notif_graph_hours")
        if (o.has("logs_enabled"))              p[KEY_LOGS_ENABLED]          = o.getBoolean("logs_enabled")
        if (o.has("auto_show_graph"))           p[KEY_AUTO_SHOW_GRAPH]       = o.getBoolean("auto_show_graph")
        if (o.has("auto_graph_hours"))          p[KEY_AUTO_GRAPH_HOURS]      = o.getInt("auto_graph_hours")
        if (o.has("auto_graph_theme"))          p[KEY_AUTO_GRAPH_THEME]      = o.getString("auto_graph_theme")
        if (o.has("smart_meal_prompt"))         p[KEY_SMART_MEAL_PROMPT]     = o.getBoolean("smart_meal_prompt")
        if (o.has("notif_quick_add"))           p[KEY_NOTIF_QUICK_ADD]       = o.getBoolean("notif_quick_add")
        if (o.has("aaps_queue_notify"))         p[KEY_AAPS_QUEUE_NOTIFY]     = o.getBoolean("aaps_queue_notify")
        if (o.has("notif_live_update"))         p[KEY_NOTIF_LIVE_UPDATE]     = o.getBoolean("notif_live_update")
        if (o.has("home_show_stats"))           p[KEY_HOME_SHOW_STATS]       = o.getBoolean("home_show_stats")
        if (o.has("home_show_diary"))           p[KEY_HOME_SHOW_DIARY]       = o.getBoolean("home_show_diary")
        // Perfil terapêutico vai no backup; a chave dos recursos de dose e o aceite do aviso NÃO
        // (no outro celular a pessoa lê o aviso e liga de novo).
        if (o.has("therapy_profile")) com.gluview.therapy.ProfileCodec.decode(o.getString("therapy_profile"))
            ?.let { p[KEY_THERAPY_PROFILE] = com.gluview.therapy.ProfileCodec.encode(it) }
        // Suavização vai no backup; calibração não (é por sensor, e o sensor é outro).
        if (o.has("smoothing_method")) p[KEY_SMOOTHING] = o.getString("smoothing_method")
        // Janela flutuante: volta DESLIGADA no outro celular (a permissão de sobrepor não vem
        // junto no backup; quem quiser liga de novo e concede ali).
        if (o.has("floating_config")) p[KEY_FLOATING_CONFIG] =
            com.gluview.app.overlay.FloatingConfig.decode(o.getString("floating_config")).copy(enabled = false).encode()
        // Modo cabeceira: "abrir sozinho" volta desligado (depende da permissão de sobrepor) e a
        // fonte volta a automática (o par do espelho é deste celular).
        if (o.has("bedside_config")) p[KEY_BEDSIDE_CONFIG] = com.gluview.app.bedside.BedsideConfig
            .decode(o.getString("bedside_config")).copy(autoOpenOnCharge = false, returnAfterRestart = false,
                source = com.gluview.app.bedside.BedsideConfig.SOURCE_AUTO).encode()
        if (o.has("profile_target_low")) p[KEY_TARGET_LOW] = o.getDouble("profile_target_low").toFloat()
        if (o.has("profile_target_high")) p[KEY_TARGET_HIGH] = o.getDouble("profile_target_high").toFloat()
        if (o.has("profile_display_name")) p[KEY_PROFILE_DISPLAY_NAME] = o.getString("profile_display_name")
        if (o.has("report_patient_name")) p[KEY_REPORT_PATIENT_NAME] = o.getString("report_patient_name")
        if (o.has("profile_diabetes_type")) p[KEY_PROFILE_DIABETES_TYPE] = o.getString("profile_diabetes_type")
        if (o.has("profile_diagnosis_year")) p[KEY_PROFILE_DIAGNOSIS_YEAR] = o.getInt("profile_diagnosis_year")
        if (o.has("profile_wake_min")) p[KEY_PROFILE_WAKE_MIN] = o.getInt("profile_wake_min")
        if (o.has("profile_breakfast_min")) p[KEY_PROFILE_BREAKFAST_MIN] = o.getInt("profile_breakfast_min")
        if (o.has("profile_lunch_min")) p[KEY_PROFILE_LUNCH_MIN] = o.getInt("profile_lunch_min")
        if (o.has("profile_dinner_min")) p[KEY_PROFILE_DINNER_MIN] = o.getInt("profile_dinner_min")
        if (o.has("profile_bed_min")) p[KEY_PROFILE_BED_MIN] = o.getInt("profile_bed_min")
        if (o.has("profile_post_meal_hours")) p[KEY_PROFILE_POST_MEAL_HOURS] = o.getInt("profile_post_meal_hours")
        if (o.has("calendar_color_by_mean")) p[KEY_CALENDAR_COLOR_BY_MEAN] = o.getBoolean("calendar_color_by_mean")
        // Toggles de alerta
        if (o.has("alert_toggles")) {
            val at = o.getJSONObject("alert_toggles")
            val alertZones = listOf(GlucoseZone.URGENT_LOW, GlucoseZone.LOW, GlucoseZone.HIGH,
                GlucoseZone.URGENT_HIGH, GlucoseZone.STALE, GlucoseZone.QUICK_DROP)
            for (zone in alertZones) {
                for (type in AlertType.entries) {
                    val key = "alert_${type.name.lowercase()}_${zone.name.lowercase()}"
                    if (at.has(key)) p[alertKey(zone, type)] = at.getBoolean(key)
                }
            }
            // Alertas vindos de outro ajuste: a ciência dada aqui não vale para eles.
            p.remove(KEY_URGENT_LOW_OFF_ACK)
        }
        SettingsBackupCheck.requireValid(o, p[KEY_THRESHOLD_URGENT_LOW], p[KEY_THRESHOLD_LOW], p[KEY_THRESHOLD_HIGH], p[KEY_THRESHOLD_URGENT_HIGH])
    }
}
