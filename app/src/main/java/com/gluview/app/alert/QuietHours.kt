package com.gluview.app.alert

import java.time.Instant
import java.time.ZoneId

/** Silêncio noturno (Ajustes › Alertas): das [startHour] às [endHour], na hora do celular. Pode passar da meia-noite. */
data class QuietHours(val startHour: Int, val endHour: Int) {

    fun contains(atMs: Long, zone: ZoneId = ZoneId.systemDefault()): Boolean {
        val hour = Instant.ofEpochMilli(atMs).atZone(zone).hour
        return if (startHour <= endHour) hour in startHour until endHour else hour >= startHour || hour < endHour
    }

    /** O próximo fim do silêncio depois de [atMs]. */
    fun endAfter(atMs: Long, zone: ZoneId = ZoneId.systemDefault()): Long {
        val day = Instant.ofEpochMilli(atMs).atZone(zone).toLocalDate()
        fun end(plusDays: Long) = day.plusDays(plusDays).atTime(endHour, 0).atZone(zone).toInstant().toEpochMilli()
        return end(0).takeIf { it > atMs } ?: end(1)
    }
}
