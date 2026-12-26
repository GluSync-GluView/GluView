package com.gluview.app.data.sensor

import kotlin.math.abs

/**
 * Leituras ao vivo que chegam, uma atrás da outra, com a mesma diferença grande entre a hora esperada (início do
 * sensor + minuto) e a hora do celular: o errado é o início guardado (a hora do celular mudou com o app fechado, ou
 * já estava errada quando o sensor foi ativado), e não a entrega. Num atraso de entrega a diferença muda a cada uma.
 */
class SteadyOffset {
    private var lastMinute = -1
    private var firstOffsetMs = 0L
    private var count = 0

    /** Chegou ao vivo a leitura do minuto [minute], [offsetMs] depois da hora esperada. Devolve quanto mover o início, ou null. */
    @Synchronized
    fun observe(minute: Int, offsetMs: Long): Long? {
        val follows = minute - lastMinute in 1..MAX_STEP_MIN && abs(offsetMs - firstOffsetMs) <= SPREAD_MS
        lastMinute = minute
        if (abs(offsetMs) < MIN_OFFSET_MS) { count = 0; return null }
        if (count == 0 || !follows) { firstOffsetMs = offsetMs; count = 1; return null }
        if (++count < NEEDED) return null
        count = 0
        return offsetMs
    }

    @Synchronized
    fun reset() { lastMinute = -1; count = 0 }

    private companion object {
        const val MIN_OFFSET_MS = 2 * 60_000L
        const val SPREAD_MS = 20_000L
        const val NEEDED = 3
        const val MAX_STEP_MIN = 6
    }
}
