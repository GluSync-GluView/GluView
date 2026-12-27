package com.gluview.wearables.core

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList

class WearableAlertsTest {
    @Test fun `ajustes ida e volta e padroes`() {
        val d = WearableAlertSettings.defaults(supportsCall = true, enabled = true)
        assertEquals(VibrationStyle.CALL, d.ruleFor(WearableAlertKind.URGENT_LOW).style)
        assertEquals(VibrationStyle.INSISTENT, WearableAlertSettings.defaults(false).ruleFor(WearableAlertKind.URGENT_LOW).style)
        val custom = d.with(WearableAlertKind.HIGH, AlertRule(false, VibrationStyle.LONG))
        assertEquals(custom, WearableAlertSettings.decode(custom.encode(), supportsCall = true))
        // lixo e campos desconhecidos ficam no padrão, sem quebrar
        val messy = WearableAlertSettings.decode("1;LOW=1:xyz;FOO=1:short;HIGH=0:long", supportsCall = false)
        assertTrue(messy.enabled)
        assertEquals(VibrationStyle.TRIPLE, messy.ruleFor(WearableAlertKind.LOW).style)
        assertEquals(AlertRule(false, VibrationStyle.LONG), messy.ruleFor(WearableAlertKind.HIGH))
        assertEquals(false, WearableAlertSettings.decode(null, false).enabled)
    }

    @Test fun `estilos tem pulsos e tempos`() {
        assertEquals(3, VibrationStyle.TRIPLE.pulses)
        assertEquals(500L, VibrationStyle.TRIPLE.onMs)
        assertEquals(200L, VibrationStyle.TRIPLE.offMs)
        assertEquals(0, VibrationStyle.OFF.pulses)
    }

    @Test fun `roteador respeita ligado, regra, soneca e adapta o estilo`() {
        val s = WearableAlertSettings.defaults(supportsCall = true, enabled = true)
        val all = VibrationStyle.entries.toSet()
        assertEquals(VibrationStyle.CALL, WearableAlertRouter.decide(s, WearableAlertKind.URGENT_LOW, all, 0, 10))
        // sem "chamada" no aparelho: insistente
        assertEquals(VibrationStyle.INSISTENT, WearableAlertRouter.decide(s, WearableAlertKind.URGENT_LOW, VibrationStyle.BASIC, 0, 10))
        // aparelho que só notifica (padrão dele)
        assertEquals(VibrationStyle.SHORT, WearableAlertRouter.decide(s, WearableAlertKind.LOW, setOf(VibrationStyle.OFF, VibrationStyle.SHORT), 0, 10))
        assertNull(WearableAlertRouter.decide(s, WearableAlertKind.LOW, all, snoozedUntilMs = 100, nowMs = 10))
        assertNull(WearableAlertRouter.decide(s.copy(enabled = false), WearableAlertKind.LOW, all, 0, 10))
        // "sem vibrar" ainda leva o texto
        assertEquals(VibrationStyle.OFF, WearableAlertRouter.decide(s.with(WearableAlertKind.LOW, AlertRule(true, VibrationStyle.OFF)), WearableAlertKind.LOW, VibrationStyle.BASIC, 0, 10))
        assertNull(WearableAlertRouter.decide(s.with(WearableAlertKind.LOW, AlertRule(false, VibrationStyle.TRIPLE)), WearableAlertKind.LOW, all, 0, 10))
    }

    private class FakeTransport(private val failFirst: Int = 0) : WearableTransport {
        override val info = WearableDeviceInfo("x", "X", "fake", WearableCapabilities(canShowGlucose = true, canVibrate = true))
        override val events = MutableSharedFlow<WearableEvent>(extraBufferCapacity = 8)
        val sent = CopyOnWriteArrayList<WearableCommand>()
        var failures = 0
        override suspend fun connect() = true
        override suspend fun disconnect() {}
        override suspend fun isConnected() = true
        override suspend fun send(command: WearableCommand): Boolean {
            if (failures < failFirst) { failures++; return false }
            sent += command; return true
        }
    }

    @Test fun `manager entrega alerta e respeita soneca`() = runBlocking {
        val scope = CoroutineScope(Dispatchers.Default + SupervisorJob())
        try {
            val t = FakeTransport()
            val m = WearableDeviceManager(t, scope, ReconnectBackoff(10, 10))
            m.start()
            m.enqueue(WearableCommand.Alert(WearableAlertKind.LOW, "Baixa", "62", VibrationStyle.TRIPLE))
            withTimeout(2_000) { while (t.sent.isEmpty()) kotlinx.coroutines.delay(10) }
            m.snoozeUntil(System.currentTimeMillis() + 60_000)
            m.enqueue(WearableCommand.Alert(WearableAlertKind.LOW, "Baixa", "60", VibrationStyle.TRIPLE))
            m.enqueue(WearableCommand.Find)
            withTimeout(2_000) { while (t.sent.size < 2) kotlinx.coroutines.delay(10) }
            assertEquals(listOf("62"), t.sent.filterIsInstance<WearableCommand.Alert>().map { it.body })   // o 2º caiu na soneca
            assertTrue(t.sent.last() is WearableCommand.Find)

            // "Encontrar" que falha não fica tentando para sempre.
            val dead = FakeTransport(failFirst = 100)
            val m3 = WearableDeviceManager(dead, scope, ReconnectBackoff(5, 5))
            m3.start()
            m3.enqueue(WearableCommand.Find)
            kotlinx.coroutines.delay(300)
            assertEquals(1, dead.failures)
        } finally { scope.cancel() }
    }

    /** Relógio e aparelho de mentira: o tempo só anda quando o teste manda. */
    private class Bench(val scope: CoroutineScope) {
        @Volatile var now = 1_000_000_000L
        @Volatile var result = SendResult.FAILED
        @Volatile var duringSend: () -> Unit = {}
        val tries = CopyOnWriteArrayList<WearableCommand.Alert>()
        val phases = CopyOnWriteArrayList<AlertPhase>()
        val transport = object : WearableTransport {
            override val info = WearableDeviceInfo("x", "X", "fake", WearableCapabilities(canVibrate = true))
            override val events = MutableSharedFlow<WearableEvent>(extraBufferCapacity = 8)
            override suspend fun connect() = true
            override suspend fun disconnect() {}
            override suspend fun isConnected() = true
            override suspend fun send(command: WearableCommand) = error("o gerente usa deliver")
            override suspend fun deliver(command: WearableCommand): SendResult {
                tries += command as WearableCommand.Alert; duringSend(); return result
            }
        }
        // O recuo é contado na hora de mentira; retryNow e alerta novo é que acordam o laço.
        val m = WearableDeviceManager(transport, scope, ReconnectBackoff(60_000, 60_000), nowMs = { now })
        init {
            scope.launch(Dispatchers.Unconfined) { m.events.collect { if (it is WearableEvent.AlertProgress) phases += it.phase } }
            m.start()
        }
        fun alert(kind: WearableAlertKind, body: String) = m.enqueue(WearableCommand.Alert(kind, "t", body, VibrationStyle.TRIPLE))
        suspend fun await(what: String, ok: () -> Boolean) =
            withTimeoutOrNull(3_000) { while (!ok()) kotlinx.coroutines.delay(5); true } ?: error("esperava $what; tentativas=$tries fases=$phases")
        fun close() = scope.cancel()
    }
    private fun bench() = Bench(CoroutineScope(Dispatchers.Default + SupervisorJob()))

    @Test fun `segunda chamada sai com a noticia do sensor quando o celular dormiu na espera`() = runBlocking<Unit> {
        val b = bench()
        try {
            b.result = SendResult.NO_ANSWER
            b.alert(WearableAlertKind.URGENT_LOW, "50")
            b.await("a 1ª chamada") { b.phases == listOf(AlertPhase.UNANSWERED) }
            b.now += 30_000; b.m.retryNow(); kotlinx.coroutines.delay(100)
            assertEquals("ainda no intervalo entre chamadas", 1, b.tries.size)
            b.now += 30_000; b.m.retryNow()
            b.await("a 2ª chamada") { b.tries.size == 2 }
        } finally { b.close() }
    }

    @Test fun `pulseira longe por 5 minutos recebe o alerta ao voltar`() = runBlocking {
        val b = bench()
        try {
            b.alert(WearableAlertKind.LOW, "62")
            b.await("a 1ª tentativa") { b.phases == listOf(AlertPhase.RETRYING) }
            repeat(5) { i ->
                b.now += 60_000
                b.m.retryNow()
                b.await("a tentativa do minuto ${i + 1}") { b.phases.size == i + 2 }
            }
            assertEquals("continua tentando, muito além de 3 vezes", 6, b.tries.size)
            b.result = SendResult.DELIVERED
            b.now += 60_000
            b.m.retryNow()
            b.await("a entrega") { b.phases.last() == AlertPhase.DELIVERED }
            assertEquals("o alerta guarda a hora em que aconteceu", 1_000_000_000L, b.tries.last().atMs)
            assertEquals("62", b.tries.last().body)
        } finally { b.close() }
    }

    @Test fun `alerta vence em vez de chegar tarde demais`() = runBlocking {
        val b = bench()
        try {
            b.alert(WearableAlertKind.QUICK_DROP, "caindo")
            b.await("a 1ª tentativa") { b.tries.size == 1 && b.phases.isNotEmpty() }
            b.now += WearableCommand.Alert.SHORT_LIFE_MS
            b.m.retryNow()
            b.await("a desistência") { b.phases.last() == AlertPhase.GAVE_UP }
            assertEquals(1, b.tries.size)
        } finally { b.close() }
    }

    @Test fun `glicemia normal ou alerta mais novo tiram o que nao chegou`() = runBlocking {
        val b = bench()
        try {
            b.alert(WearableAlertKind.LOW, "62")
            b.await("a 1ª tentativa") { b.phases.size == 1 }
            b.alert(WearableAlertKind.URGENT_LOW, "50") // mais novo: vai na hora e o de 62 sai
            b.await("a do novo") { b.tries.size == 2 && b.phases.size == 3 }
            assertEquals(listOf(AlertPhase.RETRYING, AlertPhase.DROPPED, AlertPhase.RETRYING), b.phases.toList())
            b.alert(WearableAlertKind.STALE, "sem sinal") // outro assunto: os dois esperam
            b.await("a do sem sinal") { b.phases.size == 4 }
            b.m.dropAlerts { it.kind == WearableAlertKind.URGENT_LOW }
            assertEquals(AlertPhase.DROPPED, b.phases.last())
            b.result = SendResult.DELIVERED
            b.now += 60_000
            b.m.retryNow()
            b.await("só o sem sinal") { b.phases.last() == AlertPhase.DELIVERED }
            kotlinx.coroutines.delay(50)
            assertEquals(listOf("62", "50", "sem sinal", "sem sinal"), b.tries.map { it.body })
        } finally { b.close() }
    }

    @Test fun `chamada sem resposta toca 3 vezes, com um minuto entre elas`() = runBlocking {
        val b = bench()
        try {
            b.result = SendResult.NO_ANSWER
            b.alert(WearableAlertKind.URGENT_LOW, "48")
            b.await("a 1ª chamada") { b.phases.size == 1 }
            b.now += 30_000
            b.m.retryNow()
            kotlinx.coroutines.delay(80)
            assertEquals("leitura nova não encurta o intervalo da chamada", 1, b.tries.size)
            for (n in 2..3) {
                b.now += WearableDeviceManager.CALL_GAP_MS
                b.m.enqueue(WearableCommand.Ping) // só acorda o laço
                b.await("a ${n}ª chamada") { b.phases.size == n }
            }
            assertEquals(listOf(AlertPhase.UNANSWERED, AlertPhase.UNANSWERED, AlertPhase.NO_ANSWER), b.phases.toList())
        } finally { b.close() }
    }

    @Test fun `alerta desligado durante o envio nao e tentado de novo`() = runBlocking {
        val b = bench()
        try {
            b.duringSend = { b.m.dropAlerts { true } }
            b.alert(WearableAlertKind.LOW, "62")
            b.await("o descarte") { b.phases.lastOrNull() == AlertPhase.DROPPED }
            b.now += 60_000
            b.m.retryNow()
            kotlinx.coroutines.delay(80)
            assertEquals(1, b.tries.size)
        } finally { b.close() }
    }

    @Test fun `soneca no meio das tentativas cala o alerta pendente`() = runBlocking {
        val b = bench()
        try {
            b.alert(WearableAlertKind.LOW, "62")
            b.await("a 1ª tentativa") { b.phases.size == 1 }
            b.m.snoozeUntil(b.now + 600_000)
            assertEquals("sai da fila já", AlertPhase.DROPPED, b.phases.last())
            b.now += 660_000 // a soneca acabou
            b.m.retryNow()
            kotlinx.coroutines.delay(80)
            assertEquals("não toca depois da soneca", 1, b.tries.size)
        } finally { b.close() }
    }

    @Test fun `soneca pedida no aparelho vira um evento so e silencia os alertas`() = runBlocking {
        val scope = CoroutineScope(Dispatchers.Default + SupervisorJob())
        try {
            val t = FakeTransport()
            var now = 1_000_000L
            val m = WearableDeviceManager(t, scope, ReconnectBackoff(10, 10), nowMs = { now }, snoozeMinutes = 15)
            val seen = CopyOnWriteArrayList<WearableEvent>()
            val job = scope.launch { m.events.collect { seen += it } }
            m.start()
            kotlinx.coroutines.delay(100)
            t.events.emit(WearableEvent.SnoozeRequested("x"))
            withTimeout(2_000) { while (seen.isEmpty()) kotlinx.coroutines.delay(10) }
            kotlinx.coroutines.delay(100)
            assertEquals(1, seen.count { it is WearableEvent.SnoozeRequested })
            assertEquals(now + 15 * 60_000L, m.state.value.snoozedUntilMs)
            assertTrue(m.isSnoozed())
            now += 16 * 60_000L
            assertTrue(!m.isSnoozed())
            job.cancel()
        } finally { scope.cancel() }
    }
}
