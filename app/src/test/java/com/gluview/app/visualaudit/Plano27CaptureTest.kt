package com.gluview.app.visualaudit

import android.app.Application
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.unit.dp
import com.gluview.app.domain.insights.GlucosePoint
import com.gluview.app.domain.insights.PeriodComparison
import com.gluview.app.domain.insights.SummaryPeriod
import com.gluview.app.domain.insights.WeekOverlay
import com.gluview.app.ui.components.chart.ChartAppearance
import com.gluview.app.ui.screen.dailypattern.DailyPatternContent
import com.gluview.app.ui.screen.dailypattern.PatternMode
import com.gluview.app.ui.screen.dailypattern.PatternPeriod
import com.gluview.app.ui.screen.dailypattern.WeekUiState
import com.gluview.app.ui.screen.summary.PeriodSummaryContent
import com.gluview.app.ui.screen.summary.SummaryUiState
import com.gluview.app.ui.screen.summary.VariabilityInfoSheet
import com.gluview.app.util.GlucoseUnit
import org.junit.After
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.time.DayOfWeek
import java.time.Instant
import java.util.TimeZone
import kotlin.math.PI
import kotlin.math.sin

/**
 * Plano 27, Bloco C — extras de variabilidade no resumo, folha "O que é isso?" e sobreposição
 * semanal. Só com -Pgluview.visualaudit.screens=true.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], application = Application::class)
class Plano27CaptureTest {
    @get:Rule val compose = createEmptyComposeRule()
    private val run = System.getProperty("gluview.visualaudit.run")?.takeIf { it.isNotBlank() } ?: "local"
    private lateinit var harness: ScreenHarness
    private lateinit var savedZone: TimeZone

    @Before fun setUp() {
        assumeTrue("capturas de tela desligadas", System.getProperty("gluview.visualaudit.screens") == "true")
        savedZone = TimeZone.getDefault()
        TimeZone.setDefault(TimeZone.getTimeZone(GlucoseFixtures.ZONE))
        harness = ScreenHarness(compose, run)
    }

    @After fun tearDown() {
        if (::harness.isInitialized) harness.writeReport("plano27")
        if (::savedZone.isInitialized) TimeZone.setDefault(savedZone)
    }

    private fun shoot(name: String, content: @Composable (Variant) -> Unit) {
        for (v in Matrix.REDUCED) harness.capture("plano27", name, v, Chrome.NONE) { content(v) }
    }

    private val zone = GlucoseFixtures.ZONE
    private val now = GlucoseFixtures.FIXED_NOW
    private val day = 86_400_000L
    private fun unit(v: Variant) = if (v.lang == "en") GlucoseUnit.MMOL_L else GlucoseUnit.MG_DL

    /** Mesma curva do plano 24: refeições, um dia ruim por semana, hipo de madrugada às vezes. */
    private val points: List<GlucosePoint> = (0 until 40 * 288).mapNotNull { i ->
        val t = now - 40 * day + i * 300_000L
        val local = Instant.ofEpochMilli(t).atZone(zone)
        val minute = local.hour * 60 + local.minute
        val dayIdx = i / 288
        if (dayIdx % 11 == 5 && minute in 600..900) return@mapNotNull null // buraco no sensor
        var v = 115 + 15 * sin(minute / 1440.0 * 2 * PI) + ((i * 7919) % 21 - 10)
        for (meal in listOf(420, 750, 1170)) {
            val d = minute - meal
            if (d in 0..180) v += (if (dayIdx % 7 == 3) 150 else 85) * sin(d / 180.0 * PI)
        }
        if (dayIdx % 6 == 1 && minute in 120..160) v = 58.0
        GlucosePoint(t, v)
    }

    @Test fun resumo() {
        val s7 = PeriodComparison.compare(SummaryPeriod.D7, points, 70.0, 180.0, now, zone)
        check(s7.extras != null) { "cenário deveria ter extras" }
        shoot("resumo-extras") { v ->
            Column(Modifier.verticalScroll(rememberScrollState()).padding(16.dp)) {
                PeriodSummaryContent(SummaryUiState(SummaryPeriod.D7, s7, loading = false, unit = unit(v), visible = true), {})
            }
        }
        // Metade das leituras: cobertura < 70% → "dados insuficientes".
        val sparse = points.filterIndexed { i, _ -> i % 2 == 0 }
        val low = PeriodComparison.compare(SummaryPeriod.D7, sparse, 70.0, 180.0, now, zone)
        shoot("resumo-insuficiente") { v ->
            Column(Modifier.verticalScroll(rememberScrollState()).padding(16.dp)) {
                PeriodSummaryContent(SummaryUiState(SummaryPeriod.D7, low, loading = false, unit = unit(v), visible = true), {})
            }
        }
        shoot("folha-o-que-e") { _ -> VariabilityInfoSheet() }
    }

    @Test fun semana() {
        val today = Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
        val weekStart = WeekOverlay.weekStartOf(today).minusWeeks(1)
        val overlay = WeekOverlay.build(points, weekStart, zone, 180.0)
        val base = WeekUiState(weekStart = weekStart, overlay = overlay, isCurrentWeek = false)
        shoot("semana") { v ->
            DailyPatternContent(
                period = PatternPeriod.D7, points = emptyList(), isLoading = false, error = null,
                appearance = ChartAppearance(dark = v.dark), onPeriodSelected = {},
                mode = PatternMode.WEEK, week = base.copy(unit = unit(v))
            )
        }
        shoot("semana-destaque") { v ->
            DailyPatternContent(
                period = PatternPeriod.D7, points = emptyList(), isLoading = false, error = null,
                appearance = ChartAppearance(dark = v.dark), onPeriodSelected = {},
                mode = PatternMode.WEEK, week = base.copy(unit = unit(v), selected = weekStart.plusDays(3))
            )
        }
        shoot("semana-filtro") { v ->
            DailyPatternContent(
                period = PatternPeriod.D7, points = emptyList(), isLoading = false, error = null,
                appearance = ChartAppearance(dark = v.dark), onPeriodSelected = {},
                mode = PatternMode.WEEK,
                week = base.copy(unit = unit(v), onlyEvents = true, visibleDays = DayOfWeek.entries.toSet() - DayOfWeek.SUNDAY)
            )
        }
    }
}
