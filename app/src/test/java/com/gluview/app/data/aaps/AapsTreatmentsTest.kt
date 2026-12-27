package com.gluview.app.data.aaps

import com.gluview.app.data.diary.DiaryType
import com.gluview.app.data.local.entity.EventLogEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** JSON como as extensões `toJson` do plugin "xDrip+" do AAPS 4.0.0 montam cada tratamento. */
class AapsTreatmentsTest {
    private val t = 1_800_000_000_000L

    private fun bolus(u: Double, smb: Boolean = false, type: String = if (smb) "SMB" else "NORMAL", valid: Boolean = true, id: String? = null) =
        """{"eventType":"${if (smb) "Correction Bolus" else "Meal Bolus"}","insulin":$u,"created_at":"2027-01-15T08:00:00Z","date":$t,
           "type":"$type","notes":null,"isValid":$valid,"isSMB":$smb${id?.let { ",\"_id\":\"$it\"" } ?: ""}}"""

    private fun carbs(g: Double, valid: Boolean = true, id: String? = null) =
        """{"eventType":"${if (g < 12) "Carb Correction" else "Meal Bolus"}","carbs":$g,"notes":null,"created_at":"2027-01-15T08:00:00Z",
           "isValid":$valid,"date":$t${id?.let { ",\"_id\":\"$it\"" } ?: ""}}"""

    private val wizard = """{"eventType":"Bolus Wizard","created_at":"x","isValid":true,"bolusCalculatorResult":"{}","date":$t,"glucose":120,"units":"mg/dl"}"""
    private val tempBasal = """{"created_at":"x","eventType":"Temp Basal","isValid":true,"duration":30,"rate":1.2,"absolute":1.2,"date":$t}"""

    @Test fun keeps_normal_bolus_and_carbs_only() {
        val items = AapsTreatments.parse("[${bolus(4.5)},${carbs(45.0)},${bolus(0.2, smb = true)},${bolus(0.7, type = "PRIMING")},$wizard,$tempBasal]")
        assertEquals(2, items.size)
        assertEquals(AapsTreatments.Kind.BOLUS, items[0].kind); assertEquals(4.5, items[0].amount, 1e-9)
        assertEquals(AapsTreatments.Kind.CARBS, items[1].kind); assertEquals(45.0, items[1].amount, 1e-9)
        assertEquals(t, items[1].atMs)
    }

    @Test fun uuid_does_not_change_when_the_cloud_id_arrives_later() {
        val before = AapsTreatments.parse("[${carbs(30.0)}]").single()
        val after = AapsTreatments.parse("[${carbs(30.0, id = "abc123")}]").single()
        assertEquals(before.uuid, after.uuid)
        assertTrue(before.uuid.startsWith("aaps-carbs-"))
        assertEquals("abc123", after.nsId)
    }

    @Test fun invalid_flag_is_read() {
        assertFalse(AapsTreatments.parse("[${bolus(2.0, valid = false)}]").single().valid)
    }

    @Test fun impossible_amounts_and_times_are_dropped() {
        fun ok(json: String, now: Long = t) = AapsTreatments.plausible(AapsTreatments.parse("[$json]"), now).size
        assertEquals(1, ok(bolus(25.0))); assertEquals(1, ok(carbs(300.0)))
        assertEquals(0, ok(bolus(1000.0))); assertEquals(0, ok(carbs(5000.0)))
        assertEquals(1, ok(bolus(3.0), now = t - 60_000)) // relógios com um minuto de diferença
        assertEquals(0, ok(bolus(3.0), now = t - 3_600_000))
        assertEquals(1, ok(bolus(3.0), now = t + 30L * 86_400_000)) // o AAPS manda o histórico ao reconectar
        assertEquals(0, ok(bolus(3.0), now = t + 200L * 86_400_000))
        assertEquals("carboidrato marcado para daqui a 1 h", 1, ok(carbs(40.0), now = t - 3_600_000))
        assertEquals(0, ok(carbs(40.0), now = t - 86_400_000))
    }

    @Test fun a_micro_bolus_counts_as_a_sign_of_the_pump() {
        val smb = "[${bolus(0.2, smb = true)}]"
        assertTrue(AapsTreatments.parse(smb).isEmpty()); assertTrue(AapsTreatments.hasAny(smb))
        assertFalse(AapsTreatments.hasAny("[]")); assertFalse(AapsTreatments.hasAny("x")); assertFalse(AapsTreatments.hasAny(null))
    }

    @Test fun garbage_gives_nothing() {
        assertTrue(AapsTreatments.parse(null).isEmpty())
        assertTrue(AapsTreatments.parse("{nao e array").isEmpty())
        assertTrue(AapsTreatments.parse("""[{"insulin":"x","isSMB":false,"date":$t},{"carbs":0,"date":$t},{"carbs":10}]""").isEmpty())
    }

    private fun gluviewMeal(uuid: String, g: Double, at: Long = t) =
        EventLogEntity(occurredAt = at, type = DiaryType.MEAL.key, value = g, uuid = uuid)

    @Test fun echo_of_a_gluview_entry_is_recognized_by_id_or_by_time_and_value() {
        val item = AapsTreatments.parse("[${carbs(30.0, id = "uuid-gluview")}]").single()
        val mine = gluviewMeal("uuid-gluview", 30.0)
        assertEquals(mine, AapsTreatments.echoOf(item, mine, emptyList()))
        val noId = AapsTreatments.parse("[${carbs(30.0)}]").single()
        assertEquals("u2", AapsTreatments.echoOf(noId, null, listOf(gluviewMeal("u2", 30.0, t + 500)))?.uuid)
        // Valor diferente ou outra hora: é do AAPS mesmo.
        assertNull(AapsTreatments.echoOf(noId, null, listOf(gluviewMeal("u3", 25.0))))
        assertNull(AapsTreatments.echoOf(noId, null, listOf(gluviewMeal("u4", 30.0, t + 5_000))))
        // Um registro que já veio do AAPS não conta como "do GluView".
        val fromAaps = AapsTreatments.toEntry(noId, "eu@example.invalid", t)
        assertNull(AapsTreatments.echoOf(noId, fromAaps, listOf(fromAaps)))
    }

    @Test fun aaps_keeps_whole_grams_so_the_echo_of_a_fraction_is_still_ours() {
        fun echo(sent: Double, back: Double) = AapsTreatments.echoOf(AapsTreatments.parse("[${carbs(back)}]").single(), null, listOf(gluviewMeal("u", sent)))
        assertEquals("u", echo(12.5, 13.0)?.uuid); assertEquals("u", echo(29.6, 30.0)?.uuid); assertEquals("u", echo(12.4, 12.0)?.uuid)
        assertNull("outra refeição", echo(12.0, 13.0))
        // Insulina não é arredondada: meia unidade a mais é outra dose.
        val rapid = EventLogEntity(occurredAt = t, type = DiaryType.INSULIN.key, subtype = "rapid", value = 4.0, uuid = "i")
        assertNull(AapsTreatments.echoOf(AapsTreatments.parse("[${bolus(4.5)}]").single(), null, listOf(rapid)))
    }

    @Test fun entry_is_read_only_kind_and_never_dirty() {
        val e = AapsTreatments.toEntry(AapsTreatments.parse("[${bolus(3.0)}]").single(), "eu@example.invalid", t)
        assertEquals(EventLogEntity.SOURCE_AAPS, e.source)
        assertEquals(DiaryType.INSULIN.key, e.type)
        assertEquals("rapid", e.subtype)
        assertFalse(e.dirty)
    }
}
