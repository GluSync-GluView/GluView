package com.gluview.app.data.libre2

import com.gluview.app.data.libre2.Libre2EuScanOutcome.Kind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Libre 2 europeu: o código do scan (Juggluco `nfcdata`: status << 16 | mg/dL | minutos << 24), a
 * tabela do `ScanNfcV.scan` que decide o que fazer com ele, a glicemia empacotada e a seta.
 */
class Libre2EuScanTest {

    private fun result(status: Int, mgdl: Int = 0, minutes: Int = 0) =
        Libre2EuScanResult(code = (minutes shl 24) or (status shl 16) or mgdl, reading = null, sensorStartMs = 0L)

    private fun plan(status: Int, mgdl: Int = 0, minutes: Int = 0) =
        Libre2EuScanPolicy.plan(result(status, mgdl, minutes))

    @Test
    fun `glicemia com streaming ligado so mostra o valor`() {
        val p = plan(0, 123)
        assertEquals(Kind.GLUCOSE, p.kind)
        assertFalse(p.activate)
        assertFalse(p.enableStreaming)
    }

    @Test
    fun `8 mostra a glicemia e religa o streaming`() {
        val p = plan(8, 123)
        assertEquals(Kind.GLUCOSE, p.kind)
        assertTrue(p.enableStreaming)
        assertFalse(p.activate)
    }

    @Test
    fun `3 sem glicemia ativa o sensor e nada mais`() {
        val p = plan(3)
        assertEquals(Kind.ACTIVATED, p.kind)
        assertTrue(p.activate)
        assertFalse(p.enableStreaming)
    }

    @Test
    fun `3 com valor cai no caso padrao e mostra a glicemia`() {
        val p = plan(3, 99)
        assertEquals(Kind.GLUCOSE, p.kind)
        assertFalse(p.activate)
    }

    @Test
    fun `aquecimento com 0x80 liga o streaming`() {
        assertEquals(Libre2EuScanPolicy.Plan(Kind.WARMUP, enableStreaming = true), plan(0x85, minutes = 42))
        assertEquals(Libre2EuScanPolicy.Plan(Kind.WARMUP), plan(5, minutes = 42))
    }

    @Test
    fun `inicializado com 0x80 liga o streaming`() {
        assertEquals(Libre2EuScanPolicy.Plan(Kind.INITIALIZED, enableStreaming = true), plan(0x87))
        assertEquals(Libre2EuScanPolicy.Plan(Kind.INITIALIZED), plan(7))
    }

    @Test
    fun `fim e erros nao mexem no sensor`() {
        assertEquals(Libre2EuScanPolicy.Plan(Kind.ENDED), plan(4))
        assertEquals(Libre2EuScanPolicy.Plan(Kind.SENSOR_ERROR), plan(6))
        assertEquals(Libre2EuScanPolicy.Plan(Kind.REPLACE_SENSOR), plan(13))
        assertEquals(Libre2EuScanPolicy.Plan(Kind.REPLACE_SENSOR), plan(14))
        assertEquals(Libre2EuScanPolicy.Plan(Kind.PROCESSING_ERROR), plan(2))
    }

    @Test
    fun `sensor terminado depois do scan`() {
        assertEquals(true, Libre2EuScanPolicy.finishedAfter(result(4)))
        assertEquals(true, Libre2EuScanPolicy.finishedAfter(result(14)))
        assertEquals(false, Libre2EuScanPolicy.finishedAfter(result(0, 120)))
        assertEquals(false, Libre2EuScanPolicy.finishedAfter(result(8, 120)))
        assertEquals(false, Libre2EuScanPolicy.finishedAfter(result(0x85, minutes = 10)))
        assertEquals(false, Libre2EuScanPolicy.finishedAfter(result(6)))
        assertEquals(false, Libre2EuScanPolicy.finishedAfter(result(13)))
        assertNull(Libre2EuScanPolicy.finishedAfter(result(2)))
        assertNull(Libre2EuScanPolicy.finishedAfter(result(3)))
        assertNull(Libre2EuScanPolicy.finishedAfter(result(0x87)))
    }

    @Test
    fun `campos do codigo`() {
        val r = result(0x85, minutes = 17)
        assertEquals(0x85, r.status)
        assertEquals(5, r.kind)
        assertTrue(r.enableStreaming)
        assertEquals(17, r.warmupMinutesLeft)
        assertEquals(0, r.mgdl)
        val g = result(8, 245)
        assertEquals(8, g.kind)
        assertFalse(g.enableStreaming)
        assertEquals(245, g.mgdl)
    }

    @Test
    fun `fromNative decodifica glicemia, taxa e inicio`() {
        val code = (8 shl 16) or 123
        val packed = ((-1500).toShort().toLong() and 0xFFFFL shl 32) or 1230L
        val r = Libre2EuScanResult.fromNative(longArrayOf(code.toLong(), packed, 1_700_000_000L))!!
        assertEquals(123, r.reading!!.mgdl)
        assertEquals(-1.5f, r.reading!!.rate, 0.0001f)
        assertEquals(1_700_000_000_000L, r.sensorStartMs)
    }

    @Test
    fun `fromNative sem valor nao tem leitura`() {
        val r = Libre2EuScanResult.fromNative(longArrayOf((3 shl 16).toLong(), 0L, 0L))!!
        assertNull(r.reading)
        assertEquals(0L, r.sensorStartMs)
    }

    @Test
    fun `taxa -32768 vira NaN e 0 nao e glicemia`() {
        val packed = (0x8000L shl 32) or 1000L
        val reading = decodeLibre2EuReading(packed)!!
        assertEquals(100, reading.mgdl)
        assertTrue(reading.rate.isNaN())
        assertNull(decodeLibre2EuReading(0L))
    }

    @Test
    fun `seta pela taxa com os limites do Juggluco`() {
        assertEquals("↑↑", libre2EuArrow(3f))
        assertEquals("↑", libre2EuArrow(2f))
        assertEquals("↑", libre2EuArrow(2.9f))
        assertEquals("↗", libre2EuArrow(1f))
        assertEquals("→", libre2EuArrow(0.99f))
        assertEquals("→", libre2EuArrow(-0.99f))
        assertEquals("↘", libre2EuArrow(-1f))
        assertEquals("↓", libre2EuArrow(-2f))
        assertEquals("↓↓", libre2EuArrow(-3f))
        assertEquals("", libre2EuArrow(Float.NaN))
    }
}
