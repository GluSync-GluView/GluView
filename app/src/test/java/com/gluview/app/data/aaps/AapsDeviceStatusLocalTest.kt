package com.gluview.app.data.aaps

import com.gluview.app.nightscout.AapsDeviceStatus
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant

/**
 * Plano 25, L1.4 — devicestatus que o plugin "xDrip+" do AAPS 4.0.0 manda pelo celular
 * (`DeviceStatusExtension.toJson`): traz `predBGs` mesmo em loop aberto, quando o estado dos
 * "Apps companheiros externos" ainda não traz a sugestão.
 */
class AapsDeviceStatusLocalTest {
    private val now = 1_800_000_000_000L
    private val iso = { ms: Long -> Instant.ofEpochMilli(ms).toString() }

    private fun deviceStatus(at: Long) = JSONObject("""
        {"created_at":"${iso(at + 5_000)}","device":"openaps://samsung SM-S711B",
         "pump":{"reservoir":50,"battery":{"percent":50},"status":{"status":"Loop aberto"}},
         "openaps":{"suggested":{"bg":124,"tick":-7,"eventualBG":58,"timestamp":"${iso(at)}",
           "reason":"COB: 0, Dev: -10","predBGs":{"IOB":[124,117,110,104],"ZT":[124,118,112]}}},
         "uploaderBattery":72}""")

    @Test fun reads_predictions_from_the_local_device_status() {
        val s = AapsDeviceStatus.parse(deviceStatus(now))!!
        assertEquals(listOf(124, 117, 110, 104), s.predictions["IOB"])
        assertEquals(now, s.predictionsAtMs)
        assertEquals(58.0, s.eventualBg!!, 1e-9)
    }

    @Test fun live_status_without_suggestion_keeps_predictions_from_device_status() {
        val live = AapsLiveStatus.parse(mapOf("iob" to 0.0, "cob" to 0.0, "baseBasal" to 0.8, "basalTimeStamp" to now), now)!!
        val ds = AapsDeviceStatus.parse(deviceStatus(now - 60_000))
        val merged = AapsLiveStatus.withNewestPredictions(live, ds)
        assertEquals(listOf(124, 117, 110, 104), merged.predictions["IOB"])
        assertEquals(now - 60_000, merged.predictionsAtMs)
        assertEquals(58.0, merged.eventualBg!!, 1e-9)
        assertEquals(0.8, merged.baseBasal!!, 1e-9)          // o resto vem do estado ao vivo
        assertTrue(merged.fromPhone)
    }

    @Test fun older_predictions_never_replace_newer_ones() {
        val newer = AapsDeviceStatus.parse(deviceStatus(now))!!.copy(fromPhone = true)
        val older = AapsDeviceStatus.parse(deviceStatus(now - 10 * 60_000))
        assertSame(newer, AapsLiveStatus.withNewestPredictions(newer, older))
        assertSame(newer, AapsLiveStatus.withNewestPredictions(newer, null))
        assertNotNull(AapsLiveStatus.withNewestPredictions(older!!, newer).predictionsAtMs)
        assertEquals(now, AapsLiveStatus.withNewestPredictions(older, newer).predictionsAtMs)
    }
}
