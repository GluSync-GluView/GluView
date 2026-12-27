package com.gluview.app.ui.components.glucose

import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import com.gluview.app.R
import com.gluview.app.ui.components.kit.GluCallout
import com.gluview.app.ui.components.kit.Tone
import com.gluview.therapy.GlucoseBlock

/** Por que a leitura não vale para dose, em palavras: as mesmas na calculadora e no envio ao AndroidAPS. */
@StringRes
internal fun GlucoseBlock.reasonRes(): Int = when (this) {
    GlucoseBlock.FUTURE -> R.string.dose_block_future
    GlucoseBlock.OLD -> R.string.dose_block_old
    GlucoseBlock.OUT_OF_RANGE -> R.string.dose_block_range
    GlucoseBlock.SENSOR_WARMUP -> R.string.dose_block_warmup
    GlucoseBlock.SENSOR_UNPROVEN -> R.string.dose_block_unproven
    GlucoseBlock.SOURCE_UNCONFIRMED -> R.string.dose_block_origin
    GlucoseBlock.CALIBRATION_PENDING -> R.string.dose_block_calibration
    GlucoseBlock.DISPLAY_ONLY -> R.string.dose_block_display
    GlucoseBlock.SENSOR_WARNING -> R.string.dose_block_warning
}

@Composable
internal fun doseBlocksText(blocks: Set<GlucoseBlock>): String = blocks.sorted().map { stringResource(it.reasonRes()) }.joinToString("; ")

/** A última leitura ficou no GluView: quem usa o AndroidAPS precisa saber que ele está sem glicemia, e por quê. */
@Composable
internal fun GlucoseHeldCallout(blocks: Set<GlucoseBlock>) {
    if (blocks.isNotEmpty()) GluCallout(stringResource(R.string.dose_feed_held, doseBlocksText(blocks)), tone = Tone.Warning)
}
