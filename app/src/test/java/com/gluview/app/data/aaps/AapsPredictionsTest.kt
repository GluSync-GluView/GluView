package com.gluview.app.data.aaps

import com.gluview.app.nightscout.AapsStatus
import com.gluview.app.util.graph.GraphLayout
import com.gluview.app.util.graph.GraphSpec
import com.gluview.app.util.graph.GraphWindow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AapsPredictionsTest {
    private val now = 1_800_000_000_000L
    private val step = AapsPredictions.STEP_MS

    private fun status(at: Long?, preds: Map<String, List<Int>>) = AapsStatus(
        atMs = now, device = null, reservoirU = null, pumpBatteryPct = null, pumpStatus = null, suspended = false,
        iob = null, basalIob = null, cob = null, tempBasalRate = null, tempBasalMin = null, eventualBg = null,
        loopAtMs = null, enacted = false, reason = null, uploaderBatteryPct = null,
        predictions = preds, predictionsAtMs = at
    )

    @Test fun points_start_after_the_cycle_every_5_min() {
        val s = AapsPredictions.series(status(now - 60_000L, mapOf("IOB" to listOf(130, 125, 120), "COB" to listOf(130, 140))), now)
        assertEquals(listOf("IOB", "COB"), s.map { it.kind })               // ordem de desenho
        assertEquals(listOf(now - 60_000L + step to 125, now - 60_000L + 2 * step to 120), s[0].points)
    }

    @Test fun old_or_missing_cycle_draws_nothing() {
        assertTrue(AapsPredictions.series(status(now - 16 * 60_000L, mapOf("IOB" to listOf(1, 2))), now).isEmpty())
        assertTrue(AapsPredictions.series(status(null, mapOf("IOB" to listOf(1, 2))), now).isEmpty())
        assertTrue(AapsPredictions.series(null, now).isEmpty())
    }

    @Test fun future_is_a_quarter_of_the_window_capped_by_the_prediction() {
        val long = AapsPredictions.series(status(now, mapOf("IOB" to List(49) { 120 })), now)   // 4 h
        assertEquals(45 * 60_000L, AapsPredictions.futureMs(long, 3, now))
        assertEquals(30 * 60_000L, AapsPredictions.futureMs(long, 1, now))
        assertEquals(2 * 3_600_000L, AapsPredictions.futureMs(long, 24, now))
        val short = AapsPredictions.series(status(now, mapOf("ZT" to List(5) { 120 })), now)    // 20 min
        assertEquals(20 * 60_000L, AapsPredictions.futureMs(short, 3, now))
        assertEquals(0L, AapsPredictions.futureMs(emptyList(), 3, now))
    }

    @Test fun chart_keeps_the_past_hours_and_adds_the_future() {
        val spec = GraphSpec(widthPx = 900, heightPx = 400, window = GraphWindow.Trailing(3), nowMs = now)
        val plain = GraphLayout.compute(emptyList(), spec).geometry
        val ahead = GraphLayout.compute(emptyList(), spec.copy(futureMs = 45 * 60_000L)).geometry
        assertEquals(plain.fromMs, ahead.fromMs)
        assertEquals(now, plain.nowMs)
        assertEquals(now + 45 * 60_000L, ahead.nowMs)
        // Janela fixa (arrastada para o passado) não muda.
        val fixed = GraphSpec(widthPx = 900, heightPx = 400, window = GraphWindow.Fixed(now - 7_200_000L, now), nowMs = now, futureMs = 3_600_000L)
        assertEquals(now, GraphLayout.compute(emptyList(), fixed).geometry.nowMs)
    }
}
