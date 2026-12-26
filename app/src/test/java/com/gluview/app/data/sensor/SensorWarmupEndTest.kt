package com.gluview.app.data.sensor

import com.gluview.app.data.sibionics.SibionicsSensorStatus
import com.gluview.app.data.source.DataSourceType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Fim do aquecimento que vai para o relógio Wear OS: até essa hora ele não avisa "sem leitura". */
class SensorWarmupEndTest {
    private val min = 60_000L
    private val step = 5 * min
    private val start = 1_790_000_000_000L / step * step

    private fun end(status: SibionicsSensorStatus, nowMs: Long, pairedAtMs: Long = 0L,
                    source: DataSourceType = DataSourceType.ACCU_CHEK_SMARTGUIDE) =
        SensorWarmupState.endsAtMs(source, status, pairedAtMs, nowMs)

    @Test fun `sensor mandando pacotes acaba aos 60 minutos`() {
        val now = start + 20 * min
        assertEquals(start + 60 * min, end(SibionicsSensorStatus(lastIndex = 20, lastReadingMs = now), now))
    }

    @Test fun `sensor novo e mudo conta pelo pareamento`() {
        assertEquals(start + 60 * min, end(SibionicsSensorStatus(), start + 10 * min, pairedAtMs = start))
    }

    @Test fun `sensor que emudece no aquecimento nao adia o fim para sempre`() {
        // Último pacote aos 10 min; o índice para em 10 e "faltariam 50 min" a qualquer hora.
        val status = SibionicsSensorStatus(lastIndex = 10, lastReadingMs = start + 10 * min)
        assertEquals(start + 60 * min, end(status, start + 11 * min))
        assertEquals(start + 60 * min, end(status, start + 50 * min))
        assertEquals(0L, end(status, start + 3 * 60 * min))
        for (m in 11..180) assertTrue("minuto $m", end(status, start + m * min) <= start + 60 * min + 6 * step)
    }

    @Test fun `fora do aquecimento ou fonte sem aquecimento e zero`() {
        val now = start + 90 * min
        assertEquals(0L, end(SibionicsSensorStatus(lastIndex = 90, lastReadingMs = now), now))
        assertEquals(0L, end(SibionicsSensorStatus(lastIndex = 5, lastReadingMs = now), now, source = DataSourceType.GLUSYNC))
    }

    @Test fun `Dexcom G6 aquece por 2 horas`() {
        val status = SibionicsSensorStatus(sensorStartMs = start, warmupMinutes = 120)
        assertEquals(start + 120 * min, end(status, start + 90 * min, source = DataSourceType.DEXCOM_G6))
        assertEquals(0L, end(status, start + 150 * min, source = DataSourceType.DEXCOM_G6))
    }

    @Test fun `arredonda para cima para nao mudar a cada minuto`() {
        val ends = (21..24).map { end(SibionicsSensorStatus(lastIndex = it, lastReadingMs = start + it * min + 30_000L), start + it * min + 30_000L) }
        assertEquals(setOf(start + 65 * min), ends.toSet())
    }
}
