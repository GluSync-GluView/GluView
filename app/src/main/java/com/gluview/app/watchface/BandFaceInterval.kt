package com.gluview.app.watchface

import com.gluview.app.data.datastore.AppPreferences
import kotlinx.coroutines.flow.first
import java.time.Instant
import java.time.ZoneId

/** Intervalo mínimo entre envios do visor, o da tela da Mi Band: vale para as Huami e para a Xiaomi nova. */
object BandFaceInterval {
    /** Minutos do dia; o período da noite pode cruzar a meia-noite (22:00 a 07:00) ou não (00:30 a 06:30). */
    fun minutes(dayMin: Int, nightMin: Int, startMin: Int, endMin: Int, nowMin: Int): Int {
        val night = when {
            startMin == endMin -> false
            startMin < endMin -> nowMin in startMin until endMin
            else -> nowMin >= startMin || nowMin < endMin
        }
        return (if (night) nightMin else dayMin).coerceAtLeast(1)
    }

    suspend fun currentMs(prefs: AppPreferences, nowMs: Long): Long {
        val nowMin = Instant.ofEpochMilli(nowMs).atZone(ZoneId.systemDefault()).let { it.hour * 60 + it.minute }
        return minutes(prefs.miBandDayIntervalMin.first(), prefs.miBandNightIntervalMin.first(),
            prefs.miBandNightStartMin.first(), prefs.miBandNightEndMin.first(), nowMin) * 60_000L
    }
}
