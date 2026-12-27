package com.gluview.app.ui.components.glucose

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.gluview.app.R
import com.gluview.app.data.sibionics.SibionicsFineTune
import com.gluview.app.ui.components.kit.Fact
import com.gluview.app.ui.components.kit.FactList
import com.gluview.app.ui.components.kit.GluCallout
import com.gluview.app.ui.components.kit.GluCard
import com.gluview.app.ui.components.kit.GluSection
import com.gluview.app.ui.components.kit.Tone
import com.gluview.app.util.GlucoseUnit
import com.gluview.app.util.TimeFormat
import com.gluview.app.util.formatDateTime
import com.gluview.app.util.formatGlucoseWithUnit
import java.text.DecimalFormat
import java.text.DecimalFormatSymbols
import java.util.Locale
import kotlin.math.abs

private const val MMOL_TO_MGDL = 18.0182

/** Fator ainda não lido (0) ou 1,000: o sensor está no valor de fábrica. */
internal fun isFactoryFactor(factor: Double) = factor <= 0.0 || abs(factor - 1.0) < 0.001

/** "1,042" no idioma da tela. */
internal fun factorText(factor: Double): String =
    DecimalFormat("0.000", DecimalFormatSymbols.getInstance(Locale.getDefault())).format(if (isFactoryFactor(factor)) 1.0 else factor)

/**
 * Ajuste fino do Sibionics por ponta de dedo (redesign visual, Fase 8). O Libre 2 brasileiro usa a tela
 * Calibração e suavização e o europeu tem a calibração dele.
 *
 * [rawMmol] é a leitura de fábrica (0 = ainda sem leitura), medida em [readAtMs]; o valor digitado vai em
 * mg/dL. [refusal]: por que o último valor digitado não pôde ser usado.
 */
@Composable
fun CalibrationCard(
    title: String,
    description: String,
    rawMmol: Double,
    readAtMs: Long,
    factor: Double,
    unit: GlucoseUnit,
    timeFormat: TimeFormat,
    refusal: String?,
    onCalibrate: (Int) -> Unit,
    onReset: () -> Unit
) {
    var ref by rememberSaveable { mutableStateOf("") }
    val factory = isFactoryFactor(factor)
    val hasReading = rawMmol > 0.0
    val typed = fingerstickMgDl(ref, unit)
    fun shown(mmol: Double) = formatGlucoseWithUnit(Math.rint(mmol * MMOL_TO_MGDL), unit)
    GluSection(title, description = description) {
        GluCard {
            if (hasReading) {
                FactList(buildList {
                    add(Fact(stringResource(R.string.calibration_factory_reading), shown(rawMmol)))
                    if (!factory) add(Fact(stringResource(R.string.calibration_adjusted_reading), shown(rawMmol * factor)))
                    add(Fact(stringResource(R.string.calibration_read_at), formatDateTime(readAtMs, timeFormat)))
                    add(Fact(stringResource(R.string.calibration_factor),
                        if (factory) stringResource(R.string.calibration_factor_factory, factorText(factor)) else factorText(factor)))
                })
            } else {
                GluCallout(stringResource(R.string.sensorscan_waiting_reading), tone = Tone.Info)
            }
            // Veio de uma versão sem limite.
            if (!factory && factor !in SibionicsFineTune.FACTORS) GluCallout(stringResource(R.string.calibration_factor_unsafe), tone = Tone.Danger)
            FingerstickField(ref, { ref = it }, unit, help = stringResource(R.string.calibration_meter_help))
            refusal?.let { GluCallout(it, tone = Tone.Warning) }
            Button(
                onClick = { typed?.let(onCalibrate); ref = "" },
                enabled = hasReading && typed != null,
                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
            ) { Text(stringResource(if (factory) R.string.sensorscan_adjust else R.string.sensorscan_readjust)) }
            if (!factory) {
                OutlinedButton(onClick = onReset, modifier = Modifier.fillMaxWidth()) {
                    Text(stringResource(R.string.sensorscan_restore_factory))
                }
            }
            if (!hasReading) {
                Text(stringResource(R.string.calibration_needs_reading), style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}
