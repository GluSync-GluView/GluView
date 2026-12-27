package com.gluview.wear.contract

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Plano 17, Fase 4 — contrato do diário entre relógio e celular. */
class WearDiaryTest {
    @Test fun `registro do relogio vai e volta`() {
        val e = WearDiaryEntry("u1", "insulin", 4.5, 1000L, "rapid", "Humalog")
        assertEquals(e, WearDiaryEntry.fromMap(e.toMap()))
    }

    @Test fun `recusa tipo desconhecido, valor fora da faixa e versao futura`() {
        assertNull(WearDiaryEntry.fromMap(WearDiaryEntry("u", "note", 1.0, 1L).toMap()))
        assertNull(WearDiaryEntry.fromMap(WearDiaryEntry("u", "meal", 900.0, 1L).toMap()))
        assertNull(WearDiaryEntry.fromMap(WearDiaryEntry("u", "meal", 30.0, 1L).toMap() + (WearDiaryEntry.K_VERSION to 99)))
    }

    @Test fun `coroa anda no passo e para nos limites`() {
        assertEquals(35.0, WearDiaryLimits.turn("meal", 30.0, 5), 0.0)
        assertEquals(4.0, WearDiaryLimits.turn("insulin", 4.5, -1), 0.0)
        assertEquals(0.5, WearDiaryLimits.turn("insulin", 1.0, -10), 0.0)
        assertEquals(0.6, WearDiaryLimits.turn("ketone", 0.5, 1), 1e-9)
        assertEquals(600.0, WearDiaryLimits.turn("fingerstick", 598.0, 10), 0.0)
        assertTrue(WearDiaryLimits.valid("exercise", 30.0))
        assertFalse(WearDiaryLimits.valid("exercise", 0.0))
    }

    @Test fun `resumo do dia vai e volta`() {
        val d = WearDayInfo(45.0, 6.5, 18.0, "Basal", 5000L, listOf("Alerta: baixa 62", "Lembrete adiado"),
            listOf(WearDayInfo.WearItem("i1", "Tresiba", "basal")), listOf(WearDayInfo.WearItem("f1", "Café", "40")), 99L)
        assertEquals(d, WearDayInfo.fromMap(d.toMap()))
        val mmol = d.copy(unit = SnapshotUnit.MMOL_L, owner = "ana")
        assertEquals(mmol, WearDayInfo.fromMap(mmol.toMap()))
        assertNull("celular antigo não diz a unidade", WearDayInfo.fromMap(d.toMap())!!.unit)
    }

    private fun day(at: Long, carbs: Double = 45.0) = WearDayInfo(carbs, 6.5, 18.0, "", 0L, emptyList(), emptyList(),
        listOf(WearDayInfo.WearItem("a", "Café", "12.5"), WearDayInfo.WearItem("b", "Sem carbo", "0"), WearDayInfo.WearItem("c", "Festa", "450")), at)

    @Test fun `registro diz de qual conta era o relogio`() {
        val e = WearDiaryEntry("u1", "meal", 12.5, 1000L, owner = "ana")
        assertEquals(e, WearDiaryEntry.fromMap(e.toMap()))
        assertNull(WearDiaryEntry.fromMap(WearDiaryEntry("u1", "meal", 12.5, 1000L).toMap())!!.owner)
    }

    @Test fun `registro de outra conta espera por ela e depois e recusado`() {
        val e = WearDiaryEntry("u1", "meal", 30.0, 1000L, owner = "ana")
        val week = WearDiaryFate.OTHER_ACCOUNT_WAIT_MS
        assertEquals(WearDiaryFate.SAVE, WearDiaryFate.of(e, "ana", 1000L + 2 * week))
        assertEquals(WearDiaryFate.WAIT, WearDiaryFate.of(e, "bia", 1000L + week))
        assertEquals(WearDiaryFate.REFUSE, WearDiaryFate.of(e, "bia", 1001L + week))
        assertEquals("relógio antigo não diz a conta", WearDiaryFate.SAVE, WearDiaryFate.of(e.copy(owner = null), "bia", 2000L))
        assertEquals("formato inválido", WearDiaryFate.REFUSE, WearDiaryFate.of(null, "ana", 1000L))
    }

    @Test fun `ponta de dedo gira em mmol e e guardada em mg`() {
        val mmol = SnapshotUnit.MMOL_L
        val start = WearDiaryLimits.range("fingerstick", mmol).start
        assertEquals(6.8, WearDiaryLimits.turn("fingerstick", start, 1, mmol), 1e-9)
        assertEquals(1.2, WearDiaryLimits.turn("fingerstick", start, -500, mmol), 1e-9)
        for (v in listOf(1.2, 3.9, 6.7, 10.0, 33.3)) {
            val stored = WearDiaryLimits.toStored("fingerstick", v, mmol)
            assertTrue("$v vira $stored, fora do que o celular aceita", WearDiaryLimits.valid("fingerstick", stored))
            assertEquals(v, WearDiaryLimits.toShown("fingerstick", stored, mmol), 1e-9)
        }
        assertEquals(70.2, WearDiaryLimits.toStored("fingerstick", 3.9, mmol), 1e-9)
        assertEquals("os outros tipos não mudam", 4.5, WearDiaryLimits.toStored("insulin", 4.5, mmol), 0.0)
        assertEquals(120.0, WearDiaryLimits.toStored("fingerstick", 120.0, SnapshotUnit.MG_DL), 0.0)
    }

    @Test fun `favorita que o diario recusaria nao e oferecida`() {
        assertEquals(listOf("a"), day(1L).usableFavorites.map { it.uuid })
    }

    @Test fun `resumo igual so vai de novo de hora em hora ou na virada do dia`() {
        val utc = java.time.ZoneOffset.UTC
        val noon = 1_794_139_200_000L // 12:00 UTC
        val sent = day(noon)
        assertTrue(WearDayInfo.worthSending(null, sent, utc))
        assertFalse(WearDayInfo.worthSending(sent, day(noon + 5 * 60_000), utc))
        assertTrue(WearDayInfo.worthSending(sent, day(noon + 5 * 60_000, carbs = 60.0), utc))
        assertTrue(WearDayInfo.worthSending(sent, day(noon + 60 * 60_000), utc))
        val late = noon + 11 * 3_600_000L + 58 * 60_000L // 23:58
        assertTrue("dia novo", WearDayInfo.worthSending(day(late), day(late + 5 * 60_000), utc))
        assertTrue("relógio do celular voltou", WearDayInfo.worthSending(sent, day(noon - 1), utc))
    }
}
