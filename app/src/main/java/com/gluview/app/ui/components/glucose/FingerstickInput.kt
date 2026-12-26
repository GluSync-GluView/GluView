package com.gluview.app.ui.components.glucose

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import com.gluview.app.R
import com.gluview.app.ui.screen.diary.parseDecimalInput
import com.gluview.app.util.GlucoseUnit
import com.gluview.app.util.formatGlucose
import com.gluview.app.util.formatGlucoseWithUnit
import kotlin.math.roundToInt

/** Ponta de dedo aceita para corrigir um sensor (mg/dL). */
internal val FINGERSTICK_MGDL = 40..400

/** Ponta de dedo digitada na unidade da pessoa ("6,5" ou "6.5" em mmol/L), em mg/dL; null se não for número ou fugir da faixa. */
internal fun fingerstickMgDl(text: String, unit: GlucoseUnit): Int? {
    val typed = parseDecimalInput(text) ?: return null
    return (if (unit == GlucoseUnit.MMOL_L) typed * 18.0 else typed).roundToInt().takeIf { it in FINGERSTICK_MGDL }
}

/** O mesmo valor nas duas unidades, a da pessoa primeiro: "6,5 mmol/L (117 mg/dL)". */
internal fun glucoseInBothUnits(mgdl: Int, unit: GlucoseUnit): String {
    val other = if (unit == GlucoseUnit.MMOL_L) GlucoseUnit.MG_DL else GlucoseUnit.MMOL_L
    return "${formatGlucoseWithUnit(mgdl.toDouble(), unit)} (${formatGlucoseWithUnit(mgdl.toDouble(), other)})"
}

/** Campo da ponta de dedo na unidade da pessoa, com o erro da faixa aceita. */
@Composable
internal fun FingerstickField(text: String, onTextChange: (String) -> Unit, unit: GlucoseUnit, help: String? = null) {
    val invalid = text.isNotBlank() && fingerstickMgDl(text, unit) == null
    val support = if (!invalid) help else stringResource(R.string.fingerstick_out_of_range,
        formatGlucose(FINGERSTICK_MGDL.first.toDouble(), unit), formatGlucose(FINGERSTICK_MGDL.last.toDouble(), unit), unit.label)
    OutlinedTextField(
        value = text,
        onValueChange = { new -> onTextChange(new.filter { it.isDigit() || it == ',' || it == '.' }.take(5)) },
        label = { Text(stringResource(R.string.fingerstick_label)) },
        suffix = { Text(unit.label) },
        singleLine = true,
        isError = invalid,
        supportingText = support?.let { { Text(it) } },
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
        modifier = Modifier.fillMaxWidth()
    )
}
