package com.gluview.app.alert

import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.LocalDateTime
import java.time.ZoneId

class QuietHoursTest {
    private val zone = ZoneId.of("America/Sao_Paulo")
    private fun at(day: Int, h: Int, m: Int = 0) = LocalDateTime.of(2026, 12, day, h, m).atZone(zone).toInstant().toEpochMilli()

    @Test fun `periodo que passa da meia-noite`() {
        val night = QuietHours(23, 7)
        assertEquals(listOf(false, true, true, true, false),
            listOf(at(10, 22, 59), at(10, 23), at(11, 3), at(11, 6, 59), at(11, 7)).map { night.contains(it, zone) })
        assertEquals("as 23h30 o fim e amanha", at(11, 7), night.endAfter(at(10, 23, 30), zone))
        assertEquals("as 3h o fim e hoje", at(11, 7), night.endAfter(at(11, 3), zone))
    }

    @Test fun `periodo no mesmo dia, e inicio igual ao fim nao silencia`() {
        val nap = QuietHours(13, 15)
        assertEquals(listOf(false, true, false), listOf(at(10, 12), at(10, 14), at(10, 15)).map { nap.contains(it, zone) })
        assertEquals(at(10, 15), nap.endAfter(at(10, 14), zone))
        assertEquals(false, (0..23).any { QuietHours(7, 7).contains(at(10, it), zone) })
    }
}
