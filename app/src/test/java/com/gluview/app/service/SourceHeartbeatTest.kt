package com.gluview.app.service

import com.gluview.app.alert.AlertWakeUp
import com.gluview.app.alert.WakeUpSlot
import com.gluview.app.data.source.LinkWatch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** O despertador que confere a fonte da glicemia: adiado a cada leitura, e só com o serviço no ar. */
class SourceHeartbeatTest {
    private var now = 1_000_000L
    private val alarms = mutableMapOf<WakeUpSlot, Long>()
    private val heartbeat = SourceHeartbeat(object : AlertWakeUp {
        override fun at(atMs: Long, slot: WakeUpSlot) { alarms[slot] = atMs }
        override fun cancel(slot: WakeUpSlot) { alarms -= slot }
    }) { now }
    private val alarm get() = alarms[WakeUpSlot.SOURCE]

    @Test fun `cada leitura adia o despertador, e a conferencia marca o proximo`() = runBlocking {
        var checks = 0
        heartbeat.attach { checks++ }
        assertEquals(now + SourceHeartbeat.ASLEEP_MS, alarm)
        now += 60_000L; heartbeat.alive()
        assertEquals(now + SourceHeartbeat.ASLEEP_MS, alarm)
        now += SourceHeartbeat.ASLEEP_MS
        assertTrue(heartbeat.beat()); assertEquals(1, checks)
        assertEquals(now + SourceHeartbeat.ASLEEP_MS, alarm)
    }

    @Test fun `conferencia que falha nao desarma o despertador`() {
        heartbeat.attach { error("sem rede") }
        now += SourceHeartbeat.ASLEEP_MS
        runBlocking { runCatching { heartbeat.beat() } }
        assertEquals(now + SourceHeartbeat.ASLEEP_MS, alarm)
    }

    @Test fun `servico parado de proposito nao volta pelo despertador`() = runBlocking {
        heartbeat.attach { }
        heartbeat.detach()
        assertNull(alarm)
        heartbeat.alive(); assertNull(alarm)
        assertFalse("quem recebeu o alarme tenta religar o servico", heartbeat.beat())
    }

    @Test fun `silencio vence uma vez por prazo`() {
        val watch = LinkWatch(limitMs = 5_000L, firstMs = 15_000L) { now }
        assertFalse("sem conexao nao ha prazo", watch.expired())
        watch.opened(); now += 14_999L; assertFalse(watch.expired())
        now += 1L; assertTrue(watch.expired()); assertFalse(watch.expired())
        watch.opened(); watch.packet(); now += 5_000L; assertTrue(watch.expired())
        watch.packet(); watch.closed(); now += 60_000L; assertFalse(watch.expired())
    }
}
