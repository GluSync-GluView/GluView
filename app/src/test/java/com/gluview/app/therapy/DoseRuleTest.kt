package com.gluview.app.therapy

import com.gluview.app.data.local.entity.GlucoseEntity
import com.gluview.app.domain.model.GlucoseReading
import com.gluview.app.domain.model.GlucoseZone
import com.gluview.app.domain.model.ReadingQuality
import com.gluview.app.domain.model.SensorRangeMark
import com.gluview.therapy.GlucoseBlock
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** A regra única de "vale para dose": cada motivo, e a mesma resposta para a leitura da memória e a do banco. */
class DoseRuleTest {
    private val now = 1_800_000_000_000L
    private val min = 60_000L
    private val ok = DoseContext(now, warmupMin = 0, trustedSource = true, originUnknown = false)
    private val eco = "2FNN4KKV1DG74N"

    private fun live(agoMin: Double = 1.0, quality: ReadingQuality = ReadingQuality.NORMAL, mark: SensorRangeMark? = null,
                     unproven: Boolean = false, stale: Boolean = false) =
        GlucoseReading(120.0, "Flat", "→", "", GlucoseZone.NORMAL, 0, isStale = stale, epochMs = now - (agoMin * min).toLong(),
            quality = quality, rangeMark = mark, unproven = unproven)

    private fun GlucoseReading.saved() = GlucoseEntity(dateMs = epochMs, sgvMgDl = sgvMgDl, direction = "", arrow = "", status = "", delta = 0,
        isStale = isStale, minutesAgo = 0, rangeMark = rangeMark?.code, quality = quality.code, sensorMac = if (unproven) eco else "AA")

    private fun check(expected: Set<GlucoseBlock>, reading: GlucoseReading, c: DoseContext = ok) {
        assertEquals("na memória", expected, DoseRule.blocks(reading, c))
        assertEquals("no banco", expected, DoseRule.blocks(reading.saved(), c))
    }

    @Test fun `cada motivo`() {
        check(emptySet(), live())
        check(emptySet(), live(agoMin = 15.9)); check(setOf(GlucoseBlock.OLD), live(agoMin = 16.0))
        check(setOf(GlucoseBlock.OLD), live(stale = true))
        check(emptySet(), live(agoMin = -1.0)); check(setOf(GlucoseBlock.FUTURE), live(agoMin = -1.1))
        for (m in SensorRangeMark.entries) check(setOf(GlucoseBlock.OUT_OF_RANGE), live(mark = m))
        check(setOf(GlucoseBlock.SENSOR_UNPROVEN), live(unproven = true))
        check(setOf(GlucoseBlock.SENSOR_WARMUP), live(quality = ReadingQuality.UNSETTLED))
        check(setOf(GlucoseBlock.SENSOR_WARNING), live(quality = ReadingQuality.ALGORITHM_WARNING))
        check(setOf(GlucoseBlock.DISPLAY_ONLY), live(quality = ReadingQuality.DISPLAY_ONLY))
        check(setOf(GlucoseBlock.CALIBRATION_PENDING), live(quality = ReadingQuality.CALIBRATION_PENDING))
        check(setOf(GlucoseBlock.SOURCE_UNCONFIRMED), live(quality = ReadingQuality.UNCONFIRMED_SOURCE))
        check(setOf(GlucoseBlock.SENSOR_WARMUP), live(), ok.copy(warmupMin = 60))
        check(setOf(GlucoseBlock.SENSOR_UNPROVEN), live(), ok.copy(trustedSource = false))
        check(setOf(GlucoseBlock.SOURCE_UNCONFIRMED), live(), ok.copy(originUnknown = true))
    }

    @Test fun `os motivos se somam`() = check(setOf(GlucoseBlock.OLD, GlucoseBlock.DISPLAY_ONLY, GlucoseBlock.SENSOR_WARMUP),
        live(agoMin = 20.0, quality = ReadingQuality.DISPLAY_ONLY), ok.copy(warmupMin = 60))

    @Test fun `toda qualidade fora da dose bloqueia, e nenhuma muda o alarme`() {
        for (q in ReadingQuality.entries) assertEquals("$q", q.validForDose, DoseRule.blocks(live(quality = q), ok).isEmpty())
        // A de um código que este app ainda não conhece também fica de fora.
        assertEquals(setOf(GlucoseBlock.SENSOR_WARNING), DoseRule.blocks(live().saved().copy(quality = 99), ok))
    }

    @Test fun `ao AndroidAPS vai o LO, que so faz a bomba parar, e mais nada com motivo`() {
        assertTrue(DoseRule.mayFeedLoop(emptySet(), null))
        assertTrue(DoseRule.mayFeedLoop(setOf(GlucoseBlock.OUT_OF_RANGE), SensorRangeMark.LO))
        assertFalse(DoseRule.mayFeedLoop(setOf(GlucoseBlock.OUT_OF_RANGE), SensorRangeMark.HI))
        for (b in GlucoseBlock.entries - GlucoseBlock.OUT_OF_RANGE) {
            assertFalse("$b", DoseRule.mayFeedLoop(setOf(b), null))
            assertFalse("LO com $b", DoseRule.mayFeedLoop(setOf(b, GlucoseBlock.OUT_OF_RANGE), SensorRangeMark.LO))
        }
    }

    @Test fun `medicao que vale por si`() {
        assertTrue(live().saved().measuredForDose)
        assertFalse(live(unproven = true).saved().measuredForDose)
        assertFalse(live(quality = ReadingQuality.DISPLAY_ONLY).saved().measuredForDose)
    }
}
