package com.gluview.app.visualaudit

import android.app.Application
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.unit.dp
import com.gluview.app.data.local.entity.EventLogEntity
import com.gluview.app.data.repository.DayDetail
import com.gluview.app.domain.insights.GlucosePoint
import com.gluview.app.domain.insights.GlycemicCalendar
import com.gluview.app.domain.insights.MealMoments
import com.gluview.app.domain.insights.PeriodComparison
import com.gluview.app.domain.insights.RangeStats
import com.gluview.app.domain.insights.SummaryPeriod
import com.gluview.app.domain.profile.DiabetesType
import com.gluview.app.domain.profile.PatientProfile
import com.gluview.app.ui.screen.calendar.CalendarContent
import com.gluview.app.ui.screen.calendar.CalendarUiState
import com.gluview.app.ui.screen.calendar.DaySheet
import com.gluview.app.ui.screen.history.HistoryScreen
import com.gluview.app.ui.screen.profile.ProfileContent
import com.gluview.app.ui.screen.profile.ProfileUiState
import com.gluview.app.ui.screen.summary.PeriodSummaryContent
import com.gluview.app.ui.screen.summary.SummaryUiState
import com.gluview.app.ui.screen.tir.TirContent
import com.gluview.app.util.GlucoseUnit
import com.gluview.app.util.TimeFormat
import org.junit.After
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId
import java.util.TimeZone
import kotlin.math.PI
import kotlin.math.sin

/**
 * Telas do marketing da 1.6.0 (Instagram): calendário, folha do dia, momentos, resumo comparado e
 * perfil, com uma paciente fictícia ("Ana") e um mês variado e determinístico. Pixel 6 (1080×2400),
 * tema escuro, português — o mesmo formato das telas de `assets/screens/1.5.0-novidades`.
 * Rodar: gradlew :app:testDebugUnitTest --tests "*Marketing160CaptureTest*"
 *   -Pgluview.visualaudit.screens=true -Pgluview.visualaudit.run=marketing-1.6.0 -Proborazzi.test.record=true
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], application = Application::class)
class Marketing160CaptureTest {
    @get:Rule val compose = createEmptyComposeRule()
    private val run = System.getProperty("gluview.visualaudit.run")?.takeIf { it.isNotBlank() } ?: "local"
    private lateinit var harness: ScreenHarness
    private lateinit var savedZone: TimeZone

    @Before fun setUp() {
        assumeTrue("capturas de tela desligadas", System.getProperty("gluview.visualaudit.screens") == "true")
        savedZone = TimeZone.getDefault()
        TimeZone.setDefault(TimeZone.getTimeZone(zone))
        harness = ScreenHarness(compose, run)
    }

    @After fun tearDown() { if (::savedZone.isInitialized) TimeZone.setDefault(savedZone) }

    private val variant = Variant(Profiles.PIXEL6, 1.0f, true, "pt")
    private fun shoot(name: String, content: @Composable () -> Unit) = harness.capture("marketing-1.6.0", name, variant, Chrome.NONE) { content() }

    private val zone: ZoneId = ZoneId.of("America/Sao_Paulo")
    private val today: LocalDate = LocalDate.of(2026, 11, 28)
    private val now: Long = today.atTime(20, 0).atZone(zone).toInstant().toEpochMilli()
    private val profile = PatientProfile(displayName = "Ana", diabetesType = DiabetesType.DM1, diagnosisYear = 2014)
    private val unit = GlucoseUnit.MG_DL

    /**
     * Um caractere por dia, do mais antigo (há 44 dias) até hoje: G = bom, H = bom com hipo de madrugada,
     * A = de atenção (mais tempo acima), B = fora da meta, S = troca de sensor (8 h sem dados).
     * A semana passada (antes dos últimos 7 dias) é pior que a atual, para o resumo comparado.
     */
    private val pattern = "GGAGHGGGAGGBGGHGGAGGGSGGHGGAGGGA" + "BHHAGAG" + "GHGGGGG" + "G"

    private fun dayOf(i: Int): LocalDate = today.minusDays((pattern.length - 1 - i).toLong())

    private val points: List<GlucosePoint> = pattern.flatMapIndexed { i, kind ->
        val date = dayOf(i)
        val start = date.atStartOfDay(zone).toInstant().toEpochMilli()
        (0 until 288).mapNotNull { s ->
            val t = start + s * 300_000L
            if (t > now) return@mapNotNull null
            val minute = s * 5
            if (kind == 'S' && minute in 540..1020) return@mapNotNull null
            // Ruído suave (sem serrilhado): duas senoides com fase por dia.
            val wobble = 5 * sin(minute / 37.0 + i) + 3 * sin(minute / 11.0 + i * 2)
            val base = when (kind) { 'A' -> 168.0; 'B' -> 205.0; else -> 112.0 } + 12 * sin(minute / 1440.0 * 2 * PI)
            var v = base + wobble
            val amp = when (kind) { 'A' -> 105.0; 'B' -> 100.0; else -> 55.0 + (i % 4) * 18 }
            for ((meal, k) in listOf(420 to 0.7, 765 to 1.0, 1185 to 0.9)) {
                val d = minute - meal
                if (d in 0..180) v += amp * k * sin(d / 180.0 * PI)
            }
            if (kind == 'H' && minute in 120..165) v = 61.0 + (s % 3)
            GlucosePoint(t, v.coerceIn(40.0, 400.0))
        }
    }

    @Test fun telas() {
        // Calendário de novembro (com hoje, 28, em destaque).
        val month = YearMonth.from(today)
        val cal = GlycemicCalendar.build(month, zone, points, 70.0, 180.0, false, now)
        shoot("celular-calendario") {
            HistoryScreen(initialTab = "calendar", subjectName = null,
                chartTab = {}, tirTab = {}, patternTab = {},
                calendarTab = { _ -> CalendarContent(CalendarUiState(month = month, data = cal, loading = false, unit = unit), {}, {}, {}, {}) })
        }

        // Folha de um dia com almoço registrado no diário (momentos "pelo diário").
        // Dia bom da última semana com o maior pico depois das refeições (i % 4 == 3).
        val date = dayOf(pattern.indices.filter { it >= pattern.length - 7 && pattern[it] == 'G' && it % 4 == 3 }.maxOrNull() ?: (pattern.length - 3))
        val (from, to) = GlycemicCalendar.dayBounds(date, zone)
        val lunch = from + (12 * 60 + 50) * 60_000L
        val diary = listOf(
            EventLogEntity(occurredAt = lunch, type = "meal", value = 65.0),
            EventLogEntity(occurredAt = lunch - 8 * 60_000L, type = "insulin", value = 5.0, subtype = "rapid")
        )
        val detail = DayDetail(date, RangeStats.compute(points, from, to, 70.0, 180.0, now),
            MealMoments.forDay(date, zone, points, listOf(lunch), profile, now),
            points.filter { it.timeMs in from until to }, diary, profile)
        shoot("celular-dia") {
            SheetSurface { DaySheet(date, detail, unit, TimeFormat.H24, {}) }
        }
        shoot("celular-momentos") {
            val scroll = rememberScrollState()
            LaunchedEffect(scroll.maxValue) { scroll.scrollTo((scroll.maxValue * 0.62f).toInt()) }
            SheetSurface { DaySheet(date, detail, unit, TimeFormat.H24, {}, scroll) }
        }

        // Resumo comparado de 7 dias, no topo da aba TIR.
        val firstDay = today.minusDays(7)
        val momentDays = generateSequence(firstDay) { it.plusDays(1) }.takeWhile { !it.isAfter(today) }
            .map { MealMoments.forDay(it, zone, points, emptyList(), profile, now) }.toList()
        val summary = PeriodComparison.compare(SummaryPeriod.D7, points, 70.0, 180.0, now, zone, MealMoments.averages(momentDays))
        shoot("celular-resumo") {
            HistoryScreen(initialTab = "tir", subjectName = null,
                chartTab = {}, patternTab = {}, calendarTab = { _ -> },
                tirTab = {
                    TirContent(state = Scenarios.tirState, onPeriodSelected = {}, chartDark = true, onRetry = {},
                        header = { PeriodSummaryContent(SummaryUiState(SummaryPeriod.D7, summary, loading = false, unit = unit, visible = true), {}) })
                })
        }

        // Ajustes › Perfil.
        shoot("celular-perfil") {
            ProfileContent(ProfileUiState(loaded = true, profile = profile, unit = unit), wizard = false,
                onBack = {}, onSave = {}, onSkip = {}, onTherapy = {}, currentYear = 2026)
        }
        shoot("celular-perfil-primeiro-uso") {
            ProfileContent(ProfileUiState(loaded = true, profile = profile, unit = unit), wizard = true,
                onBack = null, onSave = {}, onSkip = {}, onTherapy = {}, currentYear = 2026)
        }

        // Para conferir a variedade do mês no log do teste.
        println("marketing-1.6.0: " + cal.days.joinToString(" ") { "${it.date.dayOfMonth}:${it.tone.name.first()}${if (it.hypo) "h" else ""}${if (it.lowCoverage) "s" else ""}" })
        println("marketing-1.6.0 resumo: tir ${summary.tir?.current} vs ${summary.tir?.previous}, hipos ${summary.hypoEvents?.current} vs ${summary.hypoEvents?.previous}, insights ${summary.insights}")
    }

    /** Fundo e cor de texto da folha (no app, o ModalBottomSheet fornece os dois). */
    @Composable
    private fun SheetSurface(content: @Composable () -> Unit) {
        androidx.compose.material3.Surface(
            color = androidx.compose.material3.MaterialTheme.colorScheme.surfaceContainerLow,
            shape = androidx.compose.foundation.shape.RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
            modifier = Modifier.padding(top = 8.dp)
        ) { Box(Modifier.padding(top = 20.dp)) { content() } }
    }
}
