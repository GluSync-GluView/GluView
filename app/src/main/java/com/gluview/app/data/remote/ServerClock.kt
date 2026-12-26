package com.gluview.app.data.remote

import okhttp3.Headers
import kotlin.math.abs

/** Hora do servidor (cabeçalho Date), para conferir a do celular antes de apagar qualquer coisa. */
object ServerClock {
    private const val TOLERANCE_MS = 24L * 60 * 60 * 1000

    /** A hora do celular bate com a do servidor (até 1 dia de diferença)? Sem a hora do servidor, não dá para saber: false. */
    fun agrees(headers: Headers, nowMs: Long): Boolean =
        headers.getDate("Date")?.let { abs(it.time - nowMs) <= TOLERANCE_MS } == true
}
