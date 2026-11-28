package com.gluview.app.data.aaps

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Campos como o `TizenPlugin` do AAPS 4.0.0 monta o broadcast `info.nightscout.androidaps.status`. */
class AapsLiveStatusTest {
    private val now = 1_800_000_000_000L

    private fun full(): Map<String, Any?> = mapOf(
        "glucoseMgdl" to 132.0, "glucoseTimeStamp" to now - 120_000L, "units" to "mg/dl",
        "bolusIob" to 1.0, "basalIob" to 0.25, "iob" to 1.25, "cob" to 18.0, "futureCarbs" to 0.0,
        "phoneBattery" to 80, "rigBattery" to 80,
        "suggestedTimeStamp" to now - 60_000L,
        "suggested" to """{"eventualBG":110,"reason":"COB: 18, Dev: 4","COB":18,"IOB":1.25,
            "predBGs":{"IOB":[132,128,124,120],"ZT":[132,126,119],"COB":[132,140,"x",150],"UAM":[132]}}""",
        "enactedTimeStamp" to now - 50_000L,
        "enacted" to """{"rate":1.2,"duration":30,"reason":"Temp 1.2<1.0"}""",
        "basalTimeStamp" to now, "baseBasal" to 0.8, "profile" to "Padrão",
        "tempBasalStart" to now - 10 * 60_000L, "tempBasalDurationInMinutes" to 30L, "tempBasalPercent" to 150,
        "pumpTimeStamp" to now - 30_000L, "pumpBattery" to 60, "pumpReservoir" to 112.5, "pumpStatus" to "Normal"
    )

    @Test fun reads_the_whole_status() {
        val s = AapsLiveStatus.parse(full(), now)!!
        assertEquals(1.25, s.iob!!, 1e-9)
        assertEquals(0.25, s.basalIob!!, 1e-9)
        assertEquals(18.0, s.cob!!, 1e-9)
        assertEquals(0.8, s.baseBasal!!, 1e-9)
        assertEquals(150, s.tempBasalPercent)
        assertEquals(1.2, s.tempBasalRate!!, 1e-9)        // 150% de 0,8
        assertEquals(20, s.tempBasalMin)                   // 30 min, começou há 10
        assertEquals(110.0, s.eventualBg!!, 1e-9)
        assertTrue(s.enacted)
        assertEquals(now - 50_000L, s.loopAtMs)
        assertEquals("Temp 1.2<1.0", s.reason)
        assertEquals(112.5, s.reservoirU!!, 1e-9)
        assertEquals(60, s.pumpBatteryPct)
        assertEquals("Padrão", s.profileName)
        assertEquals(now - 120_000L, s.glucoseAtMs)
        assertTrue(s.fromPhone)
        assertEquals(listOf(132, 128, 124, 120), s.predictions["IOB"])
        assertEquals(listOf(132, 140, 150), s.predictions["COB"])   // o que não é número sai
        assertNull(s.predictions["UAM"])                             // só o "agora": nada a prever
        assertEquals(now - 60_000L, s.predictionsAtMs)
    }

    @Test fun absolute_temp_basal_wins_and_missing_cob_is_null() {
        val x = full() + mapOf("tempBasalAbsolute" to 0.0, "cob" to -1.0) - "tempBasalPercent"
        val s = AapsLiveStatus.parse(x, now)!!
        assertEquals(0.0, s.tempBasalRate!!, 1e-9)
        assertNull(s.cob)
    }

    @Test fun suggestion_only_is_not_enacted() {
        val s = AapsLiveStatus.parse(full() - "enacted" - "enactedTimeStamp", now)!!
        assertFalse(s.enacted)
        assertEquals(now - 60_000L, s.loopAtMs)
        assertEquals("COB: 18, Dev: 4", s.reason)
    }

    @Test fun bolus_progress_alone_is_ignored_and_garbage_does_not_crash() {
        assertNull(AapsLiveStatus.parse(mapOf("progressPercent" to 40, "progressStatus" to "Bolus"), now))
        assertNull(AapsLiveStatus.parse(emptyMap(), now))
        val s = AapsLiveStatus.parse(mapOf("iob" to "texto", "baseBasal" to 0.7, "suggested" to "{quebrado"), now)
        assertNotNull(s)
        assertNull(s!!.iob)
        assertNull(s.eventualBg)
    }

    @Test fun survives_a_round_trip_to_storage() {
        val s = AapsLiveStatus.parse(full(), now)!!
        assertEquals(s, AapsLiveStatus.fromJson(AapsLiveStatus.toJson(s)))
        assertNull(AapsLiveStatus.fromJson("lixo"))
    }
}
