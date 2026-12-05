package com.gluview.app.ui.screen.calendar

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.CalendarMonth
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import com.gluview.app.R
import com.gluview.app.data.diary.DiaryType
import com.gluview.app.data.repository.DayDetail
import com.gluview.app.domain.insights.CalendarDay
import com.gluview.app.domain.insights.CalendarMonth
import com.gluview.app.domain.insights.DayTone
import com.gluview.app.domain.insights.Moment
import com.gluview.app.domain.insights.MomentKind
import com.gluview.app.domain.insights.MomentSource
import com.gluview.app.domain.insights.RangeZone
import com.gluview.app.domain.model.GlucoseZone
import com.gluview.app.ui.components.kit.AppModalBottomSheet
import com.gluview.app.ui.components.kit.CappedFontScale
import com.gluview.app.ui.components.kit.ChoiceChips
import com.gluview.app.ui.components.kit.EmptyState
import com.gluview.app.ui.components.kit.ErrorState
import com.gluview.app.ui.components.kit.GluCallout
import com.gluview.app.ui.components.kit.GluCard
import com.gluview.app.ui.components.kit.GluSection
import com.gluview.app.ui.components.kit.Tone
import com.gluview.app.ui.components.kit.graphicColor
import com.gluview.app.ui.screen.diary.color
import com.gluview.app.ui.theme.Spacing
import com.gluview.app.util.DiaryText
import com.gluview.app.util.GlucoseUnit
import com.gluview.app.util.TimeFormat
import com.gluview.app.util.epochMsToTimeOfDay
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.YearMonth
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.time.format.TextStyle
import java.time.temporal.WeekFields
import java.util.Locale
import kotlin.math.roundToInt

/**
 * Plano 24, P3 — calendário glicêmico (aba do Histórico). [onOpenChart] leva o gráfico ao dia.
 */
@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
@Composable
fun CalendarScreen(onOpenChart: (LocalDate) -> Unit = {}, vm: CalendarViewModel = hiltViewModel()) {
    val ui by vm.ui.collectAsState()
    CalendarContent(
        state = ui,
        onShiftMonth = vm::shiftMonth,
        onColorByMean = vm::setColorByMean,
        onDay = vm::openDay,
        onRetry = vm::retry
    )
    val day = ui.selectedDay
    if (day != null) {
        AppModalBottomSheet(onDismissRequest = vm::closeDay) {
            DaySheet(day, ui.dayDetail, ui.unit, ui.timeFormat, onOpenChart = { vm.closeDay(); onOpenChart(day) })
        }
    }
}

@Composable
internal fun CalendarContent(
    state: CalendarUiState,
    onShiftMonth: (Long) -> Unit,
    onColorByMean: (Boolean) -> Unit,
    onDay: (LocalDate) -> Unit,
    onRetry: () -> Unit
) {
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = Spacing.md, vertical = Spacing.sm),
        verticalArrangement = Arrangement.spacedBy(Spacing.sm)
    ) {
        if (state.isFollowerOnly) {
            EmptyState(title = stringResource(R.string.calendar_title), body = stringResource(R.string.calendar_follower_unavailable),
                icon = Icons.Default.CalendarMonth)
            return@Column
        }
        MonthHeader(state.month, state.data, onShiftMonth)
        when {
            state.loading && state.data?.month != state.month ->
                Box(Modifier.fillMaxWidth().height(280.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
            state.error -> ErrorState(message = stringResource(R.string.calendar_load_error), onRetry = onRetry)
            state.data != null -> MonthGrid(state.data, state.unit, onDay)
        }
        Legend(state.colorByMean, state.unit)
        ChoiceChips(
            options = listOf(false, true),
            selected = state.colorByMean,
            onSelect = onColorByMean,
            label = { stringResource(if (it) R.string.calendar_color_by_mean else R.string.calendar_color_by_tir) }
        )
        Text(stringResource(R.string.calendar_hint), style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun MonthHeader(month: YearMonth, data: CalendarMonth?, onShift: (Long) -> Unit) {
    val locale = Locale.getDefault()
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
        IconButton(onClick = { onShift(-1) }) {
            Icon(Icons.AutoMirrored.Filled.KeyboardArrowLeft, contentDescription = stringResource(R.string.calendar_prev_month),
                tint = MaterialTheme.colorScheme.onSurface)
        }
        Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
            Text(month.month.getDisplayName(TextStyle.FULL_STANDALONE, locale).replaceFirstChar { it.titlecase(locale) } + " ${month.year}",
                style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurface)
            if (data != null && data.month == month) {
                Text(pluralStringResource(R.plurals.calendar_days_with_data, data.daysWithData, data.daysWithData),
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        IconButton(onClick = { onShift(1) }, enabled = month.isBefore(YearMonth.now())) {
            Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = stringResource(R.string.calendar_next_month),
                tint = if (month.isBefore(YearMonth.now())) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.outline)
        }
    }
}

@Composable
internal fun DayTone.color(): Color = when (this) {
    DayTone.GOOD -> GlucoseZone.NORMAL.graphicColor()
    DayTone.ATTENTION -> GlucoseZone.HIGH.graphicColor()
    DayTone.BAD -> GlucoseZone.URGENT_LOW.graphicColor()
    DayTone.NONE -> MaterialTheme.colorScheme.surfaceVariant
}

@Composable
private fun MonthGrid(data: CalendarMonth, unit: GlucoseUnit, onDay: (LocalDate) -> Unit) {
    val locale = Locale.getDefault()
    val firstDow = WeekFields.of(locale).firstDayOfWeek
    val weekDays = (0 until 7).map { firstDow.plus(it.toLong()) }
    val offset = ((data.month.atDay(1).dayOfWeek.value - firstDow.value) + 7) % 7
    val cells: List<CalendarDay?> = List(offset) { null } + data.days
    val today = LocalDate.now()
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(Modifier.fillMaxWidth()) {
            weekDays.forEach { d ->
                Text(d.getDisplayName(TextStyle.NARROW_STANDALONE, locale), Modifier.weight(1f), textAlign = TextAlign.Center,
                    style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        cells.chunked(7).forEach { week ->
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                for (i in 0 until 7) {
                    val day = week.getOrNull(i)
                    if (day == null) Spacer(Modifier.weight(1f)) else DayCell(day, unit, day.date == today, day.date.isAfter(today),
                        Modifier.weight(1f)) { onDay(day.date) }
                }
            }
        }
    }
}

@Composable
private fun DayCell(day: CalendarDay, unit: GlucoseUnit, isToday: Boolean, future: Boolean, modifier: Modifier, onClick: () -> Unit) {
    val hasData = day.stats != null
    val bg = day.tone.color()
    val fg = if (hasData) Color.White else MaterialTheme.colorScheme.onSurfaceVariant
    val mean = day.stats?.meanMgDl?.let { with(unit) { it.toDisplay() } }
    val desc = buildString {
        append(day.date.format(DateTimeFormatter.ofLocalizedDate(FormatStyle.LONG)))
        if (mean != null) append(", ").append(mean).append(' ').append(unit.label)
    }
    Box(
        modifier
            .aspectRatio(0.82f)
            .alpha(if (day.lowCoverage) 0.5f else if (future) 0.35f else 1f)
            .background(bg, RoundedCornerShape(10.dp))
            .then(if (isToday) Modifier.border(2.dp, MaterialTheme.colorScheme.primary, RoundedCornerShape(10.dp)) else Modifier)
            .clickable(enabled = !future, onClick = onClick)
            .semantics { contentDescription = desc },
        contentAlignment = Alignment.Center
    ) {
        // Célula de ~46dp: com fonte 2,0 a média era cortada ("14" no lugar de 140). Teto de 1,2×;
        // a leitura completa continua no TalkBack (contentDescription) e na folha do dia.
        CappedFontScale(1.2f) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text(day.date.dayOfMonth.toString(), style = MaterialTheme.typography.labelSmall, color = fg, maxLines = 1)
                if (mean != null) Text(mean, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Bold, color = fg,
                    maxLines = 1, softWrap = false)
            }
        }
        if (day.hypo) {
            Box(
                Modifier.align(Alignment.TopEnd).padding(4.dp).size(9.dp)
                    .background(GlucoseZone.URGENT_LOW.graphicColor(), CircleShape)
                    .border(1.5.dp, Color.White, CircleShape)
            )
        }
    }
}

@Composable
private fun Legend(byMean: Boolean, unit: GlucoseUnit) {
    GluCard {
        Column(verticalArrangement = Arrangement.spacedBy(Spacing.xxs)) {
            LegendRow(DayTone.GOOD.color(), stringResource(if (byMean) R.string.calendar_legend_mean_in else R.string.calendar_legend_tir_good))
            LegendRow(DayTone.ATTENTION.color(), stringResource(if (byMean) R.string.calendar_legend_mean_high else R.string.calendar_legend_tir_attention))
            LegendRow(DayTone.BAD.color(), stringResource(if (byMean) R.string.calendar_legend_mean_low else R.string.calendar_legend_tir_bad))
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Spacing.xs)) {
                Box(Modifier.size(14.dp), contentAlignment = Alignment.Center) {
                    Box(Modifier.size(9.dp).background(GlucoseZone.URGENT_LOW.graphicColor(), CircleShape))
                }
                Text(stringResource(R.string.calendar_legend_hypo, with(unit) { 70.0.toDisplay() }), style = MaterialTheme.typography.bodySmall)
            }
            Text(stringResource(R.string.calendar_legend_low_coverage), style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun LegendRow(color: Color, text: String) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Spacing.xs)) {
        Box(Modifier.size(14.dp).background(color, RoundedCornerShape(4.dp)))
        Text(text, style = MaterialTheme.typography.bodySmall)
    }
}

// ── Folha do dia ──────────────────────────────────────────────────────────────────────────────

@Composable
internal fun DaySheet(
    date: LocalDate, detail: DayDetail?, unit: GlucoseUnit, timeFormat: TimeFormat, onOpenChart: () -> Unit,
    // Exposto para o harness mostrar a folha rolada até os momentos (telas do marketing).
    scrollState: androidx.compose.foundation.ScrollState = rememberScrollState()
) {
    Column(
        Modifier.fillMaxWidth().verticalScroll(scrollState).padding(horizontal = Spacing.md)
            .navigationBarsPadding().padding(bottom = Spacing.lg),
        verticalArrangement = Arrangement.spacedBy(Spacing.sm)
    ) {
        Text(date.format(DateTimeFormatter.ofLocalizedDate(FormatStyle.FULL)).replaceFirstChar { it.titlecase(Locale.getDefault()) },
            style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
        if (detail == null) {
            Box(Modifier.fillMaxWidth().height(160.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
            return@Column
        }
        val s = detail.stats
        if (s == null) {
            GluCallout(stringResource(R.string.calendar_day_no_data), tone = Tone.Neutral)
        } else {
            val tone = com.gluview.app.domain.insights.GlycemicCalendar.toneByTir(s)
            GluCallout(
                stringResource(R.string.calendar_day_summary,
                    with(unit) { s.meanMgDl.toDisplay() }, unit.label, s.tirPct.roundToInt(),
                    with(unit) { s.minMgDl.toDisplay() }, with(unit) { s.maxMgDl.toDisplay() }),
                title = stringResource(when (tone) {
                    DayTone.GOOD -> R.string.calendar_day_good
                    DayTone.ATTENTION -> R.string.calendar_day_attention
                    else -> R.string.calendar_day_bad
                }),
                tone = when (tone) { DayTone.GOOD -> Tone.Success; DayTone.ATTENTION -> Tone.Warning; else -> Tone.Danger }
            )
            if (s.hasHypo) GluCallout(pluralStringResource(R.plurals.calendar_day_hypos, s.hypoEvents.size, s.hypoEvents.size), tone = Tone.Danger)
            if (s.lowCoverage) GluCallout(stringResource(R.string.calendar_day_low_coverage, s.coveragePct.roundToInt()), tone = Tone.Warning)
            DayMiniChart(detail, Modifier.fillMaxWidth().height(120.dp))
        }

        if (detail.moments.isNotEmpty()) {
            GluSection(stringResource(R.string.moments_title), description = stringResource(R.string.moments_desc)) {
                GluCard {
                    Column(verticalArrangement = Arrangement.spacedBy(Spacing.xs)) {
                        detail.moments.forEach { MomentRow(it, unit, timeFormat) }
                    }
                }
            }
        }

        val ctx = LocalContext.current
        if (detail.diary.isNotEmpty()) {
            val text = DiaryText(ctx, unit)
            GluSection(stringResource(R.string.calendar_day_diary)) {
                GluCard {
                    Column(verticalArrangement = Arrangement.spacedBy(Spacing.xs)) {
                        detail.diary.forEach { e ->
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Spacing.xs)) {
                                Box(Modifier.size(10.dp).background(DiaryType.of(e.type).color(), CircleShape))
                                Text(epochMsToTimeOfDay(e.occurredAt, timeFormat), style = MaterialTheme.typography.labelLarge)
                                Text(text.describe(e), style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
                            }
                        }
                    }
                }
            }
        }
        OutlinedButton(onClick = onOpenChart, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.calendar_open_chart)) }
    }
}

@Composable
private fun MomentRow(m: Moment, unit: GlucoseUnit, timeFormat: TimeFormat) {
    val color = when (m.zone) {
        RangeZone.LOW -> GlucoseZone.URGENT_LOW.graphicColor()
        RangeZone.HIGH -> GlucoseZone.HIGH.graphicColor()
        RangeZone.IN_RANGE -> GlucoseZone.NORMAL.graphicColor()
        null -> MaterialTheme.colorScheme.outline
    }
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Spacing.xs)) {
        Box(Modifier.size(10.dp).background(color, CircleShape))
        Column(Modifier.weight(1f)) {
            Text(stringResource(momentLabel(m.kind)), style = MaterialTheme.typography.bodyMedium)
            val sub = buildString {
                append(epochMsToTimeOfDay(m.targetMs, timeFormat))
                append(" · ")
                append(stringResource(when (m.source) {
                    MomentSource.DIARY -> R.string.moment_source_diary
                    MomentSource.HABITUAL -> R.string.moment_source_habitual
                    MomentSource.FIXED -> R.string.moment_source_fixed
                }))
                if (m.kind.isPostMeal && m.peakMgDl != null) {
                    append(" · ")
                    append(stringResource(R.string.moment_peak, with(unit) { m.peakMgDl.toDisplay() }))
                    m.riseMgDl?.let { r -> append(" (").append(if (r >= 0) "+" else "").append(with(unit) { r.toDisplay() }).append(')') }
                }
            }
            Text(sub, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Text(
            m.valueMgDl?.let { with(unit) { it.toDisplay() } } ?: stringResource(R.string.moment_no_reading),
            style = MaterialTheme.typography.titleMedium,
            fontWeight = if (m.valueMgDl != null) FontWeight.SemiBold else FontWeight.Normal,
            color = if (m.valueMgDl != null) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

internal fun momentLabel(kind: MomentKind): Int = when (kind) {
    MomentKind.NIGHT -> R.string.moment_night
    MomentKind.FASTING -> R.string.moment_fasting
    MomentKind.PRE_BREAKFAST -> R.string.moment_pre_breakfast
    MomentKind.POST_BREAKFAST -> R.string.moment_post_breakfast
    MomentKind.PRE_LUNCH -> R.string.moment_pre_lunch
    MomentKind.POST_LUNCH -> R.string.moment_post_lunch
    MomentKind.PRE_DINNER -> R.string.moment_pre_dinner
    MomentKind.POST_DINNER -> R.string.moment_post_dinner
    MomentKind.BEDTIME -> R.string.moment_bedtime
}

/** Mini-gráfico de 24 h com a faixa do perfil (sem eixo: quem quer detalhe abre o gráfico). */
@Composable
private fun DayMiniChart(detail: DayDetail, modifier: Modifier) {
    val (from, to) = com.gluview.app.domain.insights.GlycemicCalendar.dayBounds(detail.date, java.time.ZoneId.systemDefault())
    val line = MaterialTheme.colorScheme.onSurface
    val band = GlucoseZone.NORMAL.graphicColor().copy(alpha = 0.18f)
    val grid = MaterialTheme.colorScheme.outlineVariant
    val pts = detail.points
    val low = detail.profile.targetLowMgDl.toDouble()
    val high = detail.profile.targetHighMgDl.toDouble()
    GluCard {
        Canvas(modifier.semantics { contentDescription = "" }) {
            // Escala cobre o dia inteiro: um 39 não pode sair pela borda de baixo (visto no S23, 21/11).
            val maxV = maxOf(300.0, (pts.maxOfOrNull { it.mgDl } ?: 0.0) + 10)
            val minV = minOf(40.0, (pts.minOfOrNull { it.mgDl } ?: 40.0) - 5)
            fun x(t: Long) = ((t - from).toFloat() / (to - from)) * size.width
            fun y(v: Double) = (size.height * (1 - (v - minV) / (maxV - minV))).toFloat()
            drawRect(band, topLeft = Offset(0f, y(high)), size = androidx.compose.ui.geometry.Size(size.width, y(low) - y(high)))
            for (h in listOf(6, 12, 18)) {
                val gx = size.width * h / 24f
                drawLine(grid, Offset(gx, 0f), Offset(gx, size.height), strokeWidth = 1f)
            }
            val path = Path()
            var prevT = -1L
            pts.forEach { p ->
                val px = x(p.timeMs); val py = y(p.mgDl)
                if (prevT < 0 || p.timeMs - prevT > 20 * 60_000L) path.moveTo(px, py) else path.lineTo(px, py)
                prevT = p.timeMs
            }
            drawPath(path, line, style = Stroke(width = 2.dp.toPx()))
        }
    }
}
