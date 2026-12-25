package com.gluview.app.widget

import android.app.Application
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.mutablePreferencesOf
import com.gluview.app.util.GlucoseUnit
import com.gluview.app.util.GraphReading
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** O que os widgets da tela inicial guardam e as cores deles: um valor errado aqui é um número errado na tela. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class WidgetDataTest {
    @Test fun `pontos do grafico vao e voltam iguais`() {
        val points = listOf(GraphReading(1_800_000_000_000L, 101.5f, true), GraphReading(1_800_000_060_000L, 39f, false), GraphReading(1_800_000_120_000L, 400f, null))
        assertEquals(points, decodeWidgetPoints(encodeWidgetPoints(points)))
        assertTrue(decodeWidgetPoints(encodeWidgetPoints(emptyList())).isEmpty())
    }

    @Test fun `ponto estragado sai sozinho, sem derrubar o widget`() {
        assertEquals(listOf(GraphReading(5L, 100f, true)), decodeWidgetPoints("x,1,1;5,100,1;7;;9,abc,0"))
    }

    @Test fun `widget recem-colocado comeca sem sinal, e nao com uma glicemia normal`() {
        val d = ChartWidgetData.from(emptyPreferences())
        assertTrue(d.isStale); assertEquals(0f, d.sgv, 0f); assertTrue(d.points.isEmpty())
        assertEquals(70f, d.hipo, 0f); assertEquals(180f, d.hiper, 0f)
    }

    @Test fun `le de volta o que o servico gravou`() {
        val d = ChartWidgetData.from(mutablePreferencesOf(
            GluViewChartWidget.KEY_SGV to 54f, GluViewChartWidget.KEY_ZONE to "URGENT_LOW", GluViewChartWidget.KEY_STALE to false,
            GluViewChartWidget.KEY_UNIT to "MMOL_L", GluViewChartWidget.KEY_LAST_MS to "1800000000000",
            GluViewChartWidget.KEY_HIPO to 80f, GluViewChartWidget.KEY_PERSON to "Ana", GluViewChartWidget.KEY_MARK to "LO"))
        assertEquals(54f, d.sgv, 0f); assertEquals(false, d.isStale); assertEquals(GlucoseUnit.MMOL_L, d.unit)
        assertEquals(1_800_000_000_000L, d.lastMs); assertEquals(80f, d.hipo, 0f); assertEquals("Ana", d.person); assertEquals("LO", d.mark)
    }

    @Test fun `perigo e falta de sinal nunca saem com a cor de normal`() {
        for (dark in listOf(false, true)) {
            val normal = widgetZoneBackground("NORMAL", noData = false, dark = dark)
            for (zone in listOf("URGENT_LOW", "LOW", "HIGH", "URGENT_HIGH", "QUICK_DROP"))
                assertNotEquals("$zone escuro=$dark", normal, widgetZoneBackground(zone, noData = false, dark = dark))
            // Sem sinal vale mais que a última zona, qualquer que ela fosse.
            val noData = widgetZoneBackground("NORMAL", noData = true, dark = dark)
            assertNotEquals(normal, noData); assertEquals(noData, widgetZoneBackground("URGENT_LOW", noData = true, dark = dark))
        }
        val normal = simpleWidgetBackground("NORMAL", noData = false)
        for (zone in listOf("URGENT_LOW", "LOW", "HIGH", "URGENT_HIGH", "QUICK_DROP"))
            assertNotEquals(zone, normal, simpleWidgetBackground(zone, noData = false))
        assertNotEquals(normal, simpleWidgetBackground("NORMAL", noData = true))
    }

    @Test fun `imagem do widget estilo xDrip vai e volta, e texto estragado nao derruba`() {
        val now = System.currentTimeMillis()
        val b64 = GluViewXDripWidget.renderDotsToBase64(listOf(GraphReading(now - 60_000L, 100f), GraphReading(now, 60f)), hours = 3)
        assertNotNull(GluViewXDripWidget.decodeBase64Bitmap(b64))
        assertNull(GluViewXDripWidget.decodeBase64Bitmap("A"))
    }
}
