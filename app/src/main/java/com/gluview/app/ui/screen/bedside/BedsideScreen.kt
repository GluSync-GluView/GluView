package com.gluview.app.ui.screen.bedside

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.ProvideTextStyle
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import com.gluview.app.R
import com.gluview.app.bedside.BedsideAlarm
import com.gluview.app.bedside.BedsideSource
import com.gluview.app.bedside.LinkHealth
import com.gluview.app.domain.model.GlucoseZone
import com.gluview.app.ui.theme.GlucoseZoneColors
import com.gluview.app.util.GlucoseUnit
import com.gluview.app.util.epochMsToTimeOfDay
import kotlinx.coroutines.delay
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.random.Random

/** Cores da cabeceira: sempre fundo preto; à noite mais apagadas; opção toda em vermelho. */
internal data class BedsidePalette(val primary: Color, val secondary: Color, val faint: Color, val warn: Color, val red: Boolean)

internal fun bedsidePalette(night: Boolean, red: Boolean): BedsidePalette = when {
    red -> BedsidePalette(Color(0xFFE0453A), Color(0xFFB03A31), Color(0xFF5C1D18), Color(0xFFFF6B5E), true)
    night -> BedsidePalette(Color(0xFFD6D6D6), Color(0xFF9E9E9E), Color(0xFF3A3A3A), Color(0xFFFFB74D), false)
    else -> BedsidePalette(Color.White, Color(0xFFBDBDBD), Color(0xFF4A4A4A), Color(0xFFFFB74D), false)
}

/**
 * Plano 27, D1–D3 — a tela da cabeceira. Sem toque, só a leitura; o toque mostra os botões (e,
 * com alarme tocando, cala este alarme por 5 min). Com alarme, o motivo e "Silenciar 15/30 min" em
 * botões enormes. O conteúdo anda alguns pixels a cada 5 min (anti-queima, como o protetor de tela).
 */
@Composable
internal fun BedsideContent(
    state: BedsideUiState,
    onAcknowledge: () -> Unit,
    onSilence: (Int) -> Unit,
    onClearSilence: () -> Unit,
    onExit: () -> Unit,
    controlsInitiallyVisible: Boolean = false,
    moveAgainstBurnIn: Boolean = true
) {
    val palette = bedsidePalette(state.night, state.red)
    var controls by remember { mutableStateOf(controlsInitiallyVisible) }
    LaunchedEffect(controls) { if (controls && !controlsInitiallyVisible) { delay(CONTROLS_MS); controls = false } }
    var shift by remember { mutableStateOf(IntOffset.Zero) }
    val density = LocalDensity.current
    LaunchedEffect(moveAgainstBurnIn) {
        if (!moveAgainstBurnIn) return@LaunchedEffect
        while (true) {
            delay(BURN_IN_MS)
            with(density) {
                shift = IntOffset(((Random.nextFloat() * 2 - 1) * 14.dp.toPx()).roundToInt(),
                    ((Random.nextFloat() * 2 - 1) * 10.dp.toPx()).roundToInt())
            }
        }
    }
    val tapLabel = stringResource(if (state.ringing) R.string.bedside_tap_ack else R.string.bedside_tap_controls)
    BoxWithConstraints(
        Modifier.fillMaxSize().background(Color.Black)
            .clickable(remember { MutableInteractionSource() }, indication = null, onClickLabel = tapLabel) {
                if (state.ringing) onAcknowledge() else controls = !controls
            }
    ) {
        val landscape = maxWidth > maxHeight
        // lineHeight em em: o do tema vem em sp e, com a fonte do sistema grande, abria vãos enormes
        // entre as linhas de um mesmo texto.
        ProvideTextStyle(TextStyle(lineHeight = 1.25.em)) {
            BoxWithConstraints(Modifier.fillMaxSize().safeDrawingPadding().offset { shift }.padding(16.dp)) {
                // Fora do escopo do BoxWithConstraints (Row/Column) maxWidth/maxHeight não valem: guarda aqui.
                val boxW = maxWidth
                val boxH = maxHeight
                if (landscape) {
                    Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(20.dp)) {
                        val leftW = boxW * 0.54f
                        Column(Modifier.weight(1.15f).fillMaxSize(), verticalArrangement = Arrangement.Center) {
                            ValueBlock(state, palette, numberSize = min(leftW.value * 0.34f, boxH.value * 0.44f).dp)
                        }
                        Column(Modifier.weight(1f).fillMaxSize(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Clock(state, palette, size = min((boxW * 0.46f).value * 0.2f, boxH.value * 0.17f).dp)
                            MiniChart(state, palette, Modifier.fillMaxWidth().weight(1f))
                            StatusLines(state, palette)
                        }
                    }
                } else {
                    Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(10.dp),
                        horizontalAlignment = Alignment.CenterHorizontally) {
                        Clock(state, palette, size = min(boxW.value * 0.15f, boxH.value * 0.075f).dp)
                        Spacer(Modifier.weight(0.25f))
                        ValueBlock(state, palette, numberSize = min(boxW.value * 0.34f, boxH.value * 0.2f).dp,
                            centered = true)
                        Spacer(Modifier.weight(0.25f))
                        MiniChart(state, palette, Modifier.fillMaxWidth().weight(1f).heightIn(max = boxH * 0.3f))
                        StatusLines(state, palette)
                    }
                }
            }
        }
        if (state.ringing && state.alarm != null) {
            // Tela inteira preta por trás do painel: deitado, o relógio aparecia cortado acima dele.
            // Sem clickable aqui: o toque fora dos botões continua chegando ao reconhecer (5 min).
            Box(Modifier.fillMaxSize().background(Color.Black), contentAlignment = Alignment.Center) {
                AlarmPanel(state, palette, onSilence, wide = landscape, modifier = Modifier)
            }
        }
        AnimatedVisibility(controls && !state.ringing, enter = fadeIn(), exit = fadeOut(),
            modifier = Modifier.align(Alignment.BottomCenter)) {
            Controls(state, palette, onSilence, onClearSilence, onExit, wide = landscape)
        }
    }
}

// ── Pedaços ──────────────────────────────────────────────────────────────────

@Composable
private fun Dp.asSp(): TextUnit = with(LocalDensity.current) { this@asSp.toSp() }

/**
 * Fonte que cresce com a fonte do sistema só até [MAX_FONT_SCALE]: a cabeceira é uma tela fixa, sem
 * rolagem, e com a fonte em 200% as linhas de baixo e o painel do alarme não cabem (a leitura em si
 * já é dimensionada pela largura da tela).
 */
@Composable
private fun cappedSp(base: Float): TextUnit {
    val d = LocalDensity.current
    return with(d) { (base * min(d.fontScale, MAX_FONT_SCALE)).dp.toSp() }
}

@Composable
private fun Clock(state: BedsideUiState, palette: BedsidePalette, size: Dp) {
    Text(epochMsToTimeOfDay(state.nowMs, state.timeFormat), color = palette.secondary, fontSize = size.asSp(),
        fontWeight = FontWeight.Light, maxLines = 1, softWrap = false)
}

@Composable
private fun ValueBlock(state: BedsideUiState, palette: BedsidePalette, numberSize: Dp, centered: Boolean = false) {
    val stale = state.valueMgDl == null || state.stale
    val text = if (stale) "--" else with(state.unit) { state.valueMgDl!!.toDisplay() }
    // Cabe pela LARGURA (ignora a fonte grande do sistema, como o protetor de tela): 3 caracteres
    // é a medida; 4 ("12.5", "--.-") encolhe na proporção.
    val size = numberSize * (3f / max(3, text.length))
    val color = when {
        stale -> palette.secondary
        palette.red -> palette.primary
        else -> GlucoseZoneColors.text(state.zone ?: GlucoseZone.NORMAL, dark = true)
    }
    val zoneName = state.zone?.takeIf { !stale && it != GlucoseZone.NORMAL }?.let { stringResource(zoneRes(it)) }
    val described = if (stale) stringResource(R.string.bedside_no_reading)
        else listOfNotNull(text, state.unit.label, state.arrow.takeIf { it.isNotBlank() }, zoneName).joinToString(" ")
    Column(horizontalAlignment = if (centered) Alignment.CenterHorizontally else Alignment.Start,
        modifier = Modifier.semantics(mergeDescendants = true) { contentDescription = described; heading() }) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(text, color = color, fontSize = size.asSp(), fontWeight = FontWeight.SemiBold, maxLines = 1,
                softWrap = false, style = TextStyle(lineHeight = size.asSp()))
            if (!stale && state.arrow.isNotBlank()) {
                Spacer(Modifier.width(6.dp))
                Text(state.arrow, color = color, fontSize = (size * 0.5f).asSp(), maxLines = 1, softWrap = false)
            }
        }
        val sub = subline(state, stale)
        Text(sub, color = if (stale) palette.warn else palette.secondary, fontSize = (numberSize * 0.16f).coerceAtMost(30.dp).asSp(),
            maxLines = 2, overflow = TextOverflow.Ellipsis, textAlign = if (centered) TextAlign.Center else TextAlign.Start)
        if (zoneName != null) {
            Text(zoneName, color = if (palette.red) palette.primary else color,
                fontSize = (numberSize * 0.16f).coerceAtMost(30.dp).asSp(), fontWeight = FontWeight.SemiBold)
        }
    }
}

@Composable
private fun subline(state: BedsideUiState, stale: Boolean): String {
    val age = state.ageMinutes
    if (stale) {
        if (age == null || state.valueMgDl == null) return stringResource(R.string.bedside_waiting)
        return stringResource(R.string.bedside_last_reading, with(state.unit) { state.valueMgDl.toDisplay() },
            epochMsToTimeOfDay(state.readingAtMs, state.timeFormat), age.toInt())
    }
    val ageText = if (age == null || age <= 0) stringResource(R.string.home_age_now)
        else stringResource(R.string.home_age_minutes_ago, age.toInt())
    val delta = state.delta?.takeIf { state.valueMgDl != null }?.let { d ->
        "${with(state.unit) { state.valueMgDl!!.deltaToDisplay(d) }} ${state.unit.label}"
    }
    return listOfNotNull(ageText, delta).joinToString(" · ")
}

private fun zoneRes(zone: GlucoseZone): Int = when (zone) {
    GlucoseZone.URGENT_LOW -> R.string.zone_urgent_low
    GlucoseZone.LOW -> R.string.zone_low
    GlucoseZone.HIGH -> R.string.zone_high
    GlucoseZone.URGENT_HIGH -> R.string.zone_urgent_high
    GlucoseZone.QUICK_DROP -> R.string.zone_quick_drop
    GlucoseZone.STALE -> R.string.zone_stale
    GlucoseZone.NORMAL -> R.string.zone_in_range
}

/** Linha de saúde: por onde chega, a conexão, a bateria deste celular e o alarme silenciado. */
@Composable
private fun StatusLines(state: BedsideUiState, palette: BedsidePalette) {
    val source = when (state.source) {
        BedsideSource.SENSOR -> stringResource(R.string.bedside_source_sensor)
        BedsideSource.GLUSYNC -> stringResource(R.string.bedside_source_glusync)
        BedsideSource.FOLLOWER -> stringResource(R.string.bedside_source_follower, state.patientName.ifBlank { "—" })
        BedsideSource.MIRROR -> stringResource(R.string.bedside_source_mirror, state.patientName.ifBlank { "—" })
    }
    val battery = state.batteryPct?.let { pct ->
        stringResource(if (state.charging == true) R.string.bedside_battery_charging else R.string.bedside_battery_unplugged, pct)
    }
    val small = cappedSp(15f)
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        // Alarme ativo mas calado (silêncio ou toque): o motivo continua escrito. Glicemia e "sem
        // leitura" já aparecem embaixo do número (faixa / "a última foi…"); aqui só os outros.
        val alarm = state.alarm
        if (alarm != null && !state.ringing && !alarm.isGlucose && alarm != BedsideAlarm.NO_DATA) {
            Text(alarmTitle(state), color = palette.warn, fontSize = cappedSp(17f), fontWeight = FontWeight.SemiBold,
                maxLines = 2, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
        }
        if (state.silencedUntilMs > 0) {
            Text(stringResource(R.string.bedside_silenced_until, epochMsToTimeOfDay(state.silencedUntilMs, state.timeFormat)),
                color = palette.warn, fontSize = small, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        if (state.serviceStopped) {
            Text(stringResource(R.string.bedside_service_stopped), color = palette.warn, fontSize = small, maxLines = 2,
                overflow = TextOverflow.Ellipsis)
        }
        val link = if (state.link == LinkHealth.DOWN) stringResource(R.string.bedside_link_down) else null
        Text(listOfNotNull(source, link).joinToString(" · "), color = if (link != null) palette.warn else palette.secondary,
            fontSize = small, maxLines = 2, overflow = TextOverflow.Ellipsis)
        if (battery != null) {
            Text(battery, color = if (state.charging == false && state.night) palette.warn else palette.secondary,
                fontSize = small, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
internal fun alarmTitle(state: BedsideUiState): String = when (state.alarm) {
    BedsideAlarm.URGENT_LOW -> stringResource(R.string.zone_urgent_low)
    BedsideAlarm.LOW -> stringResource(R.string.zone_low)
    BedsideAlarm.QUICK_DROP -> stringResource(R.string.zone_quick_drop)
    BedsideAlarm.HIGH -> stringResource(R.string.zone_high)
    BedsideAlarm.URGENT_HIGH -> stringResource(R.string.zone_urgent_high)
    BedsideAlarm.NO_DATA -> stringResource(R.string.bedside_alarm_no_data, (state.ageMinutes ?: state.noDataMin.toLong()).toInt())
    BedsideAlarm.NO_LINK -> stringResource(R.string.bedside_alarm_no_link)
    BedsideAlarm.BATTERY_LOW -> stringResource(R.string.bedside_alarm_battery, state.batteryPct ?: 0)
    BedsideAlarm.CHARGER_OFF -> stringResource(R.string.bedside_alarm_charger)
    null -> ""
}

/** Alarme tocando: motivo enorme e os dois botões de silenciar (o toque fora deles cala por 5 min). */
@Composable
private fun AlarmPanel(state: BedsideUiState, palette: BedsidePalette, onSilence: (Int) -> Unit, wide: Boolean, modifier: Modifier) {
    val accent = if (palette.red) palette.primary else if (state.alarm?.isGlucose == true)
        GlucoseZoneColors.text(state.zone ?: GlucoseZone.NORMAL, dark = true) else palette.warn
    // Fundo opaco: com transparência o número e as linhas de baixo apareciam por trás do texto.
    // Deitado, os dois botões ficam lado a lado para caber na altura; rolagem só como rede de segurança.
    Column(
        modifier.fillMaxWidth().safeDrawingPadding().padding(if (wide) 10.dp else 16.dp)
            .background(Color(0xFF101010), RoundedCornerShape(20.dp)).verticalScroll(rememberScrollState())
            .padding(if (wide) 14.dp else 20.dp)
            .semantics(mergeDescendants = false) { liveRegion = LiveRegionMode.Assertive },
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(if (wide) 10.dp else 14.dp)
    ) {
        Text(alarmTitle(state), color = accent, fontSize = cappedSp(34f), fontWeight = FontWeight.Bold, textAlign = TextAlign.Center,
            lineHeight = 1.2.em, modifier = Modifier.semantics { heading() })
        if (state.alarm?.isGlucose == true && state.valueMgDl != null) {
            Text("${with(state.unit) { state.valueMgDl.toDisplay() }} ${state.arrow}".trim(), color = accent,
                fontSize = cappedSp(30f), fontWeight = FontWeight.SemiBold)
        }
        val colors = ButtonDefaults.buttonColors(containerColor = if (palette.red) Color(0xFF5C1D18) else Color(0xFF2E2E2E),
            contentColor = if (palette.red) palette.primary else Color.White)
        @Composable
        fun SilenceButton(minutes: Int, m: Modifier) {
            Button(onClick = { onSilence(minutes) }, colors = colors, shape = RoundedCornerShape(16.dp),
                modifier = m.heightIn(min = 72.dp)) {
                Text(stringResource(R.string.bedside_silence_minutes, minutes), fontSize = cappedSp(22f),
                    fontWeight = FontWeight.SemiBold, textAlign = TextAlign.Center, lineHeight = 1.15.em)
            }
        }
        if (wide) {
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.fillMaxWidth()) {
                for (minutes in SILENCE_OPTIONS) SilenceButton(minutes, Modifier.weight(1f))
            }
        } else {
            for (minutes in SILENCE_OPTIONS) SilenceButton(minutes, Modifier.fillMaxWidth())
        }
        Text(stringResource(R.string.bedside_tap_hint, com.gluview.app.bedside.BedsideRules.ACK_MIN),
            color = palette.secondary, fontSize = cappedSp(15f), lineHeight = 1.25.em, textAlign = TextAlign.Center)
    }
}

@Composable
private fun Controls(
    state: BedsideUiState, palette: BedsidePalette, onSilence: (Int) -> Unit, onClearSilence: () -> Unit, onExit: () -> Unit,
    wide: Boolean
) {
    val colors = ButtonDefaults.outlinedButtonColors(contentColor = if (palette.red) palette.primary else Color.White)
    @Composable
    fun Btn(text: String, onClick: () -> Unit, m: Modifier) {
        OutlinedButton(onClick, colors = colors, modifier = m.heightIn(min = 56.dp)) {
            Text(text, textAlign = TextAlign.Center)
        }
    }
    val silence: @Composable (Modifier) -> Unit = { m ->
        if (state.silencedUntilMs > 0) {
            Btn(stringResource(R.string.bedside_unsilence), onClearSilence, m)
        } else {
            for (minutes in SILENCE_OPTIONS) Btn(stringResource(R.string.bedside_silence_minutes, minutes), { onSilence(minutes) }, m)
        }
    }
    // Fundo opaco: as linhas de status por trás não podem aparecer entre os botões.
    Column(
        Modifier.fillMaxWidth().background(Color.Black).safeDrawingPadding().padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        if (wide) {
            // Deitado: os três numa linha só, para não cobrir a tela inteira.
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                silence(Modifier.weight(1f))
                Btn(stringResource(R.string.bedside_exit), onExit, Modifier.weight(1f))
            }
        } else {
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                silence(Modifier.weight(1f))
            }
            Btn(stringResource(R.string.bedside_exit), onExit, Modifier.fillMaxWidth())
        }
    }
}

/**
 * Mini gráfico das últimas 3 h: linhas dos limites baixo/alto e um ponto por leitura (cor da faixa,
 * ou vermelho no modo vermelho). Leve de propósito — o gráfico da Home pesa num celular velho.
 */
@Composable
private fun MiniChart(state: BedsideUiState, palette: BedsidePalette, modifier: Modifier) {
    val measurer = rememberTextMeasurer()
    val t = state.thresholds
    val now = state.nowMs
    val from = now - BedsideViewModel.HISTORY_HOURS * 3_600_000L
    val points = state.history.filter { it.timestampMs in from..now }
    val unit = state.unit
    val description = stringResource(R.string.bedside_chart_desc, BedsideViewModel.HISTORY_HOURS)
    Canvas(modifier.semantics { contentDescription = description }) {
        // Espremido (deitado + fonte grande) o gráfico não diz nada: some, em vez de virar risco.
        if (size.width <= 0f || size.height < MIN_CHART_HEIGHT.toPx()) return@Canvas
        val labelStyle = TextStyle(color = palette.secondary, fontSize = 12.sp)
        val labelW = measurer.measure(fmt(unit, 400f), labelStyle).size.width + 6.dp.toPx()
        val left = labelW
        val r = 3.dp.toPx()
        // Reserva o raio do ponto à direita: o ponto de agora não sai cortado na borda.
        val w = size.width - left - r
        val values = points.map { it.sgvMgDl }
        val lo = min(40f, (values.minOrNull() ?: 40f) - 10f).coerceAtLeast(30f)
        val hi = max(max(250f, t.high + 40f), (values.maxOrNull() ?: 0f) + 10f).coerceAtMost(450f)
        fun y(v: Float) = size.height - (v - lo) / (hi - lo) * size.height
        fun x(ms: Long) = left + (ms - from).toFloat() / (now - from).toFloat() * w
        val dash = PathEffect.dashPathEffect(floatArrayOf(8.dp.toPx(), 6.dp.toPx()))
        for (limit in listOf(t.low, t.high)) {
            val yy = y(limit)
            drawLine(palette.faint, Offset(left, yy), Offset(size.width, yy), strokeWidth = 1.5.dp.toPx(), pathEffect = dash)
            val label = measurer.measure(fmt(unit, limit), labelStyle)
            drawText(label, topLeft = Offset(0f, (yy - label.size.height / 2f).coerceIn(0f, max(0f, size.height - label.size.height))))
        }
        for (p in points) {
            val c = if (palette.red) palette.primary else GlucoseZoneColors.text(t.classify(p.sgvMgDl.toDouble()), dark = true)
            drawCircle(c, r, Offset(x(p.timestampMs), y(p.sgvMgDl.coerceIn(lo, hi))))
        }
    }
}

private fun fmt(unit: GlucoseUnit, mgDl: Float): String = with(unit) { mgDl.toDouble().toDisplay() }

private val SILENCE_OPTIONS = listOf(15, 30)
private const val MAX_FONT_SCALE = 1.3f
private val MIN_CHART_HEIGHT = 48.dp
private const val CONTROLS_MS = 8_000L
private const val BURN_IN_MS = 5 * 60_000L
