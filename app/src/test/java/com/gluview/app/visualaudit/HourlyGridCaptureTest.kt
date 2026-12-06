package com.gluview.app.visualaudit

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import androidx.compose.runtime.Composable
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.core.app.ApplicationProvider
import com.gluview.app.domain.monthly.HourlyGrid
import com.gluview.app.ui.screen.hourly.HourlyGridContent
import com.gluview.app.ui.screen.hourly.HourlyGridUiState
import com.gluview.app.util.GlucoseUnit
import com.gluview.app.util.HourlyGridPdf
import org.junit.After
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.time.LocalDate
import java.time.YearMonth
import java.util.Locale
import java.util.TimeZone
import kotlin.math.PI
import kotlin.math.sin

/**
 * 1.8.3 — Glicemias por horário: a tela e a folha A4 do PDF (desenhada num Bitmap pelo mesmo
 * [HourlyGridPdf.drawPage]). Só roda com -Pgluview.visualaudit.screens=true; PNGs em
 * build/visual-audit/screens/<run>/hourly/.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], application = Application::class)
class HourlyGridCaptureTest {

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
        if (::savedZone.isInitialized) TimeZone.setDefault(savedZone)
    }

    /** Leitura a cada 5 min até [untilDay]; o dia 10 inteiro e as madrugadas do dia 3 sem sensor. */
    private fun month(ym: YearMonth, untilDay: Int): HourlyGrid.MonthGrid {
        val zone = GlucoseFixtures.ZONE
        val (from, to) = HourlyGrid.bounds(ym, zone)
        val stop = ym.atDay(untilDay).plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()
        val samples = (from until minOf(to, stop) step 300_000L).mapIndexedNotNull { i, t ->
            val local = java.time.Instant.ofEpochMilli(t).atZone(zone)
            if (local.monthValue == ym.monthValue && local.dayOfMonth == 10) return@mapIndexedNotNull null
            if (local.monthValue == ym.monthValue && local.dayOfMonth == 3 && local.hour < 8) return@mapIndexedNotNull null
            val hour = local.hour + local.minute / 60.0
            val noise = ((i * 7919) % 61) - 30.0
            HourlyGrid.Sample(t, 135 + 50 * sin((hour - 4) / 24 * 2 * PI) + noise + (local.dayOfMonth % 4) * 9)
        }
        return HourlyGrid.compute(samples, ym, zone)
    }

    private fun page(name: String, grid: HourlyGrid.MonthGrid, patient: String, unit: GlucoseUnit) {
        val scale = 2f
        val bmp = Bitmap.createBitmap((595 * scale).toInt(), (842 * scale).toInt(), Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        c.drawColor(Color.WHITE)
        c.scale(scale, scale)
        val ctx = ApplicationProvider.getApplicationContext<Application>()
        HourlyGridPdf.drawPage(c, grid, 1, 3, patient, ctx, Locale.forLanguageTag("pt-BR"), unit, LocalDate.of(2026, 12, 6))
        val dir = File("build/visual-audit/screens/$run/hourly").apply { mkdirs() }
        File(dir, "$name.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun shoot(name: String, content: @Composable (Variant) -> Unit) {
        for (v in Matrix.REDUCED) harness.capture("hourly", name, v, Chrome.NONE) { content(v) }
    }

    @Config(qualifiers = "pt-rBR")
    @Test fun folhaPdf() {
        page("pdf-novembro-cheio", month(YearMonth.of(2026, 11), 30), "Felipe Ambrozin", GlucoseUnit.MG_DL)
        page("pdf-dezembro-parcial", month(YearMonth.of(2026, 12), 6), "Felipe Ambrozin", GlucoseUnit.MG_DL)
        page("pdf-fevereiro-sem-leitura-sem-nome", HourlyGrid.compute(emptyList(), YearMonth.of(2027, 2), GlucoseFixtures.ZONE), "", GlucoseUnit.MG_DL)
        page("pdf-novembro-mmol", month(YearMonth.of(2026, 11), 30), "Felipe Ambrozin", GlucoseUnit.MMOL_L)
    }

    @Test fun tela() {
        shoot("tela") { _ ->
            HourlyGridContent(HourlyGridUiState(YearMonth.of(2026, 9), YearMonth.of(2026, 12), "Felipe Ambrozin"),
                {}, {}, {}, {}, {})
        }
        shoot("tela-ajustado") { _ ->
            HourlyGridContent(HourlyGridUiState(YearMonth.of(2025, 12), YearMonth.of(2026, 11), "", adjusted = true),
                {}, {}, {}, {}, {})
        }
    }
}
