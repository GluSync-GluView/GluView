package com.gluview.app.domain.profile

import java.util.Locale
import kotlin.math.roundToInt

/**
 * Tipos de diabetes suportados no perfil do paciente (Plano 24, P1).
 * Valores de [key] coincidem com a coluna `diabetes_type` no GluSync.
 */
enum class DiabetesType(val key: String) {
    DM1("dm1"),
    DM2("dm2"),
    LADA("lada"),
    GESTATIONAL("gestational"),
    MODY("mody"),
    OTHER("other"),
    PREFER_NOT_TO_SAY("prefer_not_to_say");

    companion object {
        fun fromKey(key: String?): DiabetesType? =
            if (key.isNullOrBlank()) null else entries.firstOrNull { it.key == key }
    }
}

/**
 * Perfil do paciente guardado localmente no DataStore e sincronizado com o GluSync quando a nuvem
 * está ligada. A faixa-alvo ([targetLowMgDl]..[targetHighMgDl]) controla exibição, calendário,
 * momentos e resumo — nunca altera os limites de alerta (ADR-0005).
 */
data class PatientProfile(
    val displayName: String = "",
    val diabetesType: DiabetesType? = null,
    val diagnosisYear: Int? = null,
    val targetLowMgDl: Float = DEFAULT_TARGET_LOW,
    val targetHighMgDl: Float = DEFAULT_TARGET_HIGH,
    val wakeTimeMin: Int = DEFAULT_WAKE_MIN,
    val breakfastTimeMin: Int = DEFAULT_BREAKFAST_MIN,
    val lunchTimeMin: Int = DEFAULT_LUNCH_MIN,
    val dinnerTimeMin: Int = DEFAULT_DINNER_MIN,
    val bedTimeMin: Int = DEFAULT_BED_MIN,
    val postMealHours: Int = DEFAULT_POST_MEAL_HOURS
) {
    companion object {
        const val DEFAULT_TARGET_LOW = 70f
        const val DEFAULT_TARGET_HIGH = 180f
        const val DEFAULT_WAKE_MIN = 6 * 60 + 30       // 06:30
        const val DEFAULT_BREAKFAST_MIN = 7 * 60       // 07:00
        const val DEFAULT_LUNCH_MIN = 12 * 60 + 30     // 12:30
        const val DEFAULT_DINNER_MIN = 19 * 60 + 30    // 19:30
        const val DEFAULT_BED_MIN = 23 * 60            // 23:00
        const val DEFAULT_POST_MEAL_HOURS = 2
        const val MIN_TARGET_LOW = 40f
        const val MAX_TARGET_HIGH = 350f
        const val MIN_DIAGNOSIS_YEAR = 1900

        fun isValidTargetRange(lowMgDl: Float, highMgDl: Float): Boolean =
            lowMgDl.isFinite() && highMgDl.isFinite() &&
                lowMgDl >= MIN_TARGET_LOW && highMgDl <= MAX_TARGET_HIGH && lowMgDl < highMgDl

        fun isValidDiagnosisYear(year: Int, currentYear: Int): Boolean =
            year in MIN_DIAGNOSIS_YEAR..currentYear

        fun isValidTimeMin(minutes: Int): Boolean = minutes in 0 until 1440

        fun mgDlToMmol(mgDl: Float): Double = (mgDl / 18.0 * 10.0).roundToInt() / 10.0

        fun mmolToMgDl(mmol: Double): Float = (mmol * 18.0).roundToInt().toFloat()

        fun diagnosisYearsAgo(year: Int?, currentYear: Int): Int? =
            year?.takeIf { it in MIN_DIAGNOSIS_YEAR..currentYear }?.let { (currentYear - it).coerceAtLeast(0) }

        fun formatMinutes(minutes: Int, is24h: Boolean = true): String {
            val m = minutes.coerceIn(0, 1439)
            val h = m / 60
            val min = m % 60
            return if (is24h) {
                String.format(Locale.ROOT, "%02d:%02d", h, min)
            } else {
                val h12 = if (h % 12 == 0) 12 else h % 12
                val suffix = if (h < 12) "AM" else "PM"
                String.format(Locale.ROOT, "%d:%02d %s", h12, min, suffix)
            }
        }
    }
}
