package com.gluview.wear.contract

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** O relógio só avisa quando o celular não avisou, uma vez por motivo, e nunca com dado duvidoso. */
class WearAlarmRulesTest {
    private val t = 1_800_000_000_000L
    private val min = 60_000L
    private val vib = mapOf("STALE" to listOf(300L), "LOW" to listOf(500L, 200L, 500L), "URGENT_LOW" to listOf(800L),
        "HIGH" to listOf(400L), "URGENT_HIGH" to listOf(800L), "QUICK_DROP" to listOf(400L))
    private val cfg = WearAlarmConfig(noSignal = true, lowHigh = true, urgentLowMgdl = 54, lowMgdl = 80, highMgdl = 160,
        urgentHighMgdl = 240, vibrations = vib)
    private val none = WearAlarmState()

    private fun reading(sgv: Int = 120, at: Long = t, source: SnapshotSource = SnapshotSource.PHONE, dir: String = "Flat") = WatchFaceSnapshot(
        sgvMgdl = sgv, deltaMgdl = 0, direction = dir, measuredAtMs = at, zone = SnapshotZone.NORMAL,
        urgentLowMgdl = 55, lowMgdl = 70, highMgdl = 180, urgentHighMgdl = 250, unit = SnapshotUnit.MG_DL, use24h = true,
        source = source, staleAfterMin = 20)

    // ── Sem leitura ──
    @Test fun esperaOLimiteMaisDoisMinutos_eAvisaUmaVez() {
        val due = t + 22 * min
        assertEquals(WearAlarmRules.NoSignal(false, due), WearAlarmRules.noSignal(cfg, reading(), none, t + min))
        assertEquals(WearAlarmRules.NoSignal(false, due), WearAlarmRules.noSignal(cfg, reading(), none, due - 1))
        assertTrue(WearAlarmRules.noSignal(cfg, reading(), none, due).alarm)
        val warned = none.copy(noSignalForMs = t)
        assertEquals(WearAlarmRules.NoSignal(false, null), WearAlarmRules.noSignal(cfg, reading(), warned, due + 60 * min))
        // Leitura nova e outra interrupção: avisa de novo.
        assertTrue(WearAlarmRules.noSignal(cfg, reading(at = t + 60 * min), warned, t + 90 * min).alarm)
    }

    @Test fun celularJaAvisou_relogioCala() {
        val s = WearAlarmRules.afterPhoneAlert("STALE", none, t + 20 * min)
        assertFalse(WearAlarmRules.noSignal(cfg, reading(), s, t + 30 * min).alarm)
        // Mas o aviso de uma interrupção antiga não cala a de agora.
        assertTrue(WearAlarmRules.noSignal(cfg, reading(at = t + 60 * min), s, t + 90 * min).alarm)
    }

    @Test fun soneca_eAquecimento_adiam() {
        val snoozed = cfg.copy(silencedUntilMs = t + 60 * min)
        assertEquals(WearAlarmRules.NoSignal(false, t + 60 * min), WearAlarmRules.noSignal(snoozed, reading(), none, t + 30 * min))
        assertTrue(WearAlarmRules.noSignal(snoozed, reading(), none, t + 60 * min).alarm)
        assertFalse(WearAlarmRules.noSignal(cfg.copy(warmupUntilMs = t + 60 * min), reading(), none, t + 59 * min).alarm)
    }

    @Test fun semConfiguracao_semLeitura_ouDesligado_naoTocaNada() {
        val late = t + 500 * min
        assertEquals(WearAlarmRules.NoSignal(false, null), WearAlarmRules.noSignal(null, reading(), none, late))
        assertEquals(WearAlarmRules.NoSignal(false, null), WearAlarmRules.noSignal(cfg, null, none, late))
        assertEquals(WearAlarmRules.NoSignal(false, null), WearAlarmRules.noSignal(cfg.copy(noSignal = false), reading(), none, late))
        assertNull(WearAlarmRules.lowHigh(null, reading(50, source = SnapshotSource.CLOUD), none, t, 12))
        assertNull(WearAlarmRules.nextCloudCheck(null, reading(), none, false, t))
    }

    @Test fun horaDoRelogioAtrasada_naoAvisa_eConfereDepois() {
        val v = WearAlarmRules.noSignal(cfg, reading(at = t + 60 * min), none, t)
        assertFalse(v.alarm)
        assertEquals(t + 30 * min, v.checkAtMs)
    }

    // ── Baixa e alta ──
    private fun lowHigh(sgv: Int, state: WearAlarmState = none, c: WearAlarmConfig = cfg, now: Long = t + min, hour: Int = 12,
                        source: SnapshotSource = SnapshotSource.CLOUD, dir: String = "Flat") =
        WearAlarmRules.lowHigh(c, reading(sgv, source = source, dir = dir), state, now, hour)

    @Test fun usaOsLimitesDoCelular_naoOsPadroes() {
        assertEquals(SnapshotZone.LOW, lowHigh(78))   // 78 é normal no padrão (70) e baixo no limite dela (80)
        assertEquals(SnapshotZone.URGENT_LOW, lowHigh(54))
        assertEquals(SnapshotZone.HIGH, lowHigh(165))
        assertEquals(SnapshotZone.URGENT_HIGH, lowHigh(240))
        assertEquals(SnapshotZone.QUICK_DROP, lowHigh(120, dir = "DoubleDown"))
        assertNull(lowHigh(120))
    }

    @Test fun baixaCaindoRapido_avisaPelaBaixa_eRespeitaOQueEstaDesligado() {
        assertEquals(SnapshotZone.URGENT_LOW, lowHigh(45, dir = "DoubleDown"))
        assertEquals(SnapshotZone.LOW, lowHigh(70, dir = "DoubleDown"))
        // Baixa desligada e queda rápida ligada: vale a que está ligada.
        val semBaixa = cfg.copy(vibrations = vib - "LOW")
        assertEquals(SnapshotZone.QUICK_DROP, lowHigh(70, dir = "DoubleDown", c = semBaixa))
        assertNull("baixa desligada, sem queda rápida", lowHigh(70, c = semBaixa))
        assertNull("as duas desligadas", lowHigh(70, dir = "DoubleDown", c = cfg.copy(vibrations = vib - "LOW" - "QUICK_DROP")))
        // O mesmo episódio não toca duas vezes com nomes diferentes.
        assertNull(lowHigh(70, dir = "DoubleDown", c = semBaixa, state = none.copy(zone = SnapshotZone.LOW, zoneAtMs = t)))
        assertNull(lowHigh(70, dir = "DoubleDown", c = semBaixa, state = none.copy(zone = SnapshotZone.QUICK_DROP, zoneAtMs = t)))
    }

    @Test fun leituraDoCelular_ouVelha_ouEmSoneca_naoAvisa() {
        assertNull("o celular é quem avisa", lowHigh(50, source = SnapshotSource.PHONE))
        assertNull("leitura velha não vira alarme", lowHigh(50, now = t + 21 * min))
        assertNull(lowHigh(50, c = cfg.copy(silencedUntilMs = t + 10 * min)))
        assertNull("faixa desligada no celular", lowHigh(165, c = cfg.copy(vibrations = vib - "HIGH")))
    }

    @Test fun silencioNoturno_soCalaOQueOCelularCalaria() {
        val c = cfg.copy(quietStartHour = 23, quietEndHour = 7, quietKinds = setOf("HIGH"))
        assertNull(lowHigh(165, c = c, hour = 2))
        assertEquals(SnapshotZone.HIGH, lowHigh(165, c = c, hour = 7))
        assertEquals(SnapshotZone.LOW, lowHigh(70, c = c, hour = 2))
    }

    @Test fun umaVezPorEpisodio_repeteSoSeOCelularRepete() {
        val warned = none.copy(zone = SnapshotZone.LOW, zoneAtMs = t)
        assertNull(lowHigh(70, warned, now = t + 10 * min))
        assertEquals("piorou", SnapshotZone.URGENT_LOW, lowHigh(50, warned))
        val repeat = cfg.copy(repeatMin = 10)
        assertNull(lowHigh(70, warned, repeat, now = t + 9 * min))
        assertEquals(SnapshotZone.LOW, lowHigh(70, warned, repeat, now = t + 10 * min))
    }

    @Test fun voltarAoNormal_rearma_eOCelularConta() {
        val low = none.copy(zone = SnapshotZone.LOW, zoneAtMs = t)
        assertNull(WearAlarmRules.afterReading(cfg, reading(120), low, t).zone)
        val phone = WearAlarmRules.afterReading(cfg, reading(70), none, t)
        assertEquals("o celular já tratou esta baixa", SnapshotZone.LOW, phone.zone)
        assertNull(lowHigh(70, phone))
        // Leitura da nuvem ainda não avisada não pode se dar por avisada.
        assertEquals(none, WearAlarmRules.afterReading(cfg, reading(70, source = SnapshotSource.CLOUD), none, t))
        assertEquals(SnapshotZone.URGENT_LOW, WearAlarmRules.afterPhoneAlert("URGENT_LOW", none, t).zone)
        assertEquals("tipo desconhecido", none, WearAlarmRules.afterPhoneAlert("PREDICTIVE", none, t))
    }

    // ── Busca na nuvem ──
    @Test fun soBuscaComOCelularLongeECalado() {
        assertFalse(WearAlarmRules.shouldFetch(cfg, reading(), phoneNear = true, nowMs = t + 60 * min))
        assertFalse(WearAlarmRules.shouldFetch(cfg, reading(), phoneNear = false, nowMs = t + 6 * min))
        assertTrue(WearAlarmRules.shouldFetch(cfg, reading(), phoneNear = false, nowMs = t + 7 * min))
        assertTrue(WearAlarmRules.shouldFetch(cfg, reading(source = SnapshotSource.CLOUD), false, t + min))
        assertFalse(WearAlarmRules.shouldFetch(cfg.copy(lowHigh = false), reading(), false, t + 60 * min))
    }

    @Test fun intervaloDaBusca() {
        fun next(failures: Int, near: Boolean = false, now: Long = t + 10 * min) =
            (WearAlarmRules.nextCloudCheck(cfg, reading(), none.copy(cloudFailures = failures), near, now)!! - now) / min
        assertEquals(listOf(5L, 5L, 10L, 15L, 15L), listOf(0, 1, 2, 3, 9).map { next(it) })
        assertEquals("celular por perto: só confere", 10L, next(0, near = true))
        assertEquals("celular mandando leitura: espera ela faltar", 6L, next(0, now = t + min))
    }

    /** Noite inteira simulada minuto a minuto: celular descarrega às 0h, nuvem segue até cair às 3h. */
    @Test fun noiteComCelularDescarregado() {
        var state = none
        var last = reading(110, at = t)
        val events = mutableListOf<Pair<Int, String>>()
        var next = 0L
        for (m in 0..420) {
            val now = t + m * min
            if (now < next) continue
            if (WearAlarmRules.shouldFetch(cfg, last, phoneNear = false, nowMs = now)) {
                if (m < 180) last = reading(if (m in 60..100) 70 else 110, at = now - min, source = SnapshotSource.CLOUD)
                else state = state.copy(cloudFailures = state.cloudFailures + 1)
            }
            val zone = WearAlarmRules.lowHigh(cfg, last, state, now, 2)
            if (zone != null) { events += m to zone.name; state = state.copy(zone = zone, zoneAtMs = now) }
            else state = WearAlarmRules.afterReading(cfg, last, state, now)
            val ns = WearAlarmRules.noSignal(cfg, last, state, now)
            if (ns.alarm) { events += m to "STALE"; state = state.copy(noSignalForMs = last.measuredAtMs) }
            next = listOfNotNull(WearAlarmRules.noSignal(cfg, last, state, now).checkAtMs,
                WearAlarmRules.nextCloudCheck(cfg, last, state, false, now)).min()
        }
        assertEquals(listOf("LOW", "STALE"), events.map { it.second })
        assertTrue("baixa avisada em até 5 min: ${events[0]}", events[0].first in 60..65)
        assertTrue("sem leitura 22 min depois da última: ${events[1]}", events[1].first in 196..203)
    }

    // ── Configuração ──
    @Test fun configuracaoVaiEVolta() {
        val c = cfg.copy(silencedUntilMs = t, warmupUntilMs = t + 1, repeatMin = 15, quietStartHour = 22, quietEndHour = 6, quietKinds = setOf("HIGH", "LOW"),
            vibrations = vib + ("URGENT_HIGH" to emptyList()))
        assertEquals(c, WearAlarmConfig.fromMap(c.toMap()))
        assertEquals(cfg, WearAlarmConfig.fromMap(cfg.toMap()))
    }

    @Test fun configuracaoRuim_eRecusada() {
        val m = cfg.toMap()
        for (k in listOf("v", "noSignal", "lowHigh", "urgentLow", "low", "high", "urgentHigh", "vibrations"))
            assertNull(k, WearAlarmConfig.fromMap(m - k))
        assertNull("versão mais nova", WearAlarmConfig.fromMap(m + ("v" to 2)))
        assertNull("limites fora de ordem", WearAlarmConfig.fromMap(m + ("low" to 300)))
        assertNull(WearAlarmConfig.fromMap(emptyMap()))
    }

    // ── O alerta do celular sai da tela quando passa ──
    private fun alerted(kind: String) = none.copy(phoneAlertKind = kind, phoneAlertAtMs = t)
    private fun after(zone: SnapshotZone, at: Long = t + 5 * min) = reading(at = at).copy(zone = zone)
    private fun over(kind: String, s: WatchFaceSnapshot, now: Long = t + 6 * min) = WearAlarmRules.phoneAlertOver(alerted(kind), s, now)

    @Test fun alertaDoCelular_saiQuandoALeituraSeguinteNormaliza() {
        assertTrue(over("LOW", after(SnapshotZone.NORMAL)))
        assertTrue(over("URGENT_HIGH", after(SnapshotZone.NORMAL)))
        assertTrue(over("QUICK_DROP", after(SnapshotZone.HIGH)))
        assertFalse("ainda baixa", over("URGENT_LOW", after(SnapshotZone.LOW)))
        assertFalse("caiu rápido e agora está baixa", over("QUICK_DROP", after(SnapshotZone.LOW)))
        assertFalse("ainda alta", over("HIGH", after(SnapshotZone.URGENT_HIGH)))
        assertFalse("leitura de antes do alerta", over("LOW", after(SnapshotZone.NORMAL, at = t - min)))
        assertFalse("nenhum alerta na tela", WearAlarmRules.phoneAlertOver(none, after(SnapshotZone.NORMAL), t + 6 * min))
    }

    @Test fun alertaDeSemSinal_saiComQualquerLeituraRecente_ePrevisaoFica() {
        assertTrue(over("STALE", after(SnapshotZone.LOW)))
        assertFalse("a leitura também está velha", over("STALE", after(SnapshotZone.NORMAL), now = t + 60 * min))
        assertFalse(over("PREDICTIVE", after(SnapshotZone.NORMAL)))
    }
}
