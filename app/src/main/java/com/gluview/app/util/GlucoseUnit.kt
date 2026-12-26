package com.gluview.app.util

import com.gluview.app.domain.model.GlucoseReading
import java.util.Locale

enum class GlucoseUnit {
    MG_DL, MMOL_L;

    val label get() = if (this == MG_DL) "mg/dL" else "mmol/L"

    /** O único arredondamento do app, igual ao do relógio e ao do GluSync: 70,9 é 71. */
    fun Double.toDisplay(): String = when (this@GlucoseUnit) {
        MG_DL  -> Math.round(this).toString()
        MMOL_L -> String.format(Locale.getDefault(), "%.1f", this / 18.0)
    }

    /** O valor como a pessoa deve ler: "LO"/"HI" quando o sensor não mediu um número. */
    fun GlucoseReading.valueText(): String = rangeMark?.label ?: sgvMgDl.toDisplay()

    fun Double.deltaToDisplay(delta: Int): String {
        val converted = if (this@GlucoseUnit == MMOL_L) delta / 18.0 else delta.toDouble()
        return when {
            delta > 0 -> "+${if (this@GlucoseUnit == MG_DL) delta.toString() else String.format(Locale.getDefault(), "%.1f", converted)}"
            delta < 0 -> if (this@GlucoseUnit == MG_DL) delta.toString() else String.format(Locale.getDefault(), "%.1f", converted)
            else      -> "0"
        }
    }

    companion object {
        fun fromString(s: String) = entries.firstOrNull { it.name == s } ?: MG_DL
    }
}
