package com.gluview.wear.complication

import com.gluview.wear.contract.SnapshotSource
import com.gluview.wear.contract.SnapshotUnit
import com.gluview.wear.contract.SnapshotZone
import com.gluview.wear.contract.WatchFaceSnapshot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Textos das complications de informação: mesmas regras do visor da Mi Band (ComponentKind do :app). */
class InfoTextsTest {
    private val now = 1_794_150_000_000L
    private fun snap(sgv: Int, ageMin: Long = 2) = WatchFaceSnapshot(
        sgvMgdl = sgv, deltaMgdl = 0, direction = "Flat", measuredAtMs = now - ageMin * 60_000,
        zone = SnapshotZone.NORMAL, urgentLowMgdl = 55, lowMgdl = 70, highMgdl = 180, urgentHighMgdl = 250,
        unit = SnapshotUnit.MG_DL, use24h = true, source = SnapshotSource.PHONE,
    )

    @Test fun alertaDeBaixa_ateOLimite() {
        assertTrue(InfoTexts.alertActive(snap(69), now, low = true))
        assertTrue("no limite exato a cor já é de baixa", InfoTexts.alertActive(snap(70), now, low = true))
        assertFalse(InfoTexts.alertActive(snap(71), now, low = true))
        assertTrue("a baixa que a calibração escondia", InfoTexts.alertActive(snap(82).copy(zone = SnapshotZone.LOW), now, low = true))
        assertFalse(InfoTexts.alertActive(snap(69), now, low = false))
    }

    @Test fun alertaDeAlta_doLimiteParaCima() {
        assertTrue(InfoTexts.alertActive(snap(181), now, low = false))
        assertTrue(InfoTexts.alertActive(snap(180), now, low = false))
        assertFalse(InfoTexts.alertActive(snap(179), now, low = false))
    }

    @Test fun leituraVelha_nuncaMostraAlerta() {
        assertFalse(InfoTexts.alertActive(snap(50, ageMin = 30), now, low = true))
        assertFalse(InfoTexts.alertActive(null, now, low = true))
    }

    @Test fun sensorEBateria() {
        val s = snap(112).copy(sensorStartMs = now - 3 * 86_400_000L, sensorConnected = true, phoneBatteryPct = 45)
        assertEquals("3d", InfoTexts.sensorDays(s, now))
        assertEquals("ON", InfoTexts.sensorOnOff(s))
        assertEquals("45%", InfoTexts.phoneBattery(s))
        assertEquals("--", InfoTexts.sensorDays(snap(112), now))
        assertNull(InfoTexts.sensorOnOff(snap(112)))
        assertNull(InfoTexts.phoneBattery(snap(112)))
    }
}
