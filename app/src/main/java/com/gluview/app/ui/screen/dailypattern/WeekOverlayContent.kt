package com.gluview.app.ui.screen.dailypattern

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.gluview.app.R
import com.gluview.app.domain.insights.OverlayDay
import com.gluview.app.domain.insights.WeekOverlay
import com.gluview.app.ui.components.kit.ErrorState
import com.gluview.app.ui.components.kit.GluCard
import com.gluview.app.ui.theme.LocalAppDarkTheme
import com.gluview.app.ui.theme.Spacing
import com.gluview.app.util.formatGlucose
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.format.TextStyle as DateTextStyle
import java.util.Locale
import kotlin.math.abs

/*
 * Plano 27, C5 — sobreposição semanal. Cores das 7 curvas: as 7 primeiras posições da paleta
 * categórica de referência, em ordem fixa por dia da semana (a cor segue o dia, não muda com o
 * filtro), validadas no validador de paleta (CVD e visão normal) contra a superfície do cartão
 * claro (#F3F3F9) e escuro (#1D2024). No claro, 4 cores ficam abaixo de 3:1 de contraste: por isso a
 * identidade nunca é só a cor — chips com o nome do dia e a lista dos dias embaixo do gráfico.
 */
private val DAY_COLORS_LIGHT = longArrayOf(0xFF257DE0, 0xFFF47230, 0xFF00B894, 0xFFF2A600, 0xFFEE7FAC, 0xFF008A17, 0xFF6A4CE2)
private val DAY_COLORS_DARK = longArrayOf(0xFF338CED, 0xFFE76624, 0xFF00A888, 0xFFD28E05, 0xFFE24D8B, 0xFF0AAC23, 0xFF9887EF)

internal fun dayColor(d: DayOfWeek, dark: Boolean): Color =
    Color((if (dark) DAY_COLORS_DARK else DAY_COLORS_LIGHT)[d.value - 1])

/** Escala do eixo Y igual à do resto do app. */
private const val Y_MIN = 40.0
private const val Y_MAX = 300.0

/** Dias que aparecem com os filtros atuais (só os que têm leitura). */
internal fun WeekUiState.shownDays(): List<OverlayDay> =
    overlay?.days.orEmpty().filter { d ->
        d.points.isNotEmpty() && d.dayOfWeek in visibleDays && (!onlyEvents || d.hasHypo || d.hasHyper)
    }

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun WeekOverlayContent(
    state: WeekUiState,
    onShiftWeek: (Long) -> Unit,
    onToggleDay: (DayOfWeek) -> Unit,
    onOnlyEvents: (Boolean) -> Unit,
    onSelectDay: (LocalDate?) -> Unit,
    onRetry: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val dark = LocalAppDarkTheme.current
    val locale = Locale.getDefault()
    val dateFmt = remember(locale) { DateTimeFormatter.ofPattern("d MMM", locale) }
    val dayFmt = remember(locale) { DateTimeFormatter.ofPattern("dd/MM", locale) }
    val rangeText = stringResource(R.string.week_range, state.weekStart.format(dateFmt), state.weekStart.plusDays(6).format(dateFmt))

    Column(modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(Spacing.xs)) {
        // Semana e setas.
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = { onShiftWeek(-1) }) {
                Icon(Icons.AutoMirrored.Filled.KeyboardArrowLeft, contentDescription = stringResource(R.string.week_prev),
                    tint = MaterialTheme.colorScheme.onSurface)
            }
            Text(rangeText, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.weight(1f), textAlign = androidx.compose.ui.text.style.TextAlign.Center)
            IconButton(onClick = { onShiftWeek(1) }, enabled = !state.isCurrentWeek) {
                Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = stringResource(R.string.week_next),
                    tint = if (state.isCurrentWeek) MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f) else MaterialTheme.colorScheme.onSurface)
            }
        }
        // Filtros: um chip por dia (nome + cor = legenda) e "só dias com hipo/hiper".
        FlowRow(horizontalArrangement = Arrangement.spacedBy(Spacing.xxs), verticalArrangement = Arrangement.spacedBy(Spacing.xxs)) {
            DayOfWeek.entries.forEach { d ->
                FilterChip(
                    selected = d in state.visibleDays,
                    onClick = { onToggleDay(d) },
                    label = { Text(d.getDisplayName(DateTextStyle.SHORT, locale)) },
                    leadingIcon = { Box(Modifier.size(10.dp).background(dayColor(d, dark), CircleShape)) }
                )
            }
            FilterChip(selected = state.onlyEvents, onClick = { onOnlyEvents(!state.onlyEvents) },
                label = { Text(stringResource(R.string.week_only_events)) })
        }

        val overlay = state.overlay
        when {
            state.loading && overlay == null ->
                Box(Modifier.fillMaxWidth().height(260.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
            state.error != null && overlay == null ->
                ErrorState(stringResource(R.string.history_load_error_body), onRetry = onRetry, detail = state.error)
            overlay == null || !overlay.hasData ->
                Text(stringResource(R.string.week_empty), style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            else -> {
                val shown = state.shownDays()
                val selected = shown.firstOrNull { it.date == state.selected }
                Text(
                    selected?.let { d ->
                        stringResource(R.string.week_selected, dayLabel(d.date, locale, dayFmt),
                            d.meanMgDl?.let { formatGlucose(it, state.unit) } ?: "—", unitNoBreak(state.unit.label))
                    } ?: stringResource(R.string.week_tap_hint),
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                GluCard {
                    if (shown.isEmpty()) {
                        Text(stringResource(R.string.week_filtered_empty), style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                    } else {
                        WeekChart(state, shown, dark, onSelectDay,
                            stringResource(R.string.week_chart_desc, rangeText, shown.size))
                    }
                }
                // Lista dos dias: identidade por nome (não só cor) e toque para destacar.
                GluCard {
                    Column {
                        overlay.days.filter { it.dayOfWeek in state.visibleDays }.forEachIndexed { i, d ->
                            if (i > 0) HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                            DayRow(d, state, dark, locale, dayFmt, onSelectDay)
                        }
                    }
                }
            }
        }
    }
}

/** "mg/dL" não quebra na barra (word joiner depois da "/"). */
private fun unitNoBreak(label: String) = label.replace("/", "/\u2060")

private fun dayLabel(d: LocalDate, locale: Locale, fmt: DateTimeFormatter) =
    d.dayOfWeek.getDisplayName(DateTextStyle.SHORT, locale) + " " + d.format(fmt)

@Composable
private fun DayRow(d: OverlayDay, state: WeekUiState, dark: Boolean, locale: Locale, fmt: DateTimeFormatter, onSelectDay: (LocalDate?) -> Unit) {
    val hidden = d.points.isEmpty() || (state.onlyEvents && !d.hasHypo && !d.hasHyper)
    val isSelected = d.date == state.selected
    Row(
        Modifier.fillMaxWidth().heightIn(min = 44.dp)
            .then(if (hidden) Modifier else Modifier.clickable(role = Role.Button) { onSelectDay(d.date) })
            .semantics(mergeDescendants = true) { selected = isSelected }
            .padding(vertical = Spacing.xxs),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Spacing.xs)
    ) {
        Box(Modifier.size(12.dp).background(dayColor(d.dayOfWeek, dark).copy(alpha = if (hidden) 0.3f else 1f), CircleShape))
        Column(Modifier.weight(1f)) {
            Text(dayLabel(d.date, locale, fmt), style = MaterialTheme.typography.bodyMedium, maxLines = 1, softWrap = false,
                color = MaterialTheme.colorScheme.onSurface,
                fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal)
            val details = buildList {
                add(d.meanMgDl?.let { formatGlucose(it, state.unit) + " " + unitNoBreak(state.unit.label) }
                    ?: stringResource(R.string.week_no_data_day))
                if (d.hasHypo) add(stringResource(R.string.week_badge_hypo))
                if (d.hasHyper) add(stringResource(R.string.week_badge_hyper))
            }
            Text(details.joinToString(" · "), style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

/** Geometria do gráfico, compartilhada entre o desenho e o toque. */
private class ChartBox(width: Float, height: Float, density: Float) {
    val left = 36f * density
    val right = 8f * density
    val top = 8f * density
    val bottom = 20f * density
    val w = width - left - right
    val h = height - top - bottom
    fun x(hour: Double) = left + (hour / 24.0 * w).toFloat()
    fun y(mg: Double) = top + ((1 - (mg.coerceIn(Y_MIN, Y_MAX) - Y_MIN) / (Y_MAX - Y_MIN)) * h).toFloat()
}

@Composable
private fun WeekChart(state: WeekUiState, shown: List<OverlayDay>, dark: Boolean, onSelectDay: (LocalDate?) -> Unit, description: String) {
    val measurer = rememberTextMeasurer()
    val labelColor = MaterialTheme.colorScheme.onSurfaceVariant
    val gridColor = MaterialTheme.colorScheme.outlineVariant
    val targetColor = MaterialTheme.colorScheme.primary
    val surface = MaterialTheme.colorScheme.surfaceContainerLow
    val labelStyle = TextStyle(fontSize = 11.sp, color = labelColor)
    val selected = state.selected
    Canvas(
        Modifier.fillMaxWidth().height(260.dp)
            .semantics { contentDescription = description }
            .pointerInput(shown, selected) {
                detectTapGestures { tap ->
                    val box = ChartBox(size.width.toFloat(), size.height.toFloat(), density)
                    val hour = ((tap.x - box.left) / box.w * 24.0)
                    val hit = shown.mapNotNull { d ->
                        val p = d.points.minByOrNull { abs(it.hour - hour) } ?: return@mapNotNull null
                        if (abs(p.hour - hour) > 0.5) return@mapNotNull null
                        d to abs(box.y(p.mgDl) - tap.y)
                    }.minByOrNull { it.second }
                    onSelectDay(hit?.takeIf { it.second <= 32.dp.toPx() }?.first?.date ?: selected)
                }
            }
    ) {
        val box = ChartBox(size.width, size.height, density)
        // Faixa-alvo ao fundo, limites tracejados e rótulos (texto nas cores de texto).
        drawRect(targetColor.copy(alpha = 0.08f), Offset(box.left, box.y(state.highMgDl)),
            Size(box.w, box.y(state.lowMgDl) - box.y(state.highMgDl)))
        listOf(state.lowMgDl, state.highMgDl).forEach { v ->
            drawLine(targetColor.copy(alpha = 0.6f), Offset(box.left, box.y(v)), Offset(box.left + box.w, box.y(v)), 1.dp.toPx(),
                pathEffect = PathEffect.dashPathEffect(floatArrayOf(6f, 6f)))
        }
        listOf(state.lowMgDl, state.highMgDl, Y_MAX).distinct().forEach { v ->
            val t = measurer.measure(formatGlucose(v, state.unit), labelStyle)
            drawText(t, topLeft = Offset(box.left - t.size.width - 4.dp.toPx(), box.y(v) - t.size.height / 2f))
        }
        for (hh in 0 until 24 step 3) {
            val gx = box.x(hh.toDouble())
            if (hh > 0) drawLine(gridColor.copy(alpha = 0.5f), Offset(gx, box.top), Offset(gx, box.top + box.h), 1f)
            val t = measurer.measure(String.format(Locale.ROOT, "%02d", hh), labelStyle)
            drawText(t, topLeft = Offset((gx - t.size.width / 2f).coerceAtLeast(box.left - t.size.width / 2f), box.top + box.h + 4.dp.toPx()))
        }
        // Curvas: as não destacadas primeiro; a destacada por cima, mais grossa e com anel da superfície.
        val (hi, rest) = shown.partition { it.date == selected }
        rest.forEach { d ->
            drawDay(d, box, dayColor(d.dayOfWeek, dark).copy(alpha = if (selected == null) 1f else 0.25f), 2.dp)
        }
        hi.forEach { d ->
            drawDay(d, box, surface, 5.dp)
            drawDay(d, box, dayColor(d.dayOfWeek, dark), 3.dp)
        }
    }
}

private fun DrawScope.drawDay(d: OverlayDay, box: ChartBox, color: Color, width: Dp) {
    val stroke = Stroke(width.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round)
    var path: Path? = null
    var prevHour = Double.NaN
    var count = 0
    fun flush() {
        val p = path ?: return
        if (count == 1) drawCircle(color, width.toPx(), Offset(box.x(prevHour), box.y(d.points.first { it.hour == prevHour }.mgDl)))
        else drawPath(p, color, style = stroke)
        path = null
        count = 0
    }
    d.points.forEach { pt ->
        if (path != null && pt.hour - prevHour > WeekOverlay.GAP_BREAK_H) flush()
        val px = box.x(pt.hour); val py = box.y(pt.mgDl)
        if (path == null) { path = Path().apply { moveTo(px, py) } } else path!!.lineTo(px, py)
        count++
        prevHour = pt.hour
    }
    flush()
}
