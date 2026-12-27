package com.gluview.app.service

import org.junit.Assert.assertEquals
import org.junit.Test

/** Buraco na nuvem: mais de 5 minutos sem leitura, com folga para a que atrasa segundos. */
class GapBackfillWorkerTest {
    private val min = 60_000L
    private fun gaps(vararg cloud: Long, end: Long = 30 * min) = GapBackfillWorker.findGaps(0, end, cloud.toList())

    @Test fun `de cinco em cinco minutos, com segundos de atraso, nao e buraco`() =
        assertEquals(emptyList<Pair<Long, Long>>(), gaps(0, 5 * min, 10 * min + 20_000, 15 * min + 45_000, 20 * min + 50_000, 25 * min + 55_000))

    @Test fun `acha o do meio e os das pontas`() =
        assertEquals(listOf(0L to 7 * min, 12 * min to 22 * min), gaps(7 * min, 12 * min, 22 * min, 26 * min))

    @Test fun `nuvem vazia e um buraco so`() = assertEquals(listOf(0L to 30 * min), gaps())
}
