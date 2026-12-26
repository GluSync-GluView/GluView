package com.gluview.app.util

import java.time.Instant
import java.time.LocalTime
import java.time.ZoneId

/**
 * O valor atual do GluSync só diz a hora como "14:05". Ela vale quando cai nos últimos [windowMs] deste
 * celular; de outro fuso, ou ilegível, não cai, e a resposta é null.
 */
internal fun recentInstantOf(hhmm: String, nowMs: Long, windowMs: Long, zone: ZoneId = ZoneId.systemDefault()): Long? {
    val time = runCatching { LocalTime.parse(hhmm.trim()) }.getOrNull() ?: return null
    val now = Instant.ofEpochMilli(nowMs).atZone(zone)
    return listOf(now, now.minusDays(1)).map { it.with(time).toInstant().toEpochMilli() }.firstOrNull { nowMs - it in 0..windowMs }
}
