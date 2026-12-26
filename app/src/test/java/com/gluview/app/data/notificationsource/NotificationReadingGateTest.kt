package com.gluview.app.data.notificationsource

import com.gluview.app.data.notificationsource.NotificationReadingGate.Verdict
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Plano 27, A3 — hora da leitura, repetição, valor travado e notificação comum × fixa. */
class NotificationReadingGateTest {

    private val dexcom = "com.dexcom.g6"           // intervalo 5 min, só fixa
    private val camaps = "com.camdiab.fx_alert.mmoll" // repinta só com leitura nova (intervalo 0)
    private val stelo = "com.dexcom.stelo"          // vale em notificação comum
    private val t0 = 1_800_000_000_000L
    private val min = 60_000L

    // ── Hora: when → postTime → agora (Strimma) ──
    @Test fun timestamp_prefers_when_then_post_time_then_now() {
        val now = t0
        assertEquals(now - 5 * min, NotificationReadingGate.resolveTimestamp(now - 5 * min, now - 5 * min, now))
        assertEquals(now - 10 * min, NotificationReadingGate.resolveTimestamp(0, now - 10 * min, now))
        assertEquals(now - 2 * min, NotificationReadingGate.resolveTimestamp(now + 60 * min, now - 2 * min, now))
        assertEquals(now, NotificationReadingGate.resolveTimestamp(0, 0, now))
    }

    @Test fun when_far_behind_post_time_falls_back_to_post_time() {
        // App que reaproveita a notificação sem atualizar o `when` (ficou o da hora em que ligou).
        val now = t0
        assertEquals(now - min, NotificationReadingGate.resolveTimestamp(now - 3 * 60 * min, now - min, now))
        // Pouco antes do postTime (o app põe a hora da leitura): vale o `when`.
        assertEquals(now - 3 * min, NotificationReadingGate.resolveTimestamp(now - 3 * min, now - min, now))
    }

    @Test fun rebind_redelivery_is_not_a_new_reading() {
        val g = NotificationReadingGate()
        assertTrue(g.offer(dexcom, 120.0, t0, t0, t0, true).accepted)
        // O Android religa o leitor 10 min depois e reentrega a MESMA notificação.
        assertEquals(Verdict.REDELIVERED, g.offer(dexcom, 120.0, t0, t0, t0 + 10 * min, true).verdict)
    }

    @Test fun new_value_with_a_frozen_when_uses_the_post_time() {
        val g = NotificationReadingGate()
        assertTrue(g.offer(dexcom, 120.0, t0, t0, t0, true).accepted)
        // O app troca o número e publica de novo, sem mexer no `when`.
        val d = g.offer(dexcom, 110.0, t0, t0 + 5 * min, t0 + 5 * min, true)
        assertEquals(Verdict.ACCEPT to t0 + 5 * min, d.verdict to d.atMs)
        // O mesmo número com o `when` parado segue sendo repintura.
        assertEquals(Verdict.REDELIVERED, g.offer(dexcom, 110.0, t0, t0 + 6 * min, t0 + 6 * min, true).verdict)
        // E a notificação antiga reentregue não vira leitura nova.
        assertEquals(Verdict.REDELIVERED, g.offer(dexcom, 120.0, t0, t0, t0 + 20 * min, true).verdict)
    }

    // ── Repetição ──
    @Test fun app_repainting_every_minute_with_same_value_stores_once_per_interval() {
        val g = NotificationReadingGate()
        val accepted = mutableListOf<Long>()
        // Valor 120 parado por 11 min; o app repinta a cada minuto com `when` = agora.
        for (i in 0..11) {
            val t = t0 + i * min
            if (g.offer(dexcom, 120.0, t, t, t, true).accepted) accepted += i.toLong()
        }
        assertEquals(listOf(0L, 5L, 10L), accepted)
    }

    @Test fun new_value_is_taken_right_away_but_never_within_50s() {
        val g = NotificationReadingGate()
        assertTrue(g.offer(dexcom, 120.0, t0, t0, t0, true).accepted)
        assertEquals(Verdict.TOO_SOON, g.offer(dexcom, 125.0, t0 + 30_000, t0 + 30_000, t0 + 30_000, true).verdict)
        assertTrue(g.offer(dexcom, 125.0, t0 + 60_000, t0 + 60_000, t0 + 60_000, true).accepted)
    }

    @Test fun same_value_respects_the_app_interval() {
        val g = NotificationReadingGate()
        assertTrue(g.offer(dexcom, 120.0, t0, t0, t0, true).accepted)
        val t = t0 + 4 * min
        assertEquals(Verdict.SAME_VALUE_TOO_SOON, g.offer(dexcom, 120.0, t, t, t, true).verdict)
        // CamAPS só repinta com leitura nova: o mesmo valor 5 min depois é leitura nova.
        val c = NotificationReadingGate()
        assertTrue(c.offer(camaps, 6.0, t0, t0, t0, true).accepted)
        assertTrue(c.offer(camaps, 6.0, t0 + 5 * min, t0 + 5 * min, t0 + 5 * min, true).accepted)
    }

    @Test fun after_a_gap_any_phase_is_accepted() {
        // "Fora de sincronia" do GDH: a leitura volta numa fase qualquer depois de um buraco.
        val g = NotificationReadingGate()
        assertTrue(g.offer(dexcom, 120.0, t0, t0, t0, true).accepted)
        val t = t0 + 47 * min + 13_000
        assertTrue(g.offer(dexcom, 140.0, t, t, t, true).accepted)
    }

    // ── Valor travado (xDrip+ isJammed: >6 iguais; Medtronic >9) ──
    @Test fun jammed_value_stops_until_it_changes() {
        val g = NotificationReadingGate()
        val verdicts = (0..8).map { i -> val t = t0 + i * 5 * min; g.offer(dexcom, 120.0, t, t, t, true).verdict }
        // 1ª + 6 repetições aceitas; a 8ª igual em diante, travado.
        assertEquals(List(7) { Verdict.ACCEPT } + listOf(Verdict.JAMMED, Verdict.JAMMED), verdicts)
        val t = t0 + 9 * 5 * min
        assertTrue(g.offer(dexcom, 118.0, t, t, t, true).accepted)
    }

    @Test fun medtronic_tolerates_more_repeats() {
        val g = NotificationReadingGate()
        val pkg = "com.medtronic.diabetes.guardian"
        val accepted = (0..10).count { i -> val t = t0 + i * 5 * min; g.offer(pkg, 120.0, t, t, t, true).accepted }
        assertEquals(10, accepted)
    }

    // ── Comum × fixa ──
    @Test fun non_ongoing_only_for_apps_that_use_it() {
        val g = NotificationReadingGate()
        assertEquals(Verdict.NOT_ONGOING, g.offer(dexcom, 120.0, t0, t0, t0, false).verdict)
        assertTrue(g.offer(stelo, 120.0, t0, t0, t0, false).accepted)
    }

    @Test fun once_an_app_shows_ongoing_its_plain_notifications_are_alerts() {
        val g = NotificationReadingGate()
        assertTrue(g.offer(stelo, 120.0, t0, t0, t0, true).accepted)
        val t = t0 + 5 * min
        assertEquals(Verdict.NOT_ONGOING, g.offer(stelo, 65.0, t, t, t, false).verdict)
    }

    @Test fun packages_are_independent_and_reset_forgets() {
        val g = NotificationReadingGate()
        assertTrue(g.offer(dexcom, 120.0, t0, t0, t0, true).accepted)
        assertTrue(g.offer(camaps, 120.0, t0, t0, t0, true).accepted)
        g.reset()
        assertTrue(g.offer(dexcom, 120.0, t0, t0, t0, true).accepted)
    }

    @Test fun lo_repeated_for_an_hour_is_a_long_low_not_a_stuck_app() {
        val g = NotificationReadingGate()
        fun accepted(marked: Boolean) = (0 until 40).count { i ->
            val t = t0 + i * 5 * min
            g.offer(if (marked) dexcom else "com.dexcom.g7", 39.0, t, t, t, true, marked).accepted
        }
        assertEquals("LO: 2 h", 25, accepted(marked = true))
        assertEquals("número repetido: 30 min, como antes", 7, accepted(marked = false))
    }
}
