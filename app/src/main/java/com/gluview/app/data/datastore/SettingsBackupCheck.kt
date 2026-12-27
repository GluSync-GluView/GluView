package com.gluview.app.data.datastore

import com.gluview.app.domain.model.GlucoseThresholds
import com.gluview.app.domain.profile.PatientProfile
import com.gluview.therapy.ProfileCodec
import org.json.JSONObject
import java.time.Year

/** O backup tem um valor que não serve; [part] diz em que grupo, para a pessoa saber o que olhar. */
class InvalidBackup(val part: Part) : Exception("backup recusado: $part") {
    enum class Part { FILE, LIMITS, ALERTS, PROFILE }
}

/**
 * O que um backup não pode trazer: um limite que nunca alarmaria, uma repetição a cada 0 minuto, uma hora que não existe.
 * Tema, unidade e outras escolhas de tela que esta versão não conhece ficam de fora: a leitura delas já volta ao padrão.
 */
internal object SettingsBackupCheck {
    fun requireValid(o: JSONObject, urgentLow: Float?, low: Float?, high: Float?, urgentHigh: Float?) {
        fun require(ok: Boolean, part: InvalidBackup.Part) { if (!ok) throw InvalidBackup(part) }
        fun within(range: IntRange, vararg keys: String) = keys.all { !o.has(it) || o.getInt(it) in range }

        require(o.has("version"), InvalidBackup.Part.FILE)
        val default = GlucoseThresholds.DEFAULT
        require(GlucoseThresholds(urgentLow ?: default.urgentLow, low ?: default.low, high ?: default.high, urgentHigh ?: default.urgentHigh).isValid,
            InvalidBackup.Part.LIMITS)
        require(within(1..60, "predictive_minutes", "realarm_interval", "call_alert_delay") && within(0..23, "quiet_start_hour", "quiet_end_hour"),
            InvalidBackup.Part.ALERTS)
        val targets = PatientProfile.isValidTargetRange(
            o.optDouble("profile_target_low", PatientProfile.DEFAULT_TARGET_LOW.toDouble()).toFloat(),
            o.optDouble("profile_target_high", PatientProfile.DEFAULT_TARGET_HIGH.toDouble()).toFloat())
        val times = within(0..1439, "profile_wake_min", "profile_breakfast_min", "profile_lunch_min", "profile_dinner_min", "profile_bed_min")
        val year = !o.has("profile_diagnosis_year") || PatientProfile.isValidDiagnosisYear(o.getInt("profile_diagnosis_year"), Year.now().value)
        val therapy = !o.has("therapy_profile") || ProfileCodec.decode(o.getString("therapy_profile")) != null
        require(targets && times && year && therapy, InvalidBackup.Part.PROFILE)
    }
}
