package com.gluview.app.util

import android.app.Application
import android.content.Context
import android.content.res.Configuration
import android.graphics.Paint
import androidx.test.core.app.ApplicationProvider
import com.gluview.app.domain.agp.AgpCalculator
import com.gluview.app.domain.agp.AgpRanges
import com.gluview.app.domain.agp.AgpReport
import com.gluview.app.domain.monthly.HourlyGrid
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId
import java.util.Locale
import kotlin.math.PI
import kotlin.math.sin

/**
 * O PDF do AGP não pode ter texto por cima de texto nem fora da folha, em nenhum idioma, unidade,
 * faixa-alvo ou perfil de glicemia (o rótulo do GMI invadia o valor ao lado).
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], application = Application::class)
class AgpPdfLayoutTest {

    private val zone = ZoneId.of("America/Sao_Paulo")
    private val now = 1_781_000_000_000L

    private fun report(days: Int, ranges: AgpRanges, stepMin: Int = 5, keep: (Int) -> Boolean = { true },
                       value: (Double, Int) -> Double): AgpReport {
        val from = now - days * 86_400_000L
        val samples = (0 until days * 1440 / stepMin).filter(keep).map { i ->
            val t = from + i * stepMin * 60_000L
            AgpCalculator.Sample(t, value((t % 86_400_000L) / 3_600_000.0, i))
        }
        return AgpCalculator.compute(samples, from, now, zone, ranges)
    }

    private fun wave(mean: Double, amp: Double): (Double, Int) -> Double =
        { h, i -> (mean + amp * sin(h / 24 * 2 * PI) + (i * 7919 % 41 - 20)).coerceIn(20.0, 500.0) }

    private val targets = mapOf(
        "consenso" to AgpRanges.CONSENSUS,
        "alvo 55-65" to AgpRanges.withTarget(55.0, 65.0),
        "alvo 55-249" to AgpRanges.withTarget(55.0, 249.0),
        "alvo 80-140" to AgpRanges.withTarget(80.0, 140.0),
        "alvo 120-130" to AgpRanges.withTarget(120.0, 130.0)
    )

    private fun reports(r: AgpRanges): Map<String, AgpReport> = mapOf(
        "14 dias normal" to report(14, r, value = wave(140.0, 40.0)),
        "90 dias alto" to report(90, r, stepMin = 15, value = wave(290.0, 120.0)),
        "14 dias baixo" to report(14, r, value = wave(62.0, 25.0)),
        "100% muito alta" to report(14, r) { _, _ -> 480.0 },
        "100% muito baixa" to report(14, r) { _, _ -> 25.0 },
        "3 dias com buracos" to report(3, r, keep = { it % 7 == 0 }, value = wave(150.0, 90.0)),
        "1 leitura" to report(1, r, keep = { it == 10 }) { _, _ -> 101.0 },
        "sem leitura" to report(14, r, keep = { false }) { _, _ -> 100.0 }
    )

    private fun ctx(tag: String): Context {
        val base = ApplicationProvider.getApplicationContext<Context>()
        return base.createConfigurationContext(Configuration(base.resources.configuration).apply { setLocale(Locale.forLanguageTag(tag)) })
    }

    @Test fun `nenhum texto invade outro nem sai da folha`() {
        val problems = mutableListOf<String>()
        var pages = 0
        for (tag in listOf("pt-BR", "en-US", "es-ES")) for (unit in GlucoseUnit.entries)
            for ((target, ranges) in targets) for ((name, report) in reports(ranges)) {
                val probe = PdfTextProbe()
                AgpPdf.drawPage(probe, report, ctx(tag), Locale.forLanguageTag(tag), unit)
                pages++
                assertTrue(probe.drawn.size > 20)
                (probe.overlaps() + probe.outside(margin = 40f)).forEach { problems += "[$tag ${unit.label} $target, $name] $it" }
            }
        assertEquals(240, pages)
        assertTrue("${problems.size} problemas, ${problems.map { it.substringAfter("] ") }.distinct().size} distintos:\n" +
            problems.distinctBy { it.substringAfter("] ") }.joinToString("\n"), problems.isEmpty())
    }

    /** A folha "Glicemias por horário" (mesmo risco: nome comprido, meses de 31 dias, os três idiomas). */
    @Test fun `glicemias por horario tambem nao tem texto sobreposto`() {
        val problems = mutableListOf<String>()
        val ym = YearMonth.of(2026, 12)
        val (from, to) = HourlyGrid.bounds(ym, zone)
        for (level in listOf(45.0, 145.0, 480.0)) {
            val grid = HourlyGrid.compute((from until to step 900_000L).map { HourlyGrid.Sample(it, level) }, ym, zone)
            for (tag in listOf("pt-BR", "en-US", "es-ES")) for (unit in GlucoseUnit.entries)
                for (name in listOf("", "Ana", "Maria Aparecida ".repeat(9), "X".repeat(200))) {
                    val probe = PdfTextProbe()
                    HourlyGridPdf.drawPage(probe, grid, 12, 12, name, ctx(tag), Locale.forLanguageTag(tag), unit, LocalDate.of(2026, 12, 22))
                    assertTrue(probe.drawn.size > 200)
                    (probe.overlaps() + probe.outside(margin = 36f)).forEach { problems += "[$tag ${unit.label} $level] $it" }
                }
        }
        assertTrue(problems.distinct().take(20).joinToString("\n"), problems.isEmpty())
    }

    @Test fun `quebra de linha cabe na largura e nao perde texto`() {
        val p = Paint().apply { textSize = 11f }
        for (s in listOf("curto", "  - com recuo e uma observação bem comprida que não cabe em uma linha só",
            "https://exemplo.org/" + "a".repeat(120), "uma palavra " + "b".repeat(90) + " no meio")) {
            val lines = PdfText.wrap(s, p, 150f, hang = "    ")
            assertTrue(lines.toString(), lines.all { p.measureText(it) <= 150f })
            assertEquals(s.filter { it != ' ' }, lines.joinToString("").filter { it != ' ' })
        }
    }

    @Test fun `rotulos proximos se afastam e os distantes ficam no lugar`() {
        assertEquals(listOf(10f, 60f), PdfText.spread(listOf(10f, 60f), 10f, 0f, 100f))
        assertEquals(listOf(45.5f, 55.5f), PdfText.spread(listOf(50f, 51f), 10f, 0f, 100f))
        assertEquals(listOf(90f, 100f), PdfText.spread(listOf(99f, 100f), 10f, 0f, 100f))
        assertEquals(listOf(0f, 10f, 20f), PdfText.spread(listOf(1f, 1f, 2f), 10f, 0f, 100f))
    }
}
