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
import com.gluview.app.data.local.entity.EventLogEntity
import com.gluview.app.data.repository.DayDetail
import com.gluview.app.domain.insights.GlucosePoint
import com.gluview.app.domain.insights.GlycemicCalendar
import com.gluview.app.domain.insights.MealMoments
import com.gluview.app.domain.insights.MomentKind
import com.gluview.app.domain.insights.PeriodComparison
import com.gluview.app.domain.insights.RangeStats
import com.gluview.app.domain.insights.SummaryPeriod
import com.gluview.app.domain.profile.DiabetesType
import com.gluview.app.domain.profile.PatientProfile
import com.gluview.app.ui.screen.calendar.CalendarContent
import com.gluview.app.ui.screen.calendar.CalendarUiState
import com.gluview.app.ui.screen.calendar.DaySheet
import com.gluview.app.ui.screen.profile.ProfileContent
import com.gluview.app.ui.screen.profile.ProfileUiState
import com.gluview.app.ui.screen.summary.PeriodSummaryContent
import com.gluview.app.ui.screen.summary.SummaryUiState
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
import java.time.Instant
import java.time.YearMonth
import java.util.TimeZone
import kotlin.math.PI
import kotlin.math.sin

/** Plano 24 — Perfil, calendário, folha do dia e resumo. Só com -Pgluview.visualaudit.screens=true. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], application = Application::class)
class Plano24CaptureTest {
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
        if (::harness.isInitialized) harness.writeReport("plano24")
        if (::savedZone.isInitialized) TimeZone.setDefault(savedZone)
    }

    private fun shoot(name: String, content: @Composable (Variant) -> Unit) {
        for (v in Matrix.REDUCED) harness.capture("plano24", name, v, Chrome.NONE) { content(v) }
    }

    private val zone = GlucoseFixtures.ZONE
    private val now = GlucoseFixtures.FIXED_NOW
    private val day = 86_400_000L
    private val profile = PatientProfile(displayName = "Felipe", diabetesType = DiabetesType.DM1, diagnosisYear = 2009)
    private fun unit(v: Variant) = if (v.lang == "en") GlucoseUnit.MMOL_L else GlucoseUnit.MG_DL

    /** 40 dias de curva: picos depois das refeições, um dia ruim por semana e hipo de madrugada às vezes. */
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

    @Test fun perfil() {
        shoot("perfil-ajustes") { v ->
            ProfileContent(ProfileUiState(loaded = true, profile = profile, unit = unit(v)), wizard = false,
                onBack = {}, onSave = {}, onSkip = {}, onTherapy = {}, currentYear = 2026)
        }
        shoot("perfil-primeiro-uso") { v ->
            ProfileContent(ProfileUiState(loaded = true, unit = unit(v)), wizard = true,
                onBack = null, onSave = {}, onSkip = {}, onTherapy = {}, currentYear = 2026)
        }
    }

    @Test fun calendario() {
        // Mês anterior ao relógio fixo: o mês inteiro tem dados (inclui dias com buraco e com hipo).
        val month = YearMonth.from(Instant.ofEpochMilli(now).atZone(zone)).minusMonths(1)
        val cal = GlycemicCalendar.build(month, zone, points, 70.0, 180.0, false, now)
        shoot("calendario-tir") { v ->
            CalendarContent(CalendarUiState(month = month, data = cal, loading = false, unit = unit(v)), {}, {}, {}, {})
        }
        val calMean = GlycemicCalendar.build(month, zone, points, 70.0, 180.0, true, now)
        shoot("calendario-media") { v ->
            CalendarContent(CalendarUiState(month = month, data = calMean, loading = false, colorByMean = true, unit = unit(v)), {}, {}, {}, {})
        }
    }

    @Test fun folhaDoDia() {
        val date = Instant.ofEpochMilli(now - 2 * day).atZone(zone).toLocalDate()
        val (from, to) = GlycemicCalendar.dayBounds(date, zone)
        val lunch = from + (13 * 60 + 5) * 60_000L
        val diary = listOf(
            EventLogEntity(occurredAt = lunch, type = "meal", value = 60.0),
            EventLogEntity(occurredAt = lunch - 10 * 60_000L, type = "insulin", value = 6.0, subtype = "rapid")
        )
        val detail = DayDetail(
            date = date,
            stats = RangeStats.compute(points, from, to, 70.0, 180.0, now),
            moments = MealMoments.forDay(date, zone, points, listOf(lunch), profile, now),
            points = points.filter { it.timeMs in from until to },
            diary = diary,
            profile = profile
        )
        shoot("folha-do-dia") { v ->
            // A própria folha rola (no app ela fica dentro do bottom sheet).
            Column(Modifier.padding(top = 8.dp)) {
                DaySheet(date, detail, unit(v), if (v.lang == "en") TimeFormat.H12 else TimeFormat.H24, {})
            }
        }
    }

    @Test fun resumo() {
        val averages = mapOf(MomentKind.POST_LUNCH to 205.0, MomentKind.FASTING to 112.0)
        val s7 = PeriodComparison.compare(SummaryPeriod.D7, points, 70.0, 180.0, now, zone, averages)
        shoot("resumo-7d") { v ->
            Column(Modifier.verticalScroll(rememberScrollState()).padding(16.dp)) {
                PeriodSummaryContent(SummaryUiState(SummaryPeriod.D7, s7, loading = false, unit = unit(v), visible = true), {})
            }
        }
    }
}
