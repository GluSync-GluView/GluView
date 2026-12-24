package com.gluview.app.wear

import com.gluview.app.domain.model.GlucoseReading
import com.gluview.app.domain.model.GlucoseThresholds
import com.gluview.app.domain.model.GlucoseZone
import com.gluview.app.util.GlucoseUnit
import com.gluview.wear.contract.SnapshotSource
import com.gluview.wear.contract.SnapshotUnit
import com.gluview.wear.contract.SnapshotZone
import com.gluview.wear.contract.WatchFaceSnapshot
import org.junit.Assert.assertEquals
import org.junit.Test

class WearBridgeTest {
    private val now = 1_794_150_000_000L
    private val limits = GlucoseThresholds(54f, 72f, 190f, 270f)

    private fun reading(zone: GlucoseZone = GlucoseZone.NORMAL, sgv: Double = 112.4, stale: Boolean = false) =
        GlucoseReading(sgvMgDl = sgv, direction = "FortyFiveDown", arrow = "↘", timestamp = "14:00",
            zone = zone, delta = -3, isStale = stale, epochMs = now - 120_000)

    @Test fun converteLeituraComLimitesDoUsuario() {
        val s = WearBridge.buildSnapshot(reading(), limits, GlucoseUnit.MMOL_L, use24h = false, staleAfterMin = 20)
        assertEquals(112, s.sgvMgdl)
        assertEquals(-3, s.deltaMgdl)
        assertEquals(now - 120_000, s.measuredAtMs)
        assertEquals(listOf(54, 72, 190, 270), listOf(s.urgentLowMgdl, s.lowMgdl, s.highMgdl, s.urgentHighMgdl))
        assertEquals(SnapshotUnit.MMOL_L, s.unit)
        assertEquals(false, s.use24h)
        assertEquals(SnapshotSource.PHONE, s.source)
        assertEquals(20, s.staleAfterMin)
        // O que sai do celular sempre volta íntegro no relógio.
        assertEquals(s, WatchFaceSnapshot.fromMap(s.toMap()))
    }

    @Test fun zonaStaleDoCelular_eReclassificadaPeloValor_relogioDecideAIdade() {
        val s = WearBridge.buildSnapshot(reading(GlucoseZone.STALE, sgv = 60.0, stale = true), limits,
            GlucoseUnit.MG_DL, use24h = true, staleAfterMin = 20)
        assertEquals(SnapshotZone.LOW, s.zone)
    }

    @Test fun limiteDeDadoVelhoForaDaFaixa_eLimitado() {
        assertEquals(120, WearBridge.buildSnapshot(reading(), limits, GlucoseUnit.MG_DL, true, 500).staleAfterMin)
        assertEquals(1, WearBridge.buildSnapshot(reading(), limits, GlucoseUnit.MG_DL, true, 0).staleAfterMin)
    }

    @Test fun direcaoComoSetaOuNome_viraNomeNightscout() {
        assertEquals("Flat", WearBridge.nightscoutDirection("→"))
        assertEquals("DoubleDown", WearBridge.nightscoutDirection("↓↓"))
        assertEquals("FortyFiveUp", WearBridge.nightscoutDirection("FortyFiveUp"))
        assertEquals("NONE", WearBridge.nightscoutDirection("?"))
        val s = WearBridge.buildSnapshot(reading().copy(direction = "↓↓", arrow = "↓↓"), limits, GlucoseUnit.MG_DL, true, 20)
        assertEquals("DoubleDown", s.direction)
        assertEquals("⇊", s.arrow(now))
    }

    @Test fun levaSensorEBateria_paraOsComponentesDoVisor() {
        val sensor = com.gluview.app.data.sibionics.SibionicsSensorStatus(connected = true, sensorStartMs = now - 4 * 86_400_000L)
        val s = WearBridge.buildSnapshot(reading(), limits, GlucoseUnit.MG_DL, true, 20, sensor = sensor, phoneBatteryPct = 77)
        assertEquals(now - 4 * 86_400_000L, s.sensorStartMs)
        assertEquals(true, s.sensorConnected)
        assertEquals(77, s.phoneBatteryPct)
        // Sem sensor (início desconhecido) e bateria fora de faixa: não manda.
        val vazio = WearBridge.buildSnapshot(reading(), limits, GlucoseUnit.MG_DL, true, 20,
            sensor = com.gluview.app.data.sibionics.SibionicsSensorStatus(), phoneBatteryPct = -1)
        assertEquals(null, vazio.sensorStartMs)
        assertEquals(false, vazio.sensorConnected)
        assertEquals(null, vazio.phoneBatteryPct)
    }

    @Test fun levaDeQuemEh_eONomeDaPessoaAcompanhada() {
        val s = WearBridge.buildSnapshot(reading().copy(patientId = "p1", patientName = " Ana "), limits, GlucoseUnit.MG_DL, true, 20, owner = "marca")
        assertEquals("marca", s.owner)
        assertEquals("Ana", s.subject)
        assertEquals(s, WatchFaceSnapshot.fromMap(s.toMap()))
        assertEquals("a própria glicemia não leva nome", null, WearBridge.buildSnapshot(reading(), limits, GlucoseUnit.MG_DL, true, 20).subject)
    }

    // ── Avisos próprios do relógio ──
    private val rules = com.gluview.wearables.core.WearableAlertSettings.defaults(false)
    private fun alarmConfig(zones: Map<GlucoseZone, Set<com.gluview.app.alert.AlertType>>, quiet: Pair<Int, Int>? = 23 to 7) =
        WearBridge.buildAlarmConfig(noSignal = true, lowHigh = true, limits = limits, rules = rules, zones = zones,
            silencedUntilMs = 5L, warmupUntilMs = 7L, repeatMin = 500, quietHours = quiet)

    @Test fun avisosProprios_seguemOsAlertasELimitesDoCelular() {
        val n = com.gluview.app.alert.AlertType.NOTIFICATION; val a = com.gluview.app.alert.AlertType.ALARM
        val c = alarmConfig(mapOf(GlucoseZone.LOW to setOf(n, a), GlucoseZone.HIGH to setOf(n), GlucoseZone.URGENT_HIGH to emptySet(),
            GlucoseZone.STALE to emptySet(), GlucoseZone.NORMAL to setOf(n)))
        assertEquals(listOf(54, 72, 190, 270), listOf(c.urgentLowMgdl, c.lowMgdl, c.highMgdl, c.urgentHighMgdl))
        // Alta urgente está desligada no celular: não vai. "Sem leitura" vai sempre (o interruptor é outro).
        assertEquals(setOf("LOW", "HIGH", "STALE"), c.vibrations.keys)
        assertEquals("só notificação = calada no silêncio noturno", setOf("HIGH"), c.quietKinds)
        assertEquals(120, c.repeatMin)
        assertEquals(c, com.gluview.wear.contract.WearAlarmConfig.fromMap(c.toMap()))
        assertEquals(-1, alarmConfig(emptyMap(), quiet = null).quietStartHour)
    }
}
