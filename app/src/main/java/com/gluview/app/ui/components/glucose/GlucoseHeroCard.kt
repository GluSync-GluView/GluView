package com.gluview.app.ui.components.glucose

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.gluview.app.R
import com.gluview.app.domain.model.GlucoseThresholds
import com.gluview.app.domain.model.GlucoseZone
import com.gluview.app.ui.components.kit.CappedFontScale
import com.gluview.app.ui.components.kit.graphicColor
import com.gluview.app.ui.theme.GluType
import com.gluview.app.ui.theme.Spacing
import com.gluview.app.ui.theme.glucoseZoneTextColor

/** Teto de escala do número da glicemia: 72sp a 2,0x não cabe numa tela de 360dp. */
private const val GLUCOSE_VALUE_MAX_FONT_SCALE = 1.3f

/** Largura do slot da seta, reservada dos DOIS lados do número para ele ficar no centro real. */
private val ArrowSlotWidth = 64.dp

/** Zona da leitura a partir do valor (seguidor e acompanhado, que só recebem o número). */
fun glucoseZoneFor(sgvMgDl: Double, thresholds: GlucoseThresholds = GlucoseThresholds.DEFAULT, arrow: String = ""): GlucoseZone =
    thresholds.classify(sgvMgDl, arrow)

/** Tendência em palavras para o TalkBack (a seta sozinha é lida como "seta para a direita"). */
@Composable
fun trendLabel(directionOrArrow: String): String? = when (directionOrArrow) {
    "DoubleUp", "↑↑" -> stringResource(R.string.trend_double_up)
    "SingleUp", "↑" -> stringResource(R.string.trend_single_up)
    "FortyFiveUp", "↗" -> stringResource(R.string.trend_forty_five_up)
    "Flat", "→" -> stringResource(R.string.trend_flat)
    "FortyFiveDown", "↘" -> stringResource(R.string.trend_forty_five_down)
    "SingleDown", "↓" -> stringResource(R.string.trend_single_down)
    "DoubleDown", "↓↓" -> stringResource(R.string.trend_double_down)
    else -> null
}

/**
 * Card ÚNICO da leitura atual (redesign visual, Fase 3) — Home, seguidor e acompanhado tinham 3
 * versões. Número e seta na cor de texto da zona (contraste >= 4,5:1), sem quebrar com fonte grande
 * (escala limitada), unidade centralizada, linha de status que quebra em vez de cortar palavra, e
 * uma parada só para o TalkBack, que fala a zona por extenso:
 * "Glicemia 135 mg/dL, estável, no alvo. Medida às 14:36."
 *
 * Os slots [statusStart]/[statusEnd] (conexão e idade do sensor na Home) e [below] (aviso de sem
 * sinal) ficam com quem chama; ações neles continuam focáveis à parte.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun GlucoseHeroCard(
    valueText: String,
    arrow: String,
    unitLabel: String,
    zone: GlucoseZone,
    modifier: Modifier = Modifier,
    trendDescription: String? = trendLabel(arrow),
    timeText: String? = null,
    timeIsOld: Boolean = false,
    subtitle: String? = null,
    statusStart: (@Composable () -> Unit)? = null,
    statusEnd: (@Composable () -> Unit)? = null,
    below: (@Composable () -> Unit)? = null,
    /** Linha centralizada logo acima da linha de status (passos e calorias na Home). */
    activity: (@Composable () -> Unit)? = null,
    /** Home (pedido do Felipe, 14/11/2026): um pouco mais baixo, para sobrar altura ao gráfico. */
    compact: Boolean = false,
    /**
     * Sensor sem comunicar (pedido do Felipe, 12/12/2026): o último valor não é mais a glicemia
     * atual. Mostra o número riscado, em cinza, sem seta (a tendência já não vale) e com o cartão
     * cinza, para ninguém tomar o valor velho pelo atual.
     */
    noSignal: Boolean = false
) {
    val shownZone = if (noSignal) GlucoseZone.STALE else zone
    val color = glucoseZoneTextColor(shownZone)
    val zoneName = stringResource(zoneLabelRes(shownZone))
    // Sem a hora (seguidor e acompanhado), não fala "Medida às —": fala a linha de baixo ("+5 · agora").
    val a11y = if (noSignal) {
        stringResource(R.string.glucose_hero_a11y_no_signal, valueText, unitLabel, timeText ?: subtitle ?: "")
    } else if (timeText != null) {
        stringResource(R.string.glucose_hero_a11y, valueText, unitLabel, trendDescription ?: arrow, zoneName, timeText)
    } else {
        listOfNotNull(
            stringResource(R.string.glucose_hero_a11y_no_time, valueText, unitLabel, trendDescription ?: arrow, zoneName),
            subtitle
        ).joinToString(" ")
    }
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(24.dp),
        // Sem sinal: cinza bem visível (os 12% das zonas ficariam quase brancos).
        color = if (noSignal) MaterialTheme.colorScheme.surfaceVariant else zone.graphicColor().copy(alpha = 0.12f)
    ) {
        Column(
            Modifier.fillMaxWidth().padding(horizontal = Spacing.lg, vertical = if (compact) Spacing.xs else Spacing.sm),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(if (compact) 0.dp else Spacing.xxs)
        ) {
            // Leitura principal: uma parada só do TalkBack com a frase completa.
            Column(
                Modifier.fillMaxWidth().clearAndSetSemantics { contentDescription = a11y },
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                CappedFontScale(GLUCOSE_VALUE_MAX_FONT_SCALE) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Spacer(Modifier.width(ArrowSlotWidth))
                        Text(valueText, style = if (compact) GluType.GlucoseValueCompact else GluType.GlucoseValue,
                            color = color, maxLines = 1, softWrap = false,
                            textDecoration = if (noSignal) TextDecoration.LineThrough else null)
                        Box(Modifier.width(ArrowSlotWidth), contentAlignment = Alignment.CenterStart) {
                            if (!noSignal) Text(arrow, style = if (compact) GluType.GlucoseArrowCompact else GluType.GlucoseArrow,
                                color = color, maxLines = 1, softWrap = false,
                                modifier = Modifier.padding(start = Spacing.xs))
                        }
                    }
                }
                // Só a unidade, centralizada (o selo da zona ao lado ou à direita foi testado e saiu
                // a pedido do mantenedor em 18/10; a zona segue na cor e na leitura do TalkBack).
                Text(unitLabel, style = if (compact) MaterialTheme.typography.titleSmall else MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (subtitle != null) {
                    Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            activity?.invoke()
            if (statusStart != null || timeText != null || statusEnd != null) {
                // Conexão — horário da medição — sensor. Quebra de linha em vez de cortar palavra
                // ("Conecta/do" com fonte grande).
                // Hora SEMPRE no centro (alinhada com o valor e a unidade): antes, com SpaceBetween,
                // um lado mais largo ("Sensor 14d ⚠") empurrava a hora para fora do meio (S23, 14/11).
                // Com fonte grande ou tela estreita os três não cabem: a hora sobe para uma linha só
                // dela e conexão/sensor ficam embaixo, inteiros (antes "Conecta" cortado).
                HeroFooter(
                    start = statusStart,
                    time = timeText?.let { t -> {
                        Text(t, style = MaterialTheme.typography.bodyMedium, maxLines = 1, softWrap = false,
                            color = if (timeIsOld) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                            textAlign = TextAlign.Center,
                            modifier = Modifier.clearAndSetSemantics { })
                    } },
                    end = statusEnd,
                    modifier = Modifier.fillMaxWidth().padding(top = if (compact) 0.dp else Spacing.xxs)
                )
            }
            below?.invoke()
        }
    }
}

private fun zoneLabelRes(zone: GlucoseZone): Int = when (zone) {
    GlucoseZone.URGENT_LOW -> R.string.zone_urgent_low
    GlucoseZone.LOW -> R.string.zone_low
    GlucoseZone.NORMAL -> R.string.zone_in_range
    GlucoseZone.HIGH -> R.string.zone_high
    GlucoseZone.URGENT_HIGH -> R.string.zone_urgent_high
    GlucoseZone.QUICK_DROP -> R.string.zone_quick_drop
    GlucoseZone.STALE -> R.string.zone_stale
}

/**
 * Rodapé do cartão: conexão à esquerda, hora NO CENTRO (alinhada com o valor) e sensor à direita.
 * Se um dos lados não cabe na sua metade, a hora vai para uma linha só dela, em cima, e os lados
 * ficam na linha de baixo (ou um em cada linha, se nem assim couberem). Nunca corta palavra.
 */
@Composable
private fun HeroFooter(
    start: (@Composable () -> Unit)?,
    time: (@Composable () -> Unit)?,
    end: (@Composable () -> Unit)?,
    modifier: Modifier = Modifier
) {
    androidx.compose.ui.layout.Layout(
        content = {
            Box { start?.invoke() }
            Box { time?.invoke() }
            Box { end?.invoke() }
        },
        modifier = modifier
    ) { measurables, constraints ->
        val maxW = constraints.maxWidth
        val gap = Spacing.xs.roundToPx()
        val (mStart, mTime, mEnd) = measurables
        val inf = androidx.compose.ui.unit.Constraints.Infinity
        val sW = mStart.maxIntrinsicWidth(inf)
        val tW = mTime.maxIntrinsicWidth(inf)
        val eW = mEnd.maxIntrinsicWidth(inf)
        val side = ((maxW - tW) / 2 - gap).coerceAtLeast(0)
        fun c(w: Int) = androidx.compose.ui.unit.Constraints(maxWidth = w.coerceIn(0, maxW))
        if (sW <= side && eW <= side) {
            val ps = mStart.measure(c(side)); val pt = mTime.measure(c(maxW)); val pe = mEnd.measure(c(side))
            val h = maxOf(ps.height, pt.height, pe.height)
            layout(maxW, h) {
                ps.place(0, (h - ps.height) / 2)
                pt.place((maxW - pt.width) / 2, (h - pt.height) / 2)
                pe.place(maxW - pe.width, (h - pe.height) / 2)
            }
        } else {
            val pt = mTime.measure(c(maxW))
            val sideBySide = sW + eW + gap <= maxW
            val ps = mStart.measure(c(if (sideBySide) sW else maxW))
            val pe = mEnd.measure(c(if (sideBySide) maxW - ps.width - gap else maxW))
            val row2 = if (sideBySide) maxOf(ps.height, pe.height) else ps.height + pe.height
            layout(maxW, pt.height + row2) {
                pt.place((maxW - pt.width) / 2, 0)
                if (sideBySide) {
                    ps.place(0, pt.height + (row2 - ps.height) / 2)
                    pe.place(maxW - pe.width, pt.height + (row2 - pe.height) / 2)
                } else {
                    ps.place(0, pt.height)
                    pe.place(maxW - pe.width, pt.height + ps.height)
                }
            }
        }
    }
}
