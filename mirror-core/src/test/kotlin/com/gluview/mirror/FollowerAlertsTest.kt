package com.gluview.mirror

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class FollowerAlertsTest {
    private val now = 1_800_000_000_000L
    private val th = MirrorThresholds()
    private val prefs = FollowerAlertPrefs(repeatMin = 30, linkTimeoutMin = 10, noSignalMin = 20)
    private fun r(v: Double, minAgo: Int = 1) = MirrorReading(now - minAgo * 60_000L, v, "Flat")

    @Test fun linkCaidoTemPrioridade() {
        val a = FollowerAlerts()
        assertEquals(FollowerAlertKind.LINK_DOWN, a.evaluate(now, r(50.0), now - 11 * 60_000L, th, prefs))
    }

    @Test fun normalizouSoComLinkDePeELeituraAtualNaFaixa() {
        val a = FollowerAlerts()
        fun clear(latest: MirrorReading?, aliveMs: Long): Boolean { a.evaluate(now, latest, aliveMs, th, prefs); return a.isClear }
        assertEquals("nunca conectou: não se sabe", false, clear(null, 0L))
        assertEquals("baixa", false, clear(r(50.0), now))
        assertEquals("link caído", false, clear(r(120.0), now - 11 * 60_000L))
        assertEquals("leitura velha", false, clear(r(120.0, 25), now))
        assertEquals(true, clear(r(120.0), now))
    }

    @Test fun nuncaConectouNaoAlarma() = assertNull(FollowerAlerts().evaluate(now, null, 0L, th, prefs))

    @Test fun depoisDeReiniciarOLinkCaidoAlarmaMasDaTempoDeConectar() {
        val a = FollowerAlerts()
        val aliveBefore = now - 60 * 60_000L // guardado antes de desligar o celular
        fun at(min: Int) = a.evaluate(now + min * 60_000L, null, aliveBefore, th, prefs, startedMs = now)
        assertNull("ainda tentando conectar", at(0)); assertNull(at(2))
        assertEquals(FollowerAlertKind.LINK_DOWN, at(3))
        assertNull("não repete antes da hora", at(4))
        assertEquals(now + 33 * 60_000L, a.nextCheckMs(now + 4 * 60_000L, null, aliveBefore, prefs, now))
    }

    @Test fun depoisDeReiniciarSemConectarNaoDizQueFaltaLeitura() {
        val a = FollowerAlerts()
        val aliveBefore = now - 2 * 60_000L // religou dois minutos depois do último contato
        fun at(min: Int) = a.evaluate(now + min * 60_000L, null, aliveBefore, th, prefs, startedMs = now)
        for (min in 0..7) assertNull("minuto $min", at(min))
        assertEquals("sem contato, quem avisa é o link caído", FollowerAlertKind.LINK_DOWN, at(8))
        // A hora guardada estava no futuro e foi trazida para a de agora.
        assertNull(FollowerAlerts().evaluate(now, null, now, th, prefs, startedMs = now))
    }

    @Test fun conectouDepoisDeReiniciarEAFaltaDeLeituraVolta() {
        val a = FollowerAlerts()
        fun at(min: Int, latest: MirrorReading?) = a.evaluate(now + min * 60_000L, latest, now + min * 60_000L, th, prefs, startedMs = now)
        assertNull("o histórico ainda está a caminho", at(1, null))
        assertEquals(3L, (a.nextCheckMs(now + 60_000L, null, now + 60_000L, prefs, now)!! - now) / 60_000L)
        assertEquals(FollowerAlertKind.NO_SENSOR_DATA, at(3, null))
        assertEquals("leitura velha avisa na hora", FollowerAlertKind.NO_SENSOR_DATA,
            FollowerAlerts().evaluate(now + 60_000L, r(120.0, 25), now + 60_000L, th, prefs, startedMs = now))
    }

    @Test fun horaDoCelularQueVoltouNaoSeguraOLinkCaido() {
        val started = now + 5 * 3_600_000L // ligou com a hora adiantada, acertada depois
        assertEquals(FollowerAlertKind.LINK_DOWN, FollowerAlerts().evaluate(now, null, now - 11 * 60_000L, th, prefs, startedMs = started))
    }

    @Test fun conectouECaiuDepoisUsaOLimiteDaPessoa() {
        val alive = now + 60_000L // conectou um minuto depois de ligar
        assertEquals(FollowerAlertKind.LINK_DOWN, FollowerAlerts().evaluate(alive + 10 * 60_000L, null, alive, th, prefs, startedMs = now))
    }

    @Test fun proximaConferenciaEAQueVemPrimeiro() {
        fun next(latest: MirrorReading?, alive: Long, p: FollowerAlertPrefs = prefs, started: Long = 0L) =
            FollowerAlerts().nextCheckMs(now, latest, alive, p, started)?.let { (it - now) / 60_000L }
        assertEquals("link", 10L, next(r(120.0, 1), now))
        assertEquals("leitura", 5L, next(r(120.0, 15), now))
        assertEquals("primeira conexão", 3L, next(null, now - 60 * 60_000L, started = now))
        assertNull("nunca conectou", next(null, 0L))
        assertNull("tudo desligado não acorda o celular", next(r(120.0, 15), now, prefs.copy(enabled = emptySet())))
    }

    @Test fun semLeituraNovaComLinkOk() {
        assertEquals(FollowerAlertKind.NO_SENSOR_DATA, FollowerAlerts().evaluate(now, r(120.0, 25), now, th, prefs))
        assertEquals(FollowerAlertKind.NO_SENSOR_DATA, FollowerAlerts().evaluate(now, null, now, th, prefs))
    }

    @Test fun faixasComLimiteContandoComoFora() {
        fun k(v: Double) = FollowerAlerts().evaluate(now, r(v), now, th, prefs)
        assertEquals(FollowerAlertKind.URGENT_LOW, k(55.0))
        assertEquals(FollowerAlertKind.LOW, k(70.0))
        assertNull(k(71.0)); assertNull(k(179.0))
        assertEquals(FollowerAlertKind.HIGH, k(180.0))
        assertEquals(FollowerAlertKind.URGENT_HIGH, k(250.0))
    }

    @Test fun naoRepeteAntesDoIntervaloMasAvisaMudanca() {
        val a = FollowerAlerts()
        assertEquals(FollowerAlertKind.LOW, a.evaluate(now, r(65.0), now, th, prefs))
        assertNull(a.evaluate(now + 5 * 60_000L, r(66.0, -4), now + 5 * 60_000L, th, prefs))
        assertEquals(FollowerAlertKind.URGENT_LOW, a.evaluate(now + 6 * 60_000L, r(50.0, -5), now + 6 * 60_000L, th, prefs))
        assertEquals(FollowerAlertKind.URGENT_LOW, a.evaluate(now + 37 * 60_000L, r(50.0, -36), now + 37 * 60_000L, th, prefs))
    }

    @Test fun voltaAoNormalZeraEDesligadoNaoDispara() {
        val a = FollowerAlerts()
        assertEquals(FollowerAlertKind.HIGH, a.evaluate(now, r(200.0), now, th, prefs))
        assertNull(a.evaluate(now + 60_000L, r(150.0, 0), now + 60_000L, th, prefs))
        assertEquals(FollowerAlertKind.HIGH, a.evaluate(now + 120_000L, r(200.0, -1), now + 120_000L, th, prefs))
        val off = prefs.copy(enabled = setOf(FollowerAlertKind.URGENT_LOW))
        assertNull(FollowerAlerts().evaluate(now, r(200.0), now, th, off))
    }
}
