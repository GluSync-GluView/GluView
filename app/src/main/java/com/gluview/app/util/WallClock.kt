package com.gluview.app.util

import android.os.SystemClock
import kotlin.math.abs

/**
 * Percebe quando a hora do celular é acertada (pela pessoa ou pela rede), comparando com o relógio que conta desde
 * que ele ligou e que ninguém muda. Uma instância por serviço.
 */
class WallClock(
    private val wall: () -> Long = System::currentTimeMillis,
    private val elapsed: () -> Long = SystemClock::elapsedRealtime
) {
    private var wallMs = wall()
    private var elapsedMs = elapsed()

    /** Quanto a hora pulou desde a última resposta diferente de 0. Acerto fino (menos de [MIN_JUMP_MS]) = 0. */
    @Synchronized
    fun jump(): Long {
        val w = wall(); val e = elapsed()
        val jump = (w - wallMs) - (e - elapsedMs)
        if (abs(jump) < MIN_JUMP_MS) return 0L
        wallMs = w; elapsedMs = e
        return jump
    }

    companion object { const val MIN_JUMP_MS = 60_000L }
}
